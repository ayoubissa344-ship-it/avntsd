package com.avntsd.web;

import com.avntsd.json.Json;
import com.avntsd.registry.ProjectCatalog;
import com.avntsd.util.ProductInfo;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Loopback-only bridge from the control-room web client to the real avntsd CLI. */
public final class LocalControlServer {
    private static final int MAX_REQUEST_BYTES = 32 * 1024;
    private static final long MAX_SOURCE_BYTES = 2L * 1024 * 1024;
    private static final int MAX_PROJECT_FILES = 2500;
    private static final Set<String> SOURCE_EXTENSIONS = Set.of(
            ".c", ".h", ".cc", ".cpp", ".cxx", ".c++", ".hh", ".hpp", ".hxx", ".ipp", ".inl");
    private static final Set<String> ANALYSIS_ACTIONS = Set.of(
            "scan", "verify", "semantic", "inspect", "dataflow", "interprocedural");
    private static final Set<String> PUBLIC_ACTIONS = Set.of("doctor", "capabilities");

    private final Path project;
    private final Path compileCommands;
    private final InetAddress bindAddress;
    private final int port;
    private final CommandRunner runner;
    private final ReentrantLock analysisLock = new ReentrantLock();
    private HttpServer server;

    private LocalControlServer(Path project, Path compileCommands, InetAddress bindAddress, int port,
                               CommandRunner runner) {
        this.runner = runner;
        this.project = project;
        this.compileCommands = compileCommands;
        this.bindAddress = bindAddress;
        this.port = port;
    }

    /** Starts the Control Room and blocks until interrupted; every analysis action is delegated to {@code runner}. */
    public static int run(List<String> args, PrintStream out, PrintStream err, CommandRunner runner) {
        try {
            Map<String, String> options = new HashMap<>();
            List<String> positional = new ArrayList<>();
            for (int i = 0; i < args.size(); i++) {
                String token = args.get(i);
                if (Set.of("--host", "--port", "--compile-commands").contains(token)) {
                    if (i + 1 >= args.size()) throw new IllegalArgumentException(token + " requires a value");
                    options.put(token, args.get(++i));
                } else if (token.startsWith("--")) {
                    throw new IllegalArgumentException("unknown ui option: " + token);
                } else positional.add(token);
            }
            if (positional.size() != 1) throw new IllegalArgumentException("ui expects exactly one project directory");
            Path root = Path.of(positional.getFirst()).toAbsolutePath().normalize();
            if (!Files.isDirectory(root)) throw new IllegalArgumentException("project directory does not exist: " + root);
            root = root.toRealPath();
            String host = options.getOrDefault("--host", "127.0.0.1");
            InetAddress address = InetAddress.getByName(host);
            if (!address.isLoopbackAddress()) throw new IllegalArgumentException("the UI server may bind only to a loopback address");
            int port = Integer.parseInt(options.getOrDefault("--port", "8765"));
            if (port < 1024 || port > 65535) throw new IllegalArgumentException("port must be between 1024 and 65535");
            Path db = null;
            if (options.containsKey("--compile-commands")) {
                db = Path.of(options.get("--compile-commands")).toAbsolutePath().normalize();
                if (!Files.isRegularFile(db)) throw new IllegalArgumentException("compile commands file does not exist: " + db);
                db = db.toRealPath();
            }
            LocalControlServer control = new LocalControlServer(root, db, address, port, Objects.requireNonNull(runner, "runner"));
            control.start();
            out.println("avntSD Control Room " + ProductInfo.VERSION);
            out.println("Project: " + root);
            out.println("Listening: http://" + hostForUrl(host) + ":" + port + "/");
            out.println("API: loopback only; fixed project root; command allowlist enabled.");
            out.println("Press Ctrl+C to stop the local control room.");
            new CountDownLatch(1).await();
            return 0;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return 0;
        } catch (Exception error) {
            err.println("avntsd ui: " + error.getMessage());
            return 2;
        }
    }

    private static String hostForUrl(String host) { return host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host; }

