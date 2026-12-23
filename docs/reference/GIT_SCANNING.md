# Partial Git Repository Scanning

## Purpose

Specifies partial Git intake for the `scan-git` command.

## Scope

Covers selection of translation units, header discovery, resource limits and the security hardening of the Git invocation.

## Overview

`avntsd scan-git` scans a selected C/C++ subset from a Git remote using a partial clone:

```sh
avntsd scan-git https://example.invalid/owner/repository.git \
  --ref main --rules ./rules --include 'src/**/*.cpp' \
  --header-include 'include/**/*.h' --max-files 250 --format json
```

The scanner requests `--filter=blob:none --no-checkout --depth=1`. It enumerates tree paths and object names, but source blobs are fetched lazily only for selected translation units, explicit header patterns and recursively discovered in-repository direct includes. It then invokes the same Clang frontend and `Analyzer` used by the local project path.

The scanner refuses to silently fall back to a full clone when the remote does not establish a `blob:none` promisor clone. This matters: a command that downloads the whole repository is not a partial-scan implementation merely because its help text says so.

## Controls and limits

- `--ref` selects a branch, tag or commit; the default is the remote's default branch.
- `--include` filters source paths and may be repeated.
- `--header-include` explicitly selects additional in-repository headers and may be repeated.
- `--max-files` is capped at 5,000 and defaults to 250.
- each materialized blob is capped at 16 MiB;
- tree enumeration is capped at 2,000,000 entries;
- direct header traversal is capped at 20,000 unique headers;
- Git commands have a five-minute timeout and bounded output;
- `--keep-worktree` retains the partial worktree for inspection; otherwise it is removed after analysis.

The nested `gitScan` object in JSON follows [`schemas/git-scan.schema.json`](../../schemas/git-scan.schema.json). It reports the commit ID, clone mode, filter, candidate and selected source counts, fetched headers/blobs, unscanned source count, Clang diagnostics and retained-worktree state. A result with omitted source files is not a repository-wide scan.

## Input hardening

Remote and ref arguments are rejected when they begin with `-` or contain NUL or newline characters. The clone passes `--` before the remote, sets `GIT_TERMINAL_PROMPT=0`, limits transports with `GIT_ALLOW_PROTOCOL=file:https:ssh:git`, reads stdin from `/dev/null`, and kills descendant processes if the time limit expires. Path components named `.git` (any case) or `git~` are rejected. The include scanner uses a linear-time pattern and a basename index, so header resolution no longer scans the whole tree per header.

## Build-system limitations

The current Git intake does not synthesize a GN/Ninja/Make build. If a repository does not contain a committed `compile_commands.json`, Clang uses the explicit arguments supplied through repeatable `--clang-arg` options and the bounded C17/C++17 profile. Generated headers, platform defines, compiler wrappers and build-generated configuration may therefore be missing.

Quoted and angle-bracket includes are resolved against paths in the Git tree using direct textual include discovery. This does not reproduce arbitrary compiler search paths, macro-generated include names, generated build outputs or all dependency-manager layouts. Explicit header globs and compiler `-I` arguments can help with some repositories but do not establish full build fidelity.

## Large C++ repositories

For V8-class repositories, partial intake is a useful way to select a subsystem and avoid fetching unrelated blobs. It is not enough to claim meaningful whole-V8 analysis. A credible campaign still requires the exact revision's GN/Ninja compile commands, generated headers, correct toolchain and defines, broader header function definitions, templates, inline methods, indirect/virtual call targets, globals, exception behavior and richer lifetime semantics. The current feature registry marks those boundaries explicitly.

See [Security Task Profiles](SECURITY_TASK_PROFILES.md) and [Language Semantics Coverage](LANGUAGE_COVERAGE.md).
