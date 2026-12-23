package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;

/** Replays integral C++ function calls against the original translation unit. Runs native code, not a sandbox. */
public final class CounterexampleReplay {
    private CounterexampleReplay() {}
    public enum Status { MATCHED, MISMATCH, COUNTEREXAMPLE_REPRODUCED, COUNTEREXAMPLE_NOT_REPRODUCED,
                         COMPILE_ERROR, TIMEOUT, UNAVAILABLE, UNDEFINED_BEHAVIOR, ERROR }
    public record Result(Status status, String output, String harness, long elapsedMs) {}

    public static Result replay(Path source, String function, List<BigInteger> arguments,
                                BigInteger expectedResult, String compiler, long timeoutMs) {
        long start=System.nanoTime();
        String invalid=validate(source,function,timeoutMs);
        if(invalid!=null)return result(Status.ERROR,invalid,null,start);
        for(BigInteger a:arguments) if(a.bitLength()>63)return result(Status.ERROR,"argument outside signed 64-bit harness range",null,start);
        if(expectedResult.bitLength()>63)return result(Status.ERROR,"expected result outside signed 64-bit harness range",null,start);
        StringBuilder h=prefix(source);
        h.append("int main(){ auto avntsd_actual = ").append(function).append("(");
        for(int i=0;i<arguments.size();i++){if(i>0)h.append(",");h.append("static_cast<long long>(").append(arguments.get(i)).append("LL)");}
        h.append("); return (avntsd_actual == static_cast<long long>(").append(expectedResult).append("LL)) ? 0 : 73; }\n");
        return compileAndRun(source,h.toString(),compiler,timeoutMs,false,start);
    }

    /**
     * Parse the scalar integer parameters from a Z3 model, invoke the original C++ function,
     * and evaluate the supplied rule property using the native return value (identifier `result`).
     * A false property reproduces the symbolic counterexample; a true property does not.
     */
    public static Result replayProperty(Path source, String function, List<String> parameterNames,
                                        String z3Model, Expr property, String compiler, long timeoutMs) {
        return replayProperty(source, function, parameterNames, Map.of(), z3Model, property, compiler, timeoutMs);
    }

    /** Replays a typed QF_BV model using the exact parameter widths and signedness from Clang IR. */
    public static Result replayProperty(Path source, String function, List<String> parameterNames,
                                        Map<String, Ir.ValueType> parameterTypes, String z3Model,
                                        Expr property, String compiler, long timeoutMs) {
        long start=System.nanoTime();
        String invalid=validate(source,function,timeoutMs);
        if(invalid!=null)return result(Status.ERROR,invalid,null,start);
        if(parameterNames==null)return result(Status.ERROR,"parameter name list is required",null,start);
        if(property==null || z3Model==null)return result(Status.ERROR,"property and Z3 model are required",null,start);
        Map<String,BigInteger> values=new LinkedHashMap<>();
        for(String p:parameterNames) {
            if(p==null || !p.matches("[A-Za-z_][A-Za-z0-9_]*"))return result(Status.ERROR,"unsupported parameter identifier: "+p,null,start);
            BigInteger n=parseModelInteger(z3Model,p, parameterTypes == null ? null : parameterTypes.get(p));
            if(n==null)return result(Status.ERROR,"Z3 model has no scalar integer value for parameter '"+p+"'",null,start);
            if(n.bitLength()>63)return result(Status.ERROR,"model value outside signed 64-bit harness range for '"+p+"'",null,start);
            values.put(p,n);
        }
        StringBuilder h=prefix(source);
        h.append("int main(){\n");
        Map<String,String> env=new HashMap<>();
        for(int i=0;i<parameterNames.size();i++) {
            String p=parameterNames.get(i), local="avntsd_arg_"+i;
            env.put(p,local);
            Ir.ValueType parameterType = parameterTypes == null ? null : parameterTypes.get(p);
            if (parameterType != null && parameterType.isInteger()) {
                String nativeType;
                try { nativeType = checkedCastType(parameterType.spelling()); }
                catch (IllegalArgumentException e) { return result(Status.ERROR, e.getMessage(), h.toString(), start); }
                h.append(nativeType).append(' ').append(local).append(" = static_cast<")
                        .append(nativeType).append(">(").append(values.get(p)).append("LL);\n");
            } else {
                h.append("long long ").append(local).append(" = ").append(values.get(p)).append("LL;\n");
            }
        }
        h.append("auto avntsd_result = ").append(function).append("(");
        for(int i=0;i<parameterNames.size();i++){if(i>0)h.append(",");h.append("avntsd_arg_").append(i);}
        h.append(");\n"); env.put("result","avntsd_result");
        try { h.append("return (").append(cpp(property,env)).append(") ? 74 : 0; }\n"); }
        catch(IllegalArgumentException e){return result(Status.ERROR,e.getMessage(),h.toString(),start);}
        return compileAndRun(source,h.toString(),compiler,timeoutMs,true,start);
    }

