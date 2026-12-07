package com.chaos.cli;

import java.util.Arrays;
import java.util.Locale;

/**
 * 工程脚手架支持的 11 种标准化企业级项目/服务模板类型。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ProjectTemplateType {
    /** 模块化单体项目模板。 */
    MONOLITH("monolith", "模块化单体工程模板（支持平滑拆分为微服务）"),
    /** 标准多模块微服务工程模板。 */
    MICROSERVICE("microservice", "多模块微服务父子工程模板（api + service）"),
    /** API 网关工程模板。 */
    GATEWAY("gateway", "Spring Cloud Gateway 响应式边缘网关模板"),
    /** 认证授权中心工程模板。 */
    AUTH_SERVER("auth-server", "OAuth2 / OIDC 统一认证授权服务器模板"),
    /** 标准 REST API 业务服务模板。 */
    API_SERVICE("api-service", "Servlet 业务 REST API 微服务模板"),
    /** WebFlux 响应式业务服务模板。 */
    REACTIVE_SERVICE("reactive-service", "基于 Spring WebFlux 的响应式业务微服务模板"),
    /** 分布式定时任务执行器模板。 */
    JOB_WORKER("job-worker", "基于 DistributedJobRunner 的分布式调度服务模板"),
    /** 可靠消息消费端服务模板。 */
    MQ_CONSUMER("mq-consumer", "基于幂等消费与上下文恢复的 MQ 消费者服务模板"),
    /** DDD 战术与六边形标准工程模板。 */
    DDD("ddd", "严格遵循 DddArchitectureAssertions 的 DDD 六边形服务模板"),
    /** 传统分层 CRUD 工程模板。 */
    LAYERED("layered", "经典 Controller/Service/Mapper 分层快速开发模板"),
    /** SaaS 多租户业务工程模板。 */
    MULTI_TENANT("multi-tenant", "开启共享库行级隔离与租户状态强校验的多租户服务模板");

    private final String cliName;

    private final String summary;

    ProjectTemplateType(String cliName, String summary) {
        this.cliName = cliName;
        this.summary = summary;
    }

    /**
     * 返回命令行中使用的模板名称，例如 {@code --template ddd}。
     *
     * @return CLI 模板名称
     */
    public String cliName() {
        return cliName;
    }

    /**
     * 返回模板的中文简介，用于 CLI 帮助信息展示。
     *
     * @return 模板简介
     */
    public String summary() {
        return summary;
    }

    /**
     * 按 CLI 参数解析模板枚举。
     *
     * @param raw CLI 模板名称
     * @return 匹配的模板枚举
     */
    public static ProjectTemplateType fromCli(String raw) {
        if (raw == null || raw.isBlank()) {
            return DDD;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(t -> t.cliName.equals(normalized) || t.name().toLowerCase(Locale.ROOT).equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported template '" + raw
                        + "'. Supported templates: "
                        + String.join(", ", Arrays.stream(values()).map(ProjectTemplateType::cliName).toList())));
    }
}
