# Incremental Clang AST Cache

## Purpose

Specify the correctness boundary and invalidation rules for the incremental Clang JSON-AST cache.

## Scope

Since 3.0.1, avntSD keeps a conservative cache of Clang JSON-AST output. The cache avoids repeating the bounded `clang -ast-dump=json` invocation when the translation unit and its complete Clang-reported dependency set are unchanged.

This is an AST-generation cache, not a cache of verification results. AVIR lowering, rule evaluation, abstract interpretation, and symbolic verification still run on each invocation. Consequently, changes to analysis rules or solver behavior cannot be hidden by a cached verification result.

## Cache identity

The cache key includes:

- cache schema and frontend version;
- compiler executable name and reported compiler version;
- language and selected language standard;
- normalized compiler working directory;
- ordered compiler flags;
- every dependency path reported by Clang's `-M` output and the SHA-256 digest of its current bytes.

The translation unit itself is part of the dependency set. This makes edits to included headers invalidate the cached AST even when the `.c` or `.cpp` file is unchanged.

## Cache authentication

Every entry is stored with an HMAC-SHA-256 tag (`<key>.ast.json.mac`) computed under a per-user secret. The key is read from `AVNTSD_CACHE_KEY_DIR`, else `$XDG_CONFIG_HOME/avntsd`, else `~/.config/avntsd/cache-hmac.key`, and is created with mode 0600 on first use. An entry whose tag is missing or wrong is deleted and regenerated; if no key can be obtained the cache is disabled rather than trusted. This prevents a writable project directory from planting a forged AST that hides findings. It does not protect against an attacker who can read the user's key.

## Fail-closed behavior

Caching is disabled for a translation unit if dependency discovery fails, times out, produces an oversized dependency list, or names a dependency that cannot be read as a regular file. Clang is then invoked normally. Cache read/write failures never change the analysis result. Cache writes use a temporary file and an atomic move where supported.

## Limits

- The cache stores raw Clang AST JSON only.
- Dependency discovery and dependency hashing still occur on each run.
- Cache entries are content-addressed; obsolete entries are not yet garbage-collected.
- The implementation does not yet provide cross-process locking or a bounded cache quota. Concurrent writers for the same key publish identical content through atomic replacement, but cleanup and disk budgeting remain future work.
- Compiler environment variables and external module maps not represented in the compile flags or Clang dependency output are outside the cache contract. Use a clean build environment when those inputs are mutable.

## Validation

The cache should be tested with three cases: repeat an unchanged translation unit (same cache entry), modify an included header (new cache entry), and alter a parse-affecting compiler flag (new cache entry). If dependency information is unavailable, the frontend must still run Clang rather than reuse an unverifiable entry.

## References

- [Clang frontend](CLANG_FRONTEND.md)
- [Architecture](OVERVIEW.md)
- [Documentation standard](../project/DOCUMENTATION_STANDARD.md)
