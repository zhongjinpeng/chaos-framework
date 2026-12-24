package com.chaos.mybatis.config;

import com.baomidou.mybatisplus.annotation.DbType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * MyBatis Plus 集成配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.mybatis")
public class ChaosMybatisProperties {

    /**
     * 分页插件数据库类型。
     */
    @NotNull(message = "chaos.mybatis.db-type must not be null")
    private DbType dbType = DbType.MYSQL;

    /**
     * 多租户配置。
     */
    @Valid
    @NotNull(message = "chaos.mybatis.tenant must not be null")
    private Tenant tenant = new Tenant();

    /**
     * 数据权限配置。
     */
    @Valid
    @NotNull(message = "chaos.mybatis.data-scope must not be null")
    private DataScope dataScope = new DataScope();

    /**
     * 主键 ID 生成器配置。
     */
    @Valid
    @NotNull(message = "chaos.mybatis.id-generator must not be null")
    private IdGenerator idGenerator = new IdGenerator();

    /**
     * 新增时是否保留实体上已有的 createdAt / updatedAt。默认覆盖为当前时间，防止客户端经 DTO 拷贝伪造创建时间；
     * 数据迁移、历史数据导入需要保留原始时间时设为 true。
     */
    private boolean preserveInsertTime = false;

    public boolean isPreserveInsertTime() {
        return preserveInsertTime;
    }

    public void setPreserveInsertTime(boolean preserveInsertTime) {
        this.preserveInsertTime = preserveInsertTime;
    }

    /**
     * 雪花算法节点分配方式。
     */
    public enum NodeAllocation {
        /**
         * 显式配置优先，其次 Redis 租约，最后本机推断（仅开发）。
         */
        AUTO,
        /**
         * 只使用显式配置或本机推断，不使用 Redis 租约。
         */
        STATIC,
        /**
         * 必须使用 Redis 租约；适合 K8s 多副本等无法为每个实例单独配置节点的部署方式。
         */
        REDIS
    }

    /**
     * 分页配置。
     */
    @Valid
    @NotNull(message = "chaos.mybatis.pagination must not be null")
    private Pagination pagination = new Pagination();

    /**
     * 慢 SQL 监控与可观测性配置。
     */
    @Valid
    @NotNull(message = "chaos.mybatis.slow-sql must not be null")
    private SlowSql slowSql = new SlowSql();

    /**
     * 数据库字段加密配置。
     */
    @Valid
    @NotNull(message = "chaos.mybatis.encryption must not be null")
    private Encryption encryption = new Encryption();

    /**
     * 读写分离配置。
     */
    @Valid
    @NotNull(message = "chaos.mybatis.read-write must not be null")
    private ReadWrite readWrite = new ReadWrite();

    public ReadWrite getReadWrite() {
        return readWrite;
    }

    public void setReadWrite(ReadWrite readWrite) {
        this.readWrite = readWrite == null ? new ReadWrite() : readWrite;
    }

    /**
     * 读写分离：只读事务（{@code @Transactional(readOnly = true)}）使用副本，其余使用主库（spring.datasource）。
     */
    public static class ReadWrite {

        /**
         * 是否开启读写分离。
         */
        private boolean enabled = false;

        /**
         * 只读副本列表，多个时轮询；未单独配置的连接池参数沿用 HikariCP 默认值。
         */
        @NotNull(message = "chaos.mybatis.read-write.replicas must not be null")
        private List<@Valid Replica> replicas = new ArrayList<>();

        /**
         * 所有副本都不可用（获取连接失败或处于退避期）时，只读事务是否改用主库连接；关闭后直接抛出获取连接的异常。
         */
        private boolean fallbackToPrimary = true;

        /**
         * 副本获取连接失败后被跳过的时长，期满后由下一次只读请求顺带重新探测。
         */
        @NotNull(message = "chaos.mybatis.read-write.unhealthy-backoff must not be null")
        private Duration unhealthyBackoff = Duration.ofSeconds(30);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isFallbackToPrimary() {
            return fallbackToPrimary;
        }

