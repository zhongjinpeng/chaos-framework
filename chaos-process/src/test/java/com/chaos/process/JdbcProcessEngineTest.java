package com.chaos.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.process.jdbc.JdbcProcessStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * JDBC 存储上的流程引擎契约测试，使用 H2 与随模块发布的建表脚本。
 *
 * @author Michael
 * @since 1.0.0
 */
class JdbcProcessEngineTest extends ProcessEngineContractTest {

    @Override
    protected ProcessStore newStore() {
        return newStore(newDataSource());
    }

    /**
     * 升级前写入的定义 JSON 没有 {@code writableVariables} 字段，读出后应等同于未声明白名单的定义，
     * 重复注册不冲突；声明了白名单的定义写入后能原样读回。
     */
    @Test
    void definitionsStoredWithoutWritableVariablesShouldStayCompatible() throws Exception {
        DriverManagerDataSource dataSource = newDataSource();
        JdbcProcessStore store = newStore(dataSource);
        ProcessDefinition legacy = definition("legacy", null);
        String legacyJson = new ObjectMapper().writeValueAsString(legacy).replace(",\"writableVariables\":null", "");
        assertThat(legacyJson).doesNotContain("writableVariables");
        new JdbcTemplate(dataSource).update("insert into chaos_process_definition"
                + " (tenant_id, process_code, definition_version, definition_json) values (?, ?, ?, ?)",
                "", "legacy", 1, legacyJson);
        DefaultProcessEngine engine = new DefaultProcessEngine(store, Clock.systemUTC(), null, List.of(),
                List.of());

        engine.register(legacy);
        assertThat(store.findDefinition(null, "legacy", 1)).contains(legacy);
        assertThatThrownBy(() -> engine.register(definition("legacy", Set.of("note"))))
                .isInstanceOfSatisfying(ProcessException.class, ex -> assertThat(ex.errorCode())
                        .isEqualTo(ProcessErrorCode.PROCESS_DEFINITION_CONFLICT));

        ProcessDefinition guarded = definition("guarded", Set.of("note", "attachment"));
        engine.register(guarded);
        assertThat(store.findDefinition(null, "guarded", 1)).contains(guarded);
        assertThat(store.findDefinition(null, "guarded", 1).orElseThrow().node("review").writableVariables())
                .containsExactlyInAnyOrder("note", "attachment");
    }

    private static ProcessDefinition definition(String code, Set<String> writableVariables) {
        return new ProcessDefinition(code, 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("review", Set.of("bob"), Set.of()).withWritableVariables(writableVariables),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "review"),
                        new ProcessTransition("review", "ok", "done")));
    }

    private static DriverManagerDataSource newDataSource() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:process_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/chaos-process-schema-h2.sql")).execute(dataSource);
        return dataSource;
    }

    private static JdbcProcessStore newStore(DriverManagerDataSource dataSource) {
        return new JdbcProcessStore(new JdbcTemplate(dataSource), new ObjectMapper(),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)), "chaos_process_");
    }
}
