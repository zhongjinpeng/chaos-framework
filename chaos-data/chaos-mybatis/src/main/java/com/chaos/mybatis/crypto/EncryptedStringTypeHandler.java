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
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class EncryptedStringTypeHandler extends BaseTypeHandler<String> {

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, String parameter, JdbcType jdbcType)
            throws SQLException {
        statement.setString(index, FieldEncryptors.current().encrypt(parameter));
    }

    @Override
    public String getNullableResult(ResultSet resultSet, String columnName) throws SQLException {
        return FieldEncryptors.current().decrypt(resultSet.getString(columnName));
    }

    @Override
    public String getNullableResult(ResultSet resultSet, int columnIndex) throws SQLException {
        return FieldEncryptors.current().decrypt(resultSet.getString(columnIndex));
    }

    @Override
    public String getNullableResult(CallableStatement statement, int columnIndex) throws SQLException {
        return FieldEncryptors.current().decrypt(statement.getString(columnIndex));
    }
}
