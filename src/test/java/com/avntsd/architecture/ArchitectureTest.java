package com.avntsd.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Maven entry point of the architecture rules; {@code scripts/test-architecture.sh} runs the same checks without Maven. */
class ArchitectureTest {
    @Test void productionSourcesRespectTheLayerModel() throws Exception {
        List<String> violations = ArchitectureRules.check(Path.of("src/main/java"));
        assertEquals(List.of(), violations, () -> "architecture violations:\n" + String.join("\n", violations));
    }

    @Test void everyRuleDetectsItsViolation() throws Exception {
        ArchitectureRulesSelfCheck.main(new String[0]);
    }
}
