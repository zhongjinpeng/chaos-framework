package com.chaos.mybatis.crypto;

import com.chaos.core.annotation.Beta;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/**
 * 数据库加密字段按主键游标分批重加密与盲索引补算服务。
 *
 * <p>用于以下两类运维演进场景：</p>
 * <ol>
 *     <li><b>密钥轮换下线</b>：新增密钥并将 {@code primary-key-id} 指向新密钥后，按主键游标
 *     （{@code WHERE id > ? ORDER BY id ASC LIMIT ?}）流式扫描历史冷数据，将旧密钥密文解密并用新主密钥重写，
 *     完成后即可安全下线旧密钥；</li>
 *     <li><b>存量明文迁移与盲索引回填</b>：配合 {@code plaintext-fallback=true} 将历史明文加密落库并同步生成
 *     HMAC-SHA256 盲索引列。</li>
 * </ol>
 *
 * <p>已是当前主密钥加密且盲索引齐全的行会自动跳过，任务天然幂等、支持中断后重跑。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class FieldReencryptionService {

    private static final Pattern SAFE_SQL_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");

    private final DataSource dataSource;

    private final FieldEncryptor fieldEncryptor;

    /**
     * 创建字段分批重加密服务。
     *
     * @param dataSource 目标数据源
     * @param fieldEncryptor 已配置主密钥（及可选旧密钥/盲索引密钥）的字段加密器
     */
    public FieldReencryptionService(DataSource dataSource, FieldEncryptor fieldEncryptor) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.fieldEncryptor = Objects.requireNonNull(fieldEncryptor, "fieldEncryptor must not be null");
    }

    /**
     * 按主键游标分批重加密指定表的密文列。
     *
     * @param tableName 表名
     * @param idColumn 有序主键列名（例如 {@code "id"}）
     * @param encryptedColumns 需要重加密的列名列表
     * @param batchSize 每批扫描行数（至少为 1）
     * @return 重加密统计结果
     */
    public ReencryptionResult reencryptTable(
            String tableName,
            String idColumn,
            List<String> encryptedColumns,
            int batchSize) {
        return reencryptTable(ReencryptionSpec.of(tableName, idColumn, encryptedColumns, batchSize));
    }

    /**
     * 按给定表规格执行分批游标重加密与可选盲索引补算。
     *
     * @param spec 重加密任务规格
     * @return 重加密统计结果
     */
    public ReencryptionResult reencryptTable(ReencryptionSpec spec) {
        Objects.requireNonNull(spec, "spec must not be null");
        List<String> selectColumns = buildSelectColumns(spec);
        List<String> updateColumns = buildUpdateColumns(spec);
        String firstBatchSql = buildSelectSql(spec.tableName(), spec.idColumn(), selectColumns, false);
        String nextBatchSql = buildSelectSql(spec.tableName(), spec.idColumn(), selectColumns, true);
        String updateSql = buildUpdateSql(spec.tableName(), spec.idColumn(), updateColumns, spec.encryptedColumns());

        long scannedRows = 0L;
        long updatedRows = 0L;
        int batches = 0;
        Object cursor = null;

        try {
            while (true) {
                List<RowSnapshot> batchRows;
                try (Connection connection = dataSource.getConnection()) {
                    batchRows = fetchBatch(
                            connection,
                            cursor == null ? firstBatchSql : nextBatchSql,
                            cursor,
                            spec.batchSize(),
                            selectColumns);
                    if (batchRows.isEmpty()) {
                        break;
                    }
                    batches++;
                    scannedRows += batchRows.size();
                    cursor = batchRows.getLast().id();

                    List<RowMutation> mutations = computeMutations(batchRows, spec, updateColumns);
                    if (!mutations.isEmpty()) {
                        updatedRows += applyMutations(connection, updateSql, mutations);
                    }
                }
                if (batchRows.size() < spec.batchSize()) {
                    break;
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException(
                    "Failed to re-encrypt table " + spec.tableName() + " after cursor=" + cursor, ex);
        }
        return new ReencryptionResult(scannedRows, updatedRows, batches, cursor);
    }

    private List<RowMutation> computeMutations(
            List<RowSnapshot> batchRows,
            ReencryptionSpec spec,
            List<String> updateColumns) {
        List<RowMutation> mutations = new ArrayList<>();
        for (RowSnapshot row : batchRows) {
            boolean rowNeedsUpdate = false;
            Map<String, String> newValues = new LinkedHashMap<>();
            for (String encCol : spec.encryptedColumns()) {
                String rawStored = row.columns().get(encCol);
                String indexCol = spec.blindIndexColumns().get(encCol);
                String currentIndex = indexCol == null ? null : row.columns().get(indexCol);
                if (rawStored == null) {
                    newValues.put(encCol, null);
                    if (indexCol != null) {
                        newValues.put(indexCol, null);
                        if (currentIndex != null) {
                            rowNeedsUpdate = true;
                        }
                    }
                    continue;
                }
                boolean needsCiphertextRotation = !fieldEncryptor.isEncryptedWithPrimaryKey(rawStored);
                boolean needsBlindIndexBackfill = indexCol != null && (currentIndex == null || currentIndex.isBlank());
                if (needsCiphertextRotation || needsBlindIndexBackfill) {
                    // v2（列绑定）密文按表名.列名解密并保持 v2 格式重加密，v1 保持 v1，避免轮换时悄悄改变格式。
                    boolean columnBound = FieldEncryptor.isColumnBound(rawStored);
                    String plaintext = columnBound
                            ? fieldEncryptor.decrypt(rawStored, spec.tableName(), encCol)
                            : fieldEncryptor.decrypt(rawStored);
                    String rotated = !needsCiphertextRotation ? rawStored
                            : columnBound ? fieldEncryptor.encrypt(plaintext, spec.tableName(), encCol)
                            : fieldEncryptor.encrypt(plaintext);
                    newValues.put(encCol, rotated);
                    if (indexCol != null) {
                        newValues.put(indexCol, fieldEncryptor.blindIndex(plaintext));
                    }
                    rowNeedsUpdate = true;
                } else {
                    newValues.put(encCol, rawStored);
                    if (indexCol != null) {
                        newValues.put(indexCol, currentIndex);
                    }
                }
            }
            if (rowNeedsUpdate) {
                List<String> orderedValues = new ArrayList<>(updateColumns.size());
                for (String col : updateColumns) {
                    orderedValues.add(newValues.get(col));
                }
                List<String> expectedOldEncrypted = new ArrayList<>(spec.encryptedColumns().size());
                for (String encCol : spec.encryptedColumns()) {
                    expectedOldEncrypted.add(row.columns().get(encCol));
                }
                mutations.add(new RowMutation(row.id(), orderedValues, expectedOldEncrypted));
            }
        }
        return mutations;
    }

    private static List<RowSnapshot> fetchBatch(
            Connection connection,
            String sql,
            Object cursor,
            int batchSize,
            List<String> selectColumns) throws SQLException {
        List<RowSnapshot> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            int paramIdx = 1;
            if (cursor != null) {
                ps.setObject(paramIdx++, cursor);
            }
            ps.setInt(paramIdx, batchSize);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Object id = rs.getObject(1);
                    Map<String, String> values = new LinkedHashMap<>();
                    for (int i = 0; i < selectColumns.size(); i++) {
                        values.put(selectColumns.get(i), rs.getString(i + 2));
                    }
                    rows.add(new RowSnapshot(id, values));
                }
            }
        }
        return rows;
    }

    private static long applyMutations(
            Connection connection,
            String updateSql,
            List<RowMutation> mutations) throws SQLException {
        long applied = 0L;
        try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
            for (RowMutation mutation : mutations) {
                int idx = 1;
                for (String colValue : mutation.orderedColumnValues()) {
                    ps.setString(idx++, colValue);
                }
                ps.setObject(idx++, mutation.id());
                for (String expected : mutation.expectedOldEncryptedValues()) {
                    ps.setString(idx++, expected);
                    ps.setString(idx++, expected);
                }
                ps.addBatch();
            }
            int[] counts = ps.executeBatch();
            for (int count : counts) {
                if (count > 0 || count == PreparedStatement.SUCCESS_NO_INFO) {
                    applied += count == PreparedStatement.SUCCESS_NO_INFO ? 1 : count;
                }
            }
        }
        return applied;
    }

    private static List<String> buildSelectColumns(ReencryptionSpec spec) {
        Set<String> cols = new LinkedHashSet<>(spec.encryptedColumns());
        cols.addAll(spec.blindIndexColumns().values());
        return List.copyOf(cols);
    }

    private static List<String> buildUpdateColumns(ReencryptionSpec spec) {
        Set<String> cols = new LinkedHashSet<>(spec.encryptedColumns());
        cols.addAll(spec.blindIndexColumns().values());
        return List.copyOf(cols);
    }

    private static String buildSelectSql(
            String tableName,
            String idColumn,
            List<String> selectColumns,
            boolean withCursor) {
        StringBuilder sb = new StringBuilder("SELECT ").append(idColumn);
        for (String col : selectColumns) {
            sb.append(", ").append(col);
        }
        sb.append(" FROM ").append(tableName);
        if (withCursor) {
            sb.append(" WHERE ").append(idColumn).append(" > ?");
        }
        sb.append(" ORDER BY ").append(idColumn).append(" ASC LIMIT ?");
        return sb.toString();
    }

    private static String buildUpdateSql(
            String tableName,
            String idColumn,
            List<String> updateColumns,
            List<String> encryptedColumns) {
        StringBuilder sb = new StringBuilder("UPDATE ").append(tableName).append(" SET ");
        for (int i = 0; i < updateColumns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(updateColumns.get(i)).append(" = ?");
        }
        sb.append(" WHERE ").append(idColumn).append(" = ?");
        // 乐观 CAS 校验：若扫描与回写之间线上已并发修改密文，则跳过该行避免覆盖最新业务数据。
        for (String encCol : encryptedColumns) {
            sb.append(" AND (").append(encCol).append(" = ? OR (").append(encCol).append(" IS NULL AND ? IS NULL))");
        }
        return sb.toString();
    }

    private static String requireSafeIdentifier(String label, String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        String trimmed = identifier.trim();
        if (!SAFE_SQL_IDENTIFIER.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Illegal SQL identifier for " + label + ": " + trimmed);
        }
        return trimmed;
    }

    /**
     * 单表重加密任务规格。
     *
     * @param tableName 目标表名
     * @param idColumn 有序主键列名
     * @param encryptedColumns 密文列名集合
     * @param blindIndexColumns 密文列名到对应盲索引列名的可选映射
     * @param batchSize 单批扫描条数
     */
    public record ReencryptionSpec(
            String tableName,
            String idColumn,
            List<String> encryptedColumns,
            Map<String, String> blindIndexColumns,
            int batchSize
    ) {

        /**
         * 校验并规范化任务规格。
         */
        public ReencryptionSpec {
            tableName = requireSafeIdentifier("tableName", tableName);
            idColumn = requireSafeIdentifier("idColumn", idColumn);
            if (encryptedColumns == null || encryptedColumns.isEmpty()) {
                throw new IllegalArgumentException("encryptedColumns must not be empty");
            }
            List<String> normalizedEnc = new ArrayList<>(encryptedColumns.size());
            for (String col : encryptedColumns) {
                normalizedEnc.add(requireSafeIdentifier("encryptedColumn", col));
            }
            encryptedColumns = List.copyOf(new LinkedHashSet<>(normalizedEnc));
            Map<String, String> normalizedIdx = new LinkedHashMap<>();
            if (blindIndexColumns != null) {
                for (Map.Entry<String, String> entry : blindIndexColumns.entrySet()) {
                    String srcCol = requireSafeIdentifier("encryptedColumn", entry.getKey());
                    String idxCol = requireSafeIdentifier("blindIndexColumn", entry.getValue());
                    if (!encryptedColumns.contains(srcCol)) {
                        throw new IllegalArgumentException(
                                "blindIndexColumns source '" + srcCol + "' must be listed in encryptedColumns");
                    }
                    normalizedIdx.put(srcCol, idxCol);
                }
            }
            blindIndexColumns = Map.copyOf(normalizedIdx);
            if (batchSize < 1) {
                throw new IllegalArgumentException("batchSize must be >= 1");
            }
        }

        /**
         * 创建仅重加密密文列的规格。
         */
        public static ReencryptionSpec of(
                String tableName,
                String idColumn,
                List<String> encryptedColumns,
                int batchSize) {
            return new ReencryptionSpec(tableName, idColumn, encryptedColumns, Map.of(), batchSize);
        }

        /**
         * 创建同时重加密密文列并补算盲索引列的规格。
         */
        public static ReencryptionSpec withBlindIndexes(
                String tableName,
                String idColumn,
                List<String> encryptedColumns,
                Map<String, String> blindIndexColumns,
                int batchSize) {
            return new ReencryptionSpec(tableName, idColumn, encryptedColumns, blindIndexColumns, batchSize);
        }
    }

    /**
     * 分批重加密执行结果摘要。
     *
     * @param scannedRows 累计扫描行数
     * @param updatedRows 实际重加密或回填盲索引的更新行数
     * @param batches 执行批次数
     * @param lastCursor 最后一个处理批次的末尾主键值
     */
    public record ReencryptionResult(long scannedRows, long updatedRows, int batches, Object lastCursor) {
    }

    private record RowSnapshot(Object id, Map<String, String> columns) {
    }

    private record RowMutation(
            Object id,
            List<String> orderedColumnValues,
            List<String> expectedOldEncryptedValues) {
    }
}
