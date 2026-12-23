package com.avntsd.lang;

import java.math.BigInteger;
import java.util.*;

/** Target-profile integer promotions and arithmetic for the documented standard-integer subset. */
public final class CppIntegerModel {
    private CppIntegerModel() {}
    public enum Overflow { NONE, UNSIGNED_WRAP, SIGNED_UNDEFINED_BEHAVIOR, INVALID_OPERAND }
    public enum ConversionKind { EXACT, MODULO, BOOLEAN_NORMALIZATION }
    public record ConversionResult(BigInteger value, BigInteger sourceValue, IntegerType sourceType,
                                   IntegerType destinationType, ConversionKind kind) {}
    public record PromotionResult(IntegerType promotedType, ConversionResult conversion) {}

    public record IntegerType(String spelling, int bits, boolean signed) {
        public IntegerType {
            if (spelling == null || spelling.isBlank()) throw new IllegalArgumentException("type spelling is required");
            if (bits < 1 || bits > 256) throw new IllegalArgumentException("width must be 1..256");
        }
        public BigInteger modulus() { return BigInteger.ONE.shiftLeft(bits); }
        public BigInteger min() { return signed ? BigInteger.ONE.shiftLeft(bits - 1).negate() : BigInteger.ZERO; }
        public BigInteger max() { return signed ? BigInteger.ONE.shiftLeft(bits - 1).subtract(BigInteger.ONE) : modulus().subtract(BigInteger.ONE); }
        public boolean contains(BigInteger value) { return value != null && value.compareTo(min()) >= 0 && value.compareTo(max()) <= 0; }
    }

    public record TargetModel(String name, Map<String, IntegerType> types) {
        public TargetModel { types = Map.copyOf(types); }

        public Optional<IntegerType> resolve(String spelling) {
            String key = normalize(spelling);
            if (key.equals("signed")) key = "int";
            if (key.equals("unsigned")) key = "unsigned int";
            IntegerType direct = types.get(key);
            if (direct != null) return Optional.of(direct);
            String signedness = key.startsWith("unsigned ") ? "unsigned " : "";
            String base = key.replaceFirst("^(?:unsigned|signed)\\s+", "").trim();
            if (base.isEmpty()) base = "int";
            base = base.replaceAll("\\s+int$", "").trim();
            return Optional.ofNullable(types.get(signedness + base));
        }

        /**
         * Convert one value between standard integer types using the C++20 integral
         * conversion rule. Boolean conversion is zero/nonzero normalization; other
         * conversions preserve the value modulo 2^N and reinterpret the destination
         * signed range when required.
         */
        public ConversionResult convert(IntegerType source, BigInteger value, IntegerType destination) {
            Objects.requireNonNull(source); Objects.requireNonNull(value);
            if (!source.contains(value)) throw new IllegalArgumentException("source value " + value + " is outside " + source.spelling());
            BigInteger converted = convertValue(value, destination);
            ConversionKind kind = canonical(destination.spelling()).equals("bool")
                    ? (converted.equals(value) ? ConversionKind.EXACT : ConversionKind.BOOLEAN_NORMALIZATION)
                    : (converted.equals(value) ? ConversionKind.EXACT : ConversionKind.MODULO);
            return new ConversionResult(converted, value, source, destination, kind);
        }

        /** Convert a mathematical integer value when its source type is not needed by the caller. */
        public BigInteger convertValue(BigInteger value, IntegerType destination) {
            Objects.requireNonNull(value); Objects.requireNonNull(destination);
            if (canonical(destination.spelling()).equals("bool")) return value.signum() == 0 ? BigInteger.ZERO : BigInteger.ONE;
            BigInteger reduced = value.mod(destination.modulus());
            return destination.signed() && reduced.compareTo(destination.max()) > 0
                    ? reduced.subtract(destination.modulus()) : reduced;
        }

        /** Apply integral promotions to a value and retain the converted value as evidence. */
        public PromotionResult promoteValue(IntegerType source, BigInteger value) {
            IntegerType promoted = promote(source);
            return new PromotionResult(promoted, convert(source, value, promoted));
        }

        /** Apply the integral promotions to one source integer type. */
        public IntegerType promote(IntegerType source) {
            Objects.requireNonNull(source);
            String spelling = canonical(source.spelling());
            // C++ integral promotions include the distinct character types even
            // when their conversion rank equals that of the underlying integer type.
            if (spelling.equals("wchar_t")) return require("int");
            if (spelling.equals("char32_t")) return require("unsigned int");
            if (rank(source) >= rank(require("int"))) return source;
            IntegerType signedInt = require("int");
            if (signedInt.min().compareTo(source.min()) <= 0 && signedInt.max().compareTo(source.max()) >= 0)
                return signedInt;
            return require("unsigned int");
        }

