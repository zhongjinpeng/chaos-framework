package com.chaos.core.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * 表名校验与数据库识别。
 *
 * @author Michael
 * @since 4.4.0
 */
class SqlSupportTest {

    @Test
    void shouldAcceptPlainAndSchemaQualifiedNames() {
        assertEquals("ops.chaos_mq_outbox", SqlIdentifiers.tableName(" ops.chaos_mq_outbox ", "tableName"));
        assertEquals("2026_saga", SqlIdentifiers.tableName("2026_saga", "tableName"));
        assertEquals("fallback", SqlIdentifiers.tableName(" ", "fallback", "tableName"));
        assertEquals("wf_", SqlIdentifiers.identifier("wf_", "prefix"));
    }

    @Test
    void shouldRejectAnythingThatCouldChangeTheStatement() {
        for (String value : Arrays.asList(null, "", " ", "t;drop table x", "t where 1=1", "t\nx", "a.b.c", "a.", ".a",
                "t--", "`t`", "\"t\"", "表")) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> SqlIdentifiers.tableName(value, "outbox tableName"), () -> "应拒绝: " + value);
            assertTrue(ex.getMessage().contains("outbox tableName"));
        }
        assertThrows(IllegalArgumentException.class, () -> SqlIdentifiers.identifier("ops.wf_", "prefix"));
    }

    @Test
    void shouldDetectDatabaseByProductName() {
        assertEquals(DatabaseType.MYSQL, DatabaseType.of("MySQL"));
        assertEquals(DatabaseType.MARIADB, DatabaseType.of("MariaDB"));
        assertEquals(DatabaseType.POSTGRESQL, DatabaseType.of("PostgreSQL"));
        assertEquals(DatabaseType.H2, DatabaseType.of("H2"));
        assertEquals(DatabaseType.UNKNOWN, DatabaseType.of("Oracle"));
        assertEquals(DatabaseType.UNKNOWN, DatabaseType.of(null));
    }
}
