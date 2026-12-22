package com.chaos.authorization.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.password.InMemoryLoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import com.sun.net.httpserver.HttpServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;

class ExternalLoginTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private InMemoryDirectoryServer ldap;
    private HttpServer http;

    @AfterEach
    void stop() {
        if (ldap != null) {
            ldap.shutDown(true);
        }
        if (http != null) {
            http.stop(0);
        }
    }

    @Test
    void ldapShouldVerifyPasswordAndReturnStableSubject() throws Exception {
        LdapIdentityProvider provider = ldap("(uid={0})");
        ExternalIdentity identity = provider.authenticate(Map.of("username", "alice", "password", "alice-pw"));
        assertThat(identity.subject()).hasSize(36);
        assertThat(identity.displayName()).isEqualTo("Alice");
        assertThat(identity.email()).isEqualTo("alice@example.com");
        assertThat(identity.mobile()).isEmpty();

        assertThatThrownBy(() -> provider.authenticate(Map.of("username", "alice", "password", "wrong")))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> provider.authenticate(Map.of("username", "nobody", "password", "x")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void ldapShouldRejectBlankPasswordAndFilterInjection() throws Exception {
        LdapIdentityProvider provider = ldap("(uid={0})");
        // 空密码绑定会被 LDAP 服务器当作匿名访问而成功
        assertThatThrownBy(() -> provider.authenticate(Map.of("username", "alice", "password", " ")))
                .isInstanceOf(OAuth2AuthenticationException.class);
        for (String username : List.of("*", "ali*", "alice)(uid=*", "*)(objectClass=*")) {
            assertThatThrownBy(() -> provider.authenticate(Map.of("username", username, "password", "alice-pw")))
                    .as(username).isInstanceOf(BadCredentialsException.class);
        }
    }

    @Test
    void ldapShouldRejectAmbiguousFilterAndReportOutage() throws Exception {
        LdapIdentityProvider ambiguous = ldap("(|(uid={0})(objectClass=person))");
        assertThatThrownBy(() -> ambiguous.authenticate(Map.of("username", "alice", "password", "alice-pw")))
                .isInstanceOf(AuthenticationServiceException.class);
        ldap.shutDown(true);
        assertThatThrownBy(() -> ambiguous.authenticate(Map.of("username", "alice", "password", "alice-pw")))
                .isInstanceOf(AuthenticationServiceException.class);
    }

    @Test
    void weComShouldCacheTokenAndRenewWhenRejected() throws Exception {
        AtomicInteger tokens = new AtomicInteger();
        URI url = http(exchange -> {
            String query = exchange.getRequestURI().getQuery();
            if (exchange.getRequestURI().getPath().equals("/cgi-bin/gettoken")) {
                assertThat(query).isEqualTo("corpid=corp&corpsecret=s");
                return "{\"errcode\":0,\"access_token\":\"T" + tokens.incrementAndGet() + "\",\"expires_in\":7200}";
            }
            if (query.contains("code=expired-token") && query.contains("access_token=T1&")) {
                return "{\"errcode\":42001}";
            }
            if (query.contains("code=bad")) {
                return "{\"errcode\":40029}";
            }
            if (query.contains("code=guest")) {
                return "{\"errcode\":0,\"openid\":\"o1\"}";
            }
            return "{\"errcode\":0,\"userid\":\"zhangsan\"}";
        });
        WeComIdentityProvider provider = new WeComIdentityProvider("wecom", "t1", url, "corp", "s", TIMEOUT, TIMEOUT,
                Clock.systemUTC());
        assertThat(provider.authenticate(Map.of("code", "ok")).subject()).isEqualTo("zhangsan");
        assertThat(provider.authenticate(Map.of("code", "ok")).subject()).isEqualTo("zhangsan");
        assertThat(tokens).hasValue(1);
        assertThat(provider.authenticate(Map.of("code", "expired-token")).subject()).isEqualTo("zhangsan");
        assertThat(tokens).hasValue(2);
        assertThatThrownBy(() -> provider.authenticate(Map.of("code", "bad")))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> provider.authenticate(Map.of("code", "guest")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void dingTalkShouldExchangeCodeForUnionId() throws Exception {
        URI url = http(exchange -> {
            if (exchange.getRequestURI().getPath().equals("/v1.0/oauth2/userAccessToken")) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                assertThat(body).contains("\"grantType\":\"authorization_code\"").contains("\"clientId\":\"app\"");
                return body.contains("\"code\":\"bad\"") ? "400{\"code\":\"invalidParameter\"}"
                        : "{\"accessToken\":\"UT\"}";
            }
            assertThat(exchange.getRequestHeaders().getFirst("x-acs-dingtalk-access-token")).isEqualTo("UT");
            return "{\"unionId\":\"u-1\",\"nick\":\"张三\",\"mobile\":\"13800000000\"}";
        });
        DingTalkIdentityProvider provider = new DingTalkIdentityProvider("ding", "", url, "app", "s", TIMEOUT, TIMEOUT);
        ExternalIdentity identity = provider.authenticate(Map.of("code", "ok"));
        assertThat(identity.subject()).isEqualTo("u-1");
        assertThat(identity.displayName()).isEqualTo("张三");
        assertThat(identity.toString()).doesNotContain("138");
        assertThatThrownBy(() -> provider.authenticate(Map.of("code", "bad")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void providerOutageShouldNotLeakSecretsInMessages() {
        WeComIdentityProvider provider = new WeComIdentityProvider("wecom", "", URI.create("http://127.0.0.1:1"),
                "corp", "top-secret", TIMEOUT, TIMEOUT, Clock.systemUTC());
        assertThatThrownBy(() -> provider.authenticate(Map.of("code", "ok")))
                .isInstanceOf(AuthenticationServiceException.class).hasMessageNotContaining("top-secret")
                .hasNoCause();
    }

    @Test
    void handlerShouldEnforceTenantBindingAndFailureLimit() {
        Fake provider = new Fake();
        ExternalGrantAuthenticationHandler handler = new ExternalGrantAuthenticationHandler(List.of(provider),
                new Users(), null, new InMemoryLoginFailureLimiter(2, Duration.ofMinutes(5), 10));

        assertThat(handler.authenticate(Map.of("provider", "fake", "username", "a", "password", "ok")).tenantId())
                .isEqualTo("t1");
        assertThat(code(handler, Map.of("provider", "fake", "tenant_id", "t2", "username", "a", "password", "ok")))
                .isEqualTo("invalid_grant");
        assertThat(code(handler, Map.of("provider", "none"))).isEqualTo("invalid_request");
        assertThat(code(handler, Map.of("provider", "fake", "username", "unbound", "password", "ok")))
                .isEqualTo("invalid_grant");

        // 身份源故障不计入失败次数
        for (int i = 0; i < 3; i++) {
            assertThat(code(handler, Map.of("provider", "fake", "username", "b", "password", "down")))
                    .isEqualTo("server_error");
        }
        for (int i = 0; i < 2; i++) {
            assertThat(code(handler, Map.of("provider", "fake", "username", "b", "password", "bad")))
                    .isEqualTo("invalid_grant");
        }
        int calls = provider.calls.get();
        assertThat(code(handler, Map.of("provider", "fake", "username", "B", "password", "ok")))
                .isEqualTo("invalid_grant");
        assertThat(provider.calls).as("锁定后不再访问身份源").hasValue(calls);
    }

    private static String code(ExternalGrantAuthenticationHandler handler, Map<String, Object> parameters) {
        return catchThrowableOfType(OAuth2AuthenticationException.class, () -> handler.authenticate(parameters))
                .getError().getErrorCode();
    }

    private LdapIdentityProvider ldap(String filter) throws Exception {
        InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig("dc=example,dc=com");
        config.addAdditionalBindCredentials("cn=svc", "svc-pw");
        config.setAuthenticationRequiredOperationTypes(com.unboundid.ldap.sdk.OperationType.SEARCH);
        ldap = new InMemoryDirectoryServer(config);
        ldap.add("dn: dc=example,dc=com", "objectClass: domain", "dc: example");
        for (String name : List.of("alice", "bob")) {
            ldap.add("dn: uid=" + name + ",dc=example,dc=com", "objectClass: inetOrgPerson", "uid: " + name,
                    "cn: " + Character.toUpperCase(name.charAt(0)) + name.substring(1), "sn: x",
                    "mail: " + name + "@example.com", "userPassword: " + name + "-pw");
        }
        ldap.startListening();
        return new LdapIdentityProvider(new LdapIdentityProvider.Options("corp", "", URI.create("ldap://127.0.0.1:"
                + ldap.getListenPort()), "cn=svc", "svc-pw", "dc=example,dc=com", filter, "entryUUID", "cn", "mobile",
                "mail", TIMEOUT, TIMEOUT));
    }

    private URI http(Responder responder) throws Exception {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", exchange -> {
            String text;
            try {
                text = responder.respond(exchange);
            } catch (AssertionError e) {
                text = "500{\"assertion\":\"failed\"}";
            }
            int status = text.startsWith("{") ? 200 : Integer.parseInt(text.substring(0, 3));
            byte[] body = text.substring(text.indexOf('{')).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.start();
        return URI.create("http://127.0.0.1:" + http.getAddress().getPort());
    }

    @FunctionalInterface
    private interface Responder {
        String respond(com.sun.net.httpserver.HttpExchange exchange) throws java.io.IOException;
    }

    private static final class Fake implements ExternalIdentityProvider {

        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public String tenant() {
            return "t1";
        }

        @Override
        public String loginName(Map<String, Object> parameters) {
            return parameters.get("username").toString();
        }

        @Override
        public ExternalIdentity authenticate(Map<String, Object> parameters) {
            calls.incrementAndGet();
            return switch (parameters.get("password").toString()) {
                case "ok" -> new ExternalIdentity("fake", parameters.get("username").toString(), null, null, null, null);
                case "down" -> throw new AuthenticationServiceException("down");
                default -> throw new BadCredentialsException("bad");
            };
        }
    }

    private static final class Users implements ChaosAuthorizationUserService {

        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            throw new BadCredentialsException("unused");
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            throw new BadCredentialsException("unused");
        }

        @Override
        public LoginUser loadByExternalIdentity(String tenant, ExternalIdentity identity) {
            if (identity.subject().equals("unbound")) {
                throw new BadCredentialsException("not bound");
            }
            return new LoginUser("1", identity.subject(), tenant, Set.of(), Set.of());
        }
    }
}
