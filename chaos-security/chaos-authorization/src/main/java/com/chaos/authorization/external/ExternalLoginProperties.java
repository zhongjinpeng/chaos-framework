package com.chaos.authorization.external;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 外部身份源配置。客户端需要在 {@code grant-types} 中声明 {@code external}。
 *
 * <pre>
 * chaos:
 *   authorization:
 *     external:
 *       providers:
 *         corp-ad:
 *           type: ldap
 *           ldap:
 *             url: ldaps://ad.example.com
 *             base-dn: dc=example,dc=com
 *             user-filter: (sAMAccountName={0})
 *             subject-attribute: objectGUID
 * </pre>
 *
 * @author Michael
 * @since 4.4.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.authorization.external")
public class ExternalLoginProperties {

    /**
     * 身份源，key 为名称，对应请求参数 {@code provider}；账号绑定会引用它，投入使用后不要修改。
     */
    @NotNull
    private Map<String, @Valid Provider> providers = new LinkedHashMap<>();

    public Map<String, @Valid Provider> getProviders() {
        return providers;
    }

    public void setProviders(Map<String, Provider> providers) {
        this.providers = providers == null ? new LinkedHashMap<>() : providers;
    }

    /**
     * 身份源类型。
     */
    public enum Type {
        /** LDAP 或 Active Directory。 */
        LDAP,
        /** 企业微信。 */
        WECOM,
        /** 钉钉。 */
        DINGTALK,
        /** 微信开放平台网站应用。 */
        WECHAT,
        /** 飞书网站应用。 */
        FEISHU
    }

    /**
     * 身份源。
     */
    public static class Provider {

        /**
         * 类型。
         */
        @NotNull
        private Type type;

        /**
         * 所属租户，取值与登录请求的租户参数一致；配置后只能登录该租户。多租户系统必须配置。
         */
        private String tenant;

        /**
         * 连接超时。
         */
        @NotNull
        private Duration connectTimeout = Duration.ofSeconds(5);

        /**
         * 读取超时。
         */
        @NotNull
        private Duration readTimeout = Duration.ofSeconds(5);

        /**
         * 企业微信、钉钉的接口地址，默认官方地址，私有化部署或经代理访问时修改。
         */
        private URI baseUrl;

        /**
         * 企业微信的企业 ID，或钉钉应用的 Client ID。
         */
        private String clientId;

        private URI redirectUri;

        public URI getRedirectUri() {
            return redirectUri;
        }

        public void setRedirectUri(URI redirectUri) {
            this.redirectUri = redirectUri;
        }

        /**
         * 企业微信应用的 Secret，或钉钉应用的 Client Secret。请通过环境变量或密钥管理注入。
         */
        private String clientSecret;

        /**
         * LDAP 参数，只用于 {@code type=ldap}。
         */
        @Valid
        @NotNull
        private Ldap ldap = new Ldap();

        public Type getType() {
            return type;
        }

        public void setType(Type type) {
            this.type = type;
        }

        public String getTenant() {
            return tenant;
        }

        public void setTenant(String tenant) {
            this.tenant = tenant;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }

        public URI getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(URI baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }

        public Ldap getLdap() {
            return ldap;
        }

        public void setLdap(Ldap ldap) {
            this.ldap = ldap == null ? new Ldap() : ldap;
        }
    }

    /**
     * LDAP 参数。
     */
    public static class Ldap {

        /**
         * 地址，生产环境必须使用 {@code ldaps://}。
         */
        private URI url;

        /**
         * 查找用户的服务账号，不填则匿名查找。
         */
        private String bindDn;

        /**
         * 服务账号密码。
         */
        private String bindPassword;

        /**
         * 查找范围。
         */
        @NotNull
        private String baseDn = "";

        /**
         * 查找条件，{@code {0}} 为用户名；AD 使用 {@code (sAMAccountName={0})}。
         */
        @NotBlank
        private String userFilter = "(uid={0})";

        /**
         * 稳定标识属性；AD 使用 {@code objectGUID}。
         */
        @NotBlank
        private String subjectAttribute = "entryUUID";

        /**
         * 显示名称属性。
         */
        @NotBlank
        private String displayNameAttribute = "cn";

        /**
         * 手机号属性。
         */
        @NotBlank
        private String mobileAttribute = "mobile";

        /**
         * 邮箱属性。
         */
        @NotBlank
        private String emailAttribute = "mail";

        public URI getUrl() {
            return url;
        }

        public void setUrl(URI url) {
            this.url = url;
        }

        public String getBindDn() {
            return bindDn;
        }

        public void setBindDn(String bindDn) {
            this.bindDn = bindDn;
        }

        public String getBindPassword() {
            return bindPassword;
        }

        public void setBindPassword(String bindPassword) {
            this.bindPassword = bindPassword;
        }

        public String getBaseDn() {
            return baseDn;
        }

        public void setBaseDn(String baseDn) {
            this.baseDn = baseDn;
        }

        public String getUserFilter() {
            return userFilter;
        }

        public void setUserFilter(String userFilter) {
            this.userFilter = userFilter;
        }

        public String getSubjectAttribute() {
            return subjectAttribute;
        }

        public void setSubjectAttribute(String subjectAttribute) {
            this.subjectAttribute = subjectAttribute;
        }

        public String getDisplayNameAttribute() {
            return displayNameAttribute;
        }

        public void setDisplayNameAttribute(String displayNameAttribute) {
            this.displayNameAttribute = displayNameAttribute;
        }

        public String getMobileAttribute() {
            return mobileAttribute;
        }

        public void setMobileAttribute(String mobileAttribute) {
            this.mobileAttribute = mobileAttribute;
        }

        public String getEmailAttribute() {
            return emailAttribute;
        }

        public void setEmailAttribute(String emailAttribute) {
            this.emailAttribute = emailAttribute;
        }
    }
}
