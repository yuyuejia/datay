import { findDbType } from '@/entities/data-source/db-types';

/**
 * 各数据库方言的 SQL 生成辅助。
 *
 * <p>不同数据库的标识符引用与行数限制语法差异较大：
 * <ul>
 *   <li>MySQL / TiDB / Doris / ClickHouse：反引号 + {@code LIMIT n}</li>
 *   <li>SQL Server：方括号 + {@code SELECT TOP n}</li>
 *   <li>Oracle：双引号 + {@code FETCH FIRST n ROWS ONLY}</li>
 *   <li>GBase 8s：双引号 + {@code SELECT FIRST n}</li>
 *   <li>PostgreSQL / DuckDB 等：双引号 + {@code LIMIT n}</li>
 * </ul>
 *
 * <p>新数据源可在后端 descriptor 中声明 {@code sqlDialect} / {@code sqlFormatterDialect}，
 * 前端通过 {@code /api/data-sources/types} 动态获取，无需再修改下面的类型列表。
 */
export interface SqlDialect {
  /** 引用标识符（表名、字段名、schema 名）。 */
  quote: (identifier: string) => string;
  /** 为查询语句追加行数限制。 */
  limit: (baseSql: string, limit: number) => string;
}

/**
 * 组装限定表名。
 *
 * <p>部分数据源会把同一个命名空间同时暴露为 catalog 和 schema（例如 ClickHouse 把 database
 * 同时作为 catalog 与 schema），此时只能生成 {@code database.table}，不能生成三段
 * {@code catalog.schema.table}，否则 ClickHouse 会把第三段解析成表名的一部分并报语法错误。</p>
 *
 * @param quote   标识符引用方法
 * @param catalog catalog / database 名，可为空
 * @param schema  schema 名，可为空；与 catalog 相同则忽略
 * @param table   表名
 */
export function qualifiedTableName(
  quote: (identifier: string) => string,
  catalog?: string | null,
  schema?: string | null,
  table?: string | null,
): string {
  const parts: string[] = [];
  if (catalog) {
    parts.push(catalog);
  }
  if (schema && (!catalog || schema.toUpperCase() !== catalog.toUpperCase())) {
    parts.push(schema);
  }
  if (table) {
    parts.push(table);
  }
  return parts.map(quote).join('.');
}

/**
 * 按数据源类型组装表引用。
 *
 * <p>InfluxDB（1.x/2.x/3.x）通过请求参数 {@code db} 指定数据库/桶，查询语句中的表名只能是
 * measurement 本身，不能拼接数据库或 schema 限定：在 InfluxDB 3.x 中
 * {@code "iot_demo"."cpu"} 会被解析成不存在的 catalog.schema.table
 * （{@code public.iot_demo.cpu}）。</p>
 *
 * @param type    数据源类型，如 INFLUXDB、MYSQL、POSTGRESQL
 * @param quote   标识符引用方法
 * @param catalog catalog / database 名，可为空
 * @param schema  schema 名，可为空
 * @param table   表名
 */
export function tableReferenceForDataSource(
  type: string | null | undefined,
  quote: (identifier: string) => string,
  catalog?: string | null,
  schema?: string | null,
  table?: string | null,
): string {
  if ((type || '').toUpperCase().includes('INFLUX')) {
    return qualifiedTableName(quote, undefined, undefined, table);
  }
  return qualifiedTableName(quote, catalog, schema, table);
}

const BACKTICK_TYPES = ['MYSQL', 'TIDB', 'DORIS', 'CLICKHOUSE', 'TDENGINE', 'HIVE'];
const BRACKET_TYPES = ['SQLSERVER', 'SQL_SERVER', 'MSSQL'];

/** SQL 编辑器支持的方言标识。 */
export type SqlEditorDialect = 'duckdb' | 'hive' | 'mariadb' | 'mysql' | 'plsql' | 'postgresql' | 'sql' | 'transactsql';

/**
 * 根据数据源类型返回 SQL 编辑器的方言，用于关键字高亮与格式化。
 *
 * @param type 数据源类型，如 SQLSERVER、MYSQL、POSTGRESQL、DUCKDB、ORACLE
 */
