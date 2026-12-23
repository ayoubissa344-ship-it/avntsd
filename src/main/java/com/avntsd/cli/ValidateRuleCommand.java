package com.avntsd.cli;

import com.avntsd.diag.Diagnostic;
import com.avntsd.rules.Rule;
import com.avntsd.rules.RuleParser;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Parses one rule file and prints every rule or every diagnostic. */
final class ValidateRuleCommand implements Command {
    @Override public String name() { return "validate-rule"; }

    @Override
    public String help() {
        return "avntsd validate-rule <file.rule>\nParse one rule file; print every rule, or every diagnostic and exit 3 when the file is invalid.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of(), Set.of());
        if (o.pos.size() != 1) throw new UsageException("validate-rule expects exactly one rule file");
        Path p = Path.of(o.pos.get(0));
        if (!Files.isRegularFile(p)) throw new UsageException("rule file does not exist: " + p);
        RuleParser.Result r = RuleParser.parse(Files.readString(p), p.toString());
        for (Diagnostic d : r.diagnostics()) out.println(d.format());
        if (r.hasErrors()) {
            out.println("INVALID: " + r.diagnostics().stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR).count() + " error(s)");
            return 3;
        }
        for (Rule rule : r.rules())
            out.println("OK  " + rule.id() + "  (FUNCTION " + rule.function() + ", AT " + rule.at()
                    + ", SEVERITY " + rule.severity() + (rule.cwe() == null ? "" : ", " + rule.cwe()) + ")");
        out.println("VALID: " + r.rules().size() + " rule(s)");
        return 0;
    }
}
