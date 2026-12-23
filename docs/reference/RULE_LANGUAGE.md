# Rule language

## Purpose

Specifies the rule file grammar and rule metadata.

## Scope

Covers rule syntax, the expression language and rule validation.

Rule files are line-oriented UTF-8 text. A file may contain several rules. Blank lines and lines beginning with `#` or `//` are ignored.

```text
file       := { rule }
rule       := "RULE" IDENT NEWLINE { property }
property   := KEY ":" value NEWLINE
KEY        := FUNCTION | AT | WHEN | REQUIRE | VIOLATION | EVIDENCE
             | SEVERITY | CWE | DESCRIPTION | RECOMMENDATION
FUNCTION   := function-name | "*"                     required
AT         := "entry" | "return"                     default: return
WHEN       := boolean-expression                      optional
REQUIRE    := boolean-expression                      required
VIOLATION  := IDENT                                   required
EVIDENCE   := source_location | conflicting_values | path | abstract_state
SEVERITY   := CRITICAL | HIGH | MEDIUM | LOW | INFO   default: MEDIUM
CWE        := CWE-NNN                                 optional
DESCRIPTION:= text                                    optional
RECOMMENDATION := text                                optional
```

`WHEN` is an entry precondition. `REQUIRE` is the property that must hold. At `AT: return`, `result` names the returned value. At `AT: entry`, `result` is unavailable. A rule is not a source annotation and does not change compilation semantics.

## Expression grammar

```text
expr   := or
or     := and { "||" and }
and    := equality { "&&" equality }
equality := relation { ("==" | "!=") relation }
relation := additive { ("<" | "<=" | ">" | ">=") additive }
additive := multiplicative { ("+" | "-") multiplicative }
multiplicative := unary { "*" unary }
unary  := ("-" | "!") unary | NUMBER | IDENT | "(" expr ")"
```

Identifiers may contain dots (for example, `node.cached`). The rule expression parser is intentionally smaller than C++. It does not parse arbitrary C++ expressions, memory dereferences, function calls, casts written in C++ syntax, division, remainder, shifts, or bitwise operations.

## Typed source rules

For Clang-derived typed functions, the verifier encodes the supported expression subset using the function's source types and the accepted LP64 profile. Integer literals currently use the supported unsuffixed `int` range. Arithmetic conversions and signed overflow are modeled by the typed encoder. Unsupported type or expression combinations must remain inconclusive.

Rules over legacy hand-authored IR without type metadata use mathematical integers. This is a compatibility mode and does not reproduce C++ overflow or narrowing conversion behavior. The report's assumptions distinguish these paths.

## Triage metadata

`SEVERITY`, `CWE`, `DESCRIPTION`, and `RECOMMENDATION` are triage metadata; they do not change the proof. SARIF maps `CRITICAL`/`HIGH` violations to `error`, `MEDIUM` to `warning`, and `LOW`/`INFO` to `note`. `POTENTIAL` stays a warning and `INCONCLUSIVE` stays a note regardless of declared severity. Verified properties are not emitted as actionable SARIF results.

Diagnostics include syntax errors, unknown or missing properties, duplicate properties, expression type errors, invalid evidence names, malformed identifiers or values, invalid severity/CWE metadata, empty descriptions/recommendations, duplicate rule IDs across files, and rules that match no function. `source_location` is always included in generated evidence.