        public void setFallbackToPrimary(boolean fallbackToPrimary) {
            this.fallbackToPrimary = fallbackToPrimary;
        }

        public Duration getUnhealthyBackoff() {
            return unhealthyBackoff;
        }

        public void setUnhealthyBackoff(Duration unhealthyBackoff) {
            this.unhealthyBackoff = unhealthyBackoff;
        }

        public List<Replica> getReplicas() {
            return replicas;
        }

        public void setReplicas(List<Replica> replicas) {
            this.replicas = replicas == null ? new ArrayList<>() : replicas;
        }
    }

    /**
     * 只读副本连接信息。
     */
    public static class Replica {

        /**
         * JDBC URL。
         */
        private String url;

        /**
         * 用户名，建议使用只有只读权限的账号。
         */
        private String username;

        /**
         * 密码，通过环境变量注入。
         */
        private String password;

        /**
         * 连接池最大连接数。
         */
        @Min(value = 1, message = "chaos.mybatis.read-write.replicas.maximum-pool-size must be positive")
        private int maximumPoolSize = 10;

        /**
         * 从连接池获取连接的超时时间；未配置时沿用 HikariCP 默认值（30 秒）。副本故障时首个请求和退避期满后的探测
         * 请求会等待该时长，建议配置为数秒。
         */
        private Duration connectionTimeout;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public int getMaximumPoolSize() {
            return maximumPoolSize;
        }

        public void setMaximumPoolSize(int maximumPoolSize) {
            this.maximumPoolSize = maximumPoolSize;
        }

        public Duration getConnectionTimeout() {
            return connectionTimeout;
        }

        public void setConnectionTimeout(Duration connectionTimeout) {
            this.connectionTimeout = connectionTimeout;
        }
    }

    public Encryption getEncryption() {
        return encryption;
    }

    public void setEncryption(Encryption encryption) {
        this.encryption = encryption == null ? new Encryption() : encryption;
    }

    /**
     * 数据库字段加密配置：AES-256-GCM 加密存储，HMAC-SHA256 盲索引。
     */
    public static class Encryption {

        /**
         * 是否开启字段加密。开启后实体字段可使用 EncryptedStringTypeHandler。
         */
        private boolean enabled = false;

        /**
         * 加密新数据使用的密钥 ID，必须是 keys 中的一项。
         */
        private String primaryKeyId;

        /**
         * 数据密钥，keyId → Base64 编码的 32 字节 AES 密钥（openssl rand -base64 32）。通过环境变量注入，不要写进仓库。
         */
        private Map<String, String> keys = new LinkedHashMap<>();

        /**
         * 盲索引 HMAC 密钥，Base64 编码，至少 32 字节；只用于加密字段的等值查询，一旦使用不能更换。
         */
        private String blindIndexKey;

        /**
         * 解密时遇到非密文格式的值是否原样返回。只在把存量明文数据迁移为密文期间开启，迁移完成后关闭。
         */
        private boolean plaintextFallback = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getPrimaryKeyId() {
            return primaryKeyId;
        }

        public void setPrimaryKeyId(String primaryKeyId) {
            this.primaryKeyId = primaryKeyId;
        }

        public Map<String, String> getKeys() {
            return keys;
        }

        public void setKeys(Map<String, String> keys) {
            this.keys = keys == null ? new LinkedHashMap<>() : keys;
        }

        public String getBlindIndexKey() {
            return blindIndexKey;
        }

        public void setBlindIndexKey(String blindIndexKey) {
            this.blindIndexKey = blindIndexKey;
        }

        public boolean isPlaintextFallback() {
            return plaintextFallback;
        }

        public void setPlaintextFallback(boolean plaintextFallback) {
            this.plaintextFallback = plaintextFallback;
        }
    }

    public DbType getDbType() {
        return dbType;
    }