export function getSqlEditorDialect(type?: string | null): SqlEditorDialect {
  const configured = findDbType(type)?.sqlDialect;
  if (configured) {
    return configured as SqlEditorDialect;
  }
  const normalized = (type || '').toUpperCase();
  if (normalized.includes('MARIADB')) {
    return 'mariadb';
  }
  if (normalized.includes('HIVE')) {
    return 'hive';
  }
  if (BACKTICK_TYPES.some(t => normalized.includes(t))) {
    return 'mysql';
  }
  if (normalized.includes('DUCKDB') || normalized.includes('DUCKLAKE')) {
    return 'duckdb';
  }
  if (
    normalized.includes('POSTGRES') ||
    normalized.includes('POLARIS') ||
    normalized.includes('GREENPLUM') ||
    normalized.includes('YMATRIX') ||
    normalized.includes('KINGBASE') ||
    normalized.includes('TRINO') ||
    normalized.includes('VERTICA')
  ) {
    return 'postgresql';
  }
  if (BRACKET_TYPES.some(t => normalized.includes(t))) {
    return 'transactsql';
  }
  if (normalized.includes('ORACLE')) {
    return 'plsql';
  }
  return 'sql';
}

/**
 * 根据数据源类型返回 sql-formatter 使用的语言。
 *
 * <p>优先使用 descriptor 的 {@code sqlFormatterDialect}，否则按编辑器方言推导。</p>
 */
export function getSqlFormatterDialect(type?: string | null): string {
  const configured = findDbType(type)?.sqlFormatterDialect;
  if (configured) {
    return configured;
  }
  const normalized = (type || '').toUpperCase();
  if (normalized.includes('CLICKHOUSE')) {
    return 'clickhouse';
  }
  switch (getSqlEditorDialect(type)) {
    case 'hive':
      return 'hive';
    case 'mysql':
    case 'mariadb':
      return 'mysql';
    case 'transactsql':
      return 'transactsql';
    case 'plsql':
      return 'plsql';
    default:
      return 'postgresql';
  }
}

/**
 * 根据数据源类型返回对应的方言辅助方法。
 *
 * @param type 数据源类型，如 SQLSERVER、MYSQL、POSTGRESQL、ORACLE
 */
export function getSqlDialect(type?: string | null): SqlDialect {
  const editorDialect = getSqlEditorDialect(type);
  const isBacktick = editorDialect === 'mysql' || editorDialect === 'mariadb' || editorDialect === 'hive';
  const isBracket = editorDialect === 'transactsql';
  const isOracle = editorDialect === 'plsql';
  const isGbase8s = (type || '').toUpperCase().includes('GBASE8S');
  const isIotdbTree = (type || '').toUpperCase().includes('IOTDB_TREE');

  return {
    quote: (identifier: string) => {
      if (isIotdbTree) {
        // IoTDB 树模型以点号分隔路径，每个路径段分别用反引号引用
        return identifier
          .split('.')
          .map(part => `\`${part.replace(/`/g, '``')}\``)
          .join('.');
      }
      if (isBacktick) return `\`${identifier}\``;
      if (isBracket) return `[${identifier}]`;
      return `"${identifier}"`;
    },
    limit: (baseSql: string, limit: number) => {
      if (isGbase8s) {
        // GBase 8s 不支持 LIMIT，使用 SELECT FIRST n
        if (/^\s*SELECT\s+/i.test(baseSql)) {
          return `${baseSql.replace(/^\s*SELECT\s+/i, `SELECT FIRST ${limit} `)};`;
        }
        return `SELECT FIRST ${limit} * FROM (${baseSql}) gbase8s_dt;`;
      }
      if (isOracle) {
        return `${baseSql} FETCH FIRST ${limit} ROWS ONLY;`;
      }
      if (isBracket) {
        // SQL Server 不支持 LIMIT，需要使用 SELECT TOP n；需插到 SELECT 之后
        return `${baseSql.replace(/^\s*SELECT\s+/i, `SELECT TOP ${limit} `)};`;
      }
      return `${baseSql} LIMIT ${limit};`;
    },
  };
}
