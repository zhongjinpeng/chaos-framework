package com.chaos.mybatis.crypto;

import com.chaos.core.annotation.Beta;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/**
 * 写入时加密、读取时解密的字符串字段类型处理器。
 *
 * <p>实体字段：{@code @TableField(typeHandler = EncryptedStringTypeHandler.class)}，实体类必须标注
 * {@code @TableName(autoResultMap = true)}，否则查询结果不会解密。Mapper XML 中的 resultMap 与参数同样要显式指定
 * {@code typeHandler}。不注册为全局 String 处理器，只作用于显式声明的字段。</p>
 *
 * <p>列绑定密文（v2）：为字段声明一个子类并在无参构造器里给出表名和列名，写入的密文只能在同一表、列下解密，
 * 防止密文被复制到其他表或其他列后照常解密（不绑定行：同一列内复制到另一行仍可解密）；存量 v1 密文仍可读取，
 * 下次写入时转为 v2（因此 v1 数据迁移完成前，向该列贴入任意 v1 密文同样能解密）：</p>
 * <pre>{@code
 * public class UserPhoneTypeHandler extends EncryptedStringTypeHandler {
 *     public UserPhoneTypeHandler() {
 *         super("t_user", "phone");
 *     }
 * }
 * }</pre>
 * <p>{@code FieldReencryptionService} 按 {@code ReencryptionSpec} 的表名和列名处理 v2 密文，表名列名需与这里一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class EncryptedStringTypeHandler extends BaseTypeHandler<String> {

    private final String table;

    private final String column;

    /**
     * 不绑定列的处理器：写入 v1 密文。
     */
    public EncryptedStringTypeHandler() {
        this.table = null;
        this.column = null;
    }

    /**
     * 绑定到指定表和列的处理器：写入 v2 密文，读取时校验表名和列名。
     *
     * @param table 表名
     * @param column 列名
     * @since 3.0.0
     */
    protected EncryptedStringTypeHandler(String table, String column) {
        if (table == null || table.isBlank() || column == null || column.isBlank()) {
            throw new IllegalArgumentException("table and column must not be blank");
        }
        this.table = table;
        this.column = column;
    }

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, String parameter, JdbcType jdbcType)
            throws SQLException {
        FieldEncryptor encryptor = FieldEncryptors.current();
        statement.setString(index,
                table == null ? encryptor.encrypt(parameter) : encryptor.encrypt(parameter, table, column));
    }

    private String decrypt(String stored) {
        FieldEncryptor encryptor = FieldEncryptors.current();
        return table == null ? encryptor.decrypt(stored) : encryptor.decrypt(stored, table, column);
    }

    @Override
    public String getNullableResult(ResultSet resultSet, String columnName) throws SQLException {
        return decrypt(resultSet.getString(columnName));
    }

    @Override
    public String getNullableResult(ResultSet resultSet, int columnIndex) throws SQLException {
        return decrypt(resultSet.getString(columnIndex));
    }

    @Override
    public String getNullableResult(CallableStatement statement, int columnIndex) throws SQLException {
        return decrypt(statement.getString(columnIndex));
    }
}
