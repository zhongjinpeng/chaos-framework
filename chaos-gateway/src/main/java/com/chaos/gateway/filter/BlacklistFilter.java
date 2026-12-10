package com.chaos.gateway.filter;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.core.net.CidrMatcher;
import com.chaos.gateway.config.ChaosGatewayProperties;
import java.util.List;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Gateway IP 黑名单过滤器。
 *
 * @author Michael
 * @since 1.0.0
 */
public class BlacklistFilter implements GlobalFilter, Ordered {

    private final ChaosGatewayProperties properties;

    private final AuditEventPublisher auditEventPublisher;

    private volatile CompiledBlacklist compiledBlacklist;

    /**
     * 创建黑名单过滤器。
     */
    public BlacklistFilter(ChaosGatewayProperties properties) {
        this(properties, new NoopAuditEventPublisher());
    }

    /**
     * 创建黑名单过滤器。
     */
    public BlacklistFilter(ChaosGatewayProperties properties, AuditEventPublisher auditEventPublisher) {
        this.properties = properties;
        this.auditEventPublisher = auditEventPublisher;
    }

    /**
     * 命中精确 IP 或 CIDR 黑名单时直接返回 403。
     *
     * <p>客户端 IP 按 {@code chaos.web.forwarding.trusted-proxies} 解析，未配置可信代理时只认直连地址，
     * 防止攻击者通过伪造 {@code X-Forwarded-For} 绕过黑名单。</p>
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        List<String> rules = properties.getBlacklist();
        if (rules == null || rules.isEmpty()) {
            return chain.filter(exchange);
        }
        String clientIp = ClientIpResolver.resolve(exchange, properties.shared().getTrustedProxies());
        String matchedRule = resolveCompiled(rules).match(clientIp);
        if (!matchedRule.isBlank()) {
            auditEventPublisher.publish(AuditSupport.event(AuditAction.GATEWAY_BLACKLIST_DENIED, AuditOutcome.DENIED)
                    .traceId(GatewayExchangeAttributes.traceId(exchange))
                    .uri(exchange.getRequest().getURI().getPath())
                    .ip(clientIp)
                    .reason("ip blacklist")
                    .attributes(AuditSupport.attributes("rule", matchedRule))
                    .build());
            return GatewayErrorResponseWriter.forbidden(exchange);
        }
        return chain.filter(exchange);
    }

    private CompiledBlacklist resolveCompiled(List<String> currentRules) {
        CompiledBlacklist cached = compiledBlacklist;
        // 配置刷新（Binder 重新绑定）总会设置新的 List 实例，引用相同即可直接命中，不必每个请求逐项 equals。
        if (cached != null && (cached.source() == currentRules || cached.rawRules().equals(currentRules))) {
            return cached;
        }
        List<String> snapshot = List.copyOf(currentRules);
        List<CompiledRule> entries = snapshot.stream()
                .map(rule -> new CompiledRule(rule, CidrMatcher.lenient(List.of(rule))))
                .toList();
        CompiledBlacklist updated = new CompiledBlacklist(currentRules, snapshot, entries);
        compiledBlacklist = updated;
        return updated;
    }

    private record CompiledRule(String rule, CidrMatcher matcher) {
    }

    private record CompiledBlacklist(List<String> source, List<String> rawRules, List<CompiledRule> entries) {

        String match(String clientIp) {
            for (CompiledRule entry : entries) {
                if (entry.matcher().matches(clientIp)) {
                    return entry.rule();
                }
            }
            return "";
        }
    }

    /**
     * 返回过滤器执行顺序。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