    public void setDbType(DbType dbType) {
        this.dbType = dbType == null ? DbType.MYSQL : dbType;
    }

    public Tenant getTenant() {
        return tenant;
    }

    public void setTenant(Tenant tenant) {
        this.tenant = tenant == null ? new Tenant() : tenant;
    }

    public DataScope getDataScope() {
        return dataScope;
    }

    public void setDataScope(DataScope dataScope) {
        this.dataScope = dataScope == null ? new DataScope() : dataScope;
    }

    public IdGenerator getIdGenerator() {
        return idGenerator;
    }

    public void setIdGenerator(IdGenerator idGenerator) {
        this.idGenerator = idGenerator == null ? new IdGenerator() : idGenerator;
    }

    public Pagination getPagination() {
        return pagination;
    }

    public void setPagination(Pagination pagination) {
        this.pagination = pagination == null ? new Pagination() : pagination;
    }

    public SlowSql getSlowSql() {
        return slowSql;
    }

    public void setSlowSql(SlowSql slowSql) {
        this.slowSql = slowSql == null ? new SlowSql() : slowSql;
    }

    /**
     * 多租户 SQL 改写与动态物理路由配置。
     */
    public static class Tenant {

        /**
         * 是否启用多租户 SQL 改写。
         */
        private boolean enabled = true;

        /**
         * 是否自动将主数据源包装为支持 {@code DATABASE} / {@code SCHEMA} 多租户物理隔离切换的动态路由数据源。
         */
        private boolean routingEnabled = false;

        /**
         * 动态租户数据源（由 TenantDataSourceProvider 按需创建）的空闲淘汰时长：超过该时长没有被取用的连接池会被关闭，
         * 租户再次访问时重新创建。默认 0 表示不淘汰；启用时应大于最长事务耗时，建议不小于 30 分钟。
         */
        private Duration datasourceIdleTimeout = Duration.ZERO;

        /**
         * 是否校验写入的租户列取值：INSERT 写入或 UPDATE {@code SET} 的租户列不等于当前租户时拒绝（{@code FORBIDDEN}）。
         * 需要跨租户写入的语句优先在 Mapper 方法上标注 {@code @InterceptorIgnore(tenantLine = "true")}，
         * 只有整体不需要校验时才关闭。
         */
        private boolean columnGuardEnabled = true;

        /**
         * 独立 Schema 模式下连接归还连接池时恢复的默认 Schema（为空时自动读取连接初始 Schema）。
         */
        private String defaultSchema = "";

        /**
         * 独立 Schema 模式下自动叠加在租户 ID 前的 Schema 前缀（如 {@code "tenant_"}）。
         */
        private String schemaPrefix = "";

        /**
         * 租户字段名。
         */
        @NotBlank(message = "chaos.mybatis.tenant.column must not be blank")
        private String column = "tenant_id";

        /**
         * 忽略多租户改写的表名前缀。默认为空：命中的表不追加租户条件也不受写入防护，
         * 4.4.0 之前默认的 sys_ 会让 sys_user 这类表跨租户可见，确实需要时请显式配置。
         */
        private List<String> ignoreTablePrefixes = new ArrayList<>();

        /**
         * 忽略多租户改写的精确表名。
         */
        private List<String> ignoreTables = new ArrayList<>();

        /**
         * 当前租户 ID 缺失时的处理策略。
         */
        @NotNull(message = "chaos.mybatis.tenant.missing-tenant-behavior must not be null")
        private MissingTenantBehavior missingTenantBehavior = MissingTenantBehavior.DENY;

        /**
         * 租户 ID 白名单正则。租户 ID 会拼入 SQL 字面量，不匹配时拒绝执行 SQL。
         * 默认值与 chaos-core RequestContextSnapshot 的校验规则保持一致。
         */
        @NotBlank(message = "chaos.mybatis.tenant.id-pattern must not be blank")
        private String idPattern = "[A-Za-z0-9_.:@-]{1,128}";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isRoutingEnabled() {
            return routingEnabled;
        }

