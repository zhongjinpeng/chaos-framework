package com.chaos.security.api.signature;

import com.chaos.core.annotation.Beta;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 开放 API 签名配置，资源服务器（{@code chaos.security.api-signature}）与网关（{@code chaos.gateway.api-signature}）共用。
 *
 * <p>放在 chaos-security-api：网关只能看到本模块。本类是普通 JavaBean，不依赖 Spring。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class ApiSignatureProperties {

    /**
     * 是否启用开放 API 签名校验。
     */
    private boolean enabled = false;

    /**
     * 需要签名的路径（Spring PathPattern），命中的请求以签名代替 Bearer token 认证。
     */
    private List<String> paths = List.of("/open/**");

    /**
     * 允许的时间偏差（前后各算）；nonce 保留两倍窗口。
     */
    private Duration window = Duration.ofMinutes(5);

    /**
     * 参与签名的请求体最大字节数，超过时直接拒绝，避免为计算摘要把大文件读入内存。
     */
    private long maxBodyBytes = 1024 * 1024;

    /**
     * 基于配置的调用方列表；调用方较多时注册自己的 ApiCredentialProvider Bean 代替。
     */
    private List<Client> clients = new ArrayList<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getPaths() {
        return paths;
    }

    public void setPaths(List<String> paths) {
        this.paths = paths == null ? List.of() : List.copyOf(paths);
    }

    public Duration getWindow() {
        return window;
    }

    public void setWindow(Duration window) {
        this.window = window;
    }

    public long getMaxBodyBytes() {
        return maxBodyBytes;
    }

    public void setMaxBodyBytes(long maxBodyBytes) {
        this.maxBodyBytes = maxBodyBytes;
    }

    public List<Client> getClients() {
        return clients;
    }

    public void setClients(List<Client> clients) {
        this.clients = clients == null ? new ArrayList<>() : clients;
    }

    /**
     * 转换为凭据列表。
     *
     * @return 凭据列表
     */
    public List<ApiCredential> toCredentials() {
        return clients.stream()
                .map(client -> new ApiCredential(client.getAppKey(), client.getSecret(), client.getTenantId(),
                        client.getPermissions(), client.isEnabled()))
                .toList();
    }

    /**
     * 单个调用方配置。
     */
    public static class Client {

        /**
         * 调用方标识，对应请求头 X-App-Key。
         */
        private String appKey;

        /**
         * 签名密钥，通过环境变量或配置中心注入，不要写进仓库。
         */
        private String secret;

        /**
         * 调用方所属租户，签名通过后作为当前租户；不区分租户时留空。
         */
        private String tenantId;

        /**
         * 调用方拥有的权限编码，供 @RequireAccess 校验。
         */
        private Set<String> permissions = new LinkedHashSet<>();

        /**
         * 是否启用。
         */
        private boolean enabled = true;

        public String getAppKey() {
            return appKey;
        }

        public void setAppKey(String appKey) {
            this.appKey = appKey;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }

        public Set<String> getPermissions() {
            return permissions;
        }

        public void setPermissions(Set<String> permissions) {
            this.permissions = permissions == null ? new LinkedHashSet<>() : permissions;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
