# Local Control Room

## Purpose and execution model

The Control Room is a browser client for an already-built `avntSD` CLI. It is not a second analysis engine. The Java `LocalControlServer` serves the bundled HTML and SVG resources, reads source files from one selected project root, and executes analysis requests through the `CommandRunner` it receives from the `ui` command, which is the same in-process command dispatcher as the command line.

Start it with:

```sh
scripts/build.sh
bin/avntsd ui ./project --host 127.0.0.1 --port 8765
```

When a project uses a compilation database:

```sh
bin/avntsd ui ./project --compile-commands ./project/build/compile_commands.json
```

Open the local URL printed by the command. Stop the server with Ctrl+C. The server binds only to a loopback address; non-loopback bind addresses are rejected.

## Scope

Covers the HTTP server, its API, the bundled browser client and the security boundaries.

## UI views

- **Source** displays source text fetched from the selected project root and navigates to finding locations where available.
- **Findings** displays findings returned by the selected CLI report. Status, severity, source path, and line are report-derived, not seeded demo data.
- **Call graph** visualizes the project call-graph records returned by `interprocedural` JSON.
- **Semantic model** displays the semantic JSON produced by the CLI.
- **Capabilities** displays the runtime capability matrix, including supported and unsupported boundaries.
- **Terminal** is a command palette for a fixed allowlist of supported CLI actions. It is not a shell and does not execute arbitrary commands.
- **SARIF export** requests the CLI's real `scan` or `verify` SARIF result. It does not convert client-side pattern matches into SARIF.

A finding status is shown as emitted by the analysis command. The UI must not reinterpret `INCONCLUSIVE` as clean or `POTENTIAL` as confirmed.

## HTTP API

All endpoints are served from the same local origin.

| Method | Endpoint | Result |
|---|---|---|
| `GET` | `/api/health` | `avntsd-api-health/1`: product version, project root, server time, and security properties |
| `GET` | `/api/project` | `avntsd-api-project/1`: bounded source-file inventory |
| `GET` | `/api/file?path=<relative-path>` | `avntsd-api-source/1`: source text for one allowed in-root source file |
| `GET` | `/api/capabilities` | Actual `capabilities --format json` result |
| `GET` | `/api/doctor` | Actual `doctor --format json` result |
| `POST` | `/api/run` | `avntsd-api-run/1`: CLI exit status, elapsed time, stdout/stderr, and parsed JSON report where applicable |

The POST body is a JSON object with `action` and optional fields:

```json
{"action":"scan","format":"json","rules":"rules"}
```

Allowed analysis actions are `scan`, `verify`, `semantic`, `inspect`, `dataflow`, and `interprocedural`. `doctor` and `capabilities` are read-only actions. SARIF is accepted only for `scan` and `verify`. `verify` accepts `timeoutMs` from 100 through 300000. Rule paths must be regular files under the selected project directory after real-path resolution; symlinks resolving outside the project are rejected. The server has a 32 KiB request-body limit.

## Security and resource boundaries

- Loopback-only binding; remote network exposure is intentionally unsupported.
- One fixed project root per server process.
- No shell or arbitrary process command endpoint. The bridge runs commands through the `CommandRunner` supplied by the `ui` command, restricted to an explicit command allowlist.
- Same-loopback-origin validation for browser requests that carry an `Origin` header.
- The selected project root and optional compilation database are canonicalized with real-path resolution. Source and rule-file paths are checked against the real project root; symlinks resolving outside it are rejected.
- Only recognized C/C++ source/header extensions are readable through `/api/file`.
- Individual source reads are limited to 2 MiB; the project inventory is bounded to 2500 source files and excludes common generated/dependency directories.
- Analysis requests are serialized within one server process to avoid concurrent mutation of CLI work state.
- The interface has no external font, script, image, or API dependency. The CSP keeps application resources and connections on the local origin.

This is a local developer interface, not an authenticated multi-user web service. Do not bind it to a public interface or place it behind a public reverse proxy. For remote teams, use an authenticated deployment architecture designed and reviewed separately.

### Host and Origin validation

Every request must carry a `Host` header that is `localhost`, a literal loopback IP address (`127.x.x.x`, `[::1]`) with the exact port the server listens on; anything else receives 403. A present `Origin` header must satisfy the same literal check. Validation never resolves names, which defeats DNS rebinding. The check is not authentication: other local users can still reach the loopback port.

## Resource ownership

- HTML: `src/main/resources/web/index.html`
- Official SVG logo: `src/main/resources/web/assets/avntSD-logo.svg`
- HTTP/CLI bridge: `src/main/java/com/avntsd/web/LocalControlServer.java`
- Contract smoke test: `scripts/smoke-local-control-room.sh`

The UI is packaged as a Java resource and served by the `ui` CLI command. Editing the HTML resource requires a rebuild before the running server can serve the updated version.
