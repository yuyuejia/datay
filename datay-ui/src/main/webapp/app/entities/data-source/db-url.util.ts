import { findDbType } from './db-types';

export type UrlMode = 'simple' | 'custom';

export type OracleIdentifierType = 'service' | 'sid';

export interface SimpleUrlFields {
  hostname: string;
  port: string;
  database: string;
  /** 可选 Schema（Trino 等 catalog/schema 通过 URL 路径表达的数据源使用） */
  schema?: string;
  oracleIdentifierType?: OracleIdentifierType;
}

// 数据库 scheme 可能包含连字符（如 TDengine 的 TAOS-WS / TAOS-RS）
const NETWORK_URL_PATTERN = /^jdbc:[a-z0-9-]+:\/\/([^:/]+)(?::(\d+))?(?:\/([^?]*))?/i;
const SQLSERVER_URL_PATTERN = /^jdbc:sqlserver:\/\/([^:;]+)(?::(\d+))?.*?databaseName=([^;]+)/i;
const ORACLE_SERVICE_PATTERN = /^jdbc:oracle:thin:@\/\/([^:/]+)(?::(\d+))?\/(.+)$/i;
const ORACLE_SID_PATTERN = /^jdbc:oracle:thin:@([^:/]+)(?::(\d+))?:(.+)$/i;
const HANA_URL_PATTERN = /^jdbc:sap:\/\/([^:/;]+)(?::(\d+))?/i;
const HANA_DATABASE_PATTERN = /[?&]databaseName=([^&;]*)/i;
const HTTP_URL_PATTERN = /^(https?):\/\/([^:/]+)(?::(\d+))?/i;
const MONGO_URL_PATTERN = /^mongodb(?:\+srv)?:\/\/(?:[^@/]*@)?([^:/?]+)(?::(\d+))?(?:\/([^?]*))?/i;
const REDIS_URL_PATTERN = /^rediss?:\/\/(?:[^@/]*@)?([^:/?]+)(?::(\d+))?(?:\/([^?]*))?/i;
const POLARIS_URL_PATTERN = /^polaris:\/\/([^:/]+)(?::(\d+))?(?:\/([^?]*))?/i;
const MILVUS_URL_PATTERN = /^(?:milvus|https?):\/\/([^:/]+)(?::(\d+))?/i;
const TRINO_URL_PATTERN = /^jdbc:trino:\/\/([^:/]+)(?::(\d+))?(?:\/([^?/]*)(?:\/([^?/]*))?)?/i;
// Hive 的连接参数使用分号分隔，数据库名需要在第一个分号处截断
const HIVE_URL_PATTERN = /^jdbc:hive2:\/\/([^:/;]+)(?::(\d+))?(?:\/([^;?]*))?/i;
// GBase 8s 的数据库名在第一个冒号或分号处截断，后续为 GBASEDBTSERVER 等连接参数
const GBASE8S_URL_PATTERN = /^jdbc:gbasedbt-sqli:\/\/([^:/;?]+)(?::(\d+))?(?:\/([^:;?]*))?/i;
// GBase 8s 去掉连接参数后的基础 URL
const GBASE8S_BASE_PATTERN = /^(jdbc:gbasedbt-sqli:\/\/[^/:;]+(?::\d+)?(?:\/[^:;?]*)?)/i;

const isNetworkType = (type: string): boolean => {
  const normalized = (type ?? '').toUpperCase();
  return normalized !== 'DUCKDB' && normalized !== 'DUCKLAKE';
};

/**
 * 根据数据库类型和简易模式字段生成 JDBC URL。
 * 字段为空时保留占位符，与原有 updateUrl 行为保持一致。
 */