        public Duration getDatasourceIdleTimeout() {
            return datasourceIdleTimeout;
        }

        public void setDatasourceIdleTimeout(Duration datasourceIdleTimeout) {
            this.datasourceIdleTimeout = datasourceIdleTimeout == null ? Duration.ZERO : datasourceIdleTimeout;
        }

        public void setRoutingEnabled(boolean routingEnabled) {
            this.routingEnabled = routingEnabled;
        }

        public boolean isColumnGuardEnabled() {
            return columnGuardEnabled;
        }

        public void setColumnGuardEnabled(boolean columnGuardEnabled) {
            this.columnGuardEnabled = columnGuardEnabled;
        }

        public String getDefaultSchema() {
            return defaultSchema;
        }

        public void setDefaultSchema(String defaultSchema) {
            this.defaultSchema = defaultSchema == null ? "" : defaultSchema.trim();
        }

        public String getSchemaPrefix() {
            return schemaPrefix;
        }

        public void setSchemaPrefix(String schemaPrefix) {
            this.schemaPrefix = schemaPrefix == null ? "" : schemaPrefix.trim();
        }

        public String getColumn() {
            return column;
        }

        public void setColumn(String column) {
            this.column = column;
        }

        public List<String> getIgnoreTablePrefixes() {
            return ignoreTablePrefixes;
        }

        public void setIgnoreTablePrefixes(List<String> ignoreTablePrefixes) {
            this.ignoreTablePrefixes = ignoreTablePrefixes == null ? new ArrayList<>() : ignoreTablePrefixes;
        }

        public List<String> getIgnoreTables() {
            return ignoreTables;
        }

        public void setIgnoreTables(List<String> ignoreTables) {
            this.ignoreTables = ignoreTables == null ? new ArrayList<>() : ignoreTables;
        }

        public MissingTenantBehavior getMissingTenantBehavior() {
            return missingTenantBehavior;
        }

        public void setMissingTenantBehavior(MissingTenantBehavior missingTenantBehavior) {
            this.missingTenantBehavior = missingTenantBehavior == null ? MissingTenantBehavior.DENY : missingTenantBehavior;
        }

        public String getIdPattern() {
            return idPattern;
        }

        public void setIdPattern(String idPattern) {
            this.idPattern = idPattern;
        }
    }

    /**
     * 数据权限配置。
     */
    public static class DataScope {

        /**
         * 是否启用数据权限扩展点。
         */
        private boolean enabled = true;

        /**
         * 忽略数据权限改写的表名前缀。默认为空（4.4.0 之前默认 sys_），确实需要时请显式配置。
         */
        private List<String> ignoreTablePrefixes = new ArrayList<>();

        /**
         * 忽略数据权限改写的精确表名。
         */
        private List<String> ignoreTables = new ArrayList<>();

        /**
         * 空数据权限条件处理策略。
         */
        @NotNull(message = "chaos.mybatis.data-scope.empty-condition-behavior must not be null")
        private EmptyConditionBehavior emptyConditionBehavior = EmptyConditionBehavior.DENY;

        /**
         * 必须带数据权限的表（精确表名，忽略大小写）。数据权限是按方法声明的：访问这些表的 SQL 如果不在任何
         * {@code @DataScope} 范围内执行，按 missing-scope-behavior 处理，用来发现漏标。默认为空，不检查。
         */
        private List<String> requiredTables = new ArrayList<>();

        /**
         * 访问 required-tables 中的表却没有声明数据权限时的处理策略，默认只告警。
         */
        @NotNull(message = "chaos.mybatis.data-scope.missing-scope-behavior must not be null")
        private MissingScopeBehavior missingScopeBehavior = MissingScopeBehavior.WARN;

        /**
         * 在 PostgreSQL 同系方言下以数值字面量输出的列名白名单（忽略大小写）。
         * 默认留空，保持单引号 SQL 字面量以同时兼容 {@code VARCHAR}（如 {@code created_by}）与 {@code BIGINT} 列。
         */
        private List<String> numericColumns = new ArrayList<>();

