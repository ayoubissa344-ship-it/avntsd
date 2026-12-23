# GN/Ninja Build Database Integration

## Purpose

The frontend must analyze the commands that actually compile each translation unit. Guessing include paths, defines, language modes, target flags, or generated-header locations is not an acceptable substitute for build provenance.

## Scope

Covers compilation-database export for GN and Ninja builds and its validation.

## Exporting commands

For a GN-generated build directory, ask GN to emit the compilation database when generating the build:

```sh
gn gen out/Default --export-compile-commands
```

For an existing Ninja build directory, export the compile rules without building the project:

```sh
ninja -C out/Default -t compdb > out/Default/compile_commands.json
```

avntSD includes a small validation/export helper:

```sh
scripts/export-build-database.sh out/Default
```

The helper prefers an existing GN `compile_commands.json`; otherwise it uses `ninja -t compdb`. It validates the JSON root and each entry's directory, source file, and either `arguments[]` or `command`, then writes atomically. It does not run GN generation, invoke the project build, invent generated headers, or download dependencies.

Pass the resulting database to the normal project pipeline:

```sh
avntsd pipeline /path/to/checkout --execute \
  --rules ./rules \
  --compile-commands out/Default/compile_commands.json \
  --format json
```

## What this closes

- Reuses actual GN-exported compile commands.
- Can export compile commands from an existing Ninja graph without building targets.
- Preserves per-translation-unit working directories, command arguments and source paths.
- Rejects malformed or incomplete compilation database entries before analysis.

## What remains open

This is build-database ingestion, not full GN/Ninja semantic reproduction. avntSD does not yet resolve every generated header or action output, GN toolchain variant, response file, compiler wrapper, module dependency, remote execution environment, or configuration-specific generated source. A large project can have multiple output directories and target configurations; each must be exported and analyzed separately. Missing generated inputs remain diagnostics or unsupported coverage, never silently assumed absent.

For V8, use a pinned checkout and its exact output directory/toolchain, export the compilation database from that configuration, and record the GN args and source revision alongside the report. A successful database export is not a claim that V8 is fully analyzed.
