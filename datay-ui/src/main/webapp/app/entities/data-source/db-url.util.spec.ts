import { describe, expect, it } from 'vitest';

import {
  appendExtraParamsToUrl,
  buildSimpleUrl,
  isNetworkType,
  parseConnectionModeUrl,
  parseExtraParamsFromUrl,
  parseQuackUrl,
  parseSimpleUrl,
  renderUrlTemplate,
} from './db-url.util';

describe('db-url.util', () => {
  describe('buildSimpleUrl', () => {
    it('builds oracle service name url', () => {
      expect(
        buildSimpleUrl('ORACLE', {
          hostname: '172.20.36.17',
          port: '1521',
          database: 'orapdb',
          oracleIdentifierType: 'service',
        }),
      ).toBe('jdbc:oracle:thin:@//172.20.36.17:1521/orapdb');
    });

    it('builds oracle sid url', () => {
      expect(
        buildSimpleUrl('ORACLE', {
          hostname: '172.20.36.17',
          port: '1521',
          database: 'orapdb',
          oracleIdentifierType: 'sid',
        }),
      ).toBe('jdbc:oracle:thin:@172.20.36.17:1521:orapdb');
    });

    it('builds mysql 8.x url with ssl', () => {
      expect(buildSimpleUrl('MYSQL', { hostname: 'localhost', port: '3306', database: 'test_db' }, '8.0')).toBe(
        'jdbc:mysql://localhost:3306/test_db?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=true',
      );
    });

    it('builds mysql 5.x url with utc and no ssl', () => {
      expect(buildSimpleUrl('MYSQL', { hostname: 'localhost', port: '3306', database: 'test_db' }, '5.7')).toBe(
        'jdbc:mysql://localhost:3306/test_db?useUnicode=true&characterEncoding=UTF-8&serverTimezone=UTC&useSSL=false',
      );
    });

    it('builds dm url without database', () => {
      expect(buildSimpleUrl('DM', { hostname: 'localhost', port: '5236', database: 'SYSDBA' })).toBe('jdbc:dm://localhost:5236');
    });

    it('builds hana url with databaseName', () => {
      expect(buildSimpleUrl('HANA', { hostname: 'localhost', port: '39015', database: 'HXE' })).toBe(
        'jdbc:sap://localhost:39015/?databaseName=HXE',
      );
    });

    it('builds tdengine websocket url by default', () => {
      expect(buildSimpleUrl('TDENGINE', { hostname: 'localhost', port: '6041', database: 'power' })).toBe(
        'jdbc:TAOS-WS://localhost:6041/power',
      );
    });

    it('builds polaris url', () => {
      expect(buildSimpleUrl('POLARIS', { hostname: 'polaris.example.com', port: '8181', database: 'quickstart_catalog' })).toBe(
        'polaris://polaris.example.com:8181/quickstart_catalog',
      );
    });

    it('builds ymatrix url with postgresql protocol', () => {
      expect(buildSimpleUrl('YMATRIX', { hostname: '127.0.0.1', port: '5432', database: 'ymatrix' })).toBe(
        'jdbc:postgresql://127.0.0.1:5432/ymatrix',
      );
    });

    it('builds kingbase url with kingbase8 protocol', () => {
      expect(buildSimpleUrl('KINGBASE', { hostname: '127.0.0.1', port: '54321', database: 'test' })).toBe(
        'jdbc:kingbase8://127.0.0.1:54321/test',
      );
    });

    it('builds vertica url', () => {
      expect(buildSimpleUrl('VERTICA', { hostname: '127.0.0.1', port: '5433', database: 'analytics' })).toBe(
        'jdbc:vertica://127.0.0.1:5433/analytics',
      );
    });

    it('builds hive url', () => {
      expect(buildSimpleUrl('HIVE', { hostname: '127.0.0.1', port: '10000', database: 'default' })).toBe(
        'jdbc:hive2://127.0.0.1:10000/default',
      );
    });

    it('builds gbase 8s url', () => {
      expect(buildSimpleUrl('GBASE8S', { hostname: '127.0.0.1', port: '9088', database: 'test' })).toBe(
        'jdbc:gbasedbt-sqli://127.0.0.1:9088/test',
      );
    });

    it('builds redis url', () => {
      expect(buildSimpleUrl('REDIS', { hostname: '127.0.0.1', port: '6379', database: '' })).toBe('redis://127.0.0.1:6379');
    });

    it('builds milvus url', () => {
      expect(buildSimpleUrl('MILVUS', { hostname: '127.0.0.1', port: '19530', database: '' })).toBe('milvus://127.0.0.1:19530');
    });

    it('builds trino url with catalog and optional schema', () => {
      expect(buildSimpleUrl('TRINO', { hostname: 'localhost', port: '8080', database: 'hive' })).toBe('jdbc:trino://localhost:8080/hive');
      expect(buildSimpleUrl('TRINO', { hostname: 'localhost', port: '8080', database: 'hive', schema: 'default' })).toBe(
        'jdbc:trino://localhost:8080/hive/default',
      );
    });
  });

  describe('parseSimpleUrl', () => {
    it('parses oracle service name url', () => {
      expect(parseSimpleUrl('ORACLE', 'jdbc:oracle:thin:@//172.20.36.17:1521/orapdb')).toEqual({
        hostname: '172.20.36.17',
        port: '1521',
        database: 'orapdb',
        oracleIdentifierType: 'service',
      });
    });

    it('parses oracle sid url', () => {
      expect(parseSimpleUrl('ORACLE', 'jdbc:oracle:thin:@172.20.36.17:1521:orapdb')).toEqual({
        hostname: '172.20.36.17',
        port: '1521',
        database: 'orapdb',
        oracleIdentifierType: 'sid',
      });
    });

    it('parses postgresql url', () => {
      expect(parseSimpleUrl('POSTGRESQL', 'jdbc:postgresql://localhost:5432/testdb')).toEqual({
        hostname: 'localhost',
        port: '5432',
        database: 'testdb',
      });
      expect(parseSimpleUrl('YMATRIX', 'jdbc:postgresql://localhost:5432/ymatrix')).toEqual({
        hostname: 'localhost',
        port: '5432',
        database: 'ymatrix',
      });
    });

    it('parses kingbase url', () => {
      expect(parseSimpleUrl('KINGBASE', 'jdbc:kingbase8://localhost:54321/test')).toEqual({
        hostname: 'localhost',
        port: '54321',
        database: 'test',
      });
    });

    it('parses vertica url', () => {
      expect(parseSimpleUrl('VERTICA', 'jdbc:vertica://localhost:5433/analytics')).toEqual({
        hostname: 'localhost',
        port: '5433',
        database: 'analytics',
      });
    });

    it('parses hive url and truncates connection properties', () => {
      expect(parseSimpleUrl('HIVE', 'jdbc:hive2://localhost:10000/analytics')).toEqual({
        hostname: 'localhost',
        port: '10000',
        database: 'analytics',
      });
      expect(parseSimpleUrl('HIVE', 'jdbc:hive2://localhost:10000/analytics;principal=hive/_HOST@EXAMPLE.COM')).toEqual({
        hostname: 'localhost',
        port: '10000',
        database: 'analytics',
      });
    });

    it('parses gbase 8s url and truncates connection parameters', () => {
      expect(parseSimpleUrl('GBASE8S', 'jdbc:gbasedbt-sqli://localhost:9088/analytics')).toEqual({
        hostname: 'localhost',
        port: '9088',
        database: 'analytics',
      });
      expect(
        parseSimpleUrl('GBASE8S', 'jdbc:gbasedbt-sqli://localhost:9088/analytics:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8'),
      ).toEqual({
        hostname: 'localhost',
        port: '9088',
        database: 'analytics',
      });
    });

    it('parses sqlserver url', () => {
      expect(parseSimpleUrl('SQLSERVER', 'jdbc:sqlserver://localhost:1433;databaseName=testdb')).toEqual({
        hostname: 'localhost',
        port: '1433',
        database: 'testdb',
      });
    });

    it('parses dm url without database', () => {
      expect(parseSimpleUrl('DM', 'jdbc:dm://localhost:5236')).toEqual({
        hostname: 'localhost',
        port: '5236',
        database: '',
      });
    });

    it('parses hana url with databaseName', () => {
      expect(parseSimpleUrl('HANA', 'jdbc:sap://localhost:39015/?databaseName=HXE')).toEqual({
        hostname: 'localhost',
        port: '39015',
        database: 'HXE',
      });
    });

    it('parses tdengine websocket url', () => {
      expect(parseSimpleUrl('TDENGINE', 'jdbc:TAOS-WS://localhost:6041/power')).toEqual({
        hostname: 'localhost',
        port: '6041',
        database: 'power',
      });
    });

    it('parses tdengine rest url', () => {
      expect(parseSimpleUrl('TDENGINE', 'jdbc:TAOS-RS://127.0.0.1:6041/power?charset=UTF-8')).toEqual({
        hostname: '127.0.0.1',
        port: '6041',
        database: 'power',
      });
    });

    it('parses tdengine native url', () => {
      expect(parseSimpleUrl('TDENGINE', 'jdbc:TAOS://127.0.0.1:6030/power')).toEqual({
        hostname: '127.0.0.1',
        port: '6030',
        database: 'power',
      });
    });

    it('parses polaris url', () => {
      expect(parseSimpleUrl('POLARIS', 'polaris://polaris.example.com:8181/quickstart_catalog')).toEqual({
        hostname: 'polaris.example.com',
        port: '8181',
        database: 'quickstart_catalog',
      });
    });

    it('parses polaris url without explicit port', () => {
      expect(parseSimpleUrl('POLARIS', 'polaris://localhost/quickstart_catalog')).toEqual({
        hostname: 'localhost',
        port: '',
        database: 'quickstart_catalog',
      });
    });

    it('parses redis url', () => {
      expect(parseSimpleUrl('REDIS', 'redis://:secret@127.0.0.1:6379/2')).toEqual({
        hostname: '127.0.0.1',
        port: '6379',
        database: '2',
      });
      expect(parseSimpleUrl('REDIS', 'rediss://redis.example.com:6380')).toEqual({
        hostname: 'redis.example.com',
        port: '6380',
        database: '',
      });
    });

    it('parses milvus url with milvus or http scheme', () => {
      expect(parseSimpleUrl('MILVUS', 'milvus://127.0.0.1:19530')).toEqual({
        hostname: '127.0.0.1',
        port: '19530',
        database: '',
      });
      expect(parseSimpleUrl('MILVUS', 'https://milvus.example.com:19530')).toEqual({
        hostname: 'milvus.example.com',
        port: '19530',
        database: '',
      });
    });

    it('parses trino url with catalog and schema', () => {
      expect(parseSimpleUrl('TRINO', 'jdbc:trino://localhost:8080/hive/default')).toEqual({
        hostname: 'localhost',
        port: '8080',
        database: 'hive',
        schema: 'default',
      });
      expect(parseSimpleUrl('TRINO', 'jdbc:trino://localhost:8080/hive')).toEqual({
        hostname: 'localhost',
        port: '8080',
        database: 'hive',
      });
    });

    it('returns null for tns alias url', () => {
      expect(parseSimpleUrl('ORACLE', 'jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)))')).toBeNull();
    });
  });

  describe('parseQuackUrl', () => {
    it('parses quack host and optional port', () => {
      expect(parseQuackUrl('quack:localhost:9494')).toEqual({ hostname: 'localhost', port: '9494', database: '' });
      expect(parseQuackUrl('quack://remote.example')).toEqual({ hostname: 'remote.example', port: '', database: '' });
      expect(parseQuackUrl('jdbc:duckdb:/tmp/a.duckdb')).toBeNull();
    });

    it('dispatches by connection mode', () => {
      expect(parseConnectionModeUrl('DUCKDB', 'quack:remote:9494', 'quack')).toEqual({
        hostname: 'remote',
        port: '9494',
        database: '',
      });
      expect(parseConnectionModeUrl('POLARIS', 'polaris://polaris.example.com:8181/catalog', 'polaris')).toEqual({
        hostname: 'polaris.example.com',
        port: '8181',
        database: 'catalog',
      });
    });
  });

  describe('extra params in url', () => {
    it('appends gbase 8s connection parameters with colon and semicolon separators', () => {
      expect(
        appendExtraParamsToUrl('GBASE8S', 'jdbc:gbasedbt-sqli://127.0.0.1:9088/test', {
          GBASEDBTSERVER: 'gbase01',
          DB_LOCALE: 'zh_CN.utf8',
        }),
      ).toBe('jdbc:gbasedbt-sqli://127.0.0.1:9088/test:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8');
    });

    it('does not duplicate parameters when appending repeatedly', () => {
      const once = appendExtraParamsToUrl('GBASE8S', 'jdbc:gbasedbt-sqli://127.0.0.1:9088/test', {
        GBASEDBTSERVER: 'gbase01',
      });
      expect(appendExtraParamsToUrl('GBASE8S', once, { GBASEDBTSERVER: 'gbase01', CLIENT_LOCALE: 'zh_CN.utf8' })).toBe(
        'jdbc:gbasedbt-sqli://127.0.0.1:9088/test:GBASEDBTSERVER=gbase01;CLIENT_LOCALE=zh_CN.utf8',
      );
    });

    it('ignores blank values and types without url parameters', () => {
      expect(appendExtraParamsToUrl('GBASE8S', 'jdbc:gbasedbt-sqli://127.0.0.1:9088/test', { GBASEDBTSERVER: ' ' })).toBe(
        'jdbc:gbasedbt-sqli://127.0.0.1:9088/test',
      );
      expect(appendExtraParamsToUrl('MYSQL', 'jdbc:mysql://localhost:3306/test', { foo: 'bar' })).toBe('jdbc:mysql://localhost:3306/test');
    });

    it('parses gbase 8s connection parameters from url', () => {
      expect(
        parseExtraParamsFromUrl('GBASE8S', 'jdbc:gbasedbt-sqli://127.0.0.1:9088/test:GBASEDBTSERVER=gbase01;DB_LOCALE=zh_CN.utf8'),
      ).toEqual({ GBASEDBTSERVER: 'gbase01', DB_LOCALE: 'zh_CN.utf8' });
      expect(parseExtraParamsFromUrl('GBASE8S', 'jdbc:gbasedbt-sqli://127.0.0.1:9088/test')).toEqual({});
      expect(parseExtraParamsFromUrl('MYSQL', 'jdbc:mysql://localhost:3306/test?useSSL=true')).toEqual({});
    });
  });

  describe('renderUrlTemplate', () => {
    it('renders host and port', () => {
      expect(renderUrlTemplate('jdbc:dm://{host}:{port}', { host: 'localhost', port: '5236' })).toBe('jdbc:dm://localhost:5236');
    });

    it('drops optional port segment when empty', () => {
      expect(renderUrlTemplate('quack:{host}:{port}', { host: 'localhost', port: '' })).toBe('quack:localhost');
      expect(renderUrlTemplate('quack:{host}:{port}', { host: 'localhost', port: '9494' })).toBe('quack:localhost:9494');
    });

    it('keeps trailing colon for empty duckdb file (memory)', () => {
      expect(renderUrlTemplate('jdbc:duckdb:{file}', { file: '' })).toBe('jdbc:duckdb:');
      expect(renderUrlTemplate('jdbc:duckdb:{file}', { file: '/data/a.duckdb' })).toBe('jdbc:duckdb:/data/a.duckdb');
    });

    it('drops optional database segment when empty', () => {
      expect(renderUrlTemplate('jdbc:mysql://{host}:{port}/{database}', { host: 'h', port: '3306', database: '' })).toBe(
        'jdbc:mysql://h:3306',
      );
      expect(renderUrlTemplate('jdbc:mysql://{host}:{port}/{database}', { host: 'h', port: '3306', database: 'db' })).toBe(
        'jdbc:mysql://h:3306/db',
      );
    });
  });

  describe('isNetworkType', () => {
    it('treats regular databases as network types', () => {
      expect(isNetworkType('MYSQL')).toBe(true);
      expect(isNetworkType('ORACLE')).toBe(true);
      expect(isNetworkType('POSTGRESQL')).toBe(true);
      expect(isNetworkType('TDENGINE')).toBe(true);
      expect(isNetworkType('POLARIS')).toBe(true);
      expect(isNetworkType('YMATRIX')).toBe(true);
      expect(isNetworkType('KINGBASE')).toBe(true);
      expect(isNetworkType('TRINO')).toBe(true);
      expect(isNetworkType('HIVE')).toBe(true);
      expect(isNetworkType('GBASE8S')).toBe(true);
    });

    it('excludes duckdb and ducklake', () => {
      expect(isNetworkType('DUCKDB')).toBe(false);
      expect(isNetworkType('DUCKLAKE')).toBe(false);
    });
  });
});