        /**
         * 内置标准数据权限提供者配置。
         */
        @Valid
        @NotNull(message = "chaos.mybatis.data-scope.standard-provider must not be null")
        private StandardProvider standardProvider = new StandardProvider();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getIgnoreTablePrefixes() {
            return ignoreTablePrefixes;
        }

        public void setIgnoreTablePrefixes(List<String> ignoreTablePrefixes) {
            this.ignoreTablePrefixes = ignoreTablePrefixes == null ? new ArrayList<>() : ignoreTablePrefixes;
        }

        public List<String> getIgnoreTables() {
            return ignoreTables;
        }

        public void setIgnoreTables(List<String> ignoreTables) {
            this.ignoreTables = ignoreTables == null ? new ArrayList<>() : ignoreTables;
        }

        public List<String> getRequiredTables() {
            return requiredTables;
        }

        public void setRequiredTables(List<String> requiredTables) {
            this.requiredTables = requiredTables == null ? new ArrayList<>() : requiredTables;
        }

        public MissingScopeBehavior getMissingScopeBehavior() {
            return missingScopeBehavior;
        }

        public void setMissingScopeBehavior(MissingScopeBehavior missingScopeBehavior) {
            this.missingScopeBehavior = missingScopeBehavior == null ? MissingScopeBehavior.WARN : missingScopeBehavior;
        }

        public EmptyConditionBehavior getEmptyConditionBehavior() {
            return emptyConditionBehavior;
        }

        public void setEmptyConditionBehavior(EmptyConditionBehavior emptyConditionBehavior) {
            this.emptyConditionBehavior = emptyConditionBehavior == null ? EmptyConditionBehavior.DENY : emptyConditionBehavior;
        }

        public List<String> getNumericColumns() {
            return numericColumns;
        }

        public void setNumericColumns(List<String> numericColumns) {
            this.numericColumns = numericColumns == null ? new ArrayList<>() : numericColumns;
        }

        public StandardProvider getStandardProvider() {
            return standardProvider;
        }

        public void setStandardProvider(StandardProvider standardProvider) {
            this.standardProvider = standardProvider == null ? new StandardProvider() : standardProvider;
        }
    }

    /**
     * 开箱即用的角色与主体扩展属性驱动标准数据权限提供者配置。
     */
    public static class StandardProvider {

        /**
         * 是否启用内置 {@code StandardDataScopeProvider}（开启后替代默认 {@code NoopDataScopeProvider}）。
         */
        private boolean enabled = false;

        /**
         * {@code SELF} 本人数据权限默认过滤列名。
         */
        @NotBlank(message = "chaos.mybatis.data-scope.standard-provider.self-column must not be blank")
        private String selfColumn = "created_by";

        /**
         * {@code DEPT} / {@code DEPT_IN} 部门数据权限默认过滤列名。
         */
        @NotBlank(message = "chaos.mybatis.data-scope.standard-provider.dept-column must not be blank")
        private String deptColumn = "dept_id";

        /**
         * 从 {@code AccessSubject.attributes()} 读取当前部门 ID 的属性键名。
         */
        @NotBlank(message = "chaos.mybatis.data-scope.standard-provider.dept-id-attribute must not be blank")
        private String deptIdAttribute = "deptId";

        /**
         * 从 {@code AccessSubject.attributes()} 读取可见部门 ID 列表的属性键名。
         */
        @NotBlank(message = "chaos.mybatis.data-scope.standard-provider.dept-ids-attribute must not be blank")
        private String deptIdsAttribute = "deptIds";

        /**
         * 从 {@code AccessSubject.attributes()} 动态读取主体数据权限级别的属性键名。
         */
        @NotBlank(message = "chaos.mybatis.data-scope.standard-provider.data-scope-attribute must not be blank")
        private String dataScopeAttribute = "dataScope";

