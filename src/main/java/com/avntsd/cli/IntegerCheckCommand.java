package com.avntsd.cli;

import com.avntsd.lang.CppIntegerModel;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigInteger;
import java.util.List;
import java.util.Set;

/** Evaluates the LP64 integer promotion and overflow model for constants. */
final class IntegerCheckCommand implements Command {
    @Override public String name() { return "integer-check"; }

    @Override
    public String help() {
        return "avntsd integer-check <type> <add|sub> <left> <right> [--target lp64]\nEvaluate the supported LP64 integer promotion and overflow model for constants.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) {
        ArgumentParser.Parsed o=ArgumentParser.parse(rest,Set.of("--target"),Set.of());
        if(o.pos.size()!=4) throw new UsageException("integer-check expects <type> <add|sub> <left> <right>");
        if(!o.flags.getOrDefault("--target","lp64").equals("lp64")) throw new UsageException("only explicit target profile 'lp64' is currently provided");
        var type=CppIntegerModel.lp64().resolve(o.pos.get(0)).orElseThrow(()->new UsageException("unsupported integer type in LP64 profile: "+o.pos.get(0)));
        BigInteger a,b; try {a=new BigInteger(o.pos.get(2));b=new BigInteger(o.pos.get(3));}catch(NumberFormatException e){throw new UsageException("operands must be integer literals");}
        var target=CppIntegerModel.lp64();
        var r=switch(o.pos.get(1)){case "add"->target.add(type,a,type,b);case "sub"->target.subtract(type,a,type,b);default->throw new UsageException("operation must be add or sub");};
        if(r.overflow()==CppIntegerModel.Overflow.INVALID_OPERAND)
            throw new UsageException("operand is outside the representable range of source type '"+type.spelling()+"'");
        out.println("TARGET="+target.name()+" SOURCE_TYPE="+type.spelling()+" OPERATION_TYPE="+r.operationType().spelling()+" WIDTH="+r.operationType().bits()+" SIGNED="+r.operationType().signed());
        out.println("MATHEMATICAL="+r.mathematicalValue()+" RESULT="+r.value()+" STATUS="+r.overflow());
        return r.overflow()==CppIntegerModel.Overflow.SIGNED_UNDEFINED_BEHAVIOR?1:0;
    }
}
