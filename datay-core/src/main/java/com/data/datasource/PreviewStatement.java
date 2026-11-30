package com.data.datasource;

/**
 * 数据源生成的模型预览语句。
 *
 * <p>不同数据库的标识符引用、catalog/schema 限定以及行数限制语法不同，由各
 * {@link DataSourceProvider} 负责生成，上层只负责执行并展示。</p>
 *
 * @param sql   可直接执行的只读查询语句
 * @param table 对外展示的物理表名（未加引号）
 */
public record PreviewStatement(String sql, String table) {}
