package com.chaos.core.constant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 生产环境识别测试：没有明确标记为非生产的环境按生产对待，改个 profile 名字不能绕过生产安全检查。
 */
class ProductionProfilesTest {

    private static final List<String> PROD = ProductionProfiles.DEFAULTS;

    private static final List<String> NON_PROD = ProductionProfiles.NON_PRODUCTION_DEFAULTS;

    @Test
    void knownProductionProfilesAreProduction() {
        assertTrue(ProductionProfiles.isProduction(new String[] {"prod"}, PROD, NON_PROD, false));
        assertTrue(ProductionProfiles.isProduction(new String[] {"dev", "PRD"}, PROD, NON_PROD, false));
    }

    @Test
    void knownNonProductionProfilesAreNotProduction() {
        assertFalse(ProductionProfiles.isProduction(new String[] {"dev"}, PROD, NON_PROD, true));
        assertFalse(ProductionProfiles.isProduction(new String[] {"test", "mysql"}, PROD, NON_PROD, true));
    }

    /**
     * online、release、live 这类没人登记过的名字按生产对待，而不是因为“不叫 prod”就跳过检查。
     */
    @Test
    void unrecognizedProfilesAreTreatedAsProduction() {
        assertTrue(ProductionProfiles.isProduction(new String[] {"online"}, PROD, NON_PROD, false));
        assertTrue(ProductionProfiles.isProduction(new String[] {"release", "mysql"}, PROD, NON_PROD, false));
    }

    @Test
    void noActiveProfileFollowsTheExplicitEnvironmentSwitch() {
        assertFalse(ProductionProfiles.isProduction(new String[0], PROD, NON_PROD, false));
        assertTrue(ProductionProfiles.isProduction(new String[0], PROD, NON_PROD, true));
    }

    /**
     * 生产 profile 列表配置为空表示显式关闭生产识别（用于框架自身的测试场景）。
     */
    @Test
    void emptyProductionListDisablesDetection() {
        assertFalse(ProductionProfiles.isProduction(new String[] {"prod"}, List.of(), NON_PROD, true));
    }
}
