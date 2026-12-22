import { describe, expect, it } from 'vitest';

import {
  DB_TYPE_CATEGORY,
  dbTypeCategories,
  dbTypes,
  filterDbTypes,
  mergeDataSourceTypeDescriptors,
  resolveDbFormConfig,
} from './db-types';

describe('db-types categories', () => {
  it('exposes the requested category filters', () => {
    const labels = dbTypeCategories.map(category => category.label);
    expect(labels).toEqual(expect.arrayContaining(['全部', '分析型数据库', '轻量数据库', '时序数据库', '文档检索', '向量数据库']));
    expect(labels).not.toContain('数仓分析');
  });

  it('returns all types when no category is selected', () => {
    expect(filterDbTypes()).toHaveLength(dbTypes.length);
    expect(filterDbTypes(DB_TYPE_CATEGORY.ALL)).toHaveLength(dbTypes.length);
  });

  it('filters time-series databases', () => {
    const names = filterDbTypes(DB_TYPE_CATEGORY.TIMESERIES).map(type => type.name);
    expect(names).toEqual(expect.arrayContaining(['TDENGINE', 'INFLUXDB']));
    expect(names).not.toContain('MYSQL');
  });

  it('filters document and search databases', () => {
    const names = filterDbTypes(DB_TYPE_CATEGORY.DOCUMENT).map(type => type.name);
    expect(names).toEqual(expect.arrayContaining(['MONGODB', 'ELASTICSEARCH']));
  });

  it('filters vector databases', () => {
    const names = filterDbTypes(DB_TYPE_CATEGORY.VECTOR).map(type => type.name);
    expect(names).toEqual(expect.arrayContaining(['MILVUS']));
    expect(names).not.toContain('MYSQL');
  });

  it('configures Milvus as a non-JDBC vector database', () => {
    const milvus = dbTypes.find(type => type.name === 'MILVUS');
    expect(milvus).toBeDefined();
    expect(milvus!.displayName).toBe('Milvus');
    expect(milvus!.jdbcUrlTemplate).toBe('milvus://{host}:{port}');
    expect(milvus!.defaultPort).toBe('19530');
    expect(milvus!.jdbc).toBe(false);
    expect(milvus!.schemaEnabled).toBe(true);
    expect(milvus!.databaseEnabled).toBe(false);
    expect(milvus!.tags).toEqual([DB_TYPE_CATEGORY.VECTOR]);
  });

  it('keeps schema/bucket configuration on save for InfluxDB and Milvus', () => {
    const influxdb = dbTypes.find(type => type.name === 'INFLUXDB');
    const milvus = dbTypes.find(type => type.name === 'MILVUS');
    expect(resolveDbFormConfig(influxdb!).clearDatabaseOnSave).toBe(false);
    expect(resolveDbFormConfig(milvus!).clearDatabaseOnSave).toBe(false);
  });

  it('opens the version selector only for InfluxDB with 1.x/2.x/3.x choices', () => {
    const influxdb = dbTypes.find(type => type.name === 'INFLUXDB');
    expect(influxdb).toBeDefined();
    expect(influxdb!.supportedVersions).toEqual(['1.x', '2.x', '3.x']);
    expect(influxdb!.showVersionSelector).toBe(true);
    dbTypes
      .filter(type => type.name !== 'INFLUXDB')
      .forEach(type => expect(type.showVersionSelector, `${type.name} 不应展示版本选择`).toBeFalsy());
  });

  it('filters lightweight databases', () => {
    const names = filterDbTypes(DB_TYPE_CATEGORY.LIGHTWEIGHT).map(type => type.name);
    expect(names).toEqual(expect.arrayContaining(['DUCKDB', 'SQLITE']));
  });

  it('filters analytical databases', () => {
    const analytical = filterDbTypes(DB_TYPE_CATEGORY.ANALYTICAL).map(type => type.name);
    expect(analytical).toEqual(
      expect.arrayContaining(['CLICKHOUSE', 'DORIS', 'DUCKDB', 'STARROCKS', 'GREENPLUM', 'POLARIS', 'TRINO', 'HIVE']),
    );
  });

  it('configures Trino with catalog and schema fields', () => {
    const trino = dbTypes.find(type => type.name === 'TRINO');
    expect(trino).toBeDefined();
    expect(trino!.displayName).toBe('Trino');
    expect(trino!.jdbcUrlTemplate).toBe('jdbc:trino://{host}:{port}/{database}');
    expect(trino!.defaultPort).toBe('8080');
    expect(trino!.databaseLabel).toBe('Catalog');
    expect(trino!.schemaEnabled).toBe(true);
    expect(trino!.tags).toEqual(expect.arrayContaining([DB_TYPE_CATEGORY.ANALYTICAL]));
  });

  it('filters lakehouse catalogs', () => {
    const lakehouse = filterDbTypes(DB_TYPE_CATEGORY.LAKEHOUSE).map(type => type.name);
    expect(lakehouse).toEqual(expect.arrayContaining(['DUCKLAKE', 'POLARIS']));
  });

  it('labels the Polaris warehouse field', () => {
    const polaris = dbTypes.find(type => type.name === 'POLARIS');
    expect(polaris).toBeDefined();
    expect(polaris!.databaseLabel).toBe('Warehouse');
    expect(polaris!.defaultPort).toBe('8181');
  });

  it('configures YMatrix as a Greenplum-compatible time-series database', () => {
    const ymatrix = dbTypes.find(type => type.name === 'YMATRIX');
    expect(ymatrix).toBeDefined();
    expect(ymatrix!.jdbcUrlTemplate).toBe('jdbc:postgresql://{host}:{port}/{database}');
    expect(ymatrix!.defaultPort).toBe('5432');
    expect(ymatrix!.schemaEnabled).toBe(true);
    expect(ymatrix!.tags).toEqual(expect.arrayContaining([DB_TYPE_CATEGORY.ANALYTICAL, DB_TYPE_CATEGORY.TIMESERIES]));
  });

  it('configures KingbaseES as a PostgreSQL-compatible relational database', () => {
    const kingbase = dbTypes.find(type => type.name === 'KINGBASE');
    expect(kingbase).toBeDefined();
    expect(kingbase!.displayName).toBe('人大金仓 KingbaseES');
    expect(kingbase!.jdbcUrlTemplate).toBe('jdbc:kingbase8://{host}:{port}/{database}');
    expect(kingbase!.defaultPort).toBe('54321');
    expect(kingbase!.schemaEnabled).toBe(true);
    expect(kingbase!.tags).toEqual(expect.arrayContaining([DB_TYPE_CATEGORY.RELATIONAL]));
  });

  it('configures Vertica as a relational and analytical database', () => {
    const vertica = dbTypes.find(type => type.name === 'VERTICA');
    expect(vertica).toBeDefined();
    expect(vertica!.displayName).toBe('Vertica');
    expect(vertica!.jdbcUrlTemplate).toBe('jdbc:vertica://{host}:{port}/{database}');
    expect(vertica!.defaultPort).toBe('5433');
    expect(vertica!.schemaEnabled).toBe(true);
    expect(vertica!.tags).toEqual(expect.arrayContaining([DB_TYPE_CATEGORY.RELATIONAL, DB_TYPE_CATEGORY.ANALYTICAL]));
  });

  it('configures GBase 8s as a relational database with url connection parameters', () => {
    const gbase8s = dbTypes.find(type => type.name === 'GBASE8S');
    expect(gbase8s).toBeDefined();
    expect(gbase8s!.displayName).toBe('GBase 8s');
    expect(gbase8s!.jdbcUrlTemplate).toBe('jdbc:gbasedbt-sqli://{host}:{port}/{database}');
    expect(gbase8s!.defaultPort).toBe('9088');
    expect(gbase8s!.supportedVersions).toEqual(['V8.8']);
    expect(gbase8s!.schemaEnabled).toBe(true);
    expect(gbase8s!.extraParamsInUrl).toEqual({ prefix: ':', separator: ';' });
    expect(gbase8s!.tags).toEqual([DB_TYPE_CATEGORY.RELATIONAL]);
    const serverParam = gbase8s!.extraParamsTemplate?.find(param => param.key === 'GBASEDBTSERVER');
    expect(serverParam).toBeDefined();
    expect(serverParam!.required).toBe(true);
  });

  it('configures Hive as a relational and analytical database', () => {
    const hive = dbTypes.find(type => type.name === 'HIVE');
    expect(hive).toBeDefined();
    expect(hive!.displayName).toBe('Apache Hive');
    expect(hive!.jdbcUrlTemplate).toBe('jdbc:hive2://{host}:{port}/{database}');
    expect(hive!.defaultPort).toBe('10000');
    expect(hive!.supportedVersions).toEqual(['2.3.9', '3.1.3', '4.0.1']);
    expect(hive!.schemaEnabled).toBe(true);
    expect(hive!.tags).toEqual(expect.arrayContaining([DB_TYPE_CATEGORY.RELATIONAL, DB_TYPE_CATEGORY.ANALYTICAL]));
  });

  it('configures Redis as a non-JDBC key-value datasource', () => {
    const redis = dbTypes.find(type => type.name === 'REDIS');
    expect(redis).toBeDefined();
    expect(redis!.jdbcUrlTemplate).toBe('redis://{host}:{port}');
    expect(redis!.defaultPort).toBe('6379');
    expect(redis!.schemaEnabled).toBe(true);
    expect(redis!.databaseEnabled).toBe(false);
    expect(redis!.tags).toEqual(expect.arrayContaining([DB_TYPE_CATEGORY.OTHER]));
  });

  it('assigns at least one known category tag to every type', () => {
    const knownTags = new Set(dbTypeCategories.map(category => category.value));
    dbTypes.forEach(type => {
      expect(type.tags, `${type.name} 缺少分类标签`).toBeDefined();
      expect(type.tags!.length, `${type.name} 分类标签为空`).toBeGreaterThan(0);
      type.tags!.forEach(tag => expect(knownTags.has(tag), `${type.name} 使用了未知分类 ${tag}`).toBe(true));
    });
  });

  it('merges a backend descriptor without requiring a frontend static entry', () => {
    mergeDataSourceTypeDescriptors([
      {
        type: 'EXTDEMO',
        displayName: 'Extension Demo',
        jdbc: true,
        jdbcUrlTemplate: 'jdbc:extdemo://{host}:{port}/{database}',
        supportedVersions: ['1.0', '2.0'],
        defaultPort: '9999',
        categories: ['relational'],
        sqlDialect: 'postgresql',
        sqlFormatterDialect: 'postgresql',
        ui: { schemaEnabled: true, databaseLabel: 'DB' },
      },
    ]);

    const added = dbTypes.find(type => type.name === 'EXTDEMO');
    expect(added).toBeDefined();
    expect(added!.displayName).toBe('Extension Demo');
    expect(added!.jdbcUrlTemplate).toBe('jdbc:extdemo://{host}:{port}/{database}');
    expect(added!.defaultPort).toBe('9999');
    expect(added!.tags).toEqual([DB_TYPE_CATEGORY.RELATIONAL]);
    expect(added!.sqlDialect).toBe('postgresql');
    expect(added!.sqlFormatterDialect).toBe('postgresql');
    expect(added!.schemaEnabled).toBe(true);
    expect(added!.databaseLabel).toBe('DB');
    expect(added!.image).toBe('/content/images/jdbc.svg');
  });
});
