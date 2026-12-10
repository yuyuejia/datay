export interface SyncProgressState {
  /** 是否从日志中识别到同步进度。 */
  available: boolean;
  /** 已同步总条数：已完成分区 + 当前各线程正在处理的条数。 */
  readRows: number;
  /** 有总行数统计的表，已经读取的条数。 */
  knownReadRows: number;
  /** 有总行数统计的表的行数总和；没有总行数时为 null。 */
  knownTotalRows: number | null;
  /** 百分比；没有总行数时为 null。 */
  percent: number | null;
  /** 当前正在读取的表。 */
  currentTable: string | null;
  /** 日志中声明的总表数。 */
  totalTables: number | null;
  /** 有总行数统计的表数量。 */
  knownTableCount: number;
  /** 是否只有部分表拿到了总行数。 */
  isPartialTotal: boolean;
}

interface ActiveProgress {
  table: string;
  rows: number;
}

export interface SyncProgressParser {
  consume(chunk: string | null | undefined): SyncProgressState;
  reset(): void;
}

const THREAD_MESSAGE_PATTERN = /\s-\s\[([^\]]+)\]\s-\s\[[A-Z]+\]\s(.*)$/;
const ATTEMPT_START_PATTERN = /开始执行（第\s*\d+\s*\/\s*\d+\s*次尝试）/;
const SCHEMA_TABLE_COUNT_PATTERN = /获取schema\s+.+?\s+下的所有表，共\s+([\d,]+)\s+个表/;
const PRIMARY_KEY_TOTAL_PATTERN = /表\s+(.+?)\s+使用主键\s+.+?\s*待读取\s+([\d,]+)\s+行/;
const TABLE_TOTAL_PATTERN = /表\s+(.+?)\s+待读取\s+([\d,]+)\s+行/;
const TABLE_NO_PRIMARY_KEY_PATTERN = /表\s+(.+?)\s+没有可用的单列主键/;
const TABLE_COMPLETION_PATTERN = /表\s+(.+?)\s+(?:同步完成|读取完成)，共处理\s+([\d,]+)\s+条记录/;
const SQL_COMPLETION_PATTERN = /SQL查询执行完成，共处理\s+([\d,]+)\s+条记录,\s*表名:\s*(.+?)\s*$/;
const PROCESSED_PATTERN = /已处理\s+([\d,]+)\s+条记录,\s*table:\s*(.+?)\s*$/;
const SENT_TO_QUEUE_PATTERN = /已发送\s+([\d,]+)\s+条记录到队列,\s*表名:\s*(.+?)\s*$/;

function parseCount(value: string): number {
  const parsed = Number(value.replace(/,/g, ''));
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : 0;
}

function activeKey(thread: string | null, table: string): string {
  return thread || `table:${table}`;
}

