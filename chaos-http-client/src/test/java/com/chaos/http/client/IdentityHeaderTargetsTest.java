package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 身份请求头透传目标的判定规则。
 */
class IdentityHeaderTargetsTest {

    /**
     * 服务发现形式的地址默认视为内网；公网域名与公网 IP 不是。
     */
    @Test
    void defaultsShouldTreatDiscoveryStyleAddressesAsInternal() {
        IdentityHeaderTargets targets = IdentityHeaderTargets.defaults();

        for (String internal : List.of(
                "http://order-service/api/v1/orders",
                "http://localhost:8081/x",
                "http://iam.chaos.svc.cluster.local:8080/x",
                "http://iam.chaos.svc/x",
                "http://127.0.0.1:9000/x",
                "http://10.1.2.3/x",
                "http://172.20.0.5/x",
                "http://192.168.1.8/x",
                "http://[::1]:8080/x")) {
            assertThat(targets.isInternal(URI.create(internal))).as(internal).isTrue();
        }
        for (String external : List.of(
                "https://api.partner.com/pay",
                "https://iam.corp.example.com/x",
                "http://8.8.8.8/x",
                "http://172.32.0.1/x",
                "http://[2001:db8::1]/x",
                "https://svc.example.com/x",
                "mailto:someone@example.com")) {
            assertThat(targets.isInternal(URI.create(external))).as(external).isFalse();
        }
        assertThat(targets.isInternal(null)).isFalse();
    }

    /**
     * 显式登记的主机与域名后缀视为内网，匹配忽略大小写。
     */
    @Test
    void shouldHonourRegisteredHostsAndSuffixes() {
        IdentityHeaderTargets targets =
                IdentityHeaderTargets.withHosts(List.of(" IAM.corp.example.com ", ".internal.example.com", " "));

        assertThat(targets.isInternal(URI.create("https://iam.corp.example.com/x"))).isTrue();
        assertThat(targets.isInternal(URI.create("https://Order.Internal.Example.com/x"))).isTrue();
        assertThat(targets.isInternal(URI.create("https://other.corp.example.com/x"))).isFalse();
        assertThat(targets.isInternal(URI.create("http://order-service/x"))).isTrue();
        assertThat(IdentityHeaderTargets.withHosts(List.of())).isSameAs(IdentityHeaderTargets.defaults());
    }
}
