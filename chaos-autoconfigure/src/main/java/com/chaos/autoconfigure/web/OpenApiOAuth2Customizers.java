package com.chaos.autoconfigure.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.Scopes;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.net.URI;
import java.util.ArrayList;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;

/**
 * Servlet 与 WebFlux 双栈复用的 SpringDoc OpenAPI OAuth2 安全方案装配辅助类。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class OpenApiOAuth2Customizers {

    private OpenApiOAuth2Customizers() {
    }

    /**
     * 将配置的 OAuth2 密码登录方案与全局安全要求写入 {@link OpenAPI} 模型。
     *
     * @param openApi OpenAPI 文档模型
     * @param properties OAuth2 文档配置
     */
    public static void customizeOAuth2(OpenAPI openApi, ChaosOpenApiOAuth2Properties properties) {
        Components components = openApi.getComponents();
        if (components == null) {
            components = new Components();
            openApi.setComponents(components);
        }

        Scopes scopes = new Scopes();
        properties.getScopes().forEach(scopes::addString);
        ArrayList<String> requiredScopes = new ArrayList<>(properties.getScopes().keySet());
        for (var entry : properties.getSchemes().entrySet()) {
            ChaosOpenApiOAuth2Properties.Scheme configuredScheme = entry.getValue();
            SecurityScheme securityScheme = new SecurityScheme()
                    .type(SecurityScheme.Type.OAUTH2)
                    .description(configuredScheme.getDescription())
                    .flows(new OAuthFlows().password(new OAuthFlow()
                            .tokenUrl(resolveTokenUrl(properties.getTokenUrlBase(), configuredScheme.getTokenUrl()))
                            .scopes(scopes)));
            components.addSecuritySchemes(entry.getKey(), securityScheme);
            if (properties.isGlobalSecurityRequirement()) {
                openApi.addSecurityItem(new SecurityRequirement()
                        .addList(entry.getKey(), requiredScopes));
            }
        }
    }

    /**
     * 将公开客户端占位值与默认 scope 预填到 Swagger UI OAuth 配置。
     *
     * @param swaggerUiOAuthProperties Swagger UI OAuth 属性
     * @param properties 框架 OAuth2 文档配置
     */
    public static void applySwaggerUiDefaults(
            SwaggerUiOAuthProperties swaggerUiOAuthProperties,
            ChaosOpenApiOAuth2Properties properties) {
        swaggerUiOAuthProperties.setClientId(properties.getClientId());
        swaggerUiOAuthProperties.setClientSecret(properties.getClientSecret());
        swaggerUiOAuthProperties.setScopes(new ArrayList<>(properties.getScopes().keySet()));
    }

    private static String resolveTokenUrl(String tokenUrlBase, String configuredTokenUrl) {
        URI tokenUri = URI.create(configuredTokenUrl.trim());
        if (tokenUri.isAbsolute() || tokenUrlBase == null || tokenUrlBase.isBlank()) {
            return tokenUri.toString();
        }
        String normalizedBase = tokenUrlBase.trim().replaceFirst("/+$", "") + "/";
        String relativeTokenUrl = configuredTokenUrl.trim().replaceFirst("^/+", "");
        return URI.create(normalizedBase).resolve(relativeTokenUrl).toString();
    }
}
