package com.ezylang.evalex;

import java.math.BigDecimal;
import org.junit.Test;
import static org.junit.Assert.*;

public class VSportExpressionCompatibilityTest {
    private BigDecimal evaluate(String expression, Object value) throws Exception {
        return new Expression(expression).with("a", value).evaluate().getNumberValue();
    }
    private void expect(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }
    @Test public void roundAndConversion() throws Exception {
        expect("12.3", evaluate("round(a,1)", 12.34));
        expect("12.4", evaluate("round(a,1)", 12.36));
        expect("68", evaluate("a*9/5+32", 20));
        expect("0.737562", evaluate("a*0.737562", 1));
    }
    @Test public void horsepowerAndTorque() throws Exception {
        expect("300", evaluate("a*5252/5252", 300));
        expect("350.4894624", evaluate("(a-10)/100*528*0.737562", 100));
    }
    @Test public void repeatedVariableUpdatesUseFreshValues() throws Exception {
        Expression expression = new Expression("round(a,1)");
        expect("12.3", expression.with("a", 12.34).evaluate().getNumberValue());
        expect("0", expression.with("a", 0).evaluate().getNumberValue());
        expect("-1.2", expression.with("a", -1.24).evaluate().getNumberValue());
    }
    @Test public void invalidExpressionsCannotSilentlyBecomeValidValues() throws Exception {
        assertThrows(Exception.class, () -> evaluate("1/0", 0));
        assertThrows(Exception.class, () -> evaluate("a+(", 0));
    }
}
