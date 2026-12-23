package com.avntsd.contracts.extension;

import com.avntsd.cli.Command;
import com.avntsd.cli.CommandContext;
import com.avntsd.cli.CommandDispatcher;
import com.avntsd.cli.CommandRegistry;
import com.avntsd.diag.Diagnostic;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Frontend;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.Ir;
import com.avntsd.report.ReportFormat;
import com.avntsd.report.ReportFormats;
import com.avntsd.rules.Rule;
import com.avntsd.solver.SolverBackend;
import com.avntsd.solver.SolverRegistry;
import com.avntsd.solver.SolverResult;
import com.avntsd.solver.SolverStatus;
import com.avntsd.symbolic.SymbolicVerifier;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Contract of the three extension points: solver backends, frontends and commands. No external tool is required. */
public final class ExtensionPointsContract {
    private ExtensionPointsContract() {}

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    /** A backend that answers every query with a fixed status and counts the queries it receives. */
    private record FixedBackend(String id, SolverStatus answer, AtomicInteger queries) implements SolverBackend {
        @Override public long timeoutMs() { return 1000; }
        @Override public SolverResult check(Set<String> vars, String assertion, boolean fetchModel) { return result(); }
        @Override public SolverResult checkScript(String script) { return result(); }
        private SolverResult result() {
            queries.incrementAndGet();
            return new SolverResult(answer, answer == SolverStatus.SAT ? "(model)" : null, answer.name().toLowerCase(), 0, "fixed-1.0");
        }
    }

    private static Ir.Module identityModule(Rule rule) {
        Ir.Function f = new Ir.Function("identity", List.of("x"), "b0",
            Map.of("b0", new Ir.Block("b0", List.of(), new Ir.Return(new Expr.Var("x"), new Ir.Loc(2, 3)))), new Ir.Loc(1, 1));
        return new Ir.Module("sample", "sample.cpp", List.of(f), "sample.avir.json", "abc");
    }

