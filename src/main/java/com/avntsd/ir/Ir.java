package com.avntsd.ir;

import com.avntsd.expr.Expr;
import java.util.*;

/** Frontend-independent intermediate representation (no Clang types leak into this package). */
public final class Ir {
    private Ir() {}

    public record Loc(int line, int col) {
        public static final Loc NONE = new Loc(0, 0);
    }

    public enum TypeKind { INTEGER, POINTER, UNKNOWN }

    /** Target-resolved source type metadata carried from Clang into the semantic IR. */
    public record ValueType(String spelling, TypeKind kind, int bits, boolean signed, String pointeeType) {
        public ValueType {
            spelling = spelling == null ? "" : spelling;
            kind = kind == null ? TypeKind.UNKNOWN : kind;
            pointeeType = pointeeType == null ? "" : pointeeType;
            if (bits < 0 || bits > 256) throw new IllegalArgumentException("type width must be 0..256");
            if (kind == TypeKind.INTEGER && bits == 0) throw new IllegalArgumentException("integer type requires a known width");
            if (kind != TypeKind.POINTER && !pointeeType.isEmpty()) throw new IllegalArgumentException("only pointer types may have a pointee type");
        }
        public static ValueType unknown(String spelling) { return new ValueType(spelling, TypeKind.UNKNOWN, 0, false, ""); }
        public static ValueType integer(String spelling, int bits, boolean signed) { return new ValueType(spelling, TypeKind.INTEGER, bits, signed, ""); }
        public static ValueType pointer(String spelling, String pointee) { return new ValueType(spelling, TypeKind.POINTER, 0, false, pointee); }
        public boolean isInteger() { return kind == TypeKind.INTEGER; }
        public boolean isPointer() { return kind == TypeKind.POINTER; }
    }

    public sealed interface Stmt { Loc loc(); }
    public record Assign(String var, Expr expr, Loc loc) implements Stmt {}
    /** Call to a function whose body is not part of the IR: its result is unknown. */
    public record Call(String var, String callee, String calleeSymbol, List<Expr> args, Loc loc) implements Stmt {
        public Call(String var, String callee, List<Expr> args, Loc loc) { this(var, callee, "", args, loc); }
        public Call { calleeSymbol = calleeSymbol == null ? "" : calleeSymbol; args = List.copyOf(args); }
    }
    /** Assign a pointer to the address of a named local scalar. */
    public record AddressOf(String pointer, String location, Loc loc) implements Stmt {}
    /** Copy a pointer value without changing the pointed-to object. */
    public record PointerCopy(String pointer, String source, Loc loc) implements Stmt {}
    /** Load a scalar through a pointer. */
    public record Load(String target, String pointer, Loc loc) implements Stmt {}
    /** Store a scalar through a pointer. */
    public record Store(String pointer, Expr value, Loc loc) implements Stmt {}
    /** Address of a named local aggregate/scalar object. */
    public record HeapAddress(String pointer, String object, Loc loc) implements Stmt {}
    /** Field-sensitive pointer derivation; union members are treated as overlapping. */
    public record HeapField(String pointer, String source, String field, boolean unionMember, Loc loc) implements Stmt {}
    /** Array element derivation; null index means an unknown/symbolic index. */
    public record HeapIndex(String pointer, String source, Integer index, boolean boundsProven, Loc loc) implements Stmt {
        public HeapIndex(String pointer,String source,Integer index,Loc loc) { this(pointer,source,index,false,loc); }
    }
    /** Load a scalar through a field/element pointer. */
    public record HeapLoad(String target, String pointer, Loc loc) implements Stmt {}
    /** Store a scalar through a field/element pointer. */
    public record HeapStore(String pointer, Expr value, Loc loc) implements Stmt {}
    /** Dynamic allocation is summarized by allocation site, never by concrete object identity. */
    public record Allocate(String pointer, String site, Loc loc) implements Stmt {}
    /** Deallocation invalidates memory facts; lifetime proofs remain a separate obligation. */
    public record Deallocate(String pointer, Loc loc) implements Stmt {}
    /** A construct the frontend could not lower. Analyses must treat it as havoc, never skip it. */
    public record Unsupported(String text, Loc loc) implements Stmt {}

