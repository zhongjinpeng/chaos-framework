package com.chaos.test.web;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.context.TestPropertySource;

/**
 * {@link ChaosWebMvcTest} 组合注解属性透传与安全自动装配排除验证。
 */
class ChaosWebMvcTestTest {

    @ChaosWebMvcTest(controllers = SampleController.class, properties = "demo.flag=true")
    private static class DefaultSlice {
    }

    @ChaosWebMvcTest(value = SampleController.class, addFilters = true)
    private static class FilteredSlice {
    }

    private static class SampleController {
    }

    @Test
    void shouldPropagateWebMvcTestAttributesAndExcludeOAuth2ResourceServerAutoConfigurations() {
        WebMvcTest webMvcTest = AnnotatedElementUtils.findMergedAnnotation(DefaultSlice.class, WebMvcTest.class);
        AutoConfigureMockMvc mockMvc = AnnotatedElementUtils.findMergedAnnotation(
                DefaultSlice.class, AutoConfigureMockMvc.class);
        TestPropertySource propertySource = AnnotatedElementUtils.findMergedAnnotation(
                DefaultSlice.class, TestPropertySource.class);

        assertNotNull(webMvcTest);
        assertArrayEquals(new Class<?>[]{SampleController.class}, webMvcTest.controllers());
        assertArrayEquals(new String[]{"demo.flag=true"}, webMvcTest.properties());
        assertNotNull(mockMvc);
        assertFalse(mockMvc.addFilters());
        assertNotNull(propertySource);
        String joined = String.join(",", propertySource.properties());
        assertTrue(joined.contains("OAuth2ResourceServerAutoConfiguration"));
        assertTrue(joined.contains("OAuth2ResourceServerWebSecurityAutoConfiguration"));
    }

    @Test
    void shouldAllowEnablingSecurityFiltersExplicitly() {
        WebMvcTest webMvcTest = AnnotatedElementUtils.findMergedAnnotation(FilteredSlice.class, WebMvcTest.class);
        AutoConfigureMockMvc mockMvc = AnnotatedElementUtils.findMergedAnnotation(
                FilteredSlice.class, AutoConfigureMockMvc.class);

        assertNotNull(webMvcTest);
        assertArrayEquals(new Class<?>[]{SampleController.class}, webMvcTest.value());
        assertNotNull(mockMvc);
        assertTrue(mockMvc.addFilters());
    }
}
