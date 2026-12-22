import { shallowReactive } from 'vue';
import axios from 'axios';

export interface ExtraParamDef {
  key: string;
  label: string;
  required: boolean;
  defaultValue?: string;
  description?: string;
}

export interface ConnectionModeDef {
  value: string;
  label: string;
  description?: string;
  defaultPort?: string;
  extraParamsTemplate?: ExtraParamDef[];
  /** 该模式通过「主机/端口」连接 */
  network?: boolean;
  /** 主机字段标签（默认「IP/主机」） */
  hostLabel?: string;
  /** 该模式使用「本地文件路径」输入 */
  file?: boolean;
  /** 该模式 URL 生成模板，占位符：{host} {port} {database} {file} */
  urlTemplate?: string;
  /** 用于从已有 URL 反推当前模式的前缀 */
  urlPrefix?: string;
}

export interface IdentifierTypeDef {
  value: string;
  label: string;
}

/**
 * 数据源分类标签。一个数据源可同时属于多个分类（如 ClickHouse 同时属于关系型数据库和分析型数据库）。
 */
export const DB_TYPE_CATEGORY = {
  ALL: 'all',
  RELATIONAL: 'relational',
  ANALYTICAL: 'analytical',
  LIGHTWEIGHT: 'lightweight',
  TIMESERIES: 'timeseries',
  DOCUMENT: 'document',
  VECTOR: 'vector',
  LAKEHOUSE: 'lakehouse',
  OTHER: 'other',
} as const;

export type DbTypeCategoryValue = (typeof DB_TYPE_CATEGORY)[keyof typeof DB_TYPE_CATEGORY];

export interface DbTypeCategory {
  value: DbTypeCategoryValue;
  label: string;
}

/** 新增数据源时的分类过滤标签，第一项固定为「全部」。 */
export const dbTypeCategories: DbTypeCategory[] = [
  { value: DB_TYPE_CATEGORY.ALL, label: '全部' },
  { value: DB_TYPE_CATEGORY.RELATIONAL, label: '关系型数据库' },
  { value: DB_TYPE_CATEGORY.ANALYTICAL, label: '分析型数据库' },
  { value: DB_TYPE_CATEGORY.LIGHTWEIGHT, label: '轻量数据库' },
  { value: DB_TYPE_CATEGORY.TIMESERIES, label: '时序数据库' },
  { value: DB_TYPE_CATEGORY.DOCUMENT, label: '文档检索' },
  { value: DB_TYPE_CATEGORY.VECTOR, label: '向量数据库' },
  { value: DB_TYPE_CATEGORY.LAKEHOUSE, label: '数据湖' },
  { value: DB_TYPE_CATEGORY.OTHER, label: '其他' },
];

export interface DbType {
  name: string;
  displayName: string;
  jdbcUrlTemplate: string;
  supportedVersions: string[];
  defaultPort: string;
  image?: string;
  icon?: string;
  /** 分类标签，用于新增数据源时的类型过滤 */
  tags?: DbTypeCategoryValue[];

  // ---------------- 声明式表单/连接能力配置 ----------------
  // 通过下面的开关控制表单展示哪些字段与保存行为，新增数据源类型只需配置，
  // 无需在组件里书写 `type === 'XXX'` 之类的判断。
  /** 网络型数据库：显示主机/端口与「简易/自定义」URL 模式切换。默认 true */
  network?: boolean;
  /** 需要用户名/密码。默认 true */
  credentials?: boolean;
  /** 用户名/密码为可选（如 MongoDB 允许无认证），填写凭据时不缺省校验。默认 false */
  credentialsOptional?: boolean;
  /** 显示并保存「默认 Schema」。默认 false */
  schemaEnabled?: boolean;
  /** 简易模式下显示「数据库名」。默认 true */
  databaseEnabled?: boolean;
  /** 数据库名字段的标签（默认「数据库名」），如 Polaris 使用 Warehouse */
  databaseLabel?: string;
  /** 数据库名输入框旁的连接标识类型（如 Oracle 服务名/SID） */
  identifierTypes?: IdentifierTypeDef[];
  /** 是否在表单中展示版本选择下拉（仅对需要显式区分协议版本的类型开放，如 InfluxDB） */
  showVersionSelector?: boolean;
  /**
   * 扩展参数是否需要自动拼接到 JDBC URL。
   * prefix 为第一个参数前的分隔符，separator 为后续参数分隔符（如 GBase 8s 的 `:` + `;`）。
   */
  extraParamsInUrl?: { prefix: string; separator: string };
  /** 保存时清空用户名/密码 */
  clearCredentialsOnSave?: boolean;
  /** 保存时清空数据库名与 Schema */
  clearDatabaseOnSave?: boolean;
  /** 保存时清空默认 Schema */
  clearSchemaOnSave?: boolean;
  /** 未启用 Schema 时，用用户名（大写）作为默认 Schema（Oracle 习惯） */
  schemaFromUsername?: boolean;

