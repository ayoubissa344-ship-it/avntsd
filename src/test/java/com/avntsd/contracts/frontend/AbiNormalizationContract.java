package com.avntsd.contracts.frontend;

import com.avntsd.diag.Diagnostic;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/**
 * Contract of the ABI gate for targets whose plain char and wchar_t are unsigned (aarch64 Linux and
 * Android). A scripted fake compiler stands in for Clang, so no Clang installation is required.
 */
public final class AbiNormalizationContract {
    private AbiNormalizationContract() {}

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    /** Fake compiler: unsigned char and wchar_t unless -fsigned-char is passed; pointer size is configurable. */
    private static Path fakeClang(Path directory, int pointerBytes) throws Exception {
        Path script = directory.resolve("fake-clang-" + pointerBytes);
        Files.writeString(script, """
            #!/bin/sh
            DM=0; SIGNED=0; UNSIGNED=0
            for a in "$@"; do
              case "$a" in
                -dumpmachine) echo aarch64-unknown-linux-android24; exit 0 ;;
                --version) echo "clang version 21.0.0"; exit 0 ;;
                -dM) DM=1 ;;
                -fsigned-char) SIGNED=1 ;;
                -funsigned-char) UNSIGNED=1 ;;
              esac
            done
            if [ "$DM" = 1 ]; then
              echo "#define __SIZEOF_POINTER__ %d"
              echo "#define __SIZEOF_LONG__ 8"
              echo "#define __SIZEOF_INT__ 4"
              echo "#define __SIZEOF_SHORT__ 2"
              echo "#define __SIZEOF_LONG_LONG__ 8"
              echo "#define __SIZEOF_WCHAR_T__ 4"
              if [ "$SIGNED" = 1 ] && [ "$UNSIGNED" = 0 ]; then
                echo "#define __WCHAR_TYPE__ int"
              else
                echo "#define __CHAR_UNSIGNED__ 1"
                echo "#define __WCHAR_UNSIGNED__ 1"
                echo "#define __WCHAR_TYPE__ unsigned int"
              fi
              exit 0
            fi
            echo '{"kind":"TranslationUnitDecl","inner":[]}'
            """.formatted(pointerBytes));
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        return script;
    }

    private static boolean has(FrontendResult result, String code, Diagnostic.Severity severity) {
        return result.diagnostics().stream().anyMatch(d -> d.code().equals(code) && d.severity() == severity);
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("avntsd-abi");
        Files.writeString(directory.resolve("a.cpp"), "int f(int x) { return x; }\n");

        FrontendResult normalized = FrontendRegistry.source().generate(
                FrontendRequest.of(directory, fakeClang(directory, 8).toString(), List.of()));
        require(!has(normalized, "C008", Diagnostic.Severity.ERROR),
                "a signedness-only mismatch must not be rejected: " + normalized.diagnostics());
        require(has(normalized, "C016", Diagnostic.Severity.WARNING),
                "the normalization must be reported: " + normalized.diagnostics());

        FrontendResult explicit = FrontendRegistry.source().generate(
                FrontendRequest.of(directory, fakeClang(directory, 8).toString(), List.of("-funsigned-char")));
        require(has(explicit, "C008", Diagnostic.Severity.ERROR) && !has(explicit, "C016", Diagnostic.Severity.WARNING),
                "an explicit unsigned-char build must never be overridden: " + explicit.diagnostics());

        FrontendResult narrow = FrontendRegistry.source().generate(
                FrontendRequest.of(directory, fakeClang(directory, 4).toString(), List.of()));
        require(has(narrow, "C008", Diagnostic.Severity.ERROR) && !has(narrow, "C016", Diagnostic.Severity.WARNING),
                "a non-LP64 target must still be rejected: " + narrow.diagnostics());
        System.out.println("ABI NORMALIZATION PASS: signedness-only mismatches are normalized and reported; real ABI mismatches stay rejected");
    }
}
