import { createSyncProgressParser, parseSyncProgress } from './sync-progress';

const line = (thread: string, message: string): string => `2026-12-09 21:28:00 - [${thread}] - [INFO] ${message}\n`;

describe('sync progress parser', () => {
  it('parses partial table totals and counts completed rows without double counting', () => {
    const parser = createSyncProgressParser();

    const state = parser.consume(
      [
        line('StreamJdbcInput-1', '获取schema main 下的所有表，共 7 个表.'),
        line('StreamJdbcInput-1', '表 multi_read_source 待读取 50000 行，不超过 splitSize 100000，整表读取'),
        line('StreamJdbcInput-3', '已处理 10000 条记录, table: multi_read_source'),
        line('StreamJdbcInput-1', '表 ods_order 同步完成，共处理 40 条记录'),
        line('StreamJdbcInput-3', '已处理 20000 条记录, table: multi_read_source'),
        line('StreamJdbcInput-3', '表 multi_read_source 同步完成，共处理 50000 条记录'),
      ].join(''),
    );

    expect(state.readRows).toBe(50040);
    expect(state.knownReadRows).toBe(50000);
    expect(state.knownTotalRows).toBe(50000);
    expect(state.percent).toBe(100);
    expect(state.currentTable).toBe('multi_read_source');
    expect(state.totalTables).toBe(7);
    expect(state.knownTableCount).toBe(1);
    expect(state.isPartialTotal).toBe(true);
  });

  it('tracks active partitions by thread and replaces cumulative values', () => {
    const parser = createSyncProgressParser();

    parser.consume(
      [
        line('Input-1', '表 t 待读取 30000 行，使用主键 id 分区，splitSize 10000，实际分区数 3'),
        line('Input-1', '已处理 10000 条记录, table: t'),
      ].join(''),
    );
    expect(parser.consume('').readRows).toBe(10000);

    let state = parser.consume(line('Input-2', '已处理 5000 条记录, table: t'));
    expect(state.readRows).toBe(15000);

    state = parser.consume(line('Input-1', '已处理 20000 条记录, table: t'));
    expect(state.readRows).toBe(25000);

    state = parser.consume(line('Input-1', '表 t 同步完成，共处理 20000 条记录'));
    expect(state.readRows).toBe(25000);

    state = parser.consume(line('Input-1', '已处理 5000 条记录, table: t'));
    expect(state.readRows).toBe(30000);
    expect(state.percent).toBe(100);
  });

  it('parses the sample multi-table sync log', () => {
    const parser = createSyncProgressParser();

    const state = parser.consume(
      [
        line('StreamJdbcInput-YMmfYbbN-1', '获取schema main 下的所有表，共 7 个表.'),
        line('StreamJdbcInput-YMmfYbbN-1', '表 __ddl_probe 没有可用的单列主键，整表作为一个分区读取'),
        line('StreamJdbcInput-YMmfYbbN-1', '表 __ddl_probe 同步完成，共处理 0 条记录'),
        line('StreamJdbcInput-YMmfYbbN-4', '表 aa 没有可用的单列主键，整表作为一个分区读取'),
        line('StreamJdbcInput-YMmfYbbN-4', '表 aa 同步完成，共处理 1 条记录'),
        line('StreamJdbcInput-YMmfYbbN-3', '表 multi_read_source 待读取 50000 行，不超过 splitSize 100000，整表读取'),
        line('StreamJdbcInput-YMmfYbbN-3', '已处理 10000 条记录, table: multi_read_source'),
        line('StreamJdbcInput-YMmfYbbN-3', '已处理 20000 条记录, table: multi_read_source'),
        line('StreamJdbcInput-YMmfYbbN-3', '已处理 30000 条记录, table: multi_read_source'),
        line('StreamJdbcInput-YMmfYbbN-1', '表 ods_order 同步完成，共处理 40 条记录'),
        line('StreamJdbcInput-YMmfYbbN-4', '表 ods_product_category 同步完成，共处理 6 条记录'),
        line('StreamJdbcInput-YMmfYbbN-2', '表 ods_date 同步完成，共处理 1096 条记录'),
        line('StreamJdbcInput-YMmfYbbN-1', '表 ods_store 同步完成，共处理 5 条记录'),
        line('StreamJdbcInput-YMmfYbbN-3', '已处理 40000 条记录, table: multi_read_source'),
        line('StreamJdbcInput-YMmfYbbN-3', '已处理 50000 条记录, table: multi_read_source'),
        line('StreamJdbcInput-YMmfYbbN-3', '表 multi_read_source 同步完成，共处理 50000 条记录'),
      ].join(''),
    );

    expect(state.readRows).toBe(51148);
    expect(state.knownReadRows).toBe(50000);
    expect(state.knownTotalRows).toBe(50000);
    expect(state.percent).toBe(100);
    expect(state.totalTables).toBe(7);
    expect(state.isPartialTotal).toBe(true);
  });

  it('shows only read rows when no table total is available', () => {
    const parser = createSyncProgressParser();

    const state = parser.consume(
      [
        line('Input-1', '表 a 同步完成，共处理 10 条记录'),
        line('Input-2', '表 b 同步完成，共处理 20 条记录'),
        line('Input-1', '获取schema main 下的所有表，共 2 个表.'),
      ].join(''),
    );

    expect(state.available).toBe(true);
    expect(state.readRows).toBe(30);
    expect(state.knownTotalRows).toBeNull();
    expect(state.percent).toBeNull();
    expect(state.totalTables).toBe(2);
    expect(state.isPartialTotal).toBe(false);
  });

  it('marks logs without sync progress as unavailable', () => {
    const parser = createSyncProgressParser();

    const state = parser.consume(line('ShellJob-1', '普通任务执行完成'));

    expect(state.available).toBe(false);
    expect(state.readRows).toBe(0);
    expect(state.knownTotalRows).toBeNull();
  });

  it('buffers a line that is split across log chunks', () => {
    const parser = createSyncProgressParser();

    let state = parser.consume('2026-12-09 21:28:00 - [Input-1] - [INFO] 表 t 待读取 50');
    expect(state.knownTotalRows).toBeNull();

    state = parser.consume('000 行，整表读取\n');
    expect(state.knownTotalRows).toBe(50000);
  });

  it('flushes a final complete line without a trailing newline', () => {
    const parser = createSyncProgressParser();

    let state = parser.consume('2026-12-09 21:28:00 - [Input-1] - [INFO] 表 t 同步完成，共处理 100 条记录');
    expect(state.readRows).toBe(0);

    state = parser.consume('\n');
    expect(state.readRows).toBe(100);
  });

  it('parses a complete log text', () => {
    const state = parseSyncProgress(
      [line('Input-1', '表 t 待读取 100 行，整表读取').trimEnd(), line('Input-1', '表 t 同步完成，共处理 100 条记录').trimEnd()].join('\n'),
    );

    expect(state.available).toBe(true);
    expect(state.readRows).toBe(100);
    expect(state.knownTotalRows).toBe(100);
    expect(state.percent).toBe(100);
  });

  it('resets when a new attempt starts', () => {
    const parser = createSyncProgressParser();

    parser.consume([line('Input-1', '表 t 待读取 100 行'), line('Input-1', '已处理 50 条记录, table: t')].join(''));
    expect(parser.consume('').readRows).toBe(50);

    const state = parser.consume(
      [
        '2026-12-09 21:28:00 - 开始执行（第 2/2 次尝试）\n',
        line('Input-1', '表 t 待读取 200 行'),
        line('Input-1', '已处理 20 条记录, table: t'),
      ].join(''),
    );

    expect(state.readRows).toBe(20);
    expect(state.knownTotalRows).toBe(200);
  });

  it('parses SQL input queue and completion logs', () => {
    const parser = createSyncProgressParser();

    const state = parser.consume(
      [
        line('SqlInput-1', '已发送 1000 条记录到队列, 表名: result_table'),
        line('SqlInput-1', 'SQL查询执行完成，共处理 2500 条记录, 表名: result_table'),
      ].join(''),
    );

    expect(state.readRows).toBe(2500);
    expect(state.currentTable).toBe('result_table');
    expect(state.percent).toBeNull();
  });

  it('handles completed partitions with known total rows', () => {
    const parser = createSyncProgressParser();

    let state = parser.consume(
      [
        line('Input-1', '表 t 使用主键 id 分区，待读取 30000 行，splitSize 10000，实际分区数 3'),
        line('Input-1', '表 t 同步完成，共处理 10000 条记录'),
        line('Input-2', '表 t 同步完成，共处理 10000 条记录'),
      ].join(''),
    );
    expect(state.readRows).toBe(20000);
    expect(state.knownReadRows).toBe(20000);
    expect(state.percent).toBeCloseTo(66.67, 1);

    state = parser.consume(
      [line('Input-3', '已处理 5000 条记录, table: t'), line('Input-3', '表 t 同步完成，共处理 10000 条记录')].join(''),
    );
    expect(state.readRows).toBe(30000);
    expect(state.percent).toBe(100);
  });
});
