export interface TableSchemaResolver {
  find(id: string): Promise<any>;
  getSchemas(id: string, catalog?: string): Promise<any>;
}

const firstSchema = (value: unknown): string => {
  const response = value as { data?: unknown } | null | undefined;
  const list = Array.isArray(value) ? value : Array.isArray(response?.data) ? response.data : [];
  for (const item of list) {
    if (typeof item === 'string' && item.trim()) {
      return item.trim();
    }
    if (item && typeof item === 'object') {
      const schema = (item as { schema?: unknown; name?: unknown }).schema ?? (item as { name?: unknown }).name;
      if (typeof schema === 'string' && schema.trim()) {
        return schema.trim();
      }
    }
  }
  return '';
};

/**
 * 解析物理表所属 schema：优先使用资产节点上的 schema，缺失时回退到数据源默认 schema，
 * 避免拼接出 `/schemas//tables/...` 这类无法路由的请求。
 */
export async function resolveTableSchema(
  dataSourceService: TableSchemaResolver,
  dataSourceId?: string | null,
  schema?: string | null,
): Promise<string> {
  const direct = (schema || '').trim();
  if (direct) {
    return direct;
  }
  if (!dataSourceId) {
    return '';
  }
  try {
    const dataSource = await dataSourceService.find(dataSourceId);
    const defaultSchema = (dataSource?.schemaName || '').trim();
    if (defaultSchema) {
      return defaultSchema;
    }
  } catch {
    // 回退到 schema 列表
  }
  try {
    return firstSchema(await dataSourceService.getSchemas(dataSourceId));
  } catch {
    return '';
  }
}