export function createSyncProgressParser(): SyncProgressParser {
  const tableTotals = new Map<string, number>();
  const completedByTable = new Map<string, number>();
  const activeByThread = new Map<string, ActiveProgress>();
  const seenTables = new Set<string>();
  let totalTables: number | null = null;
  let currentTable: string | null = null;
  let hasData = false;
  let lineBuffer = '';

  const clearState = () => {
    tableTotals.clear();
    completedByTable.clear();
    activeByThread.clear();
    seenTables.clear();
    totalTables = null;
    currentTable = null;
    hasData = false;
  };

  const snapshot = (): SyncProgressState => {
    let completedRows = 0;
    for (const rows of completedByTable.values()) {
      completedRows += rows;
    }

    let activeRows = 0;
    for (const active of activeByThread.values()) {
      activeRows += active.rows;
    }

    let knownReadRows = 0;
    for (const [table, rows] of completedByTable) {
      if (tableTotals.has(table)) {
        knownReadRows += rows;
      }
    }
    for (const active of activeByThread.values()) {
      if (tableTotals.has(active.table)) {
        knownReadRows += active.rows;
      }
    }

    const knownTotalRows = tableTotals.size > 0 ? Array.from(tableTotals.values()).reduce((sum, rows) => sum + rows, 0) : null;
    let percent: number | null = null;
    if (knownTotalRows !== null) {
      percent = knownTotalRows === 0 ? 100 : Math.min(100, (knownReadRows / knownTotalRows) * 100);
    }

    const knownTableCount = tableTotals.size;
    const isPartialTotal =
      knownTotalRows !== null && (seenTables.size > knownTableCount || (totalTables !== null && knownTableCount < totalTables));

    return {
      available: hasData,
      readRows: completedRows + activeRows,
      knownReadRows,
      knownTotalRows,
      percent,
      currentTable,
      totalTables,
      knownTableCount,
      isPartialTotal,
    };
  };

  const finishPartition = (thread: string | null, table: string, rows: number) => {
    hasData = true;
    seenTables.add(table);
    currentTable = table;
    completedByTable.set(table, (completedByTable.get(table) || 0) + rows);
    activeByThread.delete(activeKey(thread, table));
  };

  const recordActive = (thread: string | null, table: string, rows: number) => {
    hasData = true;
    seenTables.add(table);
    currentTable = table;
    activeByThread.set(activeKey(thread, table), { table, rows });
  };

  const consumeLine = (rawLine: string) => {
    const line = rawLine.trim();
    if (!line) {
      return;
    }

    if (ATTEMPT_START_PATTERN.test(line)) {
      clearState();
      return;
    }

    const threadMatch = line.match(THREAD_MESSAGE_PATTERN);
    const thread = threadMatch?.[1] || null;
    const message = (threadMatch?.[2] || line).trim();

    const schemaMatch = message.match(SCHEMA_TABLE_COUNT_PATTERN);
    if (schemaMatch) {
      hasData = true;
      totalTables = parseCount(schemaMatch[1]);
      return;
    }

    const primaryKeyTotalMatch = message.match(PRIMARY_KEY_TOTAL_PATTERN);
    const tableTotalMatch = primaryKeyTotalMatch || message.match(TABLE_TOTAL_PATTERN);
    if (tableTotalMatch) {
      hasData = true;
      const table = tableTotalMatch[1].trim();
      const total = parseCount(tableTotalMatch[2]);
      seenTables.add(table);
      tableTotals.set(table, Math.max(tableTotals.get(table) || 0, total));
      currentTable = table;
      return;
    }

    const noPrimaryKeyMatch = message.match(TABLE_NO_PRIMARY_KEY_PATTERN);
    if (noPrimaryKeyMatch) {
      hasData = true;
      const table = noPrimaryKeyMatch[1].trim();
      seenTables.add(table);
      currentTable = table;
      return;
    }

    const processedMatch = message.match(PROCESSED_PATTERN);
    if (processedMatch) {
      recordActive(thread, processedMatch[2].trim(), parseCount(processedMatch[1]));
      return;
    }

    const sentMatch = message.match(SENT_TO_QUEUE_PATTERN);
    if (sentMatch) {
      recordActive(thread, sentMatch[2].trim(), parseCount(sentMatch[1]));
      return;
    }

    const tableCompletionMatch = message.match(TABLE_COMPLETION_PATTERN);
    if (tableCompletionMatch) {
      finishPartition(thread, tableCompletionMatch[1].trim(), parseCount(tableCompletionMatch[2]));
      return;
    }

    const sqlCompletionMatch = message.match(SQL_COMPLETION_PATTERN);
    if (sqlCompletionMatch) {
      finishPartition(thread, sqlCompletionMatch[2].trim(), parseCount(sqlCompletionMatch[1]));
    }
  };

  return {
    consume(chunk: string | null | undefined): SyncProgressState {
      if (!chunk) {
        return snapshot();
      }

      lineBuffer += chunk;
      const lines = lineBuffer.split(/\r?\n/);
      lineBuffer = lines.pop() || '';
      for (const line of lines) {
        consumeLine(line);
      }
      return snapshot();
    },

    reset(): void {
      clearState();
      lineBuffer = '';
    },
  };
}

export function parseSyncProgress(logText: string | null | undefined): SyncProgressState {
  const parser = createSyncProgressParser();
  parser.consume(logText || '');
  return parser.consume('\n');
}