    private static String validate(Path source,String function,long timeoutMs) {
        if(timeoutMs<1)return "timeoutMs must be positive";
        if(function==null || !function.matches("[A-Za-z_][A-Za-z0-9_:]*"))return "unsupported function name";
        if(source==null || !Files.isRegularFile(source))return "source file does not exist: "+source;
        return null;
    }
    private static StringBuilder prefix(Path source) {
        return new StringBuilder().append("#define main avntsd_original_main\n#include \"")
            .append(source.toAbsolutePath().normalize().toString().replace("\\","\\\\").replace("\"","\\\""))
            .append("\"\n#undef main\n");
    }
    private static BigInteger parseModelInteger(String model, String name, Ir.ValueType type) {
        String sym = "(?:\\|" + Pattern.quote(name) + "\\|" + "|" + Pattern.quote(name) + ")";
        Pattern p = Pattern.compile("\\(define-fun\\s+" + sym + "\\s*\\(\\)\\s+(Int|\\(_ BitVec (\\d+)\\))\\s+([^\\s)]+|\\(-\\s+\\d+\\))\\s*\\)", Pattern.DOTALL);
        Matcher m = p.matcher(model);
        if (!m.find()) return null;
        String sort = m.group(1), value = m.group(3).trim();
        try {
            if (sort.equals("Int")) {
                if (value.startsWith("(-")) {
                    Matcher neg = Pattern.compile("\\(-\\s+(\\d+)\\)").matcher(value);
                    return neg.matches() ? new BigInteger(neg.group(1)).negate() : null;
                }
                return new BigInteger(value);
            }
            int width = Integer.parseInt(m.group(2));
            BigInteger unsigned;
            if (value.startsWith("#x")) unsigned = new BigInteger(value.substring(2), 16);
            else if (value.startsWith("#b")) unsigned = new BigInteger(value.substring(2), 2);
            else {
                Matcher indexed = Pattern.compile("\\(_\\s+bv(\\d+)\\s+\\d+\\)").matcher(value);
                if (!indexed.matches()) return null;
                unsigned = new BigInteger(indexed.group(1));
            }
            boolean signed = type != null && type.isInteger() && type.signed();
            int expected = type != null && type.isInteger() ? type.bits() : width;
            if (expected != width) return null;
            if (signed && unsigned.testBit(width - 1)) return unsigned.subtract(BigInteger.ONE.shiftLeft(width));
            return unsigned;
        } catch (RuntimeException e) { return null; }
    }
    private static String cpp(Expr e,Map<String,String> env) {
        return switch(e) {
            case Expr.Num n -> n.v()<0?"(-"+BigInteger.valueOf(n.v()).negate()+"LL)":n.v()+"LL";
            case Expr.Cast c -> "static_cast<" + checkedCastType(c.targetType()) + ">(" + cpp(c.value(),env) + ")";
            case Expr.Var v -> {String x=env.get(v.name());if(x==null)throw new IllegalArgumentException("property references unavailable identifier '"+v.name()+"'");yield x;}
            case Expr.Un u -> "("+u.op()+cpp(u.e(),env)+")";
            case Expr.Bin b -> "("+cpp(b.l(),env)+" "+b.op()+" "+cpp(b.r(),env)+")";
        };
    }
    private static String checkedCastType(String sourceType) {
        String type = sourceType == null ? "" : sourceType.replaceAll("\\b(const|volatile)\\b", "").trim().replaceAll("\\s+", " ");
        Set<String> supported = Set.of("bool", "char", "signed char", "unsigned char", "short", "short int", "signed short", "signed short int", "unsigned short", "unsigned short int", "int", "signed", "signed int", "unsigned", "unsigned int", "long", "long int", "signed long", "signed long int", "unsigned long", "unsigned long int", "long long", "long long int", "signed long long", "signed long long int", "unsigned long long", "unsigned long long int", "wchar_t", "char8_t", "char16_t", "char32_t");
        if (!supported.contains(type)) throw new IllegalArgumentException("unsupported cast type for native replay: " + sourceType);
        return type;
    }

