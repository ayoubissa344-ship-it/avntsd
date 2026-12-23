package com.avntsd.semantic;

import com.avntsd.lang.CppIntegerModel;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.math.BigInteger;
import java.util.*;

/**
 * QF_BV encoder for the Clang-derived integral subset represented in avntSD IR.
 * The encoder implements LP64 integer promotions and usual arithmetic conversions,
 * explicit assignment/return casts, and signed-overflow definedness predicates.
 * It intentionally rejects expressions whose types are not represented by the IR.
 */
public final class TypedSmtLib {
    private TypedSmtLib() {}

    public record Encoded(String term, boolean booleanTerm, CppIntegerModel.IntegerType type) {}

    public static final class Context {
        private final Map<String, Ir.ValueType> types;
        private final Ir.ValueType returnType;
        private final CppIntegerModel.TargetModel target = CppIntegerModel.lp64();
        private final Map<String, Integer> symbols = new TreeMap<>();
        private final LinkedHashSet<String> overflowChecks = new LinkedHashSet<>();

        public Context(Map<String, Ir.ValueType> types, Ir.ValueType returnType) {
            this.types = Map.copyOf(types == null ? Map.of() : types);
            this.returnType = returnType == null ? Ir.ValueType.unknown("") : returnType;
        }

        public Encoded encode(Expr expression) {
            return switch (expression) {
                case Expr.Num n -> literal(n.v());
                case Expr.Var v -> variable(v.name());
                case Expr.Cast c -> cast(encode(c.value()), c.targetType());
                case Expr.Un u -> unary(u);
                case Expr.Bin b -> binary(b);
            };
        }

        public List<String> overflowChecks() { return List.copyOf(overflowChecks); }
        public int overflowCount() { return overflowChecks.size(); }
        public Map<String, Integer> symbols() { return Collections.unmodifiableMap(new TreeMap<>(symbols)); }
        public String booleanExpression(Expr expression) { return asBool(encode(expression)); }

        public String script(List<String> assertions, boolean requireDefined, long timeoutMs, boolean model) {
            return script(assertions, requireDefined, timeoutMs, model, overflowChecks.size());
        }

        public String script(List<String> assertions, boolean requireDefined, long timeoutMs, boolean model, int overflowLimit) {
            if (timeoutMs < 1) throw new IllegalArgumentException("timeout must be positive");
            StringBuilder out = new StringBuilder("(set-logic QF_BV)\n(set-option :timeout ").append(timeoutMs).append(")\n");
            if (model) out.append("(set-option :produce-models true)\n");
            for (Map.Entry<String, Integer> symbol : symbols.entrySet())
                out.append("(declare-const ").append(symbol(symbol.getKey())).append(" (_ BitVec ").append(symbol.getValue()).append("))\n");
            List<String> all = new ArrayList<>(assertions);
            if (requireDefined) for (String overflow : overflowChecks.stream().limit(Math.max(0, overflowLimit)).toList()) all.add("(not " + overflow + ")");
            if (all.isEmpty()) out.append("(assert true)\n");
            else out.append("(assert ").append(and(all)).append(")\n");
            out.append("(check-sat)\n");
            if (model) out.append("(get-model)\n");
            return out.toString();
        }

        public String overflowScript(List<String> assertions, long timeoutMs) {
            return overflowScript(assertions, timeoutMs, overflowChecks.size());
        }

        public String overflowScript(List<String> assertions, long timeoutMs, int overflowLimit) {
            if (overflowLimit <= 0) return null;
            List<String> all = new ArrayList<>(assertions);
            all.add(or(overflowChecks.stream().limit(overflowLimit).toList()));
            return scriptWithoutDefinedness(all, timeoutMs, true);
        }

