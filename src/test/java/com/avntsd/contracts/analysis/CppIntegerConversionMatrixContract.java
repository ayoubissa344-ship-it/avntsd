package com.avntsd.contracts.analysis;

import com.avntsd.lang.CppIntegerModel;
import java.math.BigInteger;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;

/** Boundary and pairwise contracts for the supported LP64 standard-integer conversion profile. */
public final class CppIntegerConversionMatrixContract {
    private static int checks;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        var model = CppIntegerModel.lp64();
        List<String> spellings = List.of("bool", "char", "signed char", "unsigned char", "short",
                "unsigned short", "int", "unsigned int", "long", "unsigned long", "long long",
                "unsigned long long", "wchar_t", "char8_t", "char16_t", "char32_t");
        List<CppIntegerModel.IntegerType> types = spellings.stream().map(s -> model.resolve(s).orElseThrow()).toList();

        for (var source : types) {
            for (var destination : types) {
                for (BigInteger value : List.of(source.min(), BigInteger.ZERO.max(source.min()).min(source.max()), source.max())) {
                    var converted = model.convert(source, value, destination);
                    check(destination.contains(converted.value()), "converted value must fit destination " + destination.spelling());
                    if (!destination.spelling().equals("bool")) {
                        BigInteger modulus = destination.modulus();
                        check(value.subtract(converted.value()).mod(modulus).equals(BigInteger.ZERO),
                                "integral conversion must preserve the value modulo 2^N");
                    } else {
                        check(converted.value().equals(value.signum() == 0 ? BigInteger.ZERO : BigInteger.ONE),
                                "bool conversion must normalize zero/nonzero");
                    }
                }
            }
        }

        for (String small : List.of("bool", "char", "signed char", "unsigned char", "short",
                "unsigned short", "char8_t", "char16_t")) {
            check(model.promote(model.resolve(small).orElseThrow()).spelling().equals("int"),
                    small + " must promote to int under this LP64 profile");
        }
        for (String sameRank : List.of("int", "unsigned int", "long", "unsigned long", "long long",
                "unsigned long long")) {
            check(model.promote(model.resolve(sameRank).orElseThrow()).spelling().equals(sameRank),
                    sameRank + " must not undergo integral promotion in this profile");
        }
        check(model.promote(model.resolve("wchar_t").orElseThrow()).spelling().equals("int"),
                "wchar_t must promote to its representable signed-int type in this profile");
        check(model.promote(model.resolve("char32_t").orElseThrow()).spelling().equals("unsigned int"),
                "char32_t must promote to unsigned int in this profile");

        for (var left : types) for (var right : types) {
            var forward = model.usualArithmeticType(left, right);
            var reverse = model.usualArithmeticType(right, left);
            check(forward.equals(reverse), "usual arithmetic conversions must be symmetric for " + left.spelling() + " and " + right.spelling());
        }
        check(model.convertValue(BigInteger.valueOf(-1), model.resolve("unsigned int").orElseThrow())
                .equals(new BigInteger("4294967295")), "negative-to-unsigned conversion must be modulo 2^32");
        check(model.usualArithmeticType(model.resolve("unsigned int").orElseThrow(), model.resolve("long").orElseThrow())
                .spelling().equals("long"), "LP64 long can represent every unsigned int value");
        check(model.usualArithmeticType(model.resolve("unsigned long").orElseThrow(), model.resolve("long long").orElseThrow())
                .spelling().equals("unsigned long long"), "signed long long cannot represent every unsigned long value");
        check(model.usualArithmeticType(model.resolve("char32_t").orElseThrow(), model.resolve("int").orElseThrow())
                .spelling().equals("unsigned int"), "char32_t uses its unsigned-int underlying type in mixed equal-rank arithmetic");
        check(model.usualArithmeticType(model.resolve("char32_t").orElseThrow(), model.resolve("wchar_t").orElseThrow())
                .spelling().equals("unsigned int"), "mixed wchar_t/char32_t arithmetic resolves through underlying integer types");
        check(model.add(model.resolve("unsigned int").orElseThrow(), new BigInteger("4294967295"),
                model.resolve("int").orElseThrow(), BigInteger.ONE).overflow() == CppIntegerModel.Overflow.UNSIGNED_WRAP,
                "mixed unsigned arithmetic must use the common unsigned operation type");
        verifyClangOracle(model, spellings);
        System.out.println("CPP INTEGER CONVERSION MATRIX PASS: " + checks + " assertions across " + types.size() + " types plus Clang differential checks");
    }

    private static void verifyClangOracle(CppIntegerModel.TargetModel model, List<String> spellings) throws Exception {
        String clang = System.getenv().getOrDefault("CLANGXX", "clang++");
        if (new ProcessBuilder("sh", "-c", "command -v \"$1\" >/dev/null 2>&1", "sh", clang).start().waitFor() != 0) {
            System.out.println("SKIP: Clang differential integer-type oracle unavailable");
            return;
        }
        StringBuilder source = new StringBuilder("#include <type_traits>\n#include <utility>\n");
        int pairCount = 0;
        for (String left : spellings) for (String right : spellings) {
            var a = model.resolve(left).orElseThrow();
            var b = model.resolve(right).orElseThrow();
            String expected = model.usualArithmeticType(a, b).spelling();
            source.append("static_assert(std::is_same_v<decltype(std::declval<")
                    .append(left).append(">() + std::declval<").append(right)
                    .append(">()), ").append(expected).append(">);\n");
            pairCount++;
        }
        Path dir = Files.createTempDirectory("avntsd-cpp-type-oracle-");
        try {
            Path file = dir.resolve("usual-arithmetic.cpp");
            Files.writeString(file, source, StandardCharsets.UTF_8);
            List<String> command = new java.util.ArrayList<>(List.of(clang, "-std=c++20", "-fsyntax-only"));
            String extra = System.getenv().getOrDefault("AVNTSD_CLANG_FLAGS", "").trim();
            if (!extra.isEmpty()) command.addAll(List.of(extra.split("\\s+")));
            command.add(file.toString());
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true).start();
            byte[] output = process.getInputStream().readAllBytes();
            if (!process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new AssertionError("Clang usual-arithmetic differential oracle timed out");
            }
            if (process.exitValue() != 0)
                throw new AssertionError("Clang disagrees with the LP64 common-type matrix:\n" + new String(output, StandardCharsets.UTF_8));
            check(true, "Clang differential oracle accepted all " + pairCount + " usual arithmetic type pairs");
        } finally {
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> { try { Files.deleteIfExists(path); } catch (Exception ignored) {} });
            }
        }
    }
}
