package com.data.datasource.provider;

import com.data.datasource.DataSourceRegister;
import com.data.datasource.DataSourceTypeDescriptor;
import com.data.metadata.DBType;

/**
 * Apache Avro 数据源 Provider，复用 {@link JdbcDataSourceProvider} 的 JDBC 标准能力。
 */
@DataSourceRegister("avro")
public class AvroDataSourceProvider extends JdbcDataSourceProvider {

    @Override
    protected DataSourceTypeDescriptor descriptor() {
        return descriptorOf(DBType.AVRO);
    }

    /**
     * Avro 非典型写目标且不支持 {@code TRUNCATE}，overwrite 保守使用 {@code DELETE FROM} 清空。
     */
    @Override
    public String clearTableSql(String qualifiedTableName) {
        return "DELETE FROM " + qualifiedTableName;
    }
}