  extraParamsTemplate?: ExtraParamDef[];
  connectionModes?: ConnectionModeDef[];
  defaultConnectionMode?: string;
  /** 该类型是否为 JDBC 数据源（决定是否展示 JDBC 驱动上传入口）。默认 true */
  jdbc?: boolean;
  /** 表目录是否按 catalog/schema 两级展示（DuckDB / Trino / Polaris 等）。默认 false */
  catalogTree?: boolean;
  /** SQL 编辑器方言；新数据源由后端 descriptor 下发，前端无需再维护类型列表 */
  sqlDialect?: string;
  /** SQL 格式化方言（sql-formatter language）；为空时按 sqlDialect 推导 */
  sqlFormatterDialect?: string;
}

/**
 * DbType 配置在组件中使用的规范化结果（补齐默认值）。
 */
export interface DbFormConfig {
  network: boolean;
  credentials: boolean;
  credentialsOptional: boolean;
  schemaEnabled: boolean;
  databaseEnabled: boolean;
  identifierTypes: IdentifierTypeDef[];
  clearCredentialsOnSave: boolean;
  clearDatabaseOnSave: boolean;
  clearSchemaOnSave: boolean;
  schemaFromUsername: boolean;
  connectionModes: ConnectionModeDef[];
  defaultConnectionMode?: string;
}

const DEFAULT_FORM_CONFIG: DbFormConfig = {
  network: true,
  credentials: true,
  credentialsOptional: false,
  schemaEnabled: false,
  databaseEnabled: true,
  identifierTypes: [],
  clearCredentialsOnSave: false,
  clearDatabaseOnSave: false,
  clearSchemaOnSave: false,
  schemaFromUsername: false,
  connectionModes: [],
};

/**
 * 按类型标识查找数据源类型配置（大小写不敏感）。
 * 数据源存储的 type 可能大小写不一致（如 MCP 注册传入 "mysql"、界面选择 "MYSQL"），
 * 统一以大小写不敏感方式匹配，避免图标/表单配置丢失。
 */
/**
 * 注册扩展数据源类型。同名类型以扩展配置覆盖平台默认值，便于企业连接器
 * 在不修改平台源码的前提下扩展类型选择器和表单配置。
 */
export function registerDbTypes(types: DbType[] = []): void {
  types.forEach(type => {
    const name = type?.name?.toUpperCase();
    if (!name) return;
    const index = dbTypes.findIndex(item => item.name.toUpperCase() === name);
    if (index >= 0) {
      dbTypes[index] = { ...dbTypes[index], ...type };
    } else {
      dbTypes.push({ ...type });
    }
  });
}

export function findDbType(type?: string | null): DbType | undefined {
  if (!type) return undefined;
  const normalized = type.toUpperCase();
  return dbTypes.find(db => db.name.toUpperCase() === normalized);
}

/**
 * 后端 {@code GET /api/data-sources/types} 返回的数据源类型描述。
 *
 * <p>新增数据源只需要后端 Provider 声明该结构（并可选提供图标），前端不再需要维护
 * 静态类型表；静态表仅作为离线/测试兜底和 UI 覆盖。</p>
 */
export interface DataSourceTypeDescriptorDto {
  type: string;
  displayName?: string;
  jdbc?: boolean;
  supportedVersions?: string[];
  defaultPort?: string;
  driverClassName?: string;
  jdbcUrlTemplate?: string;
  driverPreinstalled?: boolean;
  driverJars?: Record<string, string>;
  category?: string;
  categories?: string[];
  vendor?: string;
  icon?: string;
  sqlDialect?: string;
  sqlFormatterDialect?: string;
  /** 前端表单/展示配置，直接合并到 DbType（network/credentials/schemaEnabled 等）。 */
  ui?: Partial<DbType> & Record<string, unknown>;
  capabilities?: Record<string, unknown>;
  formFields?: unknown[];
}

const JDBC_FALLBACK_ICON = '/content/images/jdbc.svg';
const NON_JDBC_FALLBACK_ICON = '/content/images/sql.svg';

