package com.chaos.process;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link ProcessCondition} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ProcessConditionTest {

    private final Map<String, Object> variables = new HashMap<>(Map.of(
            "amount", new BigDecimal("12000.50"),
            "level", "VIP",
            "urgent", true,
            "count", 3,
            "applicant", Map.of("dept", "sales")));

    @Test
    void shouldCompareNumbersStringsAndBooleans() {
        assertTrue(test("amount > 10000"));
        assertTrue(test("amount >= 12000.5 && count == 3.0"));
        assertTrue(test("level == 'VIP' && urgent == true"));
        assertFalse(test("level != 'VIP'"));
        assertTrue(test("level > 'A'"));
        assertTrue(test("applicant.dept == 'sales'"));
        assertTrue(test("count > -1"));
    }

    @Test
    void shouldApplyPrecedenceAndParentheses() {
        assertTrue(test("amount < 100 || level == 'VIP' && urgent"));
        assertFalse(test("(amount < 100 || level == 'VIP') && !urgent"));
        assertTrue(test("!(amount < 100)"));
    }

    @Test
    void missingVariablesShouldBeNull() {
        assertTrue(test("remark == null"));
        assertFalse(test("missing > 1"));
        variables.put("remark", null);
        assertTrue(test("remark == null"));
    }

    @Test
    void shouldRejectInvalidSyntax() {
        assertThrows(IllegalArgumentException.class, () -> ProcessCondition.parse("amount >"));
        assertThrows(IllegalArgumentException.class, () -> ProcessCondition.parse("(amount > 1"));
        assertThrows(IllegalArgumentException.class, () -> ProcessCondition.parse("level == 'VIP"));
        assertThrows(IllegalArgumentException.class, () -> ProcessCondition.parse("amount = 1"));
        assertThrows(IllegalArgumentException.class, () -> ProcessCondition.parse("a.b() > 1"));
    }

    private boolean test(String expression) {
        return ProcessCondition.parse(expression).test(variables);
    }
}