    public sealed interface Term { Loc loc(); }
    public record Goto(String target, Loc loc) implements Term {}
    public record Branch(Expr cond, String thenBlock, String elseBlock, Loc loc) implements Term {}
    public record Return(Expr value, Loc loc) implements Term {}

    public record Block(String id, List<Stmt> stmts, Term term) {}

    public record Function(String name, List<String> params, String entry, Map<String, Block> blocks, Loc loc,
                           Map<String, ValueType> variableTypes, ValueType returnType, String symbol, String linkage) {
        public Function(String name, List<String> params, String entry, Map<String, Block> blocks, Loc loc) {
            this(name, params, entry, blocks, loc, Map.of(), ValueType.unknown(""), name, "unknown");
        }
        public Function(String name, List<String> params, String entry, Map<String, Block> blocks, Loc loc,
                        Map<String, ValueType> variableTypes, ValueType returnType) {
            this(name, params, entry, blocks, loc, variableTypes, returnType, name, "unknown");
        }
        public Function {
            symbol = symbol == null || symbol.isBlank() ? name : symbol;
            linkage = linkage == null || linkage.isBlank() ? "unknown" : linkage;
            params = List.copyOf(params);
            blocks = Collections.unmodifiableMap(new LinkedHashMap<>(blocks));
            variableTypes = Collections.unmodifiableMap(new TreeMap<>(variableTypes == null ? Map.of() : variableTypes));
            returnType = returnType == null ? ValueType.unknown("") : returnType;
        }
        public Set<String> variables() {
            Set<String> s = new TreeSet<>(params);
            s.addAll(variableTypes.keySet());
            for (Block b : blocks.values())
                for (Stmt st : b.stmts()) {
                    if (st instanceof Assign a) s.add(a.var());
                    if (st instanceof Call c && c.var() != null) s.add(c.var());
                    if (st instanceof AddressOf a) s.add(a.pointer());
                    if (st instanceof PointerCopy a) s.add(a.pointer());
                    if (st instanceof Load a) s.add(a.target());
                    if (st instanceof HeapAddress a) s.add(a.pointer());
                    if (st instanceof HeapField a) s.add(a.pointer());
                    if (st instanceof HeapIndex a) s.add(a.pointer());
                    if (st instanceof HeapLoad a) s.add(a.target());
                    if (st instanceof Allocate a) s.add(a.pointer());
                }
            return s;
        }
        public List<String> successors(String id) {
            Term t = blocks.get(id).term();
            return switch (t) {
                case Goto g -> List.of(g.target());
                case Branch b -> List.of(b.thenBlock(), b.elseBlock());
                case Return r -> List.of();
            };
        }
    }

    /** Verifiable provenance emitted by the source frontend; absent fields never authorize cross-TU merging. */
    public record BuildMetadata(String language, String standard, String targetAbi,
                                String compileFingerprint, String compiler, String compilerVersion,
                                String sourceSha256) {
        public BuildMetadata {
            language = clean(language); standard = clean(standard); targetAbi = clean(targetAbi);
            compileFingerprint = clean(compileFingerprint); compiler = clean(compiler);
            compilerVersion = clean(compilerVersion); sourceSha256 = clean(sourceSha256);
        }
        public static BuildMetadata unknown() { return new BuildMetadata("", "", "", "", "", "", ""); }
        public boolean hasCompatibleBuildIdentity() {
            return !language.isBlank() && !standard.isBlank() && !targetAbi.isBlank()
                    && !compileFingerprint.isBlank() && !compiler.isBlank()
                    && !compilerVersion.isBlank() && !sourceSha256.isBlank();
        }
        private static String clean(String value) { return value == null ? "" : value.trim(); }
    }

    public record Module(String name, String sourceFile, List<Function> functions, String irPath,
                         String sha256, BuildMetadata buildMetadata) {
        public Module(String name, String sourceFile, List<Function> functions, String irPath, String sha256) {
            this(name, sourceFile, functions, irPath, sha256, BuildMetadata.unknown());
        }
        public Module {
            functions = List.copyOf(functions == null ? List.of() : functions);
            buildMetadata = buildMetadata == null ? BuildMetadata.unknown() : buildMetadata;
        }
    }
}
