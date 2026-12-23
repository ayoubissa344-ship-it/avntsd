package com.avntsd.analysis;

import com.avntsd.ir.Ir;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Conservative identity primitives for cross-translation-unit reasoning.
 * Unknown compilation or ABI metadata never authorizes summary substitution.
 */
public final class CrossTuIdentity {
    private CrossTuIdentity() {}

    public record TranslationUnit(String sourcePath, String sourceSha256, String compileFingerprint,
                                  String languageStandard, String targetAbi, String irSha256) {
        public TranslationUnit(String sourcePath, String sourceSha256, String compileFingerprint,
                               String languageStandard, String targetAbi) {
            this(sourcePath, sourceSha256, compileFingerprint, languageStandard, targetAbi, "");
        }
        public TranslationUnit {
            sourcePath = normalize(sourcePath);
            sourceSha256 = clean(sourceSha256);
            compileFingerprint = clean(compileFingerprint);
            languageStandard = clean(languageStandard);
            targetAbi = clean(targetAbi);
            irSha256 = clean(irSha256);
            if (sourcePath.isBlank()) throw new IllegalArgumentException("translation-unit source path is required");
        }
        public String id() {
            String revision = !sourceSha256.isBlank() ? "source:" + sourceSha256
                    : (!irSha256.isBlank() ? "ir:" + irSha256 : "source-hash:unknown");
            return sourcePath + "#" + revision;
        }
        public boolean hasCompatibleBuildMetadata() {
            return !sourceSha256.isBlank() && !compileFingerprint.isBlank()
                    && !languageStandard.isBlank() && !targetAbi.isBlank();
        }
    }

    public enum Compatibility { COMPATIBLE, INCOMPATIBLE, INDETERMINATE }
    public record CompatibilityResult(Compatibility status, String reason) {}

    public static CompatibilityResult compare(TranslationUnit left, TranslationUnit right) {
        Objects.requireNonNull(left); Objects.requireNonNull(right);
        if (!left.hasCompatibleBuildMetadata() || !right.hasCompatibleBuildMetadata())
            return new CompatibilityResult(Compatibility.INDETERMINATE,
                    "source hash, compile fingerprint, language standard, or target ABI is missing; cross-TU merge denied");
        if (!left.targetAbi().equals(right.targetAbi()))
            return new CompatibilityResult(Compatibility.INCOMPATIBLE, "target ABI mismatch");
        if (!left.languageStandard().equals(right.languageStandard()))
            return new CompatibilityResult(Compatibility.INCOMPATIBLE, "language standard mismatch");
        if (!left.compileFingerprint().equals(right.compileFingerprint()))
            return new CompatibilityResult(Compatibility.INCOMPATIBLE, "normalized compile configuration mismatch");
        return new CompatibilityResult(Compatibility.COMPATIBLE,
                "target ABI, language standard, and normalized compile configuration match");
    }

    public record SymbolIdentity(String symbol, String linkage, String targetAbi, String translationUnitId) {
        public SymbolIdentity {
            symbol = clean(symbol); linkage = clean(linkage); targetAbi = clean(targetAbi);
            translationUnitId = clean(translationUnitId);
        }
        public boolean mergeableAcrossTranslationUnits() {
            return !symbol.isBlank() && !targetAbi.isBlank()
                    && (linkage.equals("external") || linkage.equals("extern"));
        }
        public String key() {
            if (mergeableAcrossTranslationUnits()) return "external:" + targetAbi + ":" + symbol;
            return "tu-local:" + translationUnitId + ":" + linkage + ":" + symbol;
        }
    }

    public enum MemoryScope { EXTERNAL_GLOBAL, INTERNAL_GLOBAL, PARAMETER, ALLOCATION_SITE, LOCAL, UNKNOWN }
    public record MemoryLocation(MemoryScope scope, String symbolOrSite, String translationUnitId,
                                 String targetAbi) {
        public MemoryLocation {
            Objects.requireNonNull(scope);
            symbolOrSite = clean(symbolOrSite); translationUnitId = clean(translationUnitId);
            targetAbi = clean(targetAbi);
        }
        public String key() {
            return switch (scope) {
                case EXTERNAL_GLOBAL -> targetAbi.isBlank() || symbolOrSite.isBlank()
                        ? "unknown:external-global" : "global:" + targetAbi + ":" + symbolOrSite;
                case INTERNAL_GLOBAL, LOCAL, ALLOCATION_SITE -> "tu:" + translationUnitId + ":" + scope + ":" + symbolOrSite;
                case PARAMETER -> "parameter:" + translationUnitId + ":" + symbolOrSite;
                case UNKNOWN -> "unknown:" + translationUnitId + ":" + symbolOrSite;
            };
        }
        public boolean safeForCrossTuMerge() {
            return scope == MemoryScope.EXTERNAL_GLOBAL && !targetAbi.isBlank() && !symbolOrSite.isBlank();
        }
    }

    public static TranslationUnit fromModule(Ir.Module module) {
        Objects.requireNonNull(module);
        Ir.BuildMetadata build = module.buildMetadata();
        return new TranslationUnit(module.sourceFile(), build.sourceSha256(), build.compileFingerprint(),
                build.standard(), build.targetAbi(), module.sha256());
    }

    private static String normalize(String value) {
        String s = clean(value).replace('\\', '/');
        if (s.isBlank()) return "";
        try { return Path.of(s).normalize().toString().replace('\\', '/'); }
        catch (RuntimeException ignored) { return s; }
    }
    private static String clean(String value) { return value == null ? "" : value.trim(); }
}
