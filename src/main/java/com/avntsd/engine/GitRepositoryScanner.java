package com.avntsd.engine;

import com.avntsd.diag.Diagnostic;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Partial-clone source intake. Only selected source blobs and reachable in-repository headers are materialized. */
public final class GitRepositoryScanner {
    private GitRepositoryScanner() {}
    private static final Duration GIT_TIMEOUT = Duration.ofMinutes(5);
    private static final long MAX_COMMAND_OUTPUT = 128L * 1024 * 1024;
    private static final long MAX_BLOB_BYTES = 16L * 1024 * 1024;
    private static final int MAX_TREE_ENTRIES = 2_000_000;
    private static final int MAX_HEADERS = 20_000;
    private static final Pattern INCLUDE = Pattern.compile("(?m)^[ \\t]*#[ \\t]*include[ \\t]*[\"<]([^\">\\r\\n]+)[\">]");
    private static final Set<String> SOURCE_EXT = Set.of(".c", ".cc", ".cpp", ".cxx", ".c++");
    private static final Set<String> HEADER_EXT = Set.of(".h", ".hh", ".hpp", ".hxx", ".inc", ".ipp", ".tpp");

    public record Result(Path workspace, Path worktree, List<Path> irFiles, List<Diagnostic> diagnostics,
                         Map<String,Object> report, boolean retained) {
        public Result { irFiles=List.copyOf(irFiles); diagnostics=List.copyOf(diagnostics); report=Collections.unmodifiableMap(new LinkedHashMap<>(report)); }
        public void cleanup() throws IOException { if (!retained) deleteTree(workspace); }
    }

