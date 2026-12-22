import { describe, expect, it } from 'vitest';

import { mergeDataSourceTypeDescriptors } from '@/entities/data-source/db-types';
import { getSqlDialect, getSqlEditorDialect, getSqlFormatterDialect, qualifiedTableName, tableReferenceForDataSource } from './sql-dialect';

describe('getSqlDialect', () => {
  it('SQL Server 使用方括号并生成 SELECT TOP 语句', () => {
    const dialect = getSqlDialect('SQLSERVER');
    expect(dialect.quote('dbo')).toBe('[dbo]');
    expect(dialect.limit('SELECT * FROM [dbo].[customers]', 100)).toBe('SELECT TOP 100 * FROM [dbo].[customers];');
  });

  it('兼容 Mssql / SQL_SERVER 类型别名', () => {
    expect(getSqlDialect('MSSQL').limit('SELECT * FROM t', 10)).toBe('SELECT TOP 10 * FROM t;');
    expect(getSqlDialect('SQL_SERVER').limit('select * from t', 10)).toBe('SELECT TOP 10 * from t;');
  });

  it('MySQL 使用反引号并追加 LIMIT', () => {
    const dialect = getSqlDialect('MYSQL');
    expect(dialect.quote('t')).toBe('`t`');
    expect(dialect.limit('SELECT * FROM `db`.`t`', 100)).toBe('SELECT * FROM `db`.`t` LIMIT 100;');
  });

  it('Hive 使用反引号并追加 LIMIT', () => {
    const dialect = getSqlDialect('HIVE');
    expect(dialect.quote('t')).toBe('`t`');
    expect(dialect.limit('SELECT * FROM `db`.`t`', 100)).toBe('SELECT * FROM `db`.`t` LIMIT 100;');
  });

  it('IoTDB 树模型按路径段引用并追加 LIMIT', () => {
    const dialect = getSqlDialect('IOTDB_TREE');
    expect(dialect.quote('root.sg')).toBe('`root`.`sg`');
    expect(dialect.quote('d1')).toBe('`d1`');
    expect(dialect.limit('SELECT * FROM `root`.`sg`.`d1`', 10)).toBe(
      'SELECT * FROM `root`.`sg`.`d1` LIMIT 10;',
    );
  });

  it('Oracle 使用 FETCH FIRST', () => {
    expect(getSqlDialect('ORACLE').limit('SELECT * FROM "T"', 50)).toBe('SELECT * FROM "T" FETCH FIRST 50 ROWS ONLY;');
  });

  it('GBase 8s 使用 SELECT FIRST', () => {
    const dialect = getSqlDialect('GBASE8S');
    expect(dialect.quote('t')).toBe('"t"');
    expect(dialect.limit('SELECT * FROM "owner"."t"', 50)).toBe('SELECT FIRST 50 * FROM "owner"."t";');
    expect(dialect.limit('with x as (select 1) select * from x', 5)).toBe(
      'SELECT FIRST 5 * FROM (with x as (select 1) select * from x) gbase8s_dt;',
    );
  });

  it('PostgreSQL / DuckDB 使用双引号并追加 LIMIT', () => {
    const dialect = getSqlDialect('POSTGRESQL');
    expect(dialect.quote('public')).toBe('"public"');
    expect(dialect.limit('SELECT * FROM "public"."t"', 20)).toBe('SELECT * FROM "public"."t" LIMIT 20;');
    expect(getSqlDialect('DUCKDB').limit('SELECT * FROM t', 20)).toBe('SELECT * FROM t LIMIT 20;');
  });
});

describe('getSqlEditorDialect', () => {
  it('按数据源类型返回编辑器方言', () => {
    expect(getSqlEditorDialect('MYSQL')).toBe('mysql');
    expect(getSqlEditorDialect('MARIADB')).toBe('mariadb');
    expect(getSqlEditorDialect('DUCKDB')).toBe('duckdb');
    expect(getSqlEditorDialect('POSTGRESQL')).toBe('postgresql');
    expect(getSqlEditorDialect('SQLSERVER')).toBe('transactsql');
    expect(getSqlEditorDialect('ORACLE')).toBe('plsql');
    expect(getSqlEditorDialect('HIVE')).toBe('hive');
    expect(getSqlEditorDialect('GBASE8S')).toBe('sql');
    expect(getSqlEditorDialect('')).toBe('sql');
  });

  it('优先使用后端 descriptor 声明的新类型方言', () => {
    mergeDataSourceTypeDescriptors([
      {
        type: 'EXTDB',
        displayName: 'External DB',
        jdbc: true,
        jdbcUrlTemplate: 'jdbc:extdb://{host}:{port}/{database}',
        supportedVersions: [],
        defaultPort: '',
        categories: ['relational'],
        sqlDialect: 'mysql',
        sqlFormatterDialect: 'clickhouse',
      },
    ]);

    expect(getSqlEditorDialect('EXTDB')).toBe('mysql');
    expect(getSqlDialect('EXTDB').quote('t')).toBe('`t`');
    expect(getSqlFormatterDialect('EXTDB')).toBe('clickhouse');
  });
});

describe('qualifiedTableName', () => {
  const dialect = getSqlDialect('CLICKHOUSE');

  it('catalog 与 schema 相同时只保留一段，避免 ClickHouse 三段表名', () => {
    expect(qualifiedTableName(dialect.quote, 'default', 'default', 'ch_types')).toBe('`default`.`ch_types`');
  });

  it('catalog 与 schema 不同时保留完整限定名', () => {
    expect(qualifiedTableName(dialect.quote, 'warehouse', 'public', 'orders')).toBe('`warehouse`.`public`.`orders`');
  });

  it('仅有 schema 时生成两段表名', () => {
    expect(qualifiedTableName(dialect.quote, undefined, 'default', 'ch_types')).toBe('`default`.`ch_types`');
  });
});

describe('tableReferenceForDataSource', () => {
  it('InfluxDB 只引用 measurement 本身，不拼接数据库/Schema 限定', () => {
    const dialect = getSqlDialect('INFLUXDB');
    expect(tableReferenceForDataSource('INFLUXDB', dialect.quote, 'public', 'iot_demo', 'cpu')).toBe('"cpu"');
    expect(tableReferenceForDataSource('influxdb', dialect.quote, undefined, 'iot_demo', 'cpu')).toBe('"cpu"');
  });

  it('其他数据库继续按 catalog/schema/table 生成限定表名', () => {
    const dialect = getSqlDialect('MYSQL');
    expect(tableReferenceForDataSource('MYSQL', dialect.quote, undefined, 'quickstart', 'orders')).toBe(
      '`quickstart`.`orders`',
    );
  });
});