export function buildSimpleUrl(type: string, fields: SimpleUrlFields, version?: string | null): string {
  const host = fields.hostname || '{host}';
  const port = fields.port || '{port}';
  const database = fields.database || '{database}';
  const normalizedType = (type ?? '').toUpperCase();

  if (normalizedType === 'ORACLE') {
    return fields.oracleIdentifierType === 'sid'
      ? `jdbc:oracle:thin:@${host}:${port}:${database}`
      : `jdbc:oracle:thin:@//${host}:${port}/${database}`;
  }

  if (normalizedType === 'ELASTICSEARCH' || normalizedType === 'INFLUXDB') {
    return `http://${fields.hostname || '{host}'}:${fields.port || '{port}'}`;
  }

  if (normalizedType === 'REDIS') {
    return `redis://${fields.hostname || '{host}'}:${fields.port || '{port}'}`;
  }

  if (normalizedType === 'MILVUS') {
    return `milvus://${fields.hostname || '{host}'}:${fields.port || '{port}'}`;
  }

  // Trino：路径为 catalog[/schema]
  if (normalizedType === 'TRINO') {
    const schema = fields.schema?.trim();
    return `jdbc:trino://${host}:${port}/${database}${schema ? `/${schema}` : ''}`;
  }

  const dbType = findDbType(type);
  if (!dbType || !dbType.jdbcUrlTemplate) return '';

  let url = dbType.jdbcUrlTemplate
    .replace(/{host}/g, host)
    .replace(/{port}/g, port)
    .replace(/{database}/g, database);

  if (normalizedType === 'MYSQL' && version) {
    if (version.startsWith('5.')) {
      url = url.replace('serverTimezone=Asia/Shanghai', 'serverTimezone=UTC');
      if (!url.includes('useSSL=')) {
        url += '&useSSL=false';
      }
    } else if (!url.includes('useSSL=')) {
      url += '&useSSL=true';
    }
  }

  return url;
}

/**
 * 尝试从 JDBC URL 中解析出简易模式字段，无法识别时返回 null。
 */
/**
 * 解析 Quack 远程连接地址（quack:host:port 或 quack://host:port）。
 */
export function parseQuackUrl(url?: string | null): SimpleUrlFields | null {
  if (!url) return null;
  const match = /^quack:(?:\/\/)?([^:/?#]+)(?::(\d+))?/i.exec(url.trim());
  if (!match) return null;
  return { hostname: match[1], port: match[2] ?? '', database: '' };
}

/**
 * 按数据源类型/连接模式解析地址字段。
 */
export function parseConnectionModeUrl(type: string, url?: string | null, mode?: string): SimpleUrlFields | null {
  if (mode === 'quack' || (type ?? '').toUpperCase() === 'DUCKDB') {
    return parseQuackUrl(url);
  }
  return parseSimpleUrl(type, url);
}

export function parseSimpleUrl(type: string, url?: string | null): SimpleUrlFields | null {
  if (!url || !isNetworkType(type)) return null;

  const normalizedType = (type ?? '').toUpperCase();

  if (normalizedType === 'HANA') {
    const match = HANA_URL_PATTERN.exec(url);
    if (!match) return null;
    const databaseMatch = HANA_DATABASE_PATTERN.exec(url);
    return {
      hostname: match[1],
      port: match[2] ?? '',
      database: databaseMatch ? decodeURIComponent(databaseMatch[1]) : '',
    };
  }

  if (normalizedType === 'ORACLE') {
    const serviceMatch = ORACLE_SERVICE_PATTERN.exec(url);
    if (serviceMatch) {
      return {
        hostname: serviceMatch[1],
        port: serviceMatch[2] ?? '',
        database: serviceMatch[3],
        oracleIdentifierType: 'service',
      };
    }
    const sidMatch = ORACLE_SID_PATTERN.exec(url);
    if (sidMatch) {
      return {
        hostname: sidMatch[1],
        port: sidMatch[2] ?? '',
        database: sidMatch[3],
        oracleIdentifierType: 'sid',
      };
    }
    return null;
  }

  if (normalizedType === 'SQLSERVER') {
    const match = SQLSERVER_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[1], port: match[2] ?? '', database: match[3] };
  }

  if (normalizedType === 'ELASTICSEARCH' || normalizedType === 'INFLUXDB') {
    const match = HTTP_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[2], port: match[3] ?? '', database: '' };
  }

  if (normalizedType === 'MONGODB') {
    const match = MONGO_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[1], port: match[2] ?? '', database: match[3] ?? '' };
  }

  if (normalizedType === 'REDIS') {
    const match = REDIS_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[1], port: match[2] ?? '', database: match[3] ?? '' };
  }

  if (normalizedType === 'MILVUS') {
    const match = MILVUS_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[1], port: match[2] ?? '', database: '' };
  }

  if (normalizedType === 'POLARIS') {
    const match = POLARIS_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[1], port: match[2] ?? '', database: match[3] ?? '' };
  }

  if (normalizedType === 'TRINO') {
    const match = TRINO_URL_PATTERN.exec(url);
    if (!match) return null;
    const schema = match[4]?.trim();
    return {
      hostname: match[1],
      port: match[2] ?? '',
      database: match[3] ?? '',
      ...(schema ? { schema } : {}),
    };
  }

  if (normalizedType === 'HIVE') {
    const match = HIVE_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[1], port: match[2] ?? '', database: match[3] ?? '' };
  }

  if (normalizedType === 'GBASE8S') {
    const match = GBASE8S_URL_PATTERN.exec(url);
    if (!match) return null;
    return { hostname: match[1], port: match[2] ?? '', database: match[3] ?? '' };
  }

  const match = NETWORK_URL_PATTERN.exec(url);
  if (!match) return null;
  return { hostname: match[1], port: match[2] ?? '', database: match[3] ?? '' };
}