    public static Result scan(String remote, String ref, List<String> sourceGlobs, List<String> headerGlobs,
                              int maxFiles, String clang, List<String> clangArgs, boolean keepWorktree) throws IOException {
        if (remote == null || remote.isBlank()) throw new IOException("Git remote is required");
        // A remote beginning with '-' would be parsed by git as an option (e.g. --upload-pack=<command>).
        if (remote.startsWith("-") || remote.indexOf('\0') >= 0 || remote.indexOf('\n') >= 0)
            throw new IOException("refusing a Git remote that begins with '-' or contains control characters");
        if (ref != null && (ref.startsWith("-") || ref.indexOf('\0') >= 0 || ref.indexOf('\n') >= 0))
            throw new IOException("refusing a Git ref that begins with '-' or contains control characters");
        if (maxFiles < 1 || maxFiles > 5000) throw new IOException("--max-files must be between 1 and 5000");
        if (sourceGlobs.size() > 64 || headerGlobs.size() > 64) throw new IOException("at most 64 path patterns are allowed per pattern class");
        Path temp = Files.createTempDirectory("avntsd-git-scan-");
        Path repository = temp.resolve("repository");
        boolean success = false;
        try {
            List<String> clone = new ArrayList<>(List.of("git", "clone", "--quiet", "--filter=blob:none", "--no-checkout", "--depth=1", "--no-tags"));
            if (ref != null && !ref.isBlank() && !looksLikeCommit(ref)) { clone.add("--branch"); clone.add(ref); }
            clone.add("--"); clone.add(remote); clone.add(repository.toString());
            CommandResult cloneResult = run(temp, clone, GIT_TIMEOUT, 2 * 1024 * 1024);
            String cloneText = cloneResult.stdoutText() + "\n" + cloneResult.stderrText();
            String lowerCloneText = cloneText.toLowerCase(Locale.ROOT);
            if (lowerCloneText.contains("filtering not recognized")
                    || lowerCloneText.contains("filtering not supported"))
                throw new IOException("remote Git server does not support blob filtering; refusing a full-clone fallback");
            if (cloneResult.exitCode() != 0) {
                String detail = cloneResult.stderrText().strip();
                if (detail.isEmpty()) detail = cloneResult.stdoutText().strip();
                if (!detail.isEmpty()) detail = detail.replace(remote, sanitizeRemote(remote));
                throw new IOException("Git clone failed (" + cloneResult.exitCode() + ")"
                        + (detail.isEmpty() ? "" : ": " + detail));
            }
            if (ref != null && !ref.isBlank() && looksLikeCommit(ref))
                runChecked(temp, List.of("git","-C",repository.toString(),"fetch","--quiet","--depth=1","origin",ref), GIT_TIMEOUT, 2 * 1024 * 1024);
            String revision = output(run(temp, List.of("git","-C",repository.toString(),"rev-parse",ref != null && looksLikeCommit(ref) ? "FETCH_HEAD" : "HEAD"), GIT_TIMEOUT, 4096)).strip();
            String promisor = output(run(temp, List.of("git","-C",repository.toString(),"config","--get","remote.origin.promisor"), GIT_TIMEOUT, 4096)).strip();
            String filter = output(run(temp, List.of("git","-C",repository.toString(),"config","--get","remote.origin.partialclonefilter"), GIT_TIMEOUT, 4096)).strip();
            if (!promisor.equalsIgnoreCase("true") || !filter.equals("blob:none"))
                throw new IOException("Git did not establish a blob:none promisor clone; refusing to proceed as though the repository were partial");

            byte[] treeBytes = run(temp, List.of("git","-C",repository.toString(),"ls-tree","-r","-z","--name-only",revision), GIT_TIMEOUT, MAX_COMMAND_OUTPUT).stdout();
            String tree = new String(treeBytes, StandardCharsets.UTF_8);
            List<String> paths = new ArrayList<>();
            for (String path : tree.split("\\u0000")) if (!path.isBlank()) paths.add(path);
            if (paths.size() > MAX_TREE_ENTRIES) throw new IOException("repository tree exceeds the " + MAX_TREE_ENTRIES + " entry safety limit");
            Set<String> pathSet = new HashSet<>(paths);
            Map<String,List<String>> pathsByName = new HashMap<>();
            for (String path : paths) pathsByName.computeIfAbsent(path.substring(path.lastIndexOf('/') + 1), k -> new ArrayList<>(2)).add(path);
            List<String> sourcePaths = paths.stream().filter(GitRepositoryScanner::isSource)
                    .filter(p -> matchesAny(p, sourceGlobs)).sorted().toList();
            int discoveredSources = sourcePaths.size();
            List<String> selected = sourcePaths.stream().limit(maxFiles).toList();
            if (selected.isEmpty()) throw new IOException("no C/C++ translation units matched the supplied Git path filters");

            Set<String> materialized = new TreeSet<>();
            Deque<String> headerQueue = new ArrayDeque<>();
            for (String source : selected) {
                byte[] bytes = fetchBlob(temp, repository, revision, source);
                writeBlob(repository, source, bytes);
                materialized.add(source);
                enqueueIncludes(new String(bytes, StandardCharsets.UTF_8), parent(source), headerQueue);
            }
            for (String path : paths.stream().filter(GitRepositoryScanner::isHeader)
                    .filter(p -> !headerGlobs.isEmpty() && matchesAny(p, headerGlobs)).sorted().toList()) {
                if (materialized.add(path)) {
                    byte[] bytes = fetchBlob(temp, repository, revision, path);
                    writeBlob(repository,path,bytes);
                    enqueueIncludes(new String(bytes,StandardCharsets.UTF_8),parent(path),headerQueue);
                }
            }
            int headersFetched = 0;
            Set<String> visitedHeaders = new HashSet<>();
            while (!headerQueue.isEmpty()) {
                String include = headerQueue.removeFirst();
                if (!visitedHeaders.add(include) || visitedHeaders.size() > MAX_HEADERS) continue;
                String resolved = resolveHeader(include, pathSet, pathsByName, materialized);
                if (resolved == null || !isHeader(resolved)) continue;
                byte[] bytes = fetchBlob(temp,repository,revision,resolved);
                writeBlob(repository,resolved,bytes);
                materialized.add(resolved); headersFetched++;
                enqueueIncludes(new String(bytes,StandardCharsets.UTF_8),parent(resolved),headerQueue);
            }

            FrontendResult frontend = FrontendRegistry.source().generate(new FrontendRequest(repository, clang, clangArgs, null));
            Path compileDatabase = repository.resolve("compile_commands.json");
            List<String> notes = new ArrayList<>();
            boolean hasCompileDatabase = Files.isRegularFile(compileDatabase);
            if (!hasCompileDatabase) notes.add("No committed compile_commands.json was materialized; Clang uses the bounded default C17/C++17 profile and supplied --clang-arg values.");
            if (discoveredSources > selected.size()) notes.add("Source selection was capped; omitted translation units remain unscanned.");
            if (frontend.irFiles().size() < selected.size()) notes.add("One or more selected translation units did not produce AVIR; inspect frontend diagnostics before interpreting findings.");
            if (!headerGlobs.isEmpty()) notes.add("Explicit header path patterns were applied in addition to recursive direct-include resolution.");
            long diagnosticErrors = frontend.diagnostics().stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR).count();
            long diagnosticWarnings = frontend.diagnostics().stream().filter(d -> d.severity() == Diagnostic.Severity.WARNING).count();
            boolean selectionIncomplete = discoveredSources > selected.size();
            boolean missingBuildContext = !hasCompileDatabase;
            String analysisState = diagnosticErrors > 0 ? "PARTIAL_WITH_ERRORS"
                    : diagnosticWarnings > 0 || selectionIncomplete || missingBuildContext || frontend.irFiles().size() < selected.size()
                    ? "PARTIAL_WITH_WARNINGS" : frontend.irFiles().isEmpty() ? "NO_ANALYZABLE_IR" : "ANALYZED";
            Map<String,Object> report = new LinkedHashMap<>();
            report.put("schema","avntsd-git-scan/1");
            report.put("remote",sanitizeRemote(remote)); report.put("revision",revision);
            report.put("cloneMode","PARTIAL_CLONE_BLOB_NONE_NO_CHECKOUT"); report.put("filter",filter);
            report.put("sourceCandidates",discoveredSources); report.put("sourceFilesSelected",selected.size());
            report.put("sourceFilesMaterialized",selected.size()); report.put("headersMaterialized",headersFetched);
            report.put("totalBlobsMaterialized",materialized.size()); report.put("treeEntriesEnumerated",paths.size());
            report.put("sourcePatterns",List.copyOf(sourceGlobs)); report.put("headerPatterns",List.copyOf(headerGlobs));
            report.put("maxFiles",maxFiles); report.put("irModulesProduced",frontend.irFiles().size());
            report.put("frontendDiagnostics",frontend.diagnostics().size());
            report.put("frontendDiagnosticErrors",diagnosticErrors); report.put("frontendDiagnosticWarnings",diagnosticWarnings);
            report.put("compileDatabasePresent",hasCompileDatabase);
            report.put("analysisState",analysisState);
            report.put("unscannedSourceFiles",Math.max(0,discoveredSources-selected.size()));
            report.put("worktreeRetained",keepWorktree); report.put("worktree",keepWorktree?repository.toString():"REMOVED_AFTER_ANALYSIS");
            report.put("notes",notes);
            success = true;
            return new Result(temp,keepWorktree?repository:null,frontend.irFiles(),frontend.diagnostics(),report,keepWorktree);
        } finally {
            if (!success) deleteTree(temp);
        }
    }

    private record CommandResult(byte[] stdout, byte[] stderr, int exitCode) {
        String stdoutText(){return new String(stdout,StandardCharsets.UTF_8);}
        String stderrText(){return new String(stderr,StandardCharsets.UTF_8);}
    }
    private static CommandResult run(Path temp,List<String> command,Duration timeout,long outputLimit) throws IOException {
        Path out=Files.createTempFile(temp,"git-out-",".bin"), err=Files.createTempFile(temp,"git-err-",".txt");
        try {
            ProcessBuilder builder=new ProcessBuilder(command).redirectOutput(out.toFile()).redirectError(err.toFile())
                    .redirectInput(ProcessBuilder.Redirect.from(new java.io.File(System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("win")?"NUL":"/dev/null")));
            // Never prompt for credentials and never use transports that can execute commands (ext::, fd::).
            builder.environment().put("GIT_TERMINAL_PROMPT","0");
            builder.environment().put("GIT_ALLOW_PROTOCOL","file:https:ssh:git");
            Process process=builder.start();
            boolean finished;
            try { finished=process.waitFor(timeout.toMillis(),java.util.concurrent.TimeUnit.MILLISECONDS); }
            catch(InterruptedException e){Thread.currentThread().interrupt();process.destroyForcibly();throw new IOException("interrupted while running Git");}
            if(!finished){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();throw new IOException("Git command timed out after "+timeout+": "+command.getFirst());}
            long size=Files.size(out), errorSize=Files.size(err);
            if(size>outputLimit || errorSize>2*1024*1024) throw new IOException("Git command output exceeded configured safety limit: "+command.getFirst());
            return new CommandResult(Files.readAllBytes(out),Files.readAllBytes(err),process.exitValue());
        } finally { Files.deleteIfExists(out); Files.deleteIfExists(err); }
    }
    private static void runChecked(Path temp,List<String> command,Duration timeout,long limit) throws IOException {
        CommandResult result=run(temp,command,timeout,limit);
        if(result.exitCode()!=0)throw new IOException("Git command failed ("+result.exitCode()+"): "+result.stderrText().strip());
    }
    private static String output(CommandResult result) throws IOException {
        if(result.exitCode()!=0)throw new IOException("Git query failed: "+result.stderrText().strip());
        return result.stdoutText();
    }
    private static byte[] fetchBlob(Path temp,Path repo,String rev,String path) throws IOException {
        if(path.startsWith("/") || path.contains("../") || path.equals("..")) throw new IOException("unsafe Git tree path: "+path);
        CommandResult result=run(temp,List.of("git","-C",repo.toString(),"show",rev+":"+path),GIT_TIMEOUT,MAX_BLOB_BYTES);
        if(result.exitCode()!=0)throw new IOException("cannot fetch selected Git blob '"+path+"': "+result.stderrText().strip());
        if(result.stdout().length>MAX_BLOB_BYTES)throw new IOException("selected blob exceeds 16 MiB limit: "+path);
        return result.stdout();
    }
    private static void writeBlob(Path repo,String relative,byte[] data) throws IOException {
        Path target=repo.resolve(relative).normalize();
        if(!target.startsWith(repo))throw new IOException("refusing unsafe Git materialization path: "+relative);
        for(String component:relative.split("/")) if(component.equalsIgnoreCase(".git") || component.toLowerCase(Locale.ROOT).startsWith("git~"))
            throw new IOException("refusing unsafe Git materialization path: "+relative);
        Files.createDirectories(target.getParent()); Files.write(target,data,StandardOpenOption.CREATE_NEW);
    }
    private static void enqueueIncludes(String source,String directory,Deque<String> queue) {
        Matcher matcher=INCLUDE.matcher(source);
        while(matcher.find()) { String name=matcher.group(1).replace('\\','/'); if(!name.isBlank() && !name.startsWith("/") && !name.contains("../")) {
            queue.addLast((directory.isBlank()?"":directory+"/")+name);
            queue.addLast(name);
        }}
    }
    private static String resolveHeader(String include,Set<String> paths,Map<String,List<String>> pathsByName,Set<String> materialized) {
        String normalized=normalize(include);
        if(paths.contains(normalized) && !materialized.contains(normalized))return normalized;
        // Index by file name: scanning every tree path per include was O(headers x tree entries).
        List<String> candidates=pathsByName.get(normalized.substring(normalized.lastIndexOf('/')+1));
        if(candidates!=null) for(String path:candidates) if(path.endsWith("/"+normalized) && !materialized.contains(path))return path;
        return null;
    }
    private static boolean matchesAny(String path,List<String> patterns) {
        if(patterns==null || patterns.isEmpty())return true;
        Path candidate=Path.of(path);
        for(String pattern:patterns) try { if(FileSystems.getDefault().getPathMatcher("glob:"+pattern).matches(candidate))return true; }
            catch(IllegalArgumentException ignored) { throw new IllegalArgumentException("invalid Git path glob: "+pattern); }
        return false;
    }
    private static boolean isSource(String path){String lower=path.toLowerCase(Locale.ROOT);int dot=lower.lastIndexOf('.');return dot>=0&&SOURCE_EXT.contains(lower.substring(dot));}
    private static boolean isHeader(String path){String lower=path.toLowerCase(Locale.ROOT);int dot=lower.lastIndexOf('.');return dot>=0&&HEADER_EXT.contains(lower.substring(dot));}
    private static String parent(String path){int slash=path.lastIndexOf('/');return slash<0?"":path.substring(0,slash);}
    private static String normalize(String path){String n=Path.of(path).normalize().toString().replace('\\','/');return n.startsWith("./")?n.substring(2):n;}
    private static boolean looksLikeCommit(String ref){return ref.matches("(?i)[0-9a-f]{7,64}");}
    private static String sanitizeRemote(String remote){
        try { java.net.URI uri=java.net.URI.create(remote); if(uri.getScheme()==null)return remote.replaceAll("^[^@/]+@","[redacted]@");
            return new java.net.URI(uri.getScheme(),null,uri.getHost(),uri.getPort(),uri.getPath(),null,null).toString();
        } catch(Exception ignored){return remote.replaceAll("(?i)(https?://)[^/@]+@","$1[redacted]@").replaceAll("[?#].*$","");}
    }
    private static void deleteTree(Path root) throws IOException {
        if(!Files.exists(root))return;
        try(var paths=Files.walk(root)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}
    }
}