function resolveDbTypeIcon(icon: string | undefined, jdbc: boolean): string {
  if (icon) {
    if (icon.startsWith('/') || /^https?:\/\//i.test(icon)) return icon;
    if (/\.(svg|png|jpe?g|webp)$/i.test(icon)) return `/content/images/${icon}`;
    return `/content/images/${icon}.svg`;
  }
  return jdbc ? JDBC_FALLBACK_ICON : NON_JDBC_FALLBACK_ICON;
}

function descriptorTags(descriptor: DataSourceTypeDescriptorDto): DbTypeCategoryValue[] | undefined {
  const categories = descriptor.categories?.length ? descriptor.categories : descriptor.category ? [descriptor.category] : [];
  const known = new Set<string>(dbTypeCategories.map(item => item.value));
  const tags = categories.filter((tag): tag is DbTypeCategoryValue => known.has(tag));
  return tags.length ? tags : undefined;
}

/**
 * 把后端类型描述合并到 {@link dbTypes}。
 *
 * <p>技术字段（URL 模板、版本、端口、方言）以 descriptor 为准；静态表中的 UI 扩展字段
 * （network、credentials、connectionModes 等）在没有 descriptor 覆盖时保留。新增类型会
 * 自动追加到类型选择器，图标缺省使用通用 JDBC 图标。</p>
 */
export function mergeDataSourceTypeDescriptors(descriptors: DataSourceTypeDescriptorDto[] = []): void {
  descriptors.forEach(descriptor => {
    const name = descriptor?.type?.trim().toUpperCase();
    if (!name) return;
    const index = dbTypes.findIndex(item => item.name.toUpperCase() === name);
    const existing = index >= 0 ? dbTypes[index] : undefined;
    const jdbc = descriptor.jdbc ?? existing?.jdbc ?? true;
    const ui = descriptor.ui ?? {};
    const merged: DbType = {
      ...(existing ?? {}),
      ...(ui as Partial<DbType>),
      name,
      displayName: descriptor.displayName || existing?.displayName || name,
      jdbc,
      jdbcUrlTemplate: descriptor.jdbcUrlTemplate || existing?.jdbcUrlTemplate || '',
      supportedVersions: descriptor.supportedVersions?.length ? descriptor.supportedVersions : (existing?.supportedVersions ?? []),
      defaultPort: descriptor.defaultPort || existing?.defaultPort || '',
      image: existing?.image || resolveDbTypeIcon(descriptor.icon, jdbc),
      tags: descriptorTags(descriptor) ?? existing?.tags,
      sqlDialect: descriptor.sqlDialect || existing?.sqlDialect,
      sqlFormatterDialect: descriptor.sqlFormatterDialect || existing?.sqlFormatterDialect,
    };
    if (index >= 0) {
      dbTypes[index] = merged;
    } else {
      dbTypes.push(merged);
    }
  });
}

let dbTypesLoadPromise: Promise<void> | null = null;

/**
 * 登录后从后端加载数据源类型描述并合并到静态表；只请求一次，失败时保留静态配置。
 */
export function loadDbTypesFromServer(): Promise<void> {
  if (!dbTypesLoadPromise) {
    dbTypesLoadPromise = axios
      .get('api/data-sources/types')
      .then(response => {
        mergeDataSourceTypeDescriptors(Array.isArray(response.data) ? response.data : []);
      })
      .catch(() => {
        // 后端不可用时保留静态配置，数据源页面仍可打开
      });
  }
  return dbTypesLoadPromise;
}

export function resolveDbFormConfig(dbType?: DbType | null): DbFormConfig {
  if (!dbType) return DEFAULT_FORM_CONFIG;
  return {
    network: dbType.network ?? DEFAULT_FORM_CONFIG.network,
    credentials: dbType.credentials ?? DEFAULT_FORM_CONFIG.credentials,
    credentialsOptional: dbType.credentialsOptional ?? DEFAULT_FORM_CONFIG.credentialsOptional,
    schemaEnabled: dbType.schemaEnabled ?? DEFAULT_FORM_CONFIG.schemaEnabled,
    databaseEnabled: dbType.databaseEnabled ?? DEFAULT_FORM_CONFIG.databaseEnabled,
    identifierTypes: dbType.identifierTypes ?? DEFAULT_FORM_CONFIG.identifierTypes,
    clearCredentialsOnSave: dbType.clearCredentialsOnSave ?? DEFAULT_FORM_CONFIG.clearCredentialsOnSave,
    clearDatabaseOnSave: dbType.clearDatabaseOnSave ?? DEFAULT_FORM_CONFIG.clearDatabaseOnSave,
    clearSchemaOnSave: dbType.clearSchemaOnSave ?? DEFAULT_FORM_CONFIG.clearSchemaOnSave,
    schemaFromUsername: dbType.schemaFromUsername ?? DEFAULT_FORM_CONFIG.schemaFromUsername,
    connectionModes: dbType.connectionModes ?? DEFAULT_FORM_CONFIG.connectionModes,
    defaultConnectionMode: dbType.defaultConnectionMode,
  };
}

export const dbTypes: DbType[] = shallowReactive<DbType[]>([
  {
    name: 'MYSQL',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'MySQL',
    jdbcUrlTemplate: 'jdbc:mysql://{host}:{port}/{database}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai',
    supportedVersions: ['5.7', '8.0', '8.1', '8.2', '8.3', '8.4'],
    defaultPort: '3306',
    image: '/content/images/mysql.svg',
  },
  {
    name: 'MARIADB',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'MariaDB',
    jdbcUrlTemplate: 'jdbc:mysql://{host}:{port}/{database}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai',
    supportedVersions: ['10.6', '10.11', '11.4'],
    defaultPort: '3306',
    image: '/content/images/mariadb.svg',
  },
  {
    name: 'STARROCKS',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'StarRocks',
    jdbcUrlTemplate: 'jdbc:mysql://{host}:{port}/{database}',
    supportedVersions: ['2.5', '3.0', '3.1', '3.2'],
    defaultPort: '9030',
    image: '/content/images/starrocks.svg',
  },
  {
    name: 'OCEANBASE',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'OceanBase',
    jdbcUrlTemplate: 'jdbc:mysql://{host}:{port}/{database}',
    supportedVersions: ['3.2', '4.0', '4.2', '4.3'],
    defaultPort: '2881',
    image: '/content/images/oceanbase.png',
  },
  {
    name: 'POLARDB',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'PolarDB',
    jdbcUrlTemplate: 'jdbc:mysql://{host}:{port}/{database}',
    supportedVersions: ['5.6', '5.7', '8.0'],
    defaultPort: '3306',
    image: '/content/images/polardb.png',
  },
  {
    name: 'TIDB',
    tags: [DB_TYPE_CATEGORY.RELATIONAL, DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'TiDB',
    jdbcUrlTemplate: 'jdbc:mysql://{host}:{port}/{database}?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai',
    supportedVersions: ['5.4', '6.1', '6.5', '7.1', '7.5', '8.0'],
    defaultPort: '4000',
    image: '/content/images/tidb.svg',
  },
  {
    name: 'ORACLE',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'Oracle Database',
    jdbcUrlTemplate: 'jdbc:oracle:thin:@//{host}:{port}/{database}',
    supportedVersions: ['11g', '12c', '18c', '19c', '21c', '23c'],
    defaultPort: '1521',
    image: '/content/images/oracle.svg',
    identifierTypes: [
      { value: 'service', label: '服务名 (Service Name)' },
      { value: 'sid', label: 'SID' },
    ],
    schemaFromUsername: true,
  },
  {
    name: 'HANA',
    tags: [DB_TYPE_CATEGORY.RELATIONAL, DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'SAP HANA',
    jdbcUrlTemplate: 'jdbc:sap://{host}:{port}/?databaseName={database}',
    supportedVersions: ['2.22.12', '2.23.10', '2.24.8', '2.25.9'],
    defaultPort: '30015',
    image: '/content/images/hana.svg',
    clearSchemaOnSave: true,
  },
  {
    name: 'TDENGINE',
    tags: [DB_TYPE_CATEGORY.TIMESERIES],
    displayName: 'TDengine',
    // 默认使用 WebSocket 协议；REST（TAOS-RS）与原生（TAOS）可通过“自定义 URL”填写
    jdbcUrlTemplate: 'jdbc:TAOS-WS://{host}:{port}/{database}',
    supportedVersions: ['3.5.2', '3.6.3', '3.8.4', '3.9.2', '3.10.0'],
    defaultPort: '6041',
    image: '/content/images/tdengine.svg',
    // TDengine 无 schema 概念，database 即 catalog
    clearSchemaOnSave: true,
  },
  {
    name: 'POSTGRESQL',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'PostgreSQL',
    jdbcUrlTemplate: 'jdbc:postgresql://{host}:{port}/{database}',
    supportedVersions: ['9.6', '10', '11', '12', '13', '14', '15', '16'],
    defaultPort: '5432',
    image: '/content/images/postgres.svg',
    schemaEnabled: true,
  },
  {
    name: 'GAUSSDB',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'GaussDB',
    jdbcUrlTemplate: 'jdbc:postgresql://{host}:{port}/{database}',
    supportedVersions: ['2.0', '3.0', '5.0', '6.0'],
    defaultPort: '8000',
    image: '/content/images/gaussdb.svg',
    schemaEnabled: true,
  },
  {
    name: 'DM',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: '达梦数据库',
    jdbcUrlTemplate: 'jdbc:dm://{host}:{port}',
    supportedVersions: ['8.1.1.193', '8.1.2.79', '8.1.2.141', '8.1.2.192', '8.1.3.62', '8.1.3.140'],
    defaultPort: '5236',
    image: '/content/images/dm.png',
    databaseEnabled: false,
    clearDatabaseOnSave: true,
  },
  {
    name: 'KINGBASE',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: '人大金仓 KingbaseES',
    jdbcUrlTemplate: 'jdbc:kingbase8://{host}:{port}/{database}',
    supportedVersions: ['V8R3', 'V8R6', 'V9R1'],
    defaultPort: '54321',
    image: '/content/images/kingbase.svg',
    schemaEnabled: true,
  },
  {
    name: 'SQLSERVER',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'Microsoft SQL Server',
    jdbcUrlTemplate: 'jdbc:sqlserver://{host}:{port};databaseName={database}',
    supportedVersions: ['2008', '2012', '2014', '2016', '2017', '2019', '2022'],
    defaultPort: '1433',
    image: '/content/images/sqlserver.svg',
    // SQL Server 以「数据库 + schema」定位表，无需配置默认 Schema；保存时清空该字段
    clearSchemaOnSave: true,
  },
  {
    name: 'DUCKDB',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL, DB_TYPE_CATEGORY.LIGHTWEIGHT],
    displayName: 'DuckDB',
    jdbcUrlTemplate: 'jdbc:duckdb:{database}',
    supportedVersions: ['0.8', '0.9', '1.0'],
    defaultPort: '',
    image: '/content/images/DuckDB.svg',
    // DuckDB 支持 ATTACH 多个 catalog，表树按 catalog/schema 两级展示
    catalogTree: true,
    network: false,
    credentials: false,
    databaseEnabled: false,
    clearCredentialsOnSave: true,
    defaultConnectionMode: 'file',
    connectionModes: [
      {
        value: 'file',
        label: '本地文件',
        description: '连接本地数据库文件，留空表示内存数据库，无需填写主机和端口',
        file: true,
        urlPrefix: 'jdbc:duckdb:',
        urlTemplate: 'jdbc:duckdb:{file}',
      },
      {
        value: 'quack',
        label: 'Quack 协议',
        defaultPort: '9494',
        description: '通过 Quack 远程协议连接 DuckDB 服务',
        network: true,
        hostLabel: '服务地址',
        urlPrefix: 'quack:',
        urlTemplate: 'quack:{host}:{port}',
        extraParamsTemplate: [
          { key: 'quack.token', label: 'Token', required: false, description: 'Quack 服务端认证 Token' },
          {
            key: 'quack.disable_ssl',
            label: 'DISABLE_SSL',
            required: false,
            defaultValue: 'false',
            description: '远程非 localhost 时是否使用明文 HTTP 连接',
          },
        ],
      },
    ],
  },
  {
    name: 'DUCKLAKE',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL, DB_TYPE_CATEGORY.LAKEHOUSE],
    displayName: 'DuckLake',
    jdbcUrlTemplate: 'ducklake:metadata.ducklake',
    supportedVersions: ['0.4'],
    defaultPort: '',
    image: '/content/images/DuckLake.svg',
    catalogTree: true,
    network: false,
    credentials: false,
    databaseEnabled: false,
    clearCredentialsOnSave: true,
    clearDatabaseOnSave: true,
    extraParamsTemplate: [
      { key: 's3.data_path', label: 'Data Path', required: true, description: '数据存储路径，支持本地路径或 s3:// 路径' },
      { key: 's3.key_id', label: 'S3 Key ID', required: false, description: 'S3 访问密钥 ID（s3:// 路径时需要）' },
      { key: 's3.secret', label: 'S3 Secret', required: false, description: 'S3 访问密钥（s3:// 路径时需要）' },
      { key: 's3.endpoint', label: 'S3 Endpoint', required: false, description: 'S3 服务端点，例如 http://minio:9000' },
      { key: 's3.url_style', label: 'S3 URL Style', required: false, defaultValue: 'path', description: 'URL 风格：path 或 vhost' },
      { key: 's3.use_ssl', label: 'S3 Use SSL', required: false, defaultValue: 'false', description: '是否启用 SSL 连接' },
    ],
  },
  {
    name: 'POLARIS',
    tags: [DB_TYPE_CATEGORY.LAKEHOUSE, DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'Apache Polaris',
    jdbcUrlTemplate: 'polaris://{host}:{port}/{database}',
    supportedVersions: ['1.0'],
    defaultPort: '8181',
    image: '/content/images/Polaris.svg',
    catalogTree: true,
    // Iceberg REST Catalog：通过 DuckDB iceberg 扩展读写，用户名/密码为 OAuth2 Client ID / Secret
    network: true,
    credentials: true,
    schemaEnabled: true,
    databaseEnabled: true,
    databaseLabel: 'Warehouse',
    defaultConnectionMode: 'polaris',
    connectionModes: [
      {
        value: 'polaris',
        label: 'Polaris REST',
        description: '连接 Apache Polaris Iceberg REST Catalog，由 DuckDB iceberg 扩展完成读写',
        network: true,
        hostLabel: 'Polaris 地址',
        defaultPort: '8181',
        urlPrefix: 'polaris:',
        urlTemplate: 'polaris://{host}:{port}/{database}',
      },
    ],
    extraParamsTemplate: [
      {
        key: 'polaris.catalog_uri',
        label: 'Catalog URI',
        required: false,
        description: 'REST Catalog 完整地址，默认 http://host:port/api/catalog；使用反向代理或 HTTPS 时填写',
      },
      {
        key: 'polaris.scope',
        label: 'OAuth2 Scope',
        required: false,
        description: 'OAuth2 授权范围，例如 PRINCIPAL_ROLE:ALL',
      },
      {
        key: 'polaris.oauth2_server_uri',
        label: 'OAuth2 Server URI',
        required: false,
        description: 'OAuth2 Token 地址，默认由 Catalog 地址推导',
      },
      {
        key: 'polaris.access_delegation_mode',
        label: 'Credential Mode',
        required: false,
        defaultValue: 'vended_credentials',
        description: '凭证委派模式：vended_credentials（推荐）或 none（需配置 S3 凭证）',
      },
      {
        key: 'polaris.stage_create_tables',
        label: 'Staged CREATE TABLE',
        required: false,
        description: 'Catalog 不支持暂存建表时设为 false',
      },
      {
        key: 'polaris.disable_multi_table_commit',
        label: 'Disable Multi-table Commit',
        required: false,
        description: 'Catalog 拒绝多表事务提交端点时设为 true',
      },
      { key: 's3.key_id', label: 'S3 Key ID', required: false, description: 'Credential Mode 为 none 时的 S3 访问密钥 ID' },
      { key: 's3.secret', label: 'S3 Secret', required: false, description: 'Credential Mode 为 none 时的 S3 访问密钥' },
      { key: 's3.endpoint', label: 'S3 Endpoint', required: false, description: 'S3 服务端点，例如 http://minio:9000' },
      { key: 's3.region', label: 'S3 Region', required: false, description: 'S3 区域，例如 us-east-1' },
      { key: 's3.url_style', label: 'S3 URL Style', required: false, defaultValue: 'path', description: 'URL 风格：path 或 vhost' },
      { key: 's3.use_ssl', label: 'S3 Use SSL', required: false, defaultValue: 'false', description: '是否启用 SSL 连接' },
    ],
  },
  {
    name: 'SQLITE',
    tags: [DB_TYPE_CATEGORY.LIGHTWEIGHT],
    displayName: 'SQLite',
    jdbcUrlTemplate: 'jdbc:sqlite:{database}',
    supportedVersions: ['3.45.1.0', '3.46.1.0', '3.47.1.0'],
    defaultPort: '',
    image: '/content/images/sqlite.svg',
    // 嵌入式文件数据库：无账号密码，连接本地数据库文件
    network: false,
    credentials: false,
    databaseEnabled: false,
    clearCredentialsOnSave: true,
    defaultConnectionMode: 'file',
    connectionModes: [
      {
        value: 'file',
        label: '本地文件',
        description: '连接本地 SQLite 数据库文件，例如 /data/app.db；留空表示内存数据库',
        file: true,
        urlPrefix: 'jdbc:sqlite:',
        urlTemplate: 'jdbc:sqlite:{file}',
      },
    ],
  },
  {
    name: 'CLICKHOUSE',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'ClickHouse',
    jdbcUrlTemplate: 'jdbc:clickhouse://{host}:{port}/{database}',
    supportedVersions: ['21.8', '22.3', '23.3', '24.1'],
    defaultPort: '8123',
    image: '/content/images/clickhouse.svg',
  },
  {
    name: 'TRINO',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'Trino',
    jdbcUrlTemplate: 'jdbc:trino://{host}:{port}/{database}',
    supportedVersions: ['443', '451', '458', '468', '475', '482'],
    defaultPort: '8080',
    image: '/content/images/trino.svg',
    // Trino 的 catalog/schema 两级命名空间
    catalogTree: true,
    // Trino 的数据库名对应 catalog，schema 通过默认 Schema 单独维护
    databaseLabel: 'Catalog',
    schemaEnabled: true,
  },
  {
    name: 'VERTICA',
    tags: [DB_TYPE_CATEGORY.RELATIONAL, DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'Vertica',
    jdbcUrlTemplate: 'jdbc:vertica://{host}:{port}/{database}',
    supportedVersions: ['12.0.4', '23.3.0', '23.4.0', '24.1.0', '24.2.0', '24.3.0', '24.4.0'],
    defaultPort: '5433',
    image: '/content/images/vertica.svg',
    // Vertica 以「数据库 + schema」定位表，需维护默认 Schema
    schemaEnabled: true,
  },
  {
    name: 'GBASE8S',
    tags: [DB_TYPE_CATEGORY.RELATIONAL],
    displayName: 'GBase 8s',
    jdbcUrlTemplate: 'jdbc:gbasedbt-sqli://{host}:{port}/{database}',
    supportedVersions: ['V8.8'],
    defaultPort: '9088',
    image: '/content/images/gbase8s.svg',
    // GBase 8s 的 schema 即表 owner，需要维护默认 Schema
    schemaEnabled: true,
    // 简易模式下实例名等参数自动拼入 URL：
    // jdbc:gbasedbt-sqli://host:9088/db:GBASEDBTSERVER=server;DB_LOCALE=zh_CN.utf8
    extraParamsInUrl: { prefix: ':', separator: ';' },
    extraParamsTemplate: [
      {
        key: 'GBASEDBTSERVER',
        label: '数据库实例名 (GBASEDBTSERVER)',
        required: true,
        description: 'GBase 8s 实例名，例如 gbase01',
      },
      {
        key: 'DB_LOCALE',
        label: 'DB_LOCALE',
        required: false,
        defaultValue: 'zh_CN.utf8',
        description: '数据库字符集，默认 zh_CN.utf8',
      },
      {
        key: 'CLIENT_LOCALE',
        label: 'CLIENT_LOCALE',
        required: false,
        defaultValue: 'zh_CN.utf8',
        description: '客户端字符集，默认 zh_CN.utf8',
      },
    ],
  },
  {
    name: 'HIVE',
    tags: [DB_TYPE_CATEGORY.RELATIONAL, DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'Apache Hive',
    jdbcUrlTemplate: 'jdbc:hive2://{host}:{port}/{database}',
    supportedVersions: ['2.3.9', '3.1.3', '4.0.1'],
    defaultPort: '10000',
    image: '/content/images/hive.svg',
    // Hive 的 database 同时承担 schema 角色，需维护默认 Schema
    schemaEnabled: true,
  },
  {
    name: 'GREENPLUM',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'Greenplum',
    jdbcUrlTemplate: 'jdbc:postgresql://{host}:{port}/{database}',
    supportedVersions: ['5', '6', '7'],
    defaultPort: '5432',
    image: '/content/images/Greenplum.svg',
    schemaEnabled: true,
  },
  {
    name: 'YMATRIX',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL, DB_TYPE_CATEGORY.TIMESERIES],
    displayName: 'YMatrix',
    jdbcUrlTemplate: 'jdbc:postgresql://{host}:{port}/{database}',
    supportedVersions: ['4.8', '5.0', '5.3', '6.0', '6.8'],
    defaultPort: '5432',
    image: '/content/images/ymatrix.png',
    schemaEnabled: true,
  },
  {
    name: 'DORIS',
    tags: [DB_TYPE_CATEGORY.ANALYTICAL],
    displayName: 'Apache Doris',
    jdbcUrlTemplate: 'jdbc:mysql://{host}:{port}/{database}',
    supportedVersions: ['1.2', '2.0', '2.1'],
    defaultPort: '9030',
    image: '/content/images/doris.svg',
    extraParamsTemplate: [
      { key: 'fe_endpoint', label: 'FE Endpoint', required: false, description: 'Doris FE 节点 HTTP 端点，格式：http://host:port' },
    ],
  },
  {
    name: 'JDBC',
    tags: [DB_TYPE_CATEGORY.OTHER],
    displayName: '通用 JDBC',
    jdbcUrlTemplate: '',
    supportedVersions: [],
    defaultPort: '',
    image: '/content/images/jdbc.svg',
    // 通用 JDBC：手动填写任意 JDBC URL 与驱动类，适配平台未内置的数据库（Hive/Phoenix/Trino/StarRocks 等）。
    network: false,
    credentials: true,
    credentialsOptional: true,
    databaseEnabled: false,
    schemaEnabled: true,
    extraParamsTemplate: [
      { key: 'jdbc.driverClass', label: '驱动类名', required: true, description: 'JDBC 驱动类，如 org.apache.hive.jdbc.HiveDriver' },
      {
        key: 'jdbc.driverJar',
        label: '驱动 Jar 路径',
        required: false,
        description: '驱动 Jar 文件或目录路径；上传驱动后自动填充，每个数据源独立存放，互不共享',
      },
      { key: 'jdbc.testQuery', label: '测试查询', required: false, defaultValue: 'SELECT 1', description: '连通性测试语句，默认 SELECT 1' },
    ],
  },
  {
    name: 'MONGODB',
    tags: [DB_TYPE_CATEGORY.DOCUMENT],
    displayName: 'MongoDB',
    jdbcUrlTemplate: 'mongodb://{host}:{port}/{database}',
    supportedVersions: [],
    defaultPort: '27017',
    image: '/content/images/mongodb.svg',
    // 非 JDBC 数据源：文档型数据库，集合即「表」，查询使用 JSON 信封（find/aggregate）。
    jdbc: false,
    credentials: true,
    credentialsOptional: true,
    databaseEnabled: true,
    extraParamsTemplate: [
      { key: 'authSource', label: '认证库 (authSource)', required: false, description: '认证数据库，默认取连接数据库或 admin' },
      { key: 'replicaSet', label: '副本集 (replicaSet)', required: false, description: '副本集名称' },
      { key: 'tls', label: 'TLS', required: false, defaultValue: 'false', description: '是否启用 TLS 加密连接' },
    ],
  },
  {
    name: 'ELASTICSEARCH',
    tags: [DB_TYPE_CATEGORY.DOCUMENT],
    displayName: 'Elasticsearch',
    jdbcUrlTemplate: 'http://{host}:{port}',
    supportedVersions: [],
    defaultPort: '9200',
    image: '/content/images/elasticsearch.svg',
    // 非 JDBC 数据源：通过 REST API 访问，无数据库/schema 概念，索引即「表」。
    jdbc: false,
    // 仅使用自定义 URL 模式（不提供 http/https 连接模式选择），https 证书默认忽略校验。
    network: false,
    databaseEnabled: false,
    clearDatabaseOnSave: true,
    extraParamsTemplate: [
      { key: 'es.path_prefix', label: 'Path Prefix', required: false, description: '反向代理下的路径前缀，如 es' },
      { key: 'es.api_key', label: 'API Key', required: false, description: '使用 ApiKey 认证时填写（与用户名/密码二选一）' },
      { key: 'es.default_index', label: '默认索引', required: false, description: '使用 Query DSL 查询时的默认索引' },
    ],
  },
  {
    name: 'REDIS',
    tags: [DB_TYPE_CATEGORY.OTHER],
    displayName: 'Redis',
    jdbcUrlTemplate: 'redis://{host}:{port}',
    supportedVersions: [],
    defaultPort: '6379',
    image: '/content/images/redis.svg',
    // 非 JDBC 数据源：Schema 作为 Redis DB 索引，key 在元数据浏览中映射为“表”。
    jdbc: false,
    // 使用自定义 URL 模式，保留 redis:// 与 rediss:// 协议差异。
    network: false,
    credentials: true,
    credentialsOptional: true,
    schemaEnabled: true,
    databaseEnabled: false,
    extraParamsTemplate: [
      {
        key: 'redis.timeout_seconds',
        label: '超时（秒）',
        required: false,
        defaultValue: '5',
        description: '连接与命令超时时间，默认 5 秒',
      },
    ],
  },
  {
    name: 'INFLUXDB',
    tags: [DB_TYPE_CATEGORY.TIMESERIES],
    displayName: 'InfluxDB',
    jdbcUrlTemplate: 'http://{host}:{port}',
    supportedVersions: ['1.x', '2.x', '3.x'],
    showVersionSelector: true,
    defaultPort: '8086',
    image: '/content/images/influxdb.svg',
    // 非 JDBC 时序数据库：通过 HTTP API 访问（1.x InfluxQL / 2.x Flux / 3.x SQL、InfluxQL）。
    jdbc: false,
    // 仅使用自定义 URL 模式：URL 直接携带协议与主机端口，Bucket（2.x）/ Database（1.x、3.x）存入「默认Schema」，
    // 1.x 使用用户名/密码认证；2.x 需额外的 Org 与 Token；3.x 使用 Bearer Token。
    // 版本字段为空时后端保持旧推断逻辑（有 Org/Token 按 2.x，否则 1.x）。
    network: false,
    credentials: true,
    credentialsOptional: true,
    schemaEnabled: true,
    databaseEnabled: false,
    // 默认 Schema 承载 Bucket / Database，保存时不能清空
    extraParamsTemplate: [
      { key: 'influx.org', label: 'Org (2.x)', required: false, description: 'InfluxDB 2.x 组织名' },
      {
        key: 'influx.token',
        label: 'Token (2.x/3.x)',
        required: false,
        description: 'InfluxDB 2.x/3.x API Token；3.x 使用 Bearer 认证',
      },
      {
        key: 'influx.query_language',
        label: '查询语言 (3.x)',
        required: false,
        defaultValue: 'sql',
        description: 'InfluxDB 3.x 查询语言：sql（默认）或 influxql',
      },
    ],
  },
  {
    name: 'MILVUS',
    tags: [DB_TYPE_CATEGORY.VECTOR],
    displayName: 'Milvus',
    jdbcUrlTemplate: 'milvus://{host}:{port}',
    supportedVersions: ['2.4', '2.5', '2.6'],
    defaultPort: '19530',
    image: '/content/images/milvus.svg',
    // 非 JDBC 向量数据库：通过 Milvus RESTful API v2 访问。
    // database 作为 Schema，collection 作为表，field 作为字段；查询使用 JSON 信封。
    jdbc: false,
    // 仅使用自定义 URL 模式，便于填写 http:// / https:// / milvus:// 等多种端点。
    network: false,
    credentials: true,
    credentialsOptional: true,
    schemaEnabled: true,
    databaseEnabled: false,
    // 默认 Schema 承载 Milvus Database，保存时不能清空
    extraParamsTemplate: [
      {
        key: 'milvus.token',
        label: 'Token / API Key',
        required: false,
        description: '填写后使用 Bearer Token 认证；留空时使用上面的用户名/密码拼接为 username:password',
      },
      {
        key: 'milvus.scheme',
        label: '协议',
        required: false,
        defaultValue: 'http',
        description: '当 URL 写为 milvus://host:port 时使用的协议，可选 http / https',
      },
      {
        key: 'milvus.timeout_seconds',
        label: '超时（秒）',
        required: false,
        defaultValue: '30',
        description: 'REST 请求超时时间，默认 30 秒',
      },
      {
        key: 'milvus.path_prefix',
        label: 'Path Prefix',
        required: false,
        description: '反向代理下的路径前缀，例如 milvus',
      },
    ],
  },
]);

/**
 * 按分类标签过滤数据源类型；传空或 {@link DB_TYPE_CATEGORY.ALL} 时返回全部。
 */
export function filterDbTypes(category?: string | null): DbType[] {
  if (!category || category === DB_TYPE_CATEGORY.ALL) {
    return dbTypes;
  }
  return dbTypes.filter(dbType => dbType.tags?.includes(category as DbTypeCategoryValue));
}
