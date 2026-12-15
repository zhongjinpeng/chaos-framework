package com.chaos.autoconfigure.support;

import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * {@link ConditionalOnMode} 的判定实现。
 *
 * @author Michael
 * @since 1.0.0
 */
class OnModeCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Map<String, Object> attributes = metadata.getAnnotationAttributes(ConditionalOnMode.class.getName());
        String property = (String) attributes.get("property");
        String expected = (String) attributes.get("value");
        String actual = context.getEnvironment().getProperty(property, "");
        return new ConditionOutcome(normalize(actual).equals(normalize(expected)),
                property + " is '" + actual + "', expected '" + expected + "'");
    }

    private static String normalize(String value) {
        return value.replaceAll("[-_\\s]", "").toLowerCase(Locale.ROOT);
    }
}
