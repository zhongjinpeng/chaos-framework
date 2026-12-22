package com.chaos.ai.jdbc;

import com.chaos.ai.prompt.PromptRelease;
import com.chaos.ai.prompt.PromptRepository;
import com.chaos.ai.prompt.PromptTemplate;
import com.chaos.core.annotation.Beta;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 数据库中的提示词，可在运行时发布新版本、灰度和回滚，表结构见
 * {@code db/chaos-ai-prompt-schema-{h2,mysql,postgresql}.sql}。
 *
 * <p>版本内容不可修改，读取后一直缓存；发布状态缓存 {@code releaseCacheTtl}，其他实例的切换在此时间后生效。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public class JdbcPromptRepository implements PromptRepository {

    private static final String TEMPLATE_TABLE = "chaos_ai_prompt";

    private static final String RELEASE_TABLE = "chaos_ai_prompt_release";

    private final JdbcOperations jdbcOperations;
    private final Duration releaseCacheTtl;
    private final Clock clock;
    private final Map<String, PromptTemplate> templates = new ConcurrentHashMap<>();
    private final Map<String, CachedRelease> releases = new ConcurrentHashMap<>();

    /**
     * @param jdbcOperations  JDBC 操作
     * @param releaseCacheTtl 发布状态的缓存时间，0 表示不缓存
     * @param clock           时钟
     */
    public JdbcPromptRepository(JdbcOperations jdbcOperations, Duration releaseCacheTtl, Clock clock) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations");
        this.releaseCacheTtl = Objects.requireNonNull(releaseCacheTtl, "releaseCacheTtl");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Optional<PromptTemplate> find(String name, String version) {
        PromptTemplate cached = templates.get(name + "@" + version);
        if (cached != null) {
            return Optional.of(cached);
        }
        Optional<PromptTemplate> found = jdbcOperations.queryForList(
                        "select content from " + TEMPLATE_TABLE + " where name = ? and version = ?",
                        String.class, name, version).stream()
                .findFirst().map(content -> new PromptTemplate(name, version, content));
        found.ifPresent(template -> templates.put(template.ref(), template));
        return found;
    }

    @Override
    public Optional<PromptRelease> release(String name) {
        Instant now = clock.instant();
        CachedRelease cached = releases.get(name);
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return Optional.of(cached.release());
        }
        Optional<PromptRelease> release = jdbcOperations.query(
                "select active_version, candidate_version, candidate_percent from " + RELEASE_TABLE + " where name = ?",
                (rs, rowNum) -> new PromptRelease(rs.getString(1), rs.getString(2), rs.getInt(3)), name)
                .stream().findFirst();
        release.ifPresentOrElse(value -> releases.put(name, new CachedRelease(value, now.plus(releaseCacheTtl))),
                () -> releases.remove(name));
        return release;
    }

    @Override
    public List<String> versions(String name) {
        return jdbcOperations.queryForList(
                "select version from " + TEMPLATE_TABLE + " where name = ? order by created_at, version",
                String.class, name);
    }

    /**
     * 新增一个版本，不影响线上使用的版本。
     *
     * @param template 模板
     * @param operator 操作人
     * @throws IllegalArgumentException 版本已存在（内容不可修改，请使用新版本号）
     */
    public void add(PromptTemplate template, String operator) {
        try {
            jdbcOperations.update("insert into " + TEMPLATE_TABLE
                            + " (name, version, content, created_by, created_at) values (?, ?, ?, ?, ?)",
                    template.name(), template.version(), template.content(), operator,
                    Timestamp.from(clock.instant()));
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("prompt version already exists: " + template.ref(), e);
        }
    }

    /**
     * 切换线上版本：发布、灰度、全量与回滚都通过它完成。
     *
     * @param name     提示词名称
     * @param release  新的发布状态
     * @param operator 操作人
     * @throws IllegalArgumentException 引用的版本不存在
     */
    public void publish(String name, PromptRelease release, String operator) {
        requireVersion(name, release.activeVersion());
        if (release.candidateVersion() != null) {
            requireVersion(name, release.candidateVersion());
        }
        if (update(name, release, operator) == 0) {
            try {
                jdbcOperations.update("insert into " + RELEASE_TABLE + " (active_version, candidate_version, "
                                + "candidate_percent, updated_by, updated_at, name) values (?, ?, ?, ?, ?, ?)",
                        arguments(name, release, operator));
            } catch (DuplicateKeyException e) {
                // 另一个实例同时首次发布
                update(name, release, operator);
            }
        }
        releases.remove(name);
    }

    private int update(String name, PromptRelease release, String operator) {
        return jdbcOperations.update("update " + RELEASE_TABLE + " set active_version = ?, candidate_version = ?, "
                + "candidate_percent = ?, updated_by = ?, updated_at = ? where name = ?",
                arguments(name, release, operator));
    }

    private Object[] arguments(String name, PromptRelease release, String operator) {
        return new Object[] {release.activeVersion(), release.candidateVersion(), release.candidatePercent(),
                operator, Timestamp.from(clock.instant()), name};
    }

    private void requireVersion(String name, String version) {
        if (find(name, version).isEmpty()) {
            throw new IllegalArgumentException("prompt " + name + "@" + version + " does not exist, available: "
                    + versions(name));
        }
    }

    private record CachedRelease(PromptRelease release, Instant expiresAt) {
    }
}
