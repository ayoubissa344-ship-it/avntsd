package com.avntsd.integration.cli;

import static org.junit.jupiter.api.Assertions.*;

import com.avntsd.cli.Main;
import com.avntsd.json.Json;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CliTest {
    record R(int code, String out, String err) {}

    static R run(String... args) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        int c = Main.run(args, new PrintStream(o, true, StandardCharsets.UTF_8), new PrintStream(e, true, StandardCharsets.UTF_8));
        return new R(c, o.toString(StandardCharsets.UTF_8), e.toString(StandardCharsets.UTF_8));
    }

    static Path tmp(String name, String content) throws IOException {
        Path d = Files.createTempDirectory("avntsd");
        Path p = d.resolve(name);
        Files.writeString(p, content);
        return p;
    }

    @Test void versionAndHelp() {
        assertEquals(0, run("version").code());
        assertTrue(run("version").out().contains("3.2.3"));
        assertEquals(0, run("help").code());
        assertEquals(2, run().code());
        assertEquals(2, run("frobnicate").code());
        assertEquals(2, run("analyze").code());
        assertEquals(2, run("analyze", "examples/demo", "--bogus").code());
        assertEquals(2, run("analyze", "examples/demo", "--format", "xml").code());
        assertEquals(2, run("analyze", "/no/such/dir").code());
    }


    @Test @SuppressWarnings("unchecked") void sarifScanOutputIsMachineReadable() {
        R r = run("scan", "examples/demo", "--format", "sarif");
        assertEquals(1, r.code());
        Map<String, Object> root = (Map<String, Object>) Json.parse(r.out());
        assertEquals("2.1.0", root.get("version"));
        Map<String, Object> run = (Map<String, Object>) ((List<?>) root.get("runs")).get(0);
        Map<String, Object> tool = (Map<String, Object>) run.get("tool");
        Map<String, Object> driver = (Map<String, Object>) tool.get("driver");
        assertEquals("avntSD", driver.get("name"));
        assertEquals(5, ((List<?>) run.get("results")).size());
        List<Map<String, Object>> rules = (List<Map<String, Object>>) driver.get("rules");
        Map<String, Object> buggy = rules.stream().filter(x -> "BuggyAbsNonNegative".equals(x.get("id"))).findFirst().orElseThrow();
        Map<String, Object> properties = (Map<String, Object>) buggy.get("properties");
        assertEquals("HIGH", properties.get("avntsdSeverity"));
        assertEquals("CWE-682", properties.get("cwe"));
    }

    @Test @SuppressWarnings("unchecked") void doctorReportsLocalToolchain() {
        R r = run("doctor", "--format", "json");
        assertEquals(0, r.code());
        Map<String, Object> report = (Map<String, Object>) Json.parse(r.out());
        assertEquals("avntsd-doctor/1", report.get("schema"));
        assertTrue(((Map<String, Object>) report.get("checks")).containsKey("clang"));
    }

    @Test @SuppressWarnings("unchecked") void scanAndAnalyzeAliasPreserveEquivalentFindings() {
        R scan = run("scan", "examples/demo", "--format", "json");
        R analyze = run("analyze", "examples/demo", "--format", "json");
        assertEquals(1, scan.code());
        assertEquals(1, analyze.code());
        Map<String, Object> scanReport = (Map<String, Object>) Json.parse(scan.out());
        Map<String, Object> analyzeReport = (Map<String, Object>) Json.parse(analyze.out());
        assertEquals(scanReport.get("summary"), analyzeReport.get("summary"));
        List<Map<String, Object>> scanFindings = (List<Map<String, Object>>) scanReport.get("findings");
        List<Map<String, Object>> analyzeFindings = (List<Map<String, Object>>) analyzeReport.get("findings");
        assertEquals(scanFindings.size(), analyzeFindings.size());
        for (int i = 0; i < scanFindings.size(); i++) {
            Map<String, Object> scanFinding = new LinkedHashMap<>(scanFindings.get(i));
            Map<String, Object> analyzeFinding = new LinkedHashMap<>(analyzeFindings.get(i));
            scanFinding.remove("reproducibility");
            analyzeFinding.remove("reproducibility");
            assertEquals(scanFinding, analyzeFinding);
        }
    }

    @Test void analyzeDemoExitsOneBecauseOfViolations() {
        R r = run("analyze", "examples/demo");
        assertEquals(1, r.code());
        assertTrue(r.out().contains("[VIOLATION] BuggyAbsNonNegative"));
        assertTrue(r.out().contains("Summary: 3 VIOLATION, 1 POTENTIAL, 4 VERIFIED, 1 INCONCLUSIVE"));
    }

    @Test @SuppressWarnings("unchecked") void jsonReportIsValidAndComplete() {
        R r = run("analyze", "examples/demo", "--format", "json");
        assertEquals(1, r.code());
        Map<String, Object> m = (Map<String, Object>) Json.parse(r.out());
        assertEquals("avntsd-report/1", m.get("schema"));
        assertEquals(9, ((List<?>) m.get("findings")).size());
        assertEquals(3L, ((Map<String, Object>) m.get("summary")).get("VIOLATION"));
    }

    @Test void cleanProjectExitsZeroAndStrictFlagsPotential() throws IOException {
        Path ok = tmp("ok.rule", "RULE A\nFUNCTION: abs_valid\nREQUIRE: result >= 0\nVIOLATION: V\n");
        assertEquals(0, run("analyze", "examples/demo", "--rules", ok.toString()).code());
        Path pot = tmp("pot.rule", "RULE A\nFUNCTION: square\nREQUIRE: result >= 0\nVIOLATION: V\n");
        assertEquals(0, run("analyze", "examples/demo", "--rules", pot.toString()).code());
        assertEquals(1, run("analyze", "examples/demo", "--rules", pot.toString(), "--strict").code());
    }

    @Test @SuppressWarnings("unchecked") void pipelineExecutesExistingAnalyzerAndLinksFindings() {
        R r = run("pipeline", "examples/demo", "--repository-root", ".", "--execute", "--rules", "examples/demo/rules", "--format", "json");
        assertEquals(0, r.code(), r.err());
        Map<String,Object> report = (Map<String,Object>) Json.parse(r.out());
        assertEquals("EXECUTE", report.get("mode"));
        Map<String,Object> execution = (Map<String,Object>) report.get("engineExecution");
        assertTrue(Set.of("ANALYZED", "PARTIAL_WITH_WARNINGS").contains(execution.get("state")));
        assertEquals("CROSS_TU_MEMORY_EFFECTS_INTEGRATED_WITH_FAIL_CLOSED_GATES",
                execution.get("crossTuTransfer"));
        assertEquals("PARTIAL_INTEGRATION", ((Map<String,Object>) report.get("scheduler")).get("dispatchState"));
        assertEquals(9, ((List<?>) report.get("findings")).size());
        Map<String,Object> coverage = (Map<String,Object>) report.get("coverage");
        assertEquals(1L, coverage.get("irModulesAnalyzed"));
        assertEquals(9L, coverage.get("findingsProduced"));
        Map<String,Object> graph = (Map<String,Object>) report.get("evidenceGraph");
        assertTrue(((List<Map<String,Object>>) graph.get("nodes")).stream().anyMatch(n -> "finding".equals(n.get("type"))));
        assertTrue(((List<Map<String,Object>>) graph.get("edges")).stream().anyMatch(e -> "DERIVED_FROM".equals(e.get("relation"))));
    }

    @Test void validateRule() throws IOException {
        assertEquals(0, run("validate-rule", "examples/demo/rules/demo.rule").code());
        Path bad = tmp("bad.rule", "RULE A\nFUNCTION: f\nREQUIRE: x + 1\nVIOLATION: V\n");
        R r = run("validate-rule", bad.toString());
        assertEquals(3, r.code());
        assertTrue(r.out().contains("error[R005]"));
        assertEquals(2, run("validate-rule", "/no/such.rule").code());
        Path badSeverity = tmp("severity.rule", "RULE BadSeverity\nFUNCTION: f\nREQUIRE: x >= 0\nVIOLATION: V\nSEVERITY: EXTREME\n");
        R severityResult = run("validate-rule", badSeverity.toString());
        assertEquals(3, severityResult.code());
        assertTrue(severityResult.out().contains("R011"));
    }

    @Test void invalidRulesStopAnalysis() throws IOException {
        Path bad = tmp("bad.rule", "RULE A\nFUNCTION: f\nVIOLATION: V\n");
        R r = run("analyze", "examples/demo", "--rules", bad.toString());
        assertEquals(3, r.code());
        assertTrue(r.err().contains("R003"));
        assertFalse(r.out().contains("VERIFIED"));
    }

    @Test void inspectListsFunctionsAndBlocks() {
        R r = run("inspect", "examples/demo");
        assertEquals(0, r.code());
        assertTrue(r.out().contains("function count_up(n)"));
        assertTrue(r.out().contains("b1: 0 stmt(s)"));
    }

    @Test @SuppressWarnings("unchecked") void analysisInspectionCommandsExposeStableJsonSchemas() {
        R inspect = run("inspect", "examples/semantic", "--format", "json");
        assertEquals(0, inspect.code(), inspect.err());
        Map<String,Object> inspectRoot = (Map<String,Object>) Json.parse(inspect.out());
        assertEquals("avntsd-ir-inspect/1", inspectRoot.get("schema"));
        List<Map<String,Object>> modules = (List<Map<String,Object>>) inspectRoot.get("modules");
        assertFalse(modules.isEmpty());
        assertTrue(modules.stream()
                .flatMap(module -> ((List<Map<String,Object>>) module.get("functions")).stream())
                .anyMatch(f -> f.get("name").equals("pointer_store")));

        R dataflow = run("dataflow", "examples/semantic", "--format", "json");
        assertEquals(0, dataflow.code(), dataflow.err());
        Map<String,Object> dataflowRoot = (Map<String,Object>) Json.parse(dataflow.out());
        assertEquals("avntsd-dataflow/1", dataflowRoot.get("schema"));
        assertFalse(((List<?>) dataflowRoot.get("modules")).isEmpty());

        R interprocedural = run("interprocedural", "examples/semantic", "--format", "json");
        assertEquals(0, interprocedural.code(), interprocedural.err());
        Map<String,Object> interproceduralRoot = (Map<String,Object>) Json.parse(interprocedural.out());
        assertEquals("avntsd-interprocedural/6", interproceduralRoot.get("schema"));
        assertTrue(interproceduralRoot.containsKey("projectCallGraph"));
        assertFalse(((List<?>) interproceduralRoot.get("modules")).isEmpty());
    }

    @Test void projectWithoutIrIsAUsageErrorNotAnEmptySuccess() throws IOException {
        Path d = Files.createTempDirectory("empty");
        assertEquals(2, run("analyze", d.toString()).code());
    }
}
