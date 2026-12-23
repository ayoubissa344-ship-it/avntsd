package com.avntsd.cli;

import com.avntsd.analysis.LoopInvariantVerifier;
import com.avntsd.expr.Expr;

import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Checks explicitly supplied loop-invariant obligations with the SMT solver. */
final class LoopCheckCommand implements Command {
    @Override public String name() { return "loop-check"; }

    @Override
    public String help() {
        return "avntsd loop-check --condition <expr> --invariant <expr> --transition <x=expr> --exit <expr> [--pre <expr>]\nCheck explicitly supplied initiation, preservation and exit obligations; this is not automatic source invariant inference.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) {
        ArgumentParser.Parsed o=ArgumentParser.parse(rest,Set.of("--pre","--condition","--invariant","--transition","--exit","--solver","--timeout-ms"),Set.of("--straight-line"));
        for(String k:List.of("--condition","--invariant","--transition","--exit")) if(!o.flags.containsKey(k)) throw new UsageException("loop-check requires " + k);
        Expr pre=OptionValues.parseExprOption(o,"--pre",false), cond=OptionValues.parseExprOption(o,"--condition",true), inv=OptionValues.parseExprOption(o,"--invariant",true), exit=OptionValues.parseExprOption(o,"--exit",true);
        Map<String,Expr> tx=new TreeMap<>();
        for(String part:o.flags.get("--transition").split(";")) {
            String[] kv=part.split("=",2); if(kv.length!=2 || !kv[0].trim().matches("[A-Za-z_][A-Za-z0-9_]*")) throw new UsageException("invalid transition item '"+part+"' (expected x=expression;...)");
            if(tx.put(kv[0].trim(),OptionValues.parseExpr(kv[1].trim()))!=null) throw new UsageException("duplicate transition target " + kv[0].trim());
        }
        long timeout=OptionValues.parseTimeout(o.flags.getOrDefault("--timeout-ms","5000"));
        var r=LoopInvariantVerifier.verify(pre,cond,inv,tx,exit,o.flags.containsKey("--straight-line"),o.flags.getOrDefault("--solver","z3"),timeout);
        out.println("LOOP INVARIANT: " + r.verdict()); out.println(r.reason());
        for(var c:r.checks()) out.println("  " + c.phase() + "  " + c.verdict() + "  solver=" + c.solverStatus() + (c.model()==null?"":"  model="+c.model()));
        return r.verdict()==LoopInvariantVerifier.Verdict.PROVED?0:1;
    }
}