        private String scriptWithoutDefinedness(List<String> assertions, long timeoutMs, boolean model) {
            StringBuilder out = new StringBuilder("(set-logic QF_BV)\n(set-option :timeout ").append(timeoutMs).append(")\n");
            if (model) out.append("(set-option :produce-models true)\n");
            for (Map.Entry<String, Integer> symbol : symbols.entrySet())
                out.append("(declare-const ").append(symbol(symbol.getKey())).append(" (_ BitVec ").append(symbol.getValue()).append("))\n");
            out.append("(assert ").append(assertions.isEmpty() ? "true" : and(assertions)).append(")\n(check-sat)\n");
            if (model) out.append("(get-model)\n");
            return out.toString();
        }

        private Encoded literal(long value) {
            CppIntegerModel.IntegerType type = target.resolve("int").orElseThrow();
            BigInteger n = BigInteger.valueOf(value);
            if (!type.contains(n)) throw new IllegalArgumentException("integer literal is outside the supported unsuffixed int range: " + value);
            return new Encoded(bv(n, type.bits()), false, type);
        }

        private Encoded variable(String name) {
            Ir.ValueType valueType = name.equals("result") ? returnType : types.get(name);
            if (valueType == null || !valueType.isInteger())
                throw new IllegalArgumentException("missing integral type metadata for symbolic variable '" + name + "'");
            CppIntegerModel.IntegerType type = resolve(valueType.spelling());
            Integer prior = symbols.putIfAbsent(name, type.bits());
            if (prior != null && prior != type.bits()) throw new IllegalArgumentException("inconsistent bit-width for variable '" + name + "'");
            return new Encoded(symbol(name), false, type);
        }

        private Encoded unary(Expr.Un unary) {
            Encoded operand = encode(unary.e());
            if (unary.op().equals("!")) return new Encoded("(not " + asBool(operand) + ")", true, null);
            CppIntegerModel.IntegerType type = target.promote(integerType(operand));
            String value = convert(operand, type);
            String result = "(bvneg " + value + ")";
            if (type.signed()) {
                String min = bv(type.min(), type.bits());
                overflowChecks.add("(= " + value + " " + min + ")");
            }
            return new Encoded(result, false, type);
        }

        private Encoded binary(Expr.Bin binary) {
            Encoded left = encode(binary.l()), right = encode(binary.r());
            String op = binary.op();
            if (op.equals("&&") || op.equals("||")) {
                String bop = op.equals("&&") ? "and" : "or";
                return new Encoded("(" + bop + " " + asBool(left) + " " + asBool(right) + ")", true, null);
            }
            CppIntegerModel.IntegerType common = target.usualArithmeticType(integerType(left), integerType(right));
            String a = convert(left, common), b = convert(right, common);
            return switch (op) {
                case "+" -> arithmetic("bvadd", common, a, b, false);
                case "-" -> arithmetic("bvsub", common, a, b, true);
                case "*" -> multiply(common, a, b);
                case "==" -> new Encoded("(= " + a + " " + b + ")", true, null);
                case "!=" -> new Encoded("(distinct " + a + " " + b + ")", true, null);
                case "<" -> new Encoded("(" + (common.signed() ? "bvslt" : "bvult") + " " + a + " " + b + ")", true, null);
                case "<=" -> new Encoded("(" + (common.signed() ? "bvsle" : "bvule") + " " + a + " " + b + ")", true, null);
                case ">" -> new Encoded("(" + (common.signed() ? "bvsgt" : "bvugt") + " " + a + " " + b + ")", true, null);
                case ">=" -> new Encoded("(" + (common.signed() ? "bvsge" : "bvuge") + " " + a + " " + b + ")", true, null);
                default -> throw new IllegalArgumentException("unsupported typed operator: " + op);
            };
        }

        private Encoded arithmetic(String opcode, CppIntegerModel.IntegerType type, String left, String right, boolean subtract) {
            String result = "(" + opcode + " " + left + " " + right + ")";
            if (type.signed()) {
                String overflow = subtract
                        ? CppIntegerModel.signedSubOverflow(type, left, right)
                        : CppIntegerModel.signedAddOverflow(type, left, right);
                overflowChecks.add(overflow);
            }
            return new Encoded(result, false, type);
        }