        /** Select the common type using the usual arithmetic conversions for standard integers. */
        public IntegerType usualArithmeticType(IntegerType left, IntegerType right) {
            IntegerType a = promote(left), b = promote(right);
            if (a.signed() == b.signed()) {
                int rankA = rank(a), rankB = rank(b);
                if (rankA > rankB) return a;
                if (rankB > rankA) return b;
                if (a.equals(b)) return a;
                IntegerType underlyingA = arithmeticUnderlyingType(a);
                IntegerType underlyingB = arithmeticUnderlyingType(b);
                if (underlyingA.equals(underlyingB)) return underlyingA;
                // Equal-rank implementation character types are normalized to their
                // explicitly modeled underlying integer type before tie resolution.
                if (rank(underlyingA) > rank(underlyingB)) return underlyingA;
                if (rank(underlyingB) > rank(underlyingA)) return underlyingB;
                return underlyingA.spelling().compareTo(underlyingB.spelling()) <= 0 ? underlyingA : underlyingB;
            }
            IntegerType unsigned = a.signed() ? b : a;
            IntegerType signed = a.signed() ? a : b;
            if (rank(unsigned) >= rank(signed)) {
                if (rank(unsigned) == rank(signed)) return arithmeticUnderlyingType(unsigned);
                return unsigned;
            }
            if (signed.max().compareTo(unsigned.max()) >= 0) return signed;
            return unsignedCounterpart(signed);
        }

        public ArithmeticResult add(IntegerType leftType, BigInteger left, IntegerType rightType, BigInteger right) {
            return arithmetic(leftType, left, rightType, right, false);
        }
        public ArithmeticResult subtract(IntegerType leftType, BigInteger left, IntegerType rightType, BigInteger right) {
            return arithmetic(leftType, left, rightType, right, true);
        }

        private ArithmeticResult arithmetic(IntegerType leftType, BigInteger left, IntegerType rightType,
                                            BigInteger right, boolean subtract) {
            Objects.requireNonNull(leftType); Objects.requireNonNull(rightType);
            if (!leftType.contains(left) || !rightType.contains(right))
                return new ArithmeticResult(null, Overflow.INVALID_OPERAND, null,
                        usualArithmeticType(leftType, rightType));
            IntegerType operation = usualArithmeticType(leftType, rightType);
            BigInteger convertedLeft = convert(left, operation);
            BigInteger convertedRight = convert(right, operation);
            BigInteger raw = subtract ? convertedLeft.subtract(convertedRight) : convertedLeft.add(convertedRight);
            if (operation.signed()) {
                if (raw.compareTo(operation.min()) < 0 || raw.compareTo(operation.max()) > 0)
                    return new ArithmeticResult(raw, Overflow.SIGNED_UNDEFINED_BEHAVIOR, raw, operation);
                return new ArithmeticResult(raw, Overflow.NONE, raw, operation);
            }
            BigInteger wrapped = raw.mod(operation.modulus());
            return new ArithmeticResult(wrapped, wrapped.equals(raw) ? Overflow.NONE : Overflow.UNSIGNED_WRAP, raw, operation);
        }

        private BigInteger convert(BigInteger value, IntegerType destination) {
            return destination.signed() ? value : value.mod(destination.modulus());
        }
        private IntegerType arithmeticUnderlyingType(IntegerType type) {
            String underlying = switch (canonical(type.spelling())) {
                case "wchar_t" -> "int";
                case "char8_t" -> "unsigned char";
                case "char16_t" -> "unsigned short";
                case "char32_t" -> "unsigned int";
                default -> type.spelling();
            };
            return types.getOrDefault(underlying, type);
        }
        private IntegerType unsignedCounterpart(IntegerType signed) {
            String n = canonical(signed.spelling());
            String candidate = switch (n) {
                case "char", "signed char" -> "unsigned char";
                case "short" -> "unsigned short";
                case "int" -> "unsigned int";
                case "long" -> "unsigned long";
                case "long long" -> "unsigned long long";
                case "wchar_t" -> "unsigned int";
                default -> null;
            };
            if (candidate == null) throw new IllegalArgumentException("no standard unsigned counterpart for " + signed.spelling());
            return require(candidate);
        }
        private IntegerType require(String spelling) {
            IntegerType t = types.get(spelling);
            if (t == null) throw new IllegalStateException("target profile " + name + " lacks required type " + spelling);
            return t;
        }
    }

    public record ArithmeticResult(BigInteger value, Overflow overflow, BigInteger mathematicalValue,
                                   IntegerType operationType) {}

