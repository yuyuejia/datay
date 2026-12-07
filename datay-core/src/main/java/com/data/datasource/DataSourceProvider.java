package com.data.datasource;

import com.data.job.DatasourceInfo;
import com.data.metadata.TypeConverter;
import java.util.List;

/**
 * 数据源提供者 SPI。
 *
 * <p>每一种数据源通过实现本接口进行扩展：
 * <ul>
 *   <li>JDBC 家族由 {@code JdbcDataSourceProvider} 统一实现，覆盖 {@code DBType} 中所有关系型数据库；</li>
 *   <li>非 JDBC 数据源（如 Elasticsearch）实现各自的 provider，无需依赖 JDBC。</li>
 * </ul>
 *
 * <p>实现类需标注 {@link DataSourceRegister}，启动时由 {@link DataSourceProviderFactory}
 * 扫描 {@code com.data.datasource.provider} 包自动发现注册。
 */
public interface DataSourceProvider {

    /**
     * provider 唯一标识，如 {@code jdbc}、{@code elasticsearch}。
     */
    String providerId();

    /**
     * 该 provider 负责的数据源类型描述列表。一个 provider 可覆盖多个类型（如 JDBC 家族）。
     */
    List<DataSourceTypeDescriptor> descriptors();

    /**
     * 是否负责处理指定数据源类型（不区分大小写）。
     */
    boolean supports(String type);

    /**
     * 是否负责处理指定连接地址。默认否，JDBC Provider 按 URL 前缀识别，供无显式类型的场景
     * （如仅持有 {@link java.sql.Connection} 时）解析到对应 Provider。
     */
    default boolean supportsUrl(String url) {
        return false;
    }

    /**
     * 建立与该数据源的连接。
     */
    DataSourceConnection connect(DatasourceInfo info) throws Exception;

    /**
     * 构建模型物理表预览语句。
     *
     * <p>标识符引用、catalog/schema 限定、行数限制语法等数据库差异全部由具体 provider 实现，
     * 调用方无需感知数据库类型。默认实现表示该数据源不支持模型预览。</p>
     *
     * @param info   数据源配置
     * @param schema 模型绑定的 schema，可为 {@code null}
     * @param table  物理表名
     * @param limit  最大返回行数
     * @return 预览 SQL 与对外展示的表名
     */
    default PreviewStatement buildPreviewStatement(DatasourceInfo info, String schema, String table, int limit) {
        throw new UnsupportedOperationException("当前数据源不支持模型预览: " + providerId());
    }

    /**
     * 返回该类型对应的方言（DDL / 写 SQL 生成器）；无方言时返回 {@code null}。
     */
    default TypeConverter typeConverter(String type) {
        return null;
    }

    /**
     * 由 Provider 主动贡献的方言转换器。注册 Provider 时会按它声明的所有类型自动注册，
     * 新增数据源无需再修改 {@code DatabaseConverter} 的中心注册表。
     *
     * <p>默认不贡献；需要独立方言的 Provider 覆写本方法。复用已有方言时仍可通过
     * {@link #typeConverter(String)} 返回共享转换器。</p>
     */
    default TypeConverter createTypeConverter() {
        return null;
    }

    /**
     * 从连接地址解析主机、端口、库名等信息。默认返回 {@code null}，表示由通用解析逻辑处理。
     *
     * <p>URL 格式简单的数据源无需覆写：{@code JdbcDataSourceProvider} 会基于
     * {@link DataSourceTypeDescriptor#getJdbcUrlTemplate()} 做模板化解析。只有 Oracle SID、
     * SQL Server {@code databaseName} 等特殊格式才需要覆写。</p>
     *
     * @param info 原始数据源配置
     * @return 解析结果；返回 {@code null} 表示未处理
     */
    default DatasourceInfo parseConnectionUrl(DatasourceInfo info) {
        return null;
    }

    /**
     * 注册优先级，值越大越优先。企业连接器与内置连接器同类型时，只有显式
     * {@link #override()} 为 {@code true} 才允许覆盖。
     */
    default int priority() {
        return 0;
    }

    /**
     * 是否允许覆盖同类型 Provider。默认禁止，避免企业插件静默替换社区连接器。
     */
    default boolean override() {
        return false;
    }

    /**
     * Provider 来源标识，用于诊断和冲突日志，例如 builtin / enterprise / plugin。
     */
    default String source() {
        return "builtin";
    }
}
