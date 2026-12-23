package com.avntsd.rules;

import com.avntsd.expr.Expr;
import java.util.List;

/** A validated property rule with optional security triage metadata. */
public record Rule(String id, String function, String at, Expr when, Expr require,
                   String violation, List<String> evidence, String severity, String cwe,
                   String description, String recommendation, String file, int line) {

    /** Backwards-compatible constructor for programmatically authored rules. */
    public Rule(String id, String function, String at, Expr when, Expr require,
                String violation, List<String> evidence, String file, int line) {
        this(id, function, at, when, require, violation, evidence, "MEDIUM", null,
                null, null, file, line);
    }
}
