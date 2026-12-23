# Real-world CVE intake corpus

This directory currently tracks **50 CVE records** across OpenSSL, curl/libcurl, sudo, and libwebp.
It is an intake and provenance-tracking corpus, not a claim that avntSD detects all 50 issues.

## Current admission state

- 50 CVE identifiers indexed.
- 4 immutable upstream fixing commits pinned (the original sudo, OpenSSL, and libwebp candidates).
- 46 additional records indexed against the CVE record and upstream advisory index; detailed weakness normalization and fixing-commit verification remain pending.
- 0 vulnerable revisions pinned.
- 0 source-derived or minimized fixtures admitted.
- 0 analyzer result artifacts.
- 0 independent reviews.
- 0 benchmark-eligible cases.

Run `scripts/validate-real-world-corpus.py` to validate identifiers, provenance URLs, staged intake status, and the admission gates.

## Required progression for each case

1. Verify the CVE record and upstream advisory, including affected and fixed version ranges.
2. Pin both the vulnerable source revision and the fixing commit using immutable commit IDs.
3. Review the exact upstream revision's license before extracting or redistributing any source. Do not copy upstream tests or patches into this repository without that review.
4. Create an original minimized fixture or a properly attributed, license-compliant source-derived fixture.
5. Run avntSD on the vulnerable and fixed fixtures; preserve commands, toolchain versions, hashes, diagnostics, and output artifacts.
6. Obtain independent review from someone other than the fixture author.
7. Only then mark the case benchmark-eligible.

`ADVISORY_INDEXED`, `FIXED_COMMIT_PINNED`, `ANALYZER_EVALUATED`, `INDEPENDENTLY_REVIEWED`, and `BENCHMARK_ELIGIBLE` are separate evidence stages. Presence in the manifest is never counted as a true positive or as proof of detection.