    /** Conventional x86_64 LP64 profile; plain char signedness is an explicit target-profile assumption. */
    public static TargetModel lp64() {
        Map<String, IntegerType> m = new LinkedHashMap<>();
        put(m, "bool", 1, false); put(m, "char", 8, true); put(m, "signed char", 8, true);
        put(m, "unsigned char", 8, false); put(m, "short", 16, true); put(m, "unsigned short", 16, false);
        put(m, "int", 32, true); put(m, "unsigned int", 32, false); put(m, "long", 64, true);
        put(m, "unsigned long", 64, false); put(m, "long long", 64, true); put(m, "unsigned long long", 64, false);
        put(m, "wchar_t", 32, true); put(m, "char8_t", 8, false); put(m, "char16_t", 16, false); put(m, "char32_t", 32, false);
        return new TargetModel("LP64 C++20 (explicit x86_64-style profile)", m);
    }

    private static void put(Map<String, IntegerType> m, String n, int w, boolean s) { m.put(n, new IntegerType(n, w, s)); }
    private static String normalize(String s) {
        return s == null ? "" : s.replaceAll("\\b(const|volatile)\\b", "").replaceAll("\\s+", " ").trim();
    }
    private static String canonical(String spelling) {
        String s = normalize(spelling).replaceFirst("^(?:signed|unsigned)\\s+", "");
        return s.replaceAll("\\s+int$", "").trim();
    }
    private static int rank(IntegerType t) {
        String n = canonical(t.spelling());
        // The distinct character types have the conversion rank of their underlying
        // standard integer type on the explicitly supported x86_64 LP64 profile.
        return switch (n) {
            case "bool" -> 0;
            case "char", "signed char", "unsigned char", "char8_t" -> 1;
            case "short", "unsigned short", "char16_t" -> 2;
            case "int", "unsigned int", "wchar_t", "char32_t" -> 3;
            case "long", "unsigned long" -> 4;
            case "long long", "unsigned long long" -> 5;
            default -> throw new IllegalArgumentException("unsupported integer rank for " + t.spelling());
        };
    }

    /** Compatibility helper: both operands have the same source type under the LP64 profile. */
    public static ArithmeticResult add(IntegerType type, BigInteger left, BigInteger right) {
        return lp64().add(type, left, type, right);
    }
    /** Compatibility helper: both operands have the same source type under the LP64 profile. */
    public static ArithmeticResult subtract(IntegerType type, BigInteger left, BigInteger right) {
        return lp64().subtract(type, left, type, right);
    }

    /** SMT-LIB2 terms for operands already converted to this fixed-width bit-vector type. */
    public static String bvAdd(IntegerType type, String left, String right) {
        return "(bvadd " + left + " " + right + ")";
    }
    public static String bvSub(IntegerType type, String left, String right) {
        return "(bvsub " + left + " " + right + ")";
    }
    public static String signedAddOverflow(IntegerType type, String left, String right) {
        if (!type.signed()) throw new IllegalArgumentException("signed overflow predicate requested for unsigned type");
        int msb = type.bits() - 1;
        String sl = "((_ extract " + msb + " " + msb + ") " + left + ")";
        String sr = "((_ extract " + msb + " " + msb + ") " + right + ")";
        String so = "((_ extract " + msb + " " + msb + ") " + bvAdd(type, left, right) + ")";
        return "(and (= " + sl + " " + sr + ") (distinct " + sl + " " + so + "))";
    }
    public static String unsignedAddOverflow(IntegerType type, String left, String right) {
        if (type.signed()) throw new IllegalArgumentException("unsigned overflow predicate requested for signed type");
        return "(bvult " + bvAdd(type, left, right) + " " + left + ")";
    }
    /** Signed subtraction overflow predicate: operands have different signs and result differs from the left sign. */
    public static String signedSubOverflow(IntegerType type, String left, String right) {
        if (!type.signed()) throw new IllegalArgumentException("signed overflow predicate requested for unsigned type");
        int msb = type.bits() - 1;
        String sl = "((_ extract " + msb + " " + msb + ") " + left + ")";
        String sr = "((_ extract " + msb + " " + msb + ") " + right + ")";
        String so = "((_ extract " + msb + " " + msb + ") " + bvSub(type, left, right) + ")";
        return "(and (distinct " + sl + " " + sr + ") (distinct " + sl + " " + so + "))";
    }
    /** Unsigned subtraction underflow predicate over already converted fixed-width operands. */
    public static String unsignedSubUnderflow(IntegerType type, String left, String right) {
        if (type.signed()) throw new IllegalArgumentException("unsigned underflow predicate requested for signed type");
        return "(bvult " + left + " " + right + ")";
    }
}
