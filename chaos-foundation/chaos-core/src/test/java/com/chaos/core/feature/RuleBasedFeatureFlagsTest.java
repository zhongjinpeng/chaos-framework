package com.chaos.core.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * {@link RuleBasedFeatureFlags} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RuleBasedFeatureFlagsTest {

    private final Map<String, FeatureRule> rules = new HashMap<>();

    private final FeatureFlags featureFlags = new RuleBasedFeatureFlags(() -> rules);

    @Test
    void unknownOrDisabledFeatureShouldBeOff() {
        rules.put("new-checkout", new FeatureRule());

        assertFalse(featureFlags.enabled("missing", "t1", "u1"));
        assertFalse(featureFlags.enabled("new-checkout", "t1", "u1"));
    }

    @Test
    void tenantAndUserListsShouldBothApply() {
        FeatureRule rule = enabledRule();
        rule.setTenants(Set.of("t1"));
        rule.setUsers(Set.of("u1"));
        rules.put("new-checkout", rule);

        assertTrue(featureFlags.enabled("new-checkout", "t1", "u1"));
        assertFalse(featureFlags.enabled("new-checkout", "t2", "u1"));
        assertFalse(featureFlags.enabled("new-checkout", "t1", "u2"));
    }

    @Test
    void missingTenantOrUserShouldNotMatchListsInsteadOfThrowing() {
        FeatureRule rule = enabledRule();
        rule.setTenants(Set.of("t1"));
        rules.put("tenant-only", rule);
        FeatureRule userRule = enabledRule();
        userRule.setUsers(Set.of("u1"));
        rules.put("user-only", userRule);

        assertFalse(featureFlags.enabled("tenant-only", null, "u1"));
        assertFalse(featureFlags.enabled("user-only", "t1", null));
    }

    @Test
    void percentageShouldBeStableAndRoughlyProportional() {
        FeatureRule rule = enabledRule();
        rule.setPercentage(30);
        rules.put("new-checkout", rule);

        long enabledUsers = IntStream.range(0, 10_000)
                .filter(i -> featureFlags.enabled("new-checkout", "t1", "user-" + i)).count();
        boolean first = featureFlags.enabled("new-checkout", "t1", "user-42");

        assertTrue(enabledUsers > 2_700 && enabledUsers < 3_300, "enabled users: " + enabledUsers);
        assertEquals(first, featureFlags.enabled("new-checkout", "t1", "user-42"));
        assertFalse(featureFlags.enabled("new-checkout", "", ""));
    }

    @Test
    void raisingPercentageShouldKeepAlreadyEnabledUsers() {
        FeatureRule rule = enabledRule();
        rules.put("new-checkout", rule);
        rule.setPercentage(20);
        Set<String> before = enabledUsers();
        rule.setPercentage(60);

        assertTrue(enabledUsers().containsAll(before));
    }

    @Test
    void rulesShouldBeReadOnEveryCall() {
        rules.put("new-checkout", enabledRule());
        assertTrue(featureFlags.enabled("new-checkout", "t1", "u1"));

        rules.get("new-checkout").setEnabled(false);

        assertFalse(featureFlags.enabled("new-checkout", "t1", "u1"));
    }

    private Set<String> enabledUsers() {
        return IntStream.range(0, 1_000).mapToObj(i -> "user-" + i)
                .filter(user -> featureFlags.enabled("new-checkout", "t1", user))
                .collect(Collectors.toSet());
    }

    private static FeatureRule enabledRule() {
        FeatureRule rule = new FeatureRule();
        rule.setEnabled(true);
        return rule;
    }
}