/**
 * 把配置了 {@link DbType.extraParamsInUrl} 的扩展参数拼接到 JDBC URL。
 *
 * <p>例如 GBase 8s 会生成
 * {@code jdbc:gbasedbt-sqli://host:9088/db:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8}。
 * 函数会先移除 URL 中已有的连接参数，保证重复调用不会产生重复参数。</p>
 */
export function appendExtraParamsToUrl(type: string, url: string, params?: Record<string, string> | null): string {
  const config = findDbType(type)?.extraParamsInUrl;
  if (!url || !config) return url;
  const normalizedType = (type ?? '').toUpperCase();
  const base = normalizedType === 'GBASE8S' ? (GBASE8S_BASE_PATTERN.exec(url)?.[1] ?? url) : url;
  const entries = Object.entries(params ?? {}).filter(
    ([key, value]) => !!key && value !== null && value !== undefined && String(value).trim() !== '',
  );
  if (entries.length === 0) return base;
  return (
    base + entries.map(([key, value], index) => `${index === 0 ? config.prefix : config.separator}${key}=${String(value).trim()}`).join('')
  );
}

/**
 * 从 JDBC URL 中解析 {@link DbType.extraParamsInUrl} 配置的扩展参数。
 * 未配置或无法识别时返回空对象。
 */
export function parseExtraParamsFromUrl(type: string, url?: string | null): Record<string, string> {
  const config = findDbType(type)?.extraParamsInUrl;
  if (!url || !config) return {};
  const normalizedType = (type ?? '').toUpperCase();
  if (normalizedType !== 'GBASE8S') return {};
  const match = /^jdbc:gbasedbt-sqli:\/\/[^/:;]+(?::\d+)?(?:\/[^:;?]*)?(.*)$/i.exec(url);
  let tail = match?.[1] ?? '';
  if (!tail) return {};
  const separator = tail.startsWith('?') ? '&' : config.separator;
  tail = tail.replace(/^[:;?]/, '');
  const result: Record<string, string> = {};
  tail.split(separator).forEach(pair => {
    const index = pair.indexOf('=');
    if (index <= 0) return;
    const key = pair.slice(0, index).trim();
    const value = pair.slice(index + 1).trim();
    if (key) result[key] = value;
  });
  return result;
}

export { isNetworkType };

export interface UrlTemplateValues {
  host?: string;
  port?: string;
  database?: string;
  file?: string;
}

/**
 * 按模板生成 JDBC URL，支持 {host} {port} {database} {file} 占位符。
 * {port} 与 {database} 为空时连同其前置分隔符一并移除（可选段），
 * 便于表达如 `quack:{host}:{port}` 这类端口可省略的地址。
 */
export function renderUrlTemplate(template: string, values: UrlTemplateValues): string {
  return template
    .replace(/[:/]?\{(port|database)\}/gi, (match, key: string) => {
      const value = values[key as keyof UrlTemplateValues];
      return value ? match.replace(/\{(\w+)\}/, String(value)) : '';
    })
    .replace(/\{(host|file)\}/gi, (_match, key: string) => values[key as keyof UrlTemplateValues] ?? '');
}