        /**
         * 默认拥有全量数据权限（{@code ALL}）的角色编码集合。
         */
        private Set<String> allScopeRoles = new LinkedHashSet<>(Set.of(
                "super_admin", "SUPER_ADMIN", "ROLE_SUPER_ADMIN",
                "tenant_admin", "TENANT_ADMIN", "ROLE_TENANT_ADMIN"));

        /**
         * 角色编码到标准数据权限范围类型的映射（多角色命中时取最宽范围：{@code ALL > DEPT_IN > DEPT > SELF}）。
         */
        private Map<String, StandardScopeType> roleScopes = new LinkedHashMap<>();

        /**
         * 业务自定义命名 scope（如 {@code order}、{@code customer}）到列名/别名及固定范围类型的映射。
         */
        private Map<String, ScopeMapping> scopes = new LinkedHashMap<>();

        /**
         * 未匹配显式 scope 名、主体属性或角色映射时的兜底范围类型（默认 {@code null}，即交由 {@code empty-condition-behavior} 拒绝）。
         */
        private StandardScopeType defaultScopeType;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getSelfColumn() {
            return selfColumn;
        }

        public void setSelfColumn(String selfColumn) {
            this.selfColumn = (selfColumn == null || selfColumn.isBlank()) ? "created_by" : selfColumn.trim();
        }

        public String getDeptColumn() {
            return deptColumn;
        }

        public void setDeptColumn(String deptColumn) {
            this.deptColumn = (deptColumn == null || deptColumn.isBlank()) ? "dept_id" : deptColumn.trim();
        }

        public String getDeptIdAttribute() {
            return deptIdAttribute;
        }

        public void setDeptIdAttribute(String deptIdAttribute) {
            this.deptIdAttribute = (deptIdAttribute == null || deptIdAttribute.isBlank())
                    ? "deptId"
                    : deptIdAttribute.trim();
        }

        public String getDeptIdsAttribute() {
            return deptIdsAttribute;
        }

        public void setDeptIdsAttribute(String deptIdsAttribute) {
            this.deptIdsAttribute = (deptIdsAttribute == null || deptIdsAttribute.isBlank())
                    ? "deptIds"
                    : deptIdsAttribute.trim();
        }

        public String getDataScopeAttribute() {
            return dataScopeAttribute;
        }

        public void setDataScopeAttribute(String dataScopeAttribute) {
            this.dataScopeAttribute = (dataScopeAttribute == null || dataScopeAttribute.isBlank())
                    ? "dataScope"
                    : dataScopeAttribute.trim();
        }

        public Set<String> getAllScopeRoles() {
            return allScopeRoles;
        }

        public void setAllScopeRoles(Set<String> allScopeRoles) {
            this.allScopeRoles = allScopeRoles == null ? new LinkedHashSet<>() : new LinkedHashSet<>(allScopeRoles);
        }

        public Map<String, StandardScopeType> getRoleScopes() {
            return roleScopes;
        }

        public void setRoleScopes(Map<String, StandardScopeType> roleScopes) {
            this.roleScopes = roleScopes == null ? new LinkedHashMap<>() : new LinkedHashMap<>(roleScopes);
        }

        public Map<String, ScopeMapping> getScopes() {
            return scopes;
        }

        public void setScopes(Map<String, ScopeMapping> scopes) {
            this.scopes = scopes == null ? new LinkedHashMap<>() : new LinkedHashMap<>(scopes);
        }

        public StandardScopeType getDefaultScopeType() {
            return defaultScopeType;
        }

        public void setDefaultScopeType(StandardScopeType defaultScopeType) {
            this.defaultScopeType = defaultScopeType;
        }
    }

    /**
     * 命名业务数据权限映射项。
     */
    public static class ScopeMapping {

        /**
         * 固定数据权限类型；为空时按当前访问主体的扩展属性与角色动态解析。
         */
        private StandardScopeType type;

