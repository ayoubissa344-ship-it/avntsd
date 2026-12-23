package com.avntsd.unit.analysis;

import com.avntsd.analysis.*;
import com.avntsd.expr.*;
import com.avntsd.ir.Ir;
import java.math.BigInteger;
import java.nio.file.*;
import java.util.*;
import com.avntsd.lang.CppIntegerModel;

/** Dependency-free contract tests for the six analysis-domain tracks. */
public final class AnalysisDomainContractTest {
    private static int passed;
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); passed++; }
    private static Expr e(String s) { return ExprParser.parse(s); }

    public static void main(String[] args) throws Exception {
        loopObligations(); integerSemantics(); exhaustiveIntegerDifferential(); concreteCastSemantics(); abstractCastSemantics(); bitVectorSolver(args); pointsTo(); interprocedural(); controlEffects(); concurrency(); replay();
        System.out.println("ANALYSIS DOMAIN CONTRACT TEST PASS: " + passed + " assertions across 6 tracks");
    }
    private static void loopObligations() {
        var os=LoopInvariantVerifier.obligations(e("x >= 0"),e("x < 10"),e("x >= 0 && x <= 10"),
            Map.of("x",e("x + 1")),e("x >= 10"));
        check(os.size()==3,"three loop proof obligations");
        check(os.get(0).phase()==LoopInvariantVerifier.Phase.INITIATION,"initiation phase");
        check(os.get(1).assertion().contains("(+ |x| 1)"),"simultaneous transition substituted");
        var unsupported=LoopInvariantVerifier.verify(null,e("x<10"),e("x>=0"),Map.of("x",e("x+1")),e("x>=10"),false,"z3",100);
        check(unsupported.verdict()==LoopInvariantVerifier.Verdict.INCONCLUSIVE,"unsupported loop stays inconclusive");
    }
    private static void integerSemantics() {
        var lp=CppIntegerModel.lp64();
        var si=lp.resolve("int").orElseThrow(); var ui=lp.resolve("unsigned int").orElseThrow();
        var a=CppIntegerModel.add(si,si.max(),BigInteger.ONE);
        check(a.overflow()==CppIntegerModel.Overflow.SIGNED_UNDEFINED_BEHAVIOR,"signed overflow classified UB");
        var b=CppIntegerModel.add(ui,ui.max(),BigInteger.ONE);
        check(b.overflow()==CppIntegerModel.Overflow.UNSIGNED_WRAP && b.value().equals(BigInteger.ZERO),"unsigned addition wraps");
        check(CppIntegerModel.signedAddOverflow(si,"x","y").contains("extract 31 31"),"SMT signed overflow predicate width");
        check(CppIntegerModel.signedSubOverflow(si,"x","y").contains("distinct"),"SMT signed subtraction overflow predicate");
        check(CppIntegerModel.unsignedSubUnderflow(ui,"x","y").equals("(bvult x y)"),"SMT unsigned subtraction underflow predicate");
        check(lp.resolve("unsigned long int").orElseThrow().bits()==64,"canonicalized target-dependent type spelling");
        check(lp.resolve("signed").orElseThrow().spelling().equals("int"),"signed shorthand resolves to int");
        var sh=lp.resolve("short").orElseThrow();
        var promoted=lp.add(sh,sh.max(),sh,BigInteger.ONE);
        check(promoted.operationType().spelling().equals("int") && promoted.value().equals(BigInteger.valueOf(32768)),"short operands promote to int before addition");
        var us=lp.resolve("unsigned short").orElseThrow();
        var unsignedShortPromotion=lp.add(us,us.max(),us,BigInteger.ONE);
        check(unsignedShortPromotion.operationType().spelling().equals("int") && unsignedShortPromotion.value().equals(BigInteger.valueOf(65536)),"unsigned short promotes to int when int represents its full range");
        var mixed=lp.add(si,BigInteger.valueOf(-1),ui,BigInteger.ONE);
        check(mixed.operationType().spelling().equals("unsigned int") && mixed.value().equals(BigInteger.ZERO) && mixed.overflow()==CppIntegerModel.Overflow.UNSIGNED_WRAP,"usual arithmetic conversion handles signed/unsigned operands");
        var invalid=lp.add(si,BigInteger.ONE.shiftLeft(40),si,BigInteger.ZERO);
        check(invalid.overflow()==CppIntegerModel.Overflow.INVALID_OPERAND,"out-of-range source operand is rejected");
        var convertedNegative=lp.convert(si,BigInteger.valueOf(-1),ui);
        check(convertedNegative.value().equals(ui.max()) && convertedNegative.kind()==CppIntegerModel.ConversionKind.MODULO,
                "C++20 signed-to-unsigned conversion is reduced modulo 2^N");
        var convertedWide=lp.convert(ui,BigInteger.ONE.shiftLeft(31),si);
        check(convertedWide.value().equals(si.min()) && convertedWide.kind()==CppIntegerModel.ConversionKind.MODULO,
                "C++20 out-of-range unsigned-to-signed conversion selects the congruent signed value");
        var convertedBool=lp.convert(si,BigInteger.valueOf(-9),lp.resolve("bool").orElseThrow());
        check(convertedBool.value().equals(BigInteger.ONE) && convertedBool.kind()==CppIntegerModel.ConversionKind.BOOLEAN_NORMALIZATION,
                "conversion to bool normalizes every nonzero integer to one");
        var promotedChar=lp.promoteValue(lp.resolve("unsigned char").orElseThrow(),BigInteger.valueOf(255));
        check(promotedChar.promotedType().spelling().equals("int") && promotedChar.conversion().value().equals(BigInteger.valueOf(255)),
                "unsigned char value conversion is retained when integral promotion selects int");
    }
    private static void concreteCastSemantics() {
        check(com.avntsd.analysis.Concrete.eval(new Expr.Cast("unsigned char", new Expr.Num(257)), Map.of()) == 1,
                "concrete unsigned-char cast must reduce modulo 256");
        check(com.avntsd.analysis.Concrete.eval(new Expr.Cast("bool", new Expr.Num(-3)), Map.of()) == 1,
                "concrete bool cast must normalize nonzero to one");
        check(com.avntsd.analysis.Concrete.eval(new Expr.Cast("signed char", new Expr.Num(255)), Map.of()) == -1,
                "concrete C++20 signed narrowing cast must select the congruent signed value");
    }
    private static void abstractCastSemantics() {
        var state = com.avntsd.analysis.AbsState.empty().with("wide", new com.avntsd.analysis.Interval(300, 300, false));
        var narrowed = com.avntsd.analysis.Absint.evalInt(new Expr.Cast("unsigned char", new Expr.Var("wide")), state);
        check(narrowed.equals(com.avntsd.analysis.Interval.of(44)), "abstract singleton cast must preserve exact modulo result");
        var broad = com.avntsd.analysis.AbsState.empty().with("wide", new com.avntsd.analysis.Interval(-200, 200, false));
        var signed = com.avntsd.analysis.Absint.evalInt(new Expr.Cast("signed char", new Expr.Var("wide")), broad);
        check(signed.lo() == -128 && signed.hi() == 127, "abstract narrowing interval must conservatively cover signed-char range");
        var boolInterval = com.avntsd.analysis.Absint.evalInt(new Expr.Cast("bool", new Expr.Var("wide")), broad);
        check(boolInterval.lo() == 0 && boolInterval.hi() == 1, "abstract bool conversion must retain both zero and nonzero outcomes");
    }

    /** Exhaustive differential checks for all 8-bit operand pairs after C++ integral promotion. */
    private static void exhaustiveIntegerDifferential() {
        var lp=CppIntegerModel.lp64();
        var sc=lp.resolve("signed char").orElseThrow();
        var uc=lp.resolve("unsigned char").orElseThrow();
        long cases=0;
        for (int a=-128;a<=127;a++) for (int b=-128;b<=127;b++) {
            var add=lp.add(sc,BigInteger.valueOf(a),sc,BigInteger.valueOf(b));
            var sub=lp.subtract(sc,BigInteger.valueOf(a),sc,BigInteger.valueOf(b));
            if (!add.value().equals(BigInteger.valueOf(a+b)) || add.overflow()!=CppIntegerModel.Overflow.NONE ||
                !sub.value().equals(BigInteger.valueOf(a-b)) || sub.overflow()!=CppIntegerModel.Overflow.NONE)
                throw new AssertionError("signed-char promotion differential mismatch: "+a+", "+b);
            cases+=2;
        }
        for (int a=0;a<=255;a++) for (int b=0;b<=255;b++) {
            var add=lp.add(uc,BigInteger.valueOf(a),uc,BigInteger.valueOf(b));
            var sub=lp.subtract(uc,BigInteger.valueOf(a),uc,BigInteger.valueOf(b));
            if (!add.value().equals(BigInteger.valueOf(a+b)) || add.overflow()!=CppIntegerModel.Overflow.NONE ||
                !sub.value().equals(BigInteger.valueOf(a-b)) || sub.overflow()!=CppIntegerModel.Overflow.NONE)
                throw new AssertionError("unsigned-char promotion differential mismatch: "+a+", "+b);
            cases+=2;
        }
        check(cases==262144,"exhaustive 8-bit differential arithmetic checks: "+cases);
    }
    private static void bitVectorSolver(String[] args) {
        if (args.length == 0) { check(true, "bit-vector solver integration skipped: no solver path supplied"); return; }
        String solver = args[0];
        var lp = CppIntegerModel.lp64();
        var si = lp.resolve("int").orElseThrow();
        var ui = lp.resolve("unsigned char").orElseThrow();
        var safe = BitVectorVerification.proveNoSignedAddOverflow(solver, 5000, si,
            "(and (bvsge x (_ bv0 32)) (bvsle x (_ bv100 32)) (bvsge y (_ bv0 32)) (bvsle y (_ bv100 32)))", "x", "y");
        check(safe.verdict() == BitVectorVerification.Verdict.PROVED, "QF_BV proves constrained signed addition safe: " + safe.solverOutput());
        var unsafe = BitVectorVerification.proveNoSignedAddOverflow(solver, 5000, si,
            "(and (= x (_ bv2147483647 32)) (= y (_ bv1 32)))", "x", "y");
        check(unsafe.verdict() == BitVectorVerification.Verdict.COUNTEREXAMPLE, "QF_BV finds signed overflow witness");
        var wrap = BitVectorVerification.proveUnsignedAddResult(solver, 5000, ui,
            "(and (= x (_ bv255 8)) (= y (_ bv1 8)))", "x", "y", BigInteger.ZERO);
        check(wrap.verdict() == BitVectorVerification.Verdict.PROVED, "QF_BV proves unsigned 8-bit wrap result");
        var signedSubSafe = BitVectorVerification.proveNoSignedSubOverflow(solver, 5000, si,
            "(and (bvsge x (_ bv0 32)) (bvsle x (_ bv100 32)) (bvsge y (_ bv0 32)) (bvsle y (_ bv100 32)))", "x", "y");
        check(signedSubSafe.verdict() == BitVectorVerification.Verdict.PROVED, "QF_BV proves constrained signed subtraction safe");
        var signedSubBad = BitVectorVerification.proveNoSignedSubOverflow(solver, 5000, si,
            "(and (= x (_ bv2147483648 32)) (= y (_ bv1 32)))", "x", "y");
        check(signedSubBad.verdict() == BitVectorVerification.Verdict.COUNTEREXAMPLE, "QF_BV finds signed subtraction overflow witness");
        var unsignedSubSafe = BitVectorVerification.proveNoUnsignedSubUnderflow(solver, 5000, ui,
            "(and (bvuge x (_ bv10 8)) (bvule x (_ bv255 8)) (bvule y (_ bv10 8)))", "x", "y");
        check(unsignedSubSafe.verdict() == BitVectorVerification.Verdict.PROVED, "QF_BV proves constrained unsigned subtraction has no underflow");
    }
    private static void pointsTo() {
        var s=new PointsToAnalysis.State();
        s.addressOf("p","stack:x"); s.assignPointer("q","p"); s.addressOf("r","stack:y");
        check(s.alias("p","q")==PointsToAnalysis.Alias.MUST_ALIAS,"copied pointers must alias");
        check(s.alias("p","r")==PointsToAnalysis.Alias.NO_ALIAS,"disjoint concrete targets do not alias");
        s.havocPointer("u"); check(s.alias("u","p")==PointsToAnalysis.Alias.MAY_ALIAS,"unknown pointer may alias");
        s.store("p","value-7"); check(s.load("q").contains("value-7"),"store visible through alias");
        s.store("u","unknown-write"); check(s.load("r").contains("unknown-write"),"unknown pointer write conservatively affects known loads");
        check(s.load("u").contains("value-7"),"unknown pointer read includes every known concrete heap value");
    }
    private static void interprocedural() {
        Ir.Loc l=new Ir.Loc(1,1);
        Ir.Function inc=new Ir.Function("inc",List.of("x"),"i",Map.of("i",new Ir.Block("i",List.of(new Ir.Assign("y",e("x+1"),l)),new Ir.Return(e("y"),l))),l);
        Ir.Function caller=new Ir.Function("caller",List.of("a"),"c",Map.of("c",new Ir.Block("c",List.of(new Ir.Call("z","inc",List.of(e("a")),l)),new Ir.Return(e("z"),l))),l);
        Ir.Module m=new Ir.Module("m","x.cpp",List.of(inc,caller),"m.avir.json","hash");
        var r=InterproceduralAnalysis.analyze(m);
        check(r.summaries().get("inc").complete(),"simple callee summarized");
        check(Expr.show(r.summaries().get("caller").returnExpression()).contains("a + 1"),"callee summary instantiated at callsite");
        check(r.callGraph().edges().get("caller").contains("inc"),"call graph edge exists");
        Ir.Function recursive=new Ir.Function("recursive",List.of("x"),"r",Map.of("r",new Ir.Block("r",List.of(new Ir.Call("z","recursive",List.of(e("x")),l)),new Ir.Return(e("z"),l))),l);
        var rr=InterproceduralAnalysis.analyze(new Ir.Module("r","r.cpp",List.of(recursive),"r.avir.json","h"));
        check(rr.callGraph().recursiveComponents().size()==1,"recursive SCC detected");
        check(!rr.summaries().get("recursive").complete(),"recursive function not assigned an unsound summary");
    }
    private static void controlEffects() {
        var h=new CxxControlEffects.Hierarchy(List.of(
            new CxxControlEffects.ClassInfo("Base",null,Map.of("run","Base::run"),false,false),
            new CxxControlEffects.ClassInfo("Derived","Base",Map.of("run","Derived::run"),false,true),
            new CxxControlEffects.ClassInfo("Error",null,Map.of(),false,false),
            new CxxControlEffects.ClassInfo("MyError","Error",Map.of(),false,true)));
        var d=h.resolveVirtual("Base","run",true);
        check(d.complete() && d.targets().containsAll(Set.of("Base::run","Derived::run")),"virtual target set resolved in closed world");
        check(!h.resolveVirtual("Base","run",false).complete(),"open-world dispatch remains incomplete");
        var ex=h.routeException("MyError",List.of(new CxxControlEffects.Handler("Error","catch-error")),true);
        check(ex.handlers().equals(List.of("catch-error")) && !ex.escapes(),"derived exception routes to base handler");
        var unknown=h.routeException("UnmodeledException",List.of(new CxxControlEffects.Handler("Error","catch-error")),true);
        check(!unknown.complete(),"unknown thrown exception type cannot be classified as escaping");
        var malformed=new CxxControlEffects.Hierarchy(List.of(
            new CxxControlEffects.ClassInfo("Orphan","MissingBase",Map.of(),false,false)));
        check(!malformed.resolveVirtual("Orphan","run",true).complete(),"malformed inheritance graph cannot produce a complete dispatch result");
    }
    private static void concurrency() {
        var write=new ConcurrencyModel.Access("T1",Set.of("global:x"),ConcurrencyModel.Kind.WRITE,Set.of(),false,10);
        var read=new ConcurrencyModel.Access("T2",Set.of("global:x"),ConcurrencyModel.Kind.READ,Set.of(),false,20);
        check(ConcurrencyModel.findRaces(List.of(write,read)).getFirst().classification()==ConcurrencyModel.Classification.DATA_RACE,"unordered shared read/write flagged");
        var lockedWrite=new ConcurrencyModel.Access("T1",Set.of("global:x"),ConcurrencyModel.Kind.WRITE,Set.of("mutex:m"),false,10);
        var lockedRead=new ConcurrencyModel.Access("T2",Set.of("global:x"),ConcurrencyModel.Kind.READ,Set.of("mutex:m"),false,20);
        check(ConcurrencyModel.findRaces(List.of(lockedWrite,lockedRead)).isEmpty(),"common modeled lock suppresses race");
        var unknownRead=new ConcurrencyModel.Access("T3",Set.of(PointsToAnalysis.UNKNOWN),ConcurrencyModel.Kind.READ,Set.of(),false,30);
        check(ConcurrencyModel.findRaces(List.of(write,unknownRead)).getFirst().classification()==ConcurrencyModel.Classification.POSSIBLE_RACE,"unknown alias remains possible race");
        var atomicWrite=new ConcurrencyModel.Access("T1",Set.of("global:x"),ConcurrencyModel.Kind.WRITE,Set.of(),true,10);
        var atomicRead=new ConcurrencyModel.Access("T2",Set.of("global:x"),ConcurrencyModel.Kind.READ,Set.of(),true,20);
        check(ConcurrencyModel.findRaces(List.of(atomicWrite,atomicRead)).isEmpty(),"atomic-only pair excluded from data-race report");
    }
    private static void replay() throws Exception {
        Path dir=Files.createTempDirectory("avntsd-test-source-");
        try {
            Path src=dir.resolve("sample.cpp");
            Files.writeString(src,"long long plusOne(long long x) { return x + 1; }\nint main(){ return 0; }\n");
            var ok=CounterexampleReplay.replay(src,"plusOne",List.of(BigInteger.valueOf(4)),BigInteger.valueOf(5),"clang++",5000);
            check(ok.status()==CounterexampleReplay.Status.MATCHED,"native counterexample replay matches expected output");
            var bad=CounterexampleReplay.replay(src,"plusOne",List.of(BigInteger.valueOf(4)),BigInteger.valueOf(6),"clang++",5000);
            check(bad.status()==CounterexampleReplay.Status.MISMATCH,"native replay rejects wrong predicted result");
            Path dec=dir.resolve("decrement.cpp");
            Files.writeString(dec,"long long decrement(long long value) { return value - 1; }\nint main(){return 0;}\n");
            String model="sat\n(model\n  (define-fun |value| () Int 4)\n)";
            var reproduced=CounterexampleReplay.replayProperty(dec,"decrement",List.of("value"),model,e("result >= value"),"clang++",5000);
            check(reproduced.status()==CounterexampleReplay.Status.COUNTEREXAMPLE_REPRODUCED,"Z3 scalar model drives native property replay: "+reproduced.status()+" / "+reproduced.output()+" / "+reproduced.harness());
            var notReproduced=CounterexampleReplay.replayProperty(dec,"decrement",List.of("value"),model,e("result == value - 1"),"clang++",5000);
            check(notReproduced.status()==CounterexampleReplay.Status.COUNTEREXAMPLE_NOT_REPRODUCED,"native replay checks a property satisfied by source");
            String negativeModel="(model (define-fun |value| () Int (- 4)))";
            var negative=CounterexampleReplay.replayProperty(dec,"decrement",List.of("value"),negativeModel,e("result >= value"),"clang++",5000);
            check(negative.status()==CounterexampleReplay.Status.COUNTEREXAMPLE_REPRODUCED,"negative SMT integer model is parsed and replayed");
            Path overflow=dir.resolve("overflow.cpp");
            Files.writeString(overflow,"int increment(int value) { return value + 1; }\nint main(){return 0;}\n");
            String overflowModel="(model (define-fun |value| () Int 2147483647))";
            var ub=CounterexampleReplay.replayProperty(overflow,"increment",List.of("value"),overflowModel,e("result >= value"),"clang++",5000);
            check(ub.status()==CounterexampleReplay.Status.UNDEFINED_BEHAVIOR,"native replay refuses to treat signed overflow as a reproduced counterexample");
        } finally { try(var w=Files.walk(dir)){w.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(Exception ignored){}});} }
    }
}
