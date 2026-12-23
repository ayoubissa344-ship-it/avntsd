package com.avntsd.cli;

import com.avntsd.analysis.CounterexampleReplay;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Replays a counterexample natively behind an explicit opt-in. */
final class ReplayCommand implements Command {
    @Override public String name() { return "replay"; }

    @Override
    public String help() {
        return "avntsd replay <source.cpp> --function <name> (--args ... | --model ...) --unsafe-allow-native-execution\nManual native replay; use only trusted code inside external isolation. For source-typed counterexample replay, prefer verify --replay.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) throws IOException {
        ArgumentParser.Parsed o=ArgumentParser.parse(rest,Set.of("--function","--args","--expect","--compiler","--timeout-ms","--model","--parameters","--property"),Set.of("--unsafe-allow-native-execution"));
        if(o.pos.size()!=1 || !o.flags.containsKey("--function"))
            throw new UsageException("replay expects <source.cpp> --function <name> plus either --args/--expect or --model/--parameters/--property");
        if (!o.flags.containsKey("--unsafe-allow-native-execution"))
            throw new UsageException("replay compiles and executes project code; add --unsafe-allow-native-execution only for trusted source in an isolated environment");
        long timeout=OptionValues.parseTimeout(o.flags.getOrDefault("--timeout-ms","5000"));
        String compiler=o.flags.getOrDefault("--compiler","clang++");
        CounterexampleReplay.Result r;
        if(o.flags.containsKey("--model")) {
            for(String k:List.of("--parameters","--property")) if(!o.flags.containsKey(k)) throw new UsageException("model replay also requires "+k);
            List<String> params=Arrays.stream(o.flags.get("--parameters").split(",")).map(String::trim).filter(x->!x.isEmpty()).toList();
            String model=Files.readString(Path.of(o.flags.get("--model")));
            r=CounterexampleReplay.replayProperty(Path.of(o.pos.get(0)),o.flags.get("--function"),params,model,OptionValues.parseExpr(o.flags.get("--property")),compiler,timeout);
        } else {
            if(!o.flags.containsKey("--args") || !o.flags.containsKey("--expect")) throw new UsageException("direct replay requires --args and --expect");
            List<BigInteger> args=new ArrayList<>();
            if(!o.flags.get("--args").isBlank()) for(String x:o.flags.get("--args").split(",")) try{args.add(new BigInteger(x.trim()));}catch(NumberFormatException e){throw new UsageException("invalid --args integer: "+x);}
            BigInteger expected; try{expected=new BigInteger(o.flags.get("--expect"));}catch(NumberFormatException e){throw new UsageException("--expect must be an integer");}
            r=CounterexampleReplay.replay(Path.of(o.pos.get(0)),o.flags.get("--function"),args,expected,compiler,timeout);
        }
        out.println("REPLAY " + r.status() + " elapsedMs=" + r.elapsedMs()); if(!r.output().isBlank()) out.println(r.output());
        if(r.harness()!=null) out.println("HARNESS:\n"+r.harness());
        return r.status()==CounterexampleReplay.Status.MATCHED || r.status()==CounterexampleReplay.Status.COUNTEREXAMPLE_REPRODUCED?0:1;
    }
}