        /**
         * SQL 表别名（可选）。
         */
        private String tableAlias = "";

        /**
         * 覆盖部门过滤列名（可选）。
         */
        private String deptColumn = "";

        /**
         * 覆盖本人过滤列名（可选）。
         */
        private String selfColumn = "";

        public StandardScopeType getType() {
            return type;
        }

        public void setType(StandardScopeType type) {
            this.type = type;
        }

        public String getTableAlias() {
            return tableAlias;
        }

        public void setTableAlias(String tableAlias) {
            this.tableAlias = tableAlias == null ? "" : tableAlias.trim();
        }

        public String getDeptColumn() {
            return deptColumn;
        }

        public void setDeptColumn(String deptColumn) {
            this.deptColumn = deptColumn == null ? "" : deptColumn.trim();
        }

        public String getSelfColumn() {
            return selfColumn;
        }

        public void setSelfColumn(String selfColumn) {
            this.selfColumn = selfColumn == null ? "" : selfColumn.trim();
        }
    }

    /**
     * 标准数据权限范围级别（优先级从低到高：{@code SELF < DEPT < DEPT_IN < ALL}）。
     */
    public enum StandardScopeType {
        /** 仅本人数据。 */
        SELF,
        /** 本部门数据。 */
        DEPT,
        /** 本部门及授权子部门集合数据。 */
        DEPT_IN,
        /** 当前租户内全量数据。 */
        ALL
    }

    /**
     * MyBatis Plus 雪花 ID 生成器配置。
     */
    public static class IdGenerator {

        /**
         * 工作机器 ID，取值范围 0-31；生产多节点建议显式指定且保持唯一组合。
         */
        @Min(value = 0, message = "chaos.mybatis.id-generator.worker-id must be between 0 and 31")
        @Max(value = 31, message = "chaos.mybatis.id-generator.worker-id must be between 0 and 31")
        private Long workerId;

        /**
         * 数据中心 ID，取值范围 0-31；生产多节点建议显式指定且保持唯一组合。
         */
        @Min(value = 0, message = "chaos.mybatis.id-generator.datacenter-id must be between 0 and 31")
        @Max(value = 31, message = "chaos.mybatis.id-generator.datacenter-id must be between 0 and 31")
        private Long datacenterId;

        /**
         * 统一 10 位雪花节点编号（0-1023），等价于 {@code workerId = nodeId & 31} 与 {@code datacenterId = nodeId >> 5}；
         * 与 {@code worker-id}/{@code datacenter-id} 互斥，不能同时配置。
         */
        @Min(value = 0, message = "chaos.mybatis.id-generator.node-id must be between 0 and 1023")
        @Max(value = 1023, message = "chaos.mybatis.id-generator.node-id must be between 0 and 1023")
        private Integer nodeId;

        /**
         * 允许配置的 {@code node-id} 最大上限（默认 1023）；需要为停机恢复等运维工具保留高位节点时可设为 1022。
         */
        @Min(value = 0, message = "chaos.mybatis.id-generator.max-node-id must be between 0 and 1023")
        @Max(value = 1023, message = "chaos.mybatis.id-generator.max-node-id must be between 0 and 1023")
        private int maxNodeId = 1023;

        /**
         * 生产环境（激活 {@code prod}/{@code production}/{@code prd} profile 或开启生产安全模式）强制要求显式存在的
         * 环境属性或环境变量名（例如 {@code GONGCELIAN_SNOWFLAKE_NODE_ID}）；留空时不额外校验特定环境变量名。
         */
        private String requiredProdEnvProperty = "";

        /**
         * 节点分配方式。
         */
        @NotNull(message = "chaos.mybatis.id-generator.node-allocation must not be null")
        private NodeAllocation nodeAllocation = NodeAllocation.AUTO;

        /**
         * Redis 节点租约时长，至少 3 秒，默认 30 秒；续期周期为租约的三分之一。
         */
        @NotNull(message = "chaos.mybatis.id-generator.lease-time must not be null")
        private Duration leaseTime = Duration.ofSeconds(30);

