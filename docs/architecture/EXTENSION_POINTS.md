# Extension points

## Purpose

Specifies the interfaces through which avntSD is extended: commands, solver backends, source frontends and report formats.

## Scope

Covers the contracts of `cli.Command`, `solver.SolverBackend`, `ir.Frontend` and `report.ReportFormat`, their registries, and the obligations of an implementation. Analyses have no extension interface; see the [component guide](COMPONENT_GUIDE.md#limitations).

## Definitions

- **Registry:** the object that maps an identifier to an implementation. Identifiers are lower-case, start with a letter and contain letters, digits and hyphens (solvers and frontends: at most 32 characters).
- **Fail closed:** every failure of an extension becomes a visible diagnostic or an `INCONCLUSIVE` outcome, never a clean result.

## Specification

### Commands (`cli`)

```java
public interface Command {
    String name();
    default List<String> aliases() { return List.of(); }
    String help();
    int execute(CommandContext context) throws IOException;
}
```

`CommandRegistry.builtIn()` creates the built-in set; `register` adds a command and rejects a duplicate name or alias. `CommandDispatcher.run` resolves the command, prints `help`, and maps outcomes to exit status: a returned value is used as is, `UsageException` becomes 2, `IOException` becomes 4, and any other exception becomes 4. An implementation MUST NOT call `System.exit`, MUST validate its own options, and MUST write results to `context.out()` and diagnostics to `context.err()`.

### Solver backends (`solver`)

```java
public interface SolverBackend {
    String id();
    long timeoutMs();
    SolverResult check(Set<String> intVariables, String assertion, boolean fetchModel);
    SolverResult checkScript(String smtLib2Script);
}
```

`SolverRegistry.register(id, factory)` adds a backend; `SolverRegistry.create(id, executable, timeoutMs)` instantiates it. The built-in identifier is `z3`. An implementation MUST be thread-safe, MUST bound every query by `timeoutMs()`, and MUST report `SAT` or `UNSAT` only when the solver decided. Missing binary, timeout, malformed output and exceeded resource limits map to `UNAVAILABLE`, `TIMEOUT`, `ERROR` or `UNKNOWN`. The verification engines turn every non-decisive status into `INCONCLUSIVE`.

### Frontends (`ir`)

```java
public interface Frontend {
    String id();
    FrontendResult generate(FrontendRequest request) throws IOException;
}
```

`FrontendRegistry.register(frontend)` adds a frontend; `FrontendRegistry.get(id)` and `source()` resolve one. The built-in identifier is `clang`. An implementation MUST NOT execute project code, MUST emit IR that satisfies the [IR format](../reference/IR_FORMAT.md), and MUST report every construct it cannot lower as a diagnostic.

### Report formats (`report`)

```java
public interface ReportFormat {
    String id();
    String render(Input input);   // Input: analyzer result, command line, frontend diagnostics
}
```

`ReportFormats.register(format)` adds a format and `--format <id>` of `scan` selects it; the built-ins are `text`, `json` and `sarif`. An implementation MUST be deterministic for equal input, MUST include every finding and diagnostic, and MUST NOT turn an uncertain finding into a clean result. The no-IR and invalid-input outcomes are rendered by the command itself, in the three built-in formats. `verify` and `scan-git` still use fixed formats.

## Limitations

- Registries are process-wide and populated by explicit calls; there is no discovery through `ServiceLoader` or the class path.
- The `--solver` option selects an executable for the `z3` backend. Selecting another registered backend from the command line is not exposed.
- `FrontendRegistry.source()` is the only frontend the commands use today.
- Only `scan` selects report formats through the registry.

## Validation

`scripts/test-extension-points.sh` registers a fake solver, a fake frontend and a custom command and checks routing, duplicate and malformed identifier rejection, the fail-closed mapping of undecided solver answers, and exit-status mapping. It needs neither Z3 nor Clang.

## References

- [Layering](LAYERING.md)
- [Symbolic verification](../specification/SYMBOLIC_VERIFICATION.md)
- [Clang frontend](CLANG_FRONTEND.md)
