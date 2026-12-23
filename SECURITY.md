# Security policy

## Supported versions

Security fixes are provided for the latest released minor version (currently 3.1.x). Older versions receive fixes only at the maintainer's discretion.

## Reporting a vulnerability

Please report suspected vulnerabilities **privately**. Use GitHub's "Report a vulnerability" feature (private security advisories) on the repository's *Security* tab. Do not open a public issue for an unfixed vulnerability.

Include the affected version, a minimal reproduction, the impact you observed and your environment (operating system, JDK, Clang and Z3 versions). You can expect an acknowledgement within 7 days and a status update within 30 days. Coordinated disclosure is preferred; credit is given in the changelog unless you ask otherwise.

## Scope

In scope: the Java tool, the Control Room web server, Git intake, the AST cache, the native library and its loader, and the packaging scripts.

Out of scope: vulnerabilities in Clang, Z3 or the JDK themselves; findings that require running untrusted code with `--unsafe-allow-native-execution` (that flag is an explicit acknowledgement, not a sandbox); and missing analysis results for constructs the documentation lists as unsupported.

## Security model summary

- The Control Room binds to loopback only, validates `Host` and `Origin` against literal loopback authorities, and exposes an allow-listed command set.
- The AST cache is authenticated with a per-user HMAC key; unauthenticated entries are never trusted.
- The native library is loaded only from an explicitly configured absolute path, and is refused if the file or its directory is writable by group or others.
- Git intake rejects option-like arguments and restricts transports.

The full model, including residual risks, is in [`docs/architecture/SECURITY_MODEL.md`](docs/architecture/SECURITY_MODEL.md).
