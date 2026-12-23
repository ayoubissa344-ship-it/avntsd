package com.avntsd.ir;

import com.avntsd.json.Json;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Strict, bounded reader for the standard Clang compilation database format. */
final class CompileCommandDatabase {
    private static final long MAX_DATABASE_BYTES = 128L * 1024 * 1024;
    record Entry(Path source, Path directory, List<String> arguments) {}
    private CompileCommandDatabase() {}

    static List<Entry> read(Path database) throws IOException {
        Path db = database.toAbsolutePath().normalize();
        if (!Files.isRegularFile(db)) throw new IOException("compile database is not a regular file: " + db);
        long databaseBytes = Files.size(db);
        if (databaseBytes > MAX_DATABASE_BYTES)
            throw new IOException("compile database exceeds the " + MAX_DATABASE_BYTES + " byte safety limit");
        Object parsed;
        try { parsed = Json.parse(Files.readString(db)); }
        catch (RuntimeException e) { throw new IOException("invalid compile_commands.json: " + e.getMessage(), e); }
        if (!(parsed instanceof List<?> rows)) throw new IOException("compile_commands.json root must be a JSON array");
        if (rows.size() > 200_000) throw new IOException("compile database exceeds 200000 entries");
        List<Entry> result = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            if (!(rows.get(i) instanceof Map<?,?> row)) throw new IOException("entry " + i + " must be an object");
            Object d = row.get("directory"), f = row.get("file");
            if (!(d instanceof String dir) || dir.isBlank() || !(f instanceof String file) || file.isBlank())
                throw new IOException("entry " + i + " requires non-empty directory and file strings");
            Path working = Path.of(dir);
            if (!working.isAbsolute()) working = db.getParent().resolve(working);
            working = working.toAbsolutePath().normalize();
            Path source = Path.of(file);
            if (!source.isAbsolute()) source = working.resolve(source);
            source = source.toAbsolutePath().normalize();
            List<String> args;
            Object av = row.get("arguments"), cv = row.get("command");
            if (av instanceof List<?> list) {
                args = new ArrayList<>();
                for (Object value : list) {
                    if (!(value instanceof String s)) throw new IOException("entry " + i + " arguments must contain only strings");
                    args.add(s);
                }
            } else if (cv instanceof String command && !command.isBlank()) args = tokenize(command, i);
            else throw new IOException("entry " + i + " requires either arguments[] or command");
            if (args.isEmpty() || args.getFirst().isBlank())
                throw new IOException("entry " + i + " requires a non-empty compiler executable in arguments[] or command");
            if (!seen.add(source)) throw new IOException("multiple compile commands target the same translation unit: " + source + "; select a single build configuration");
            result.add(new Entry(source, working, List.copyOf(args)));
        }
        result.sort(Comparator.comparing(e -> e.source().toString()));
        return List.copyOf(result);
    }

    /** POSIX-like command tokenizer for compile_commands.command; no shell expansion is performed. */
    private static List<String> tokenize(String input, int entry) throws IOException {
        List<String> out = new ArrayList<>(); StringBuilder token = new StringBuilder();
        boolean single = false, dbl = false, escaped = false, active = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (escaped) { token.append(c); escaped = false; active = true; continue; }
            if (c == '\\' && !single) { escaped = true; active = true; continue; }
            if (c == '\'' && !dbl) { single = !single; active = true; continue; }
            if (c == '"' && !single) { dbl = !dbl; active = true; continue; }
            if (Character.isWhitespace(c) && !single && !dbl) {
                if (active) { out.add(token.toString()); token.setLength(0); active = false; }
            } else { token.append(c); active = true; }
        }
        if (escaped || single || dbl) throw new IOException("entry " + entry + " has an unterminated quote or escape in command");
        if (active) out.add(token.toString());
        return out;
    }

    /** Returns the last explicit language-standard flag, matching compiler option precedence. */
    static String explicitStandard(Entry entry) {
        String selected = null;
        List<String> raw = entry.arguments();
        for (int i = 1; i < raw.size(); i++) {
            String arg = raw.get(i);
            if (arg.equals("-std") && i + 1 < raw.size()) selected = raw.get(++i);
            else if (arg.startsWith("-std=") && arg.length() > 5) selected = arg.substring(5);
            else if (arg.startsWith("/std:") && arg.length() > 5) selected = arg.substring(5);
        }
        return selected;
    }

    static List<String> clangFlags(Entry entry) {
        List<String> raw = entry.arguments(); List<String> out = new ArrayList<>();
        int start = 1; // The first argument is the compiler executable in the compilation database contract.
        String first = Path.of(raw.getFirst()).getFileName().toString();
        if (Set.of("ccache", "sccache", "distcc").contains(first)) start = Math.min(2, raw.size());
        if (first.equals("env")) {
            start = 1;
            while (start < raw.size() && (raw.get(start).contains("=") || raw.get(start).startsWith("-"))) start++;
            if (start < raw.size()) start++;
        }
        for (int i = start; i < raw.size(); i++) {
            String a = raw.get(i);
            if (Set.of("-c", "-MD", "-MMD", "-MP", "-pipe").contains(a)) continue;
            if (Set.of("-o", "-MF", "-MT", "-MQ", "-MJ", "--serialize-diagnostics").contains(a)) { i++; continue; }
            if (a.equals("-x")) { i++; continue; }
            if (a.equals("-std")) { if (i + 1 < raw.size()) i++; continue; }
            if (a.startsWith("-std=") || a.startsWith("/std:")) continue;
            if (a.equals("-fsyntax-only") || a.equals("-Xclang") && i + 1 < raw.size() && raw.get(i + 1).equals("-ast-dump=json")) {
                if (a.equals("-Xclang")) i++; continue;
            }
            if (!a.startsWith("-")) {
                try {
                    Path candidate = Path.of(a);
                    if (!candidate.isAbsolute()) candidate = entry.directory().resolve(candidate);
                    if (candidate.toAbsolutePath().normalize().equals(entry.source())) continue;
                } catch (InvalidPathException ignored) { }
            }
            if (a.startsWith("-o") && a.length() > 2 || a.startsWith("-MF") && a.length() > 3 || a.startsWith("-MT") && a.length() > 3 || a.startsWith("-MQ") && a.length() > 3) continue;
            out.add(a);
        }
        return List.copyOf(out);
    }
}