    private void start() throws IOException {
        // Bound slow-client resource use: the pool has only four workers, so an idle connection must not hold one.
        System.setProperty("sun.net.httpserver.maxReqTime", System.getProperty("sun.net.httpserver.maxReqTime", "30"));
        System.setProperty("sun.net.httpserver.maxRspTime", System.getProperty("sun.net.httpserver.maxRspTime", "300"));
        System.setProperty("sun.net.httpserver.idleInterval", System.getProperty("sun.net.httpserver.idleInterval", "30"));
        server = HttpServer.create(new InetSocketAddress(bindAddress, port), 32);
        server.setExecutor(Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "avntsd-local-ui");
            thread.setDaemon(false);
            return thread;
        }));
        server.createContext("/", this::handle);
        server.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (!hostAllowed(exchange)) { sendJson(exchange, 403, error("host header is not allowed")); return; }
            if (!originAllowed(exchange)) { sendJson(exchange, 403, error("origin is not allowed")); return; }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if (path.equals("/api/health") && method.equals("GET")) { sendJson(exchange, 200, health()); return; }
            if (path.equals("/api/catalog") && method.equals("GET")) { sendJson(exchange, 200, ProjectCatalog.load(ProjectCatalog.discoverRoot())); return; }
            if (path.equals("/api/project") && method.equals("GET")) { sendJson(exchange, 200, projectInfo()); return; }
            if (path.equals("/api/file") && method.equals("GET")) { serveSource(exchange); return; }
            if (path.equals("/api/capabilities") && method.equals("GET")) { runReadOnlyCommand(exchange, "capabilities"); return; }
            if (path.equals("/api/doctor") && method.equals("GET")) { runReadOnlyCommand(exchange, "doctor"); return; }
            if (path.equals("/api/run") && method.equals("POST")) { runAnalysis(exchange); return; }
            if (path.equals("/") && method.equals("GET")) { serveResource(exchange, "/web/index.html", "text/html; charset=utf-8"); return; }
            if (path.equals("/assets/avntSD-logo.svg") && method.equals("GET")) {
                serveResource(exchange, "/web/assets/avntSD-logo.svg", "image/svg+xml; charset=utf-8"); return;
            }
            if (path.startsWith("/api/")) { sendJson(exchange, 404, error("unknown API endpoint")); return; }
            sendText(exchange, 404, "Not found", "text/plain; charset=utf-8");
        } catch (IllegalArgumentException badRequest) {
            try { sendJson(exchange, 400, error(badRequest.getMessage())); } catch (Exception ignored) { }
        } catch (Exception failure) {
            try { sendJson(exchange, 500, error("local control server error: " + failure.getClass().getSimpleName())); } catch (Exception ignored) { }
        } finally {
            exchange.close();
        }
    }

    /**
     * Rejects requests whose Host header is not this server's own loopback address. Without this check a
     * DNS-rebinding page (attacker.example resolving to 127.0.0.1) could read project sources, because
     * browsers attach no Origin header to same-origin GET requests.
     */
    private boolean hostAllowed(HttpExchange exchange) {
        String hostHeader = exchange.getRequestHeaders().getFirst("Host");
        if (hostHeader == null || hostHeader.isBlank()) return false;
        return authorityIsLocal(hostHeader.strip(), port);
    }

    private boolean originAllowed(HttpExchange exchange) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin == null || origin.isBlank()) return true;
        try {
            URI uri = URI.create(origin);
            if (!"http".equalsIgnoreCase(uri.getScheme())) return false;
            String authority = uri.getRawAuthority();
            return authority != null && authorityIsLocal(authority, port);
        } catch (RuntimeException invalid) { return false; }
    }

    /** True for "localhost", a literal loopback IP, or "[::1]", with exactly the given port. Never resolves DNS. */
    static boolean authorityIsLocal(String authority, int expectedPort) {
        String host; String portText = null;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0) return false;
            host = authority.substring(1, close);
            String rest = authority.substring(close + 1);
            if (!rest.isEmpty()) { if (!rest.startsWith(":")) return false; portText = rest.substring(1); }
        } else {
            int colon = authority.lastIndexOf(':');
            if (colon >= 0) { host = authority.substring(0, colon); portText = authority.substring(colon + 1); }
            else host = authority;
        }
        if (portText == null || portText.isEmpty() || portText.length() > 5 || !portText.chars().allMatch(Character::isDigit)) return false;
        if (Integer.parseInt(portText) != expectedPort) return false;
        return isLoopbackLiteral(host);
    }

    private static boolean isLoopbackLiteral(String host) {
        if (host.equalsIgnoreCase("localhost")) return true;
        if (host.equals("::1") || host.equals("0:0:0:0:0:0:0:1")) return true;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 3 || !parts[i].chars().allMatch(Character::isDigit)) return false;
            octets[i] = Integer.parseInt(parts[i]);
            if (octets[i] > 255) return false;
        }
        return octets[0] == 127;
    }

    private Map<String, Object> health() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema", "avntsd-api-health/1"); data.put("name", "avntSD");
        data.put("version", ProductInfo.VERSION); data.put("engine", "ready");
        data.put("project", project.toString()); data.put("serverTime", Instant.now().toString());
        data.put("compileCommands", compileCommands == null ? null : compileCommands.toString());
        data.put("security", Map.of("binding", "loopback", "fixedProjectRoot", true, "arbitraryCommands", false));
        return data;
    }

    private Map<String, Object> projectInfo() throws IOException {
        List<Map<String, Object>> files = new ArrayList<>();
        final boolean[] truncated = {false};
        Files.walkFileTree(project, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(project)) return FileVisitResult.CONTINUE;
                Path relative = project.relativize(dir);
                for (Path part : relative) if (Set.of(".git", "build", "target", "node_modules", ".avntsd", "vendor", "dist").contains(part.toString()))
                    return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && isSource(file)) {
                    if (files.size() >= MAX_PROJECT_FILES) { truncated[0] = true; return FileVisitResult.TERMINATE; }
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("path", project.relativize(file).toString().replace(File.separatorChar, '/'));
                    row.put("sizeBytes", attrs.size()); row.put("modified", attrs.lastModifiedTime().toInstant().toString());
                    files.add(row);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(Comparator.comparing(row -> row.get("path").toString()));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema", "avntsd-api-project/1"); data.put("root", project.toString());
        data.put("sourceFiles", files.size()); data.put("truncated", truncated[0]); data.put("files", files);
        return data;
    }

    private void serveSource(HttpExchange exchange) throws IOException {
        String rawQuery = exchange.getRequestURI().getRawQuery();
        String requested = queryValue(rawQuery, "path");
        if (requested == null || requested.isBlank()) throw new IllegalArgumentException("path query parameter is required");
        Path resolved = project.resolve(requested).normalize();
        if (!resolved.startsWith(project) || !Files.isRegularFile(resolved) || !isSource(resolved)) {
            sendJson(exchange, 404, error("source file is not available under the selected project")); return;
        }
        Path real = resolved.toRealPath();
        if (!real.startsWith(project.toRealPath())) { sendJson(exchange, 403, error("source path resolves outside the selected project")); return; }
        long size = Files.size(real);
        if (size > MAX_SOURCE_BYTES) { sendJson(exchange, 413, error("source file exceeds 2 MiB UI limit")); return; }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema", "avntsd-api-source/1"); data.put("path", project.relativize(real).toString().replace(File.separatorChar, '/'));
        data.put("content", com.avntsd.util.TextFiles.readLenient(real)); data.put("sizeBytes", size);
        sendJson(exchange, 200, data);
    }

    private void runReadOnlyCommand(HttpExchange exchange, String command) throws IOException {
        RunResult result = invoke(List.of(command, "--format", "json"));
        sendJson(exchange, result.exitCode() >= 2 ? 422 : 200, result.toMap(command, "json"));
    }

    @SuppressWarnings("unchecked")
    private void runAnalysis(HttpExchange exchange) throws IOException {
        String body = readBody(exchange, MAX_REQUEST_BYTES);
        Object parsed;
        try { parsed = Json.parse(body); }
        catch (RuntimeException malformed) { throw new IllegalArgumentException("request body must be a JSON object"); }
        if (!(parsed instanceof Map<?, ?> raw)) throw new IllegalArgumentException("request body must be a JSON object");
        Map<String, Object> request = (Map<String, Object>) raw;
        String action = string(request.get("action"), "action");
        if (!ANALYSIS_ACTIONS.contains(action) && !PUBLIC_ACTIONS.contains(action))
            throw new IllegalArgumentException("action is not in the local CLI allowlist");
        String format = request.get("format") == null ? "json" : string(request.get("format"), "format");
        if (!Set.of("json", "sarif").contains(format)) throw new IllegalArgumentException("format must be json or sarif");
        if (format.equals("sarif") && !Set.of("scan", "verify").contains(action))
            throw new IllegalArgumentException("SARIF export is available for scan and verify only");
        List<String> command = new ArrayList<>(); command.add(action);
        if (ANALYSIS_ACTIONS.contains(action)) command.add(project.toString());
        if (compileCommands != null && Set.of("scan", "verify", "semantic", "inspect", "dataflow", "interprocedural").contains(action)) {
            command.add("--compile-commands"); command.add(compileCommands.toString());
        }
        Object rules = request.get("rules");
        if (rules != null && Set.of("scan", "verify").contains(action)) {
            Path rulesPath = project.resolve(string(rules, "rules")).normalize();
            if (!rulesPath.startsWith(project) || !Files.isRegularFile(rulesPath))
                throw new IllegalArgumentException("rules path must be a file inside the selected project");
            rulesPath = rulesPath.toRealPath();
            if (!rulesPath.startsWith(project))
                throw new IllegalArgumentException("rules path resolves outside the selected project");
            command.add("--rules"); command.add(rulesPath.toString());
        }
        if (action.equals("verify")) {
            long timeout = number(request.get("timeoutMs"), 10_000L);
            if (timeout < 100 || timeout > 300_000) throw new IllegalArgumentException("timeoutMs must be between 100 and 300000");
            command.add("--timeout-ms"); command.add(Long.toString(timeout));
        }
        if (Boolean.TRUE.equals(request.get("strict")) && Set.of("scan", "verify").contains(action)) command.add("--strict");
        command.add("--format"); command.add(format);
        RunResult result = invoke(command);
        sendJson(exchange, result.exitCode() >= 2 ? 422 : 200, result.toMap(action, format));
    }

    private RunResult invoke(List<String> command) {
        analysisLock.lock();
        try {
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            long started = System.nanoTime();
            int exit = runner.run(command.toArray(String[]::new),
                    new PrintStream(stdout, true, StandardCharsets.UTF_8),
                    new PrintStream(stderr, true, StandardCharsets.UTF_8));
            return new RunResult(exit, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                    stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
        } finally { analysisLock.unlock(); }
    }

    private record RunResult(int exitCode, long durationMs, String stdout, String stderr) {
        Map<String, Object> toMap(String action, String format) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("schema", "avntsd-api-run/1"); data.put("action", action); data.put("format", format);
            data.put("exitCode", exitCode); data.put("durationMs", durationMs);
            data.put("stdout", stdout); data.put("stderr", stderr); data.put("ok", exitCode < 2);
            if (format.equals("json")) {
                try { data.put("report", Json.parse(stdout)); }
                catch (RuntimeException invalidJson) { data.put("report", null); }
            }
            return data;
        }
    }

    private static String readBody(HttpExchange exchange, int limit) throws IOException {
        try (InputStream input = exchange.getRequestBody(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int read;
            while ((read = input.read(buffer)) >= 0) {
                if (output.size() + read > limit) throw new IllegalArgumentException("request body exceeds size limit");
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }

    private static String queryValue(String query, String name) {
        if (query == null) return null;
        for (String part : query.split("&")) {
            int equals = part.indexOf('=');
            String key = equals < 0 ? part : part.substring(0, equals);
            if (URLDecoder.decode(key, StandardCharsets.UTF_8).equals(name))
                return URLDecoder.decode(equals < 0 ? "" : part.substring(equals + 1), StandardCharsets.UTF_8);
        }
        return null;
    }

    private static String string(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank()) throw new IllegalArgumentException(field + " must be a non-empty string");
        return text;
    }
    private static long number(Object value, long fallback) {
        if (value == null) return fallback;
        if (value instanceof Number number) return number.longValue();
        throw new IllegalArgumentException("numeric request field expected");
    }
    private static boolean isSource(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.'); return dot >= 0 && SOURCE_EXTENSIONS.contains(name.substring(dot));
    }
    private static Map<String, Object> error(String message) {
        return Map.of("schema", "avntsd-api-error/1", "error", message == null ? "request failed" : message);
    }

    private static void sendJson(HttpExchange exchange, int status, Object object) throws IOException {
        sendText(exchange, status, Json.write(object, true), "application/json; charset=utf-8");
    }
    private static void sendText(HttpExchange exchange, int status, String body, String contentType) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", contentType); headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer"); headers.set("Cross-Origin-Resource-Policy", "same-origin");
        headers.set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; font-src 'self' data:; script-src 'self' 'unsafe-inline'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) { output.write(bytes); }
    }
    private static void serveResource(HttpExchange exchange, String resource, String type) throws IOException {
        try (InputStream input = LocalControlServer.class.getResourceAsStream(resource)) {
            if (input == null) { sendText(exchange, 500, "Bundled UI asset missing: " + resource, "text/plain; charset=utf-8"); return; }
            byte[] bytes = input.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            exchange.getResponseHeaders().set("Cross-Origin-Resource-Policy", "same-origin");
            exchange.getResponseHeaders().set("Content-Security-Policy", "default-src 'self'; img-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self' data:; script-src 'self' 'unsafe-inline'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) { output.write(bytes); }
        }
    }
}