    public static void main(String[] args) throws Exception {
        Rule rule = new Rule("NonNegative", "identity", "return", null,
            new Expr.Bin(">=", new Expr.Var("result"), new Expr.Num(0)), "NegativeResult", List.of("path"), "rules.rule", 1);
        Ir.Module module = identityModule(rule);
        Ir.Function function = module.functions().getFirst();

        // --- solver backends -------------------------------------------------------------------
        require(SolverRegistry.ids().contains("z3"), "z3 is the built-in backend");
        AtomicInteger queries = new AtomicInteger();
        SolverRegistry.register("fixed-sat", (exe, timeout) -> new FixedBackend("fixed-sat", SolverStatus.SAT, queries));
        SolverRegistry.register("fixed-unknown", (exe, timeout) -> new FixedBackend("fixed-unknown", SolverStatus.UNKNOWN, queries));
        boolean rejected = false;
        try { SolverRegistry.register("fixed-sat", (e, t) -> null); } catch (IllegalArgumentException expected) { rejected = true; }
        require(rejected, "duplicate solver ids are rejected");
        rejected = false;
        try { SolverRegistry.register("Bad Id", (e, t) -> null); } catch (IllegalArgumentException expected) { rejected = true; }
        require(rejected, "malformed solver ids are rejected");
        rejected = false;
        try { SolverRegistry.create("nope", "x", 1); } catch (IllegalArgumentException expected) { rejected = true; }
        require(rejected, "unknown solver ids are rejected");

        SolverBackend sat = SolverRegistry.create("fixed-sat", "unused", 1000);
        SymbolicVerifier.Result violation = SymbolicVerifier.verify(module, function, rule, sat);
        require(queries.get() > 0, "the verifier must query the supplied backend");
        require(violation.status() == SymbolicVerifier.Status.VIOLATION,
            "a backend answering SAT yields a violation with its model: " + violation.status());

        SolverBackend unknown = SolverRegistry.create("fixed-unknown", "unused", 1000);
        SymbolicVerifier.Result open = SymbolicVerifier.verify(module, function, rule, unknown);
        require(open.status() == SymbolicVerifier.Status.INCONCLUSIVE,
            "a backend answering UNKNOWN can never yield VERIFIED or VIOLATION: " + open.status());

        SymbolicVerifier.Result missing = SymbolicVerifier.verify(module, function, rule, "avntsd-no-such-z3", 100);
        require(missing.status() == SymbolicVerifier.Status.INCONCLUSIVE && missing.solverStatus().equals("UNAVAILABLE"),
            "a missing solver executable stays INCONCLUSIVE");

        // --- frontends -------------------------------------------------------------------------
        require(FrontendRegistry.ids().contains("clang"), "clang is the built-in frontend");
        require(FrontendRegistry.source().id().equals("clang"), "source() resolves the default frontend");
        Frontend fake = new Frontend() {
            @Override public String id() { return "fake"; }
            @Override public FrontendResult generate(FrontendRequest request) {
                return new FrontendResult(List.of(), List.of(Diagnostic.error("X001", "fake frontend ran", request.project().toString(), 0, 0)));
            }
        };
        FrontendRegistry.register(fake);
        FrontendResult produced = FrontendRegistry.get("fake").generate(FrontendRequest.of(Path.of("."), "clang++", List.of()));
        require(produced.hasErrors() && produced.diagnostics().getFirst().code().equals("X001"), "registered frontend is used");
        rejected = false;
        try { FrontendRegistry.register(fake); } catch (IllegalArgumentException expected) { rejected = true; }
        require(rejected, "duplicate frontend ids are rejected");

        // --- commands --------------------------------------------------------------------------
        CommandRegistry registry = CommandRegistry.builtIn();
        for (String name : List.of("scan", "analyze", "scan-git", "verify", "verify-cbmc", "doctor", "ui", "inspect", "semantic",
                "dataflow", "interprocedural", "validate-rule", "capabilities", "language-support", "engines", "catalog",
                "pipeline", "loop-check", "integer-check", "replay", "completion", "version", "--version"))
            require(registry.find(name).isPresent(), "built-in command missing: " + name);
        for (Command command : registry.commands())
            require(command.help() != null && command.help().contains("avntsd " + command.name()), "help of " + command.name());
        rejected = false;
        try { registry.register(new Command() {
            @Override public String name() { return "scan"; }
            @Override public String help() { return ""; }
            @Override public int execute(CommandContext c) { return 0; }
        }); } catch (IllegalArgumentException expected) { rejected = true; }
        require(rejected, "duplicate command names are rejected");

        registry.register(new Command() {
            @Override public String name() { return "echo"; }
            @Override public String help() { return "avntsd echo <text>\n"; }
            @Override public int execute(CommandContext c) { c.out().println(String.join(" ", c.arguments())); return 7; }
        });
        ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        PrintStream po = new PrintStream(out, true, StandardCharsets.UTF_8), pe = new PrintStream(err, true, StandardCharsets.UTF_8);
        CommandDispatcher dispatcher = new CommandDispatcher(registry);
        require(dispatcher.run(new String[] {"echo", "a", "b"}, po, pe) == 7 && out.toString(StandardCharsets.UTF_8).equals("a b\n"),
            "custom commands run through the dispatcher with their own exit status");
        require(dispatcher.run(new String[] {"nope"}, po, pe) == 2, "unknown command is a usage error");
        require(dispatcher.run(new String[] {"help", "echo"}, po, pe) == 0 && out.toString(StandardCharsets.UTF_8).contains("avntsd echo <text>"),
            "help resolves custom commands");
        Command boom = new Command() {
            @Override public String name() { return "boom"; }
            @Override public String help() { return ""; }
            @Override public int execute(CommandContext c) { throw new IllegalStateException("x"); }
        };
        require(new CommandDispatcher(new CommandRegistry().register(boom)).run(new String[] {"boom"}, po, pe) == 4,
            "unexpected exceptions map to exit status 4");
        // --- report formats --------------------------------------------------------------------
        require(ReportFormats.ids().equals(List.of("text", "json", "sarif")), "built-in formats keep their order");
        require(ReportFormats.describe().equals("text, json, or sarif"), "usage text of built-in formats");
        ReportFormats.register(new ReportFormat() {
            @Override public String id() { return "count"; }
            @Override public String render(Input in) { return "findings=" + in.result().findings().size() + "\n"; }
        });
        rejected = false;
        try { ReportFormats.register(ReportFormats.find("json")); } catch (IllegalArgumentException expected) { rejected = true; }
        require(rejected, "duplicate report formats are rejected");
        out.reset(); err.reset();
        int exit = dispatcher.run(new String[] {"scan", "examples/demo", "--rules", "examples/demo/rules", "--format", "count"}, po, pe);
        require(out.toString(StandardCharsets.UTF_8).startsWith("findings="), "scan renders through a registered format (exit " + exit + ")");
        out.reset(); err.reset();
        require(dispatcher.run(new String[] {"scan", "examples/demo", "--format", "nope"}, po, pe) == 2
                && err.toString(StandardCharsets.UTF_8).contains("text, json, sarif, or count"), "unknown formats list the registered ones");
        System.out.println("EXTENSION POINTS PASS: solver backends, frontends, commands and report formats are pluggable and fail closed");
    }
}