        /**
         * Redis 节点租约命名空间：同一命名空间内的实例共享 1024 个节点槽位。
         */
        private String namespace;

        public NodeAllocation getNodeAllocation() {
            return nodeAllocation;
        }

        public void setNodeAllocation(NodeAllocation nodeAllocation) {
            this.nodeAllocation = nodeAllocation;
        }

        public Duration getLeaseTime() {
            return leaseTime;
        }

        public void setLeaseTime(Duration leaseTime) {
            this.leaseTime = leaseTime;
        }

        public String getNamespace() {
            return namespace;
        }

        public void setNamespace(String namespace) {
            this.namespace = namespace;
        }

        public Long getWorkerId() {
            return workerId;
        }

        public void setWorkerId(Long workerId) {
            this.workerId = workerId;
        }

        public Long getDatacenterId() {
            return datacenterId;
        }

        public void setDatacenterId(Long datacenterId) {
            this.datacenterId = datacenterId;
        }

        public Integer getNodeId() {
            return nodeId;
        }

        public void setNodeId(Integer nodeId) {
            this.nodeId = nodeId;
        }

        public int getMaxNodeId() {
            return maxNodeId;
        }

        public void setMaxNodeId(int maxNodeId) {
            this.maxNodeId = maxNodeId;
        }

        public String getRequiredProdEnvProperty() {
            return requiredProdEnvProperty;
        }

        public void setRequiredProdEnvProperty(String requiredProdEnvProperty) {
            this.requiredProdEnvProperty = requiredProdEnvProperty == null ? "" : requiredProdEnvProperty.trim();
        }
    }

    /**
     * 分页配置。
     */
    public static class Pagination {

        /**
         * 单页最大条数。
         */
        private long maxLimit = 500;

        /**
         * 页码超过总页数时是否回到第一页。
         */
        private boolean overflow;

        public long getMaxLimit() {
            return maxLimit;
        }

        public void setMaxLimit(long maxLimit) {
            this.maxLimit = maxLimit;
        }

        public boolean isOverflow() {
            return overflow;
        }

        public void setOverflow(boolean overflow) {
            this.overflow = overflow;
        }
    }

    /**
     * 慢 SQL 检测与指标上报配置。
     */
    public static class SlowSql {

        /**
         * 是否启用慢 SQL 拦截监控与指标统计。
         */
        private boolean enabled = true;

        /**
         * 慢 SQL 判定耗时阈值，默认 500 毫秒。
         */
        @NotNull(message = "chaos.mybatis.slow-sql.threshold must not be null")
        private Duration threshold = Duration.ofMillis(500);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getThreshold() {
            return threshold;
        }

        public void setThreshold(Duration threshold) {
            this.threshold = threshold == null || threshold.isNegative() ? Duration.ofMillis(500) : threshold;
        }
    }

    /**
     * 访问"必须带数据权限"的表却没有声明数据权限时的处理策略。
     *
     * @since 4.4.0
     */
    public enum MissingScopeBehavior {
        /**
         * 保持原 SQL，每个"语句 + 表"记录一次 WARN 日志。
         */
        WARN,
        /**
         * 追加永假条件（查不到、改不到任何数据）并记录 WARN 日志。
         */
        DENY
    }

    /**
     * 数据权限条件为空时的处理策略。
     */
    public enum EmptyConditionBehavior {
        /**
         * 忽略数据权限条件，保持原 SQL。
         */
        IGNORE,
        /**
         * 追加永假条件，避免误放行。
         */
        DENY
    }

    /**
     * 租户 ID 缺失时的处理策略。
     */
    public enum MissingTenantBehavior {
        /**
         * 忽略租户条件，保持原 SQL。
         */
        IGNORE,
        /**
         * 直接拒绝 SQL 改写，避免误放行。
         */
        DENY
    }
}