        private Encoded multiply(CppIntegerModel.IntegerType type, String left, String right) {
            String result = "(bvmul " + left + " " + right + ")";
            if (type.signed()) {
                int width = type.bits();
                String wideLeft = "((_ sign_extend " + width + ") " + left + ")";
                String wideRight = "((_ sign_extend " + width + ") " + right + ")";
                String full = "(bvmul " + wideLeft + " " + wideRight + ")";
                String narrowedThenExtended = "((_ sign_extend " + width + ") " + result + ")";
                overflowChecks.add("(distinct " + full + " " + narrowedThenExtended + ")");
            }
            return new Encoded(result, false, type);
        }

        private Encoded cast(Encoded source, String targetSpelling) {
            String normalized = targetSpelling.replaceAll("\\b(const|volatile)\\b", "").trim();
            if (normalized.equals("bool")) {
                CppIntegerModel.IntegerType destination = resolve("bool");
                String value = "(ite " + asBool(source) + " " + bv(BigInteger.ONE, destination.bits()) + " " + bv(BigInteger.ZERO, destination.bits()) + ")";
                return new Encoded(value, false, destination);
            }
            CppIntegerModel.IntegerType destination = resolve(normalized);
            return new Encoded(convert(source, destination), false, destination);
        }

        private CppIntegerModel.IntegerType integerType(Encoded encoded) {
            if (encoded.booleanTerm()) return resolve("int");
            if (encoded.type() == null) throw new IllegalArgumentException("typed integer expression lost its source type");
            return encoded.type();
        }

        private CppIntegerModel.IntegerType resolve(String spelling) {
            return target.resolve(spelling).orElseThrow(() -> new IllegalArgumentException("unsupported C++ integer type in LP64 profile: " + spelling));
        }

        private String convert(Encoded source, CppIntegerModel.IntegerType destination) {
            if (source.booleanTerm()) return "(ite " + source.term() + " " + bv(BigInteger.ONE, destination.bits()) + " " + bv(BigInteger.ZERO, destination.bits()) + ")";
            CppIntegerModel.IntegerType sourceType = integerType(source);
            int sourceBits = sourceType.bits();
            if (sourceBits == destination.bits()) return source.term();
            if (sourceBits > destination.bits())
                return "((_ extract " + (destination.bits() - 1) + " 0) " + source.term() + ")";
            String extension = sourceType.signed() ? "sign_extend" : "zero_extend";
            return "((_ " + extension + " " + (destination.bits() - sourceBits) + ") " + source.term() + ")";
        }

        private String asBool(Encoded value) {
            if (value.booleanTerm()) return value.term();
            CppIntegerModel.IntegerType type = integerType(value);
            return "(distinct " + value.term() + " " + bv(BigInteger.ZERO, type.bits()) + ")";
        }

        private static String bv(BigInteger value, int bits) {
            BigInteger modulo = BigInteger.ONE.shiftLeft(bits);
            BigInteger normalized = value.mod(modulo);
            return "(_ bv" + normalized + " " + bits + ")";
        }

        private static String symbol(String name) {
            if (name == null || name.isBlank() || name.contains("|") || name.contains("\\"))
                throw new IllegalArgumentException("invalid typed symbolic identifier: " + name);
            return "|" + name + "|";
        }

        private static String and(List<String> terms) {
            if (terms.isEmpty()) return "true";
            if (terms.size() == 1) return terms.getFirst();
            return "(and " + String.join(" ", terms) + ")";
        }
        private static String or(List<String> terms) {
            if (terms.isEmpty()) return "false";
            if (terms.size() == 1) return terms.getFirst();
            return "(or " + String.join(" ", terms) + ")";
        }
    }
}