    private static Result compileAndRun(Path source,String harness,String compiler,long timeoutMs,boolean propertyMode,long start) {
        Path dir=null;
        try {
            dir=Files.createTempDirectory("avntsd-replay-");
            Path harnessPath=dir.resolve("replay.cpp"),exe=dir.resolve("replay-bin");
            Files.writeString(harnessPath,harness,StandardCharsets.UTF_8);
            Run compile=run(List.of(compiler,"-std=c++20","-O0","-g0","-fsanitize=undefined","-fno-sanitize-recover=all",harnessPath.toString(),"-o",exe.toString()),dir,timeoutMs);
            if(compile.unavailable)return result(Status.UNAVAILABLE,compile.output,harness,start);
            if(compile.timeout)return result(Status.TIMEOUT,"compile: "+compile.output,harness,start);
            if(compile.exit!=0)return result(Status.COMPILE_ERROR,compile.output,harness,start);
            Run execute=run(List.of(exe.toString()),dir,timeoutMs);
            if(execute.timeout)return result(Status.TIMEOUT,"execution: "+execute.output,harness,start);
            if(execute.unavailable)return result(Status.ERROR,execute.output,harness,start);
            if (execute.output.contains("runtime error:") || execute.output.contains("UndefinedBehaviorSanitizer:"))
                return result(Status.UNDEFINED_BEHAVIOR,"Undefined behavior detected during native replay: "+execute.output,harness,start);
            if(propertyMode) {
                if(execute.exit==0)return result(Status.COUNTEREXAMPLE_REPRODUCED,"native execution violates the supplied property",harness,start);
                if(execute.exit==74)return result(Status.COUNTEREXAMPLE_NOT_REPRODUCED,"native execution satisfies the supplied property",harness,start);
            } else {
                if(execute.exit==0)return result(Status.MATCHED,execute.output,harness,start);
                if(execute.exit==73)return result(Status.MISMATCH,"program returned a different value than the model prediction",harness,start);
            }
            return result(Status.ERROR,"program exited with status "+execute.exit+": "+execute.output,harness,start);
        } catch(IOException e){return result(Status.ERROR,e.toString(),harness,start);}
        finally {if(dir!=null)try(var w=Files.walk(dir)){w.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(IOException ignored){}});}catch(IOException ignored){}}
    }
    private record Run(int exit,boolean timeout,boolean unavailable,String output) {}
    private static Run run(List<String> cmd,Path dir,long timeout) {
        try {
            Process p=new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            Thread reader=Thread.ofVirtual().start(()->{try{p.getInputStream().transferTo(out);}catch(IOException ignored){}});
            if(!p.waitFor(timeout,TimeUnit.MILLISECONDS)){
                p.descendants().forEach(child -> { try { child.destroyForcibly(); } catch (RuntimeException ignored) {} });
                p.destroyForcibly();
                p.waitFor(250,TimeUnit.MILLISECONDS); reader.join(250);
                return new Run(-1,true,false,out.toString(StandardCharsets.UTF_8));
            }
            reader.join(1000);return new Run(p.exitValue(),false,false,out.toString(StandardCharsets.UTF_8));
        }catch(InterruptedException e){Thread.currentThread().interrupt();return new Run(-1,false,false,"interrupted");}
         catch(IOException e){return new Run(-1,false,true,e.toString());}
    }
    private static Result result(Status s,String o,String h,long start){return new Result(s,o,h,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));}
}
