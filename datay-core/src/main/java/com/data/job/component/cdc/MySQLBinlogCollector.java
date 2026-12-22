package com.data.job.component.cdc;

import com.alibaba.fastjson2.JSONObject;
import com.data.job.DatasourceInfo;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import com.github.shyiko.mysql.binlog.BinaryLogClient;
import com.github.shyiko.mysql.binlog.event.*;
import com.github.shyiko.mysql.binlog.event.deserialization.EventDeserializer;
import com.github.shyiko.mysql.binlog.event.deserialization.MissingTableMapEventException;
import com.github.shyiko.mysql.binlog.event.deserialization.json.JsonBinary;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.alter.RenameTableStatement;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.drop.Drop;
import net.sf.jsqlparser.statement.truncate.Truncate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Serializable;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MySQL Binlog采集器
 * 使用mysql-binlog-connector-java库进行Binlog采集和解析
 */
public class MySQLBinlogCollector {

    private static final Logger log = LoggerFactory.getLogger(MySQLBinlogCollector.class);

    /** 默认的从库 server-id，可通过 {@link #setServerId(long)} 覆盖。 */
    public static final long DEFAULT_SERVER_ID = 1000L;

    /** MySQL server_id 为无符号 32 位整数。 */
    private static final long MAX_SERVER_ID = 4294967295L;

    /** 默认最大重连次数：连续失败超过该次数后终止任务。 */
    public static final int DEFAULT_RECONNECT_MAX_ATTEMPTS = 5;

    /** 默认重连间隔（毫秒）。 */
    public static final long DEFAULT_RECONNECT_INTERVAL_MS = 3000L;

    /**
     * 连接稳定判定阈值：连接存活达到该时长后，下一次断线会重新累计重连次数，
     * 避免“连上后短暂断开”被误判为连续失败，也避免长期运行后的偶发断线直接耗尽重试次数。
     */
    private static final long STABLE_CONNECTION_MILLIS = 10_000L;

    private final BinaryLogClient client;
    private final BinlogEventHandler eventHandler;

    // 表映射缓存，用于TABLE_MAP事件
    private final Map<Long, TableMeta> tableMapCache = new ConcurrentHashMap<>();

    // 配置信息
    private DatasourceInfo datasourceInfo;
    private final String host;
    private final int port;
    private final String username;
    private final String password;

    private volatile Pattern databaseNamePattern;
    private volatile Pattern tableNamePattern;

    /**
     * 匹配带 {@code TABLE} 关键字的 DDL 目标，第一个分组为可选的库名（{@code db.tbl} 形式），
     * 第二个分组为表名。
     */
    private static final Pattern DDL_TABLE_PATTERN = Pattern.compile(
        "(?i)\\b(?:alter|create|truncate|drop)\\s+table\\s+(?:if\\s+(?:not\\s+)?exists\\s+)?" +
        "(?:([`\"']?[\\w$]+[`\"']?)\\s*\\.\\s*)?([`\"']?[\\w$]+[`\"']?)"
    );

    /** 匹配 {@code TRUNCATE db.tbl} 这种省略 {@code TABLE} 关键字的写法。 */
    private static final Pattern DDL_TRUNCATE_PATTERN = Pattern.compile(
        "(?i)\\btruncate\\s+(?:([`\"']?[\\w$]+[`\"']?)\\s*\\.\\s*)?([`\"']?[\\w$]+[`\"']?)"
    );

    /** 匹配 {@code RENAME TABLE db.old TO db.new}，只取第一个被重命名的表。 */
    private static final Pattern DDL_RENAME_TABLE_PATTERN = Pattern.compile(
        "(?i)\\brename\\s+table\\s+(?:([`\"']?[\\w$]+[`\"']?)\\s*\\.\\s*)?([`\"']?[\\w$]+[`\"']?)"
    );

    /**
     * 匹配视图、存储过程、函数、触发器、事件等库级对象 DDL。
     * 这类 DDL 没有可解析的目标表，当前不参与下游同步。
     */
    private static final Pattern DDL_SCHEMA_OBJECT_PATTERN = Pattern.compile(
        "(?is)^\\s*(?:" +
        "create\\s+(?:or\\s+replace\\s+)?(?:algorithm\\s*=\\s*\\w+\\s+)?(?:definer\\s*=\\s*\\S+\\s+)?" +
        "(?:sql\\s+security\\s+\\w+\\s+)?view\\b" +
        "|alter\\s+(?:algorithm\\s*=\\s*\\w+\\s+)?(?:definer\\s*=\\s*\\S+\\s+)?" +
        "(?:sql\\s+security\\s+\\w+\\s+)?view\\b" +
        "|create\\s+(?:or\\s+replace\\s+)?(?:definer\\s*=\\s*\\S+\\s+)?(?:procedure|function|trigger|event)\\b" +
        "|alter\\s+(?:definer\\s*=\\s*\\S+\\s+)?(?:procedure|function|event)\\b" +
        "|drop\\s+(?:view|procedure|function|trigger|event)\\b" +
        ")"
    );

    /** 数据库级 DDL 不参与下游同步。 */
    private static final Pattern DDL_DATABASE_PATTERN = Pattern.compile(
        "(?is)^\\s*(?:create|alter|drop)\\s+(?:database|schema)\\b"
    );

    /** 从 JDBC URL 提取 Connector/J 连接时区参数（serverTimezone 为 connectionTimeZone 的别名）。 */
    private static final Pattern JDBC_URL_TIMEZONE_PATTERN = Pattern.compile(
        "(?i)(?:^|[?&])(?:connectionTimeZone|serverTimezone)=([^&]+)"
    );

    /** DDL 目标解析结果；{@code schema} 为空表示语句未限定库名，应回退到 {@code USE} 指定的默认库。 */
    private static final class DdlTarget {

        private final String schema;
        private final String table;

        private DdlTarget(String schema, String table) {
            this.schema = schema;
            this.table = table;
        }
    }

    // 状态信息
    private volatile boolean running = false;
    private String lastBinlogFile;
    private long lastBinlogPosition;

    /**
     * 最近一个安全的事务边界（XID / DDL 之后的位点）。
     *
     * <p>行事件本身处于事务中间，不能作为恢复位点；否则重启时会缺少 TABLE_MAP，
     * 无法解析后续行事件。</p>
     */
    private volatile String committedBinlogFile;
    private volatile long committedBinlogPosition;

    /** 反序列化遇到缺少 TABLE_MAP 时记录为致命错误，避免任务看似运行但不再推进。 */
    private volatile Exception fatalDeserializationError;

    /** 是否收到停止请求；用于区分“手动停止”和“连接异常”。 */
    private volatile boolean stopped = false;

    /** 最近一次成功建立连接的时间；0 表示当前这轮连接未成功建立。 */
    private volatile long connectedAt = 0L;

    /** 连续重连失败的最大次数，超过后任务失败。 */
    private volatile int reconnectMaxAttempts = DEFAULT_RECONNECT_MAX_ATTEMPTS;

    /** 两次重连之间的等待时间（毫秒）。 */
    private volatile long reconnectIntervalMs = DEFAULT_RECONNECT_INTERVAL_MS;

    /** 是否将 DDL 作为 QUERY 事件下发；默认关闭。 */
    private volatile boolean collectDdl = false;

    // 伪装成从库的唯一标识，默认 1000，可配置
    private long serverId = DEFAULT_SERVER_ID;

    /** Binlog TIMESTAMP 是 UTC 瞬时值，转墙上时间时使用的连接时区（延迟解析并缓存）。 */
    private volatile ZoneId sourceTimeZone;

    public MySQLBinlogCollector(String host, int port, String username, String password, BinlogEventHandler eventHandler) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.eventHandler = eventHandler;

        this.client = new BinaryLogClient(host, port, username, password);
        configureClient();
    }

    public MySQLBinlogCollector(DatasourceInfo datasourceInfo, BinlogEventHandler eventHandler) {
        this.datasourceInfo = datasourceInfo;
        this.host = getHostFromUrl(datasourceInfo.getUrl());
        this.port = getPortFromUrl(datasourceInfo.getUrl());
        this.username = datasourceInfo.getUsername();
        this.password = datasourceInfo.getPassword();
        this.eventHandler = eventHandler;

        this.client = new BinaryLogClient(host, port, username, password);
        configureClient();
    }

    /**
     * 从URL中提取主机名
     */
    private String getHostFromUrl(String url) {
        // 简化实现，实际应用中需要解析JDBC URL
        // 格式示例：jdbc:mysql://localhost:3306/database
        if (url.startsWith("jdbc:mysql://")) {
            String[] parts = url.substring(13).split("[:/]");
            return parts.length > 0 ? parts[0] : "localhost";
        }
        return "localhost";
    }

    /**
     * 从URL中提取端口号
     */
    private int getPortFromUrl(String url) {
        // 简化实现，实际应用中需要解析JDBC URL
        if (url.startsWith("jdbc:mysql://")) {
            String[] parts = url.substring(13).split("[:/]");
            if (parts.length > 1) {
                try {
                    return Integer.parseInt(parts[1]);
                } catch (NumberFormatException e) {
                    // 使用默认端口
                }
            }
        }
        return 3306; // MySQL默认端口
    }

    /**
     * 配置Binlog客户端
     */
    private void configureClient() {
        // 设置从库 server-id
        client.setServerId(serverId);

        // 设置事件监听器
        client.registerEventListener(this::handleEvent);

        // CHAR/BINARY 按字节数组反序列化，避免二进制列（VARBINARY/BINARY）被按字符编码解码而丢失数据
        EventDeserializer eventDeserializer = new EventDeserializer();
        // 时间类型按微秒精度返回 epoch 微秒值，避免连接器默认 Date 只保留毫秒导致
        // DATETIME(6)/TIMESTAMP(6)/TIME(6) 在增量同步时丢失微秒部分。
        eventDeserializer.setCompatibilityMode(
            EventDeserializer.CompatibilityMode.CHAR_AND_BINARY_AS_BYTE_ARRAY,
            EventDeserializer.CompatibilityMode.DATE_AND_TIME_AS_LONG_MICRO
        );
        client.setEventDeserializer(eventDeserializer);

        // 设置连接异常处理器
        client.registerLifecycleListener(
            new BinaryLogClient.LifecycleListener() {
                @Override
                public void onConnect(BinaryLogClient client) {
                    log.info("成功连接到MySQL服务器: {}:{}", host, port);
                    running = true;
                    connectedAt = System.currentTimeMillis();
                    if (committedBinlogFile == null || committedBinlogFile.isEmpty()) {
                        committedBinlogFile = client.getBinlogFilename();
                        committedBinlogPosition = client.getBinlogPosition();
                    }
                }

                @Override
                public void onCommunicationFailure(BinaryLogClient client, Exception ex) {
                    log.error("与MySQL服务器通信失败: {}", ex.getMessage(), ex);
                    running = false;
                }

                @Override
                public void onEventDeserializationFailure(BinaryLogClient client, Exception ex) {
                    log.error("Binlog事件反序列化失败: {}", ex.getMessage(), ex);
                    if (isMissingTableMap(ex)) {
                        fatalDeserializationError = ex;
                    }
                }

                @Override
                public void onDisconnect(BinaryLogClient client) {
                    log.info("与MySQL服务器断开连接");
                    running = false;
                }
            }
        );
    }

    /**
     * 启动Binlog采集。
     *
     * <p>连接异常（包括初始连接失败和中途通信中断）不会直接吞掉：会按
     * {@link #reconnectMaxAttempts} 进行重连，只有连续失败次数超过上限后才抛出异常，
     * 由上层 ETL 流程将任务状态置为 FAILED。手动调用 {@link #stop()} 属于正常停止，不会重连。</p>
     */
    public void start() {
        if (running) {
            log.warn("Binlog采集器已经在运行中");
            return;
        }

        if (stopped) {
            // 启动前已经收到停止请求（如任务在提交后立即被取消），直接退出，避免取消后仍建立连接。
            return;
        }
        int failedAttempts = 0;

        while (!stopped) {
            connectedAt = 0L;
            boolean connectThrew = false;
            // 重连时回到最近的事务边界，避免从事务中间恢复导致缺少 TABLE_MAP
            if (committedBinlogFile != null && !committedBinlogFile.isEmpty()) {
                client.setBinlogFilename(committedBinlogFile);
                client.setBinlogPosition(committedBinlogPosition);
            }
            try {
                log.info("开始启动MySQL Binlog采集器，连接: {}:{}，server-id: {}", host, port, serverId);
                client.connect();
            } catch (Exception e) {
                connectThrew = true;
                if (stopped) {
                    log.info("MySQL Binlog采集器已停止，忽略连接异常");
                    break;
                }
                log.error("MySQL Binlog连接失败: {}", e.getMessage(), e);
            }

            if (stopped) {
                break;
            }

            Exception fatal = fatalDeserializationError;
            if (fatal != null) {
                fatalDeserializationError = null;
                running = false;
                throw new RuntimeException(
                    "MySQL Binlog 位点不在事务边界，无法解析后续行事件（缺少 TABLE_MAP）：" +
                    fatal.getMessage() +
                    "。请回退到上一个事务边界，或重新初始化增量同步。",
                    fatal
                );
            }

            // client.connect() 在通信中断时会正常返回（异常由 LifecycleListener 接收），
            // 因此这里需要主动判断：不是主动停止就按连接异常处理并重连。
            long connectedFor = connectedAt > 0 ? System.currentTimeMillis() - connectedAt : 0L;
            if (connectedAt > 0 && connectedFor >= STABLE_CONNECTION_MILLIS) {
                // 上一次连接稳定运行过，重新累计连续失败次数
                failedAttempts = 0;
            }
            failedAttempts++;

            if (failedAttempts > reconnectMaxAttempts) {
                int performedReconnects = Math.max(0, failedAttempts - 1);
                String reason =
                    "MySQL Binlog连接异常，重连 " +
                    performedReconnects +
                    " 次后仍未恢复（最大重连次数 " +
                    reconnectMaxAttempts +
                    "），任务终止";
                log.error(reason);
                running = false;
                throw new RuntimeException(reason);
            }

            long waitMillis = Math.max(0L, reconnectIntervalMs);
            log.warn(
                "MySQL Binlog连接已断开（{}），{} ms 后进行第 {}/{} 次重连",
                connectThrew ? "连接失败" : "通信中断或服务端关闭",
                waitMillis,
                failedAttempts,
                reconnectMaxAttempts
            );
            if (!sleepBeforeReconnect(waitMillis)) {
                break;
            }
        }

        if (stopped) {
            running = false;
        }
    }

    /**
     * 停止Binlog采集。可安全地在重连等待期间调用。
     */
    public synchronized void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        try {
            log.info("停止MySQL Binlog采集器");
            client.disconnect();
        } catch (IOException e) {
            log.error("停止Binlog采集器失败: {}", e.getMessage(), e);
        } finally {
            running = false;
        }
    }

    /**
     * 重连等待，期间可被 {@link #stop()} 快速打断。
     *
     * @return true 表示等待结束且未收到停止请求
     */
    private boolean sleepBeforeReconnect(long millis) {
        long remaining = millis;
        while (remaining > 0 && !stopped) {
            long sleep = Math.min(remaining, 200L);
            try {
                Thread.sleep(sleep);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            remaining -= sleep;
        }
        return !stopped;
    }

    /**
     * 从指定位置开始采集
     */
    public void startFromPosition(String binlogFile, long position) {
        this.committedBinlogFile = binlogFile;
        this.committedBinlogPosition = position;
        this.lastBinlogFile = binlogFile;
        this.lastBinlogPosition = position;
        client.setBinlogFilename(binlogFile);
        client.setBinlogPosition(position);
        start();
    }

    /**
     * 处理Binlog事件
     */
    private void handleEvent(Event event) {
        try {
            EventType eventType = event.getHeader().getEventType();
            // 更新binlog位置
            updateLastPosition(event);

            // 注释：这里处理数据库事务相关的逻辑
            // 注意：在实际生产环境中，需要根据业务需求处理事务边界
            // 当前实现中，我们只处理数据变更事件，不处理完整的事务

            switch (eventType) {
                case TABLE_MAP:
                    handleTableMapEvent(event);
                    break;
                case EXT_WRITE_ROWS:
                case PRE_GA_WRITE_ROWS:
                case WRITE_ROWS:
                    handleWriteRowsEvent(event);
                    break;
                case PRE_GA_UPDATE_ROWS:
                case EXT_UPDATE_ROWS:
                case UPDATE_ROWS:
                    handleUpdateRowsEvent(event);
                    break;
                case EXT_DELETE_ROWS:
                case PRE_GA_DELETE_ROWS:
                case DELETE_ROWS:
                    handleDeleteRowsEvent(event);
                    break;
                case QUERY:
                    handleQueryEvent((QueryEventData) event.getData());
                    break;
                case XID:
                    handleXidEvent((XidEventData) event.getData());
                    break;
                case ROTATE:
                    handleRotateEvent((RotateEventData) event.getData());
                    break;
                case FORMAT_DESCRIPTION:
                    handleFormatDescriptionEvent((FormatDescriptionEventData) event.getData());
                    break;
                default:
                    log.debug("忽略未处理的事件类型: {}", eventType);
            }
        } catch (Exception e) {
            log.error("处理Binlog事件失败: {}", e.getMessage(), e);
            // 创建错误事件并传递给处理器
            BinlogEvent errorEvent = createErrorEvent(event, e);
            eventHandler.handleError(errorEvent, e);
        }
    }

    /**
     * 处理TABLE_MAP事件
     */
    private void handleTableMapEvent(Event event) throws SQLException {
        TableMapEventData eventData = event.getData();
        if (tableMapCache.containsKey(eventData.getTableId())) {
            return;
        }
        if (databaseNamePattern != null && !databaseNamePattern.matcher(eventData.getDatabase()).matches()) {
            return;
        }
        if (tableNamePattern != null && !tableNamePattern.matcher(eventData.getTable()).matches()) {
            return;
        }
        try (Connection connection = DBUtils.getConnection(getDatasourceInfo())) {
            TableMeta tableInfo = DBUtils.getTableMetaData(connection, eventData.getDatabase(), eventData.getTable());
            if (tableInfo.columns().isEmpty()) {
                log.warn("未找到表元数据: {}.{}", eventData.getDatabase(), eventData.getTable());
                return;
            }
            com.data.metadata.DatabaseConverter.enrichSourceTableMeta(
                "mysql", connection, eventData.getDatabase(), eventData.getTable(), tableInfo
            );
            tableMapCache.put(eventData.getTableId(), tableInfo);
        }
        log.debug("处理TABLE_MAP事件: {}.{}", eventData.getDatabase(), eventData.getTable());
    }

    /**
     * 将 Binlog 中的 ENUM 下标 / SET 位图转换为源库展示值。
     */
    private Object decodeColumnValue(ColumnMeta column, Object value) {
        if (value == null || column == null) {
            return value;
        }
        String definition = column.getTypeDefinition() == null ? "" : column.getTypeDefinition().trim();
        String upper = definition.toUpperCase();
        if (upper.isEmpty() && column.getType() != null) {
            upper = column.getType().trim().toUpperCase();
        }
        try {
            // BIT(1) 统一转为 0/1，避免 DuckDB 等目标收到 BitSet/Boolean 后绑定失败
            if (upper.startsWith("BIT") && column.getLength() <= 1 && value != null) {
                if (value instanceof Boolean bool) {
                    return bool ? 1 : 0;
                }
                if (value instanceof java.util.BitSet bits) {
                    return bits.get(0) ? 1 : 0;
                }
            }
            // 兼容 DATE_AND_TIME_AS_LONG_MICRO：连接器返回 epoch 微秒（UTC 基准）。
            // 无时区的 DATETIME/DATE/TIME 按 UTC 墙上时间还原，TIMESTAMP 是瞬时值，
            // 按 JDBC URL 声明的连接时区还原为源库墙上时间，与全量/查询读取保持一致。
            if (value instanceof Long micros && isTemporalType(upper)) {
                return decodeTemporalMicros(upper, micros);
            }
            // 兼容未开启微秒模式时连接器返回的 java.sql.Timestamp
            if (value instanceof java.sql.Timestamp timestamp && upper.startsWith("TIMESTAMP")) {
                return LocalDateTime.ofInstant(timestamp.toInstant(), resolveSourceTimeZone());
            }
            // 固定长度 BINARY(n)：Binlog 会去掉尾部 0x00，按列长度补回，保持与源库一致
            if (value instanceof byte[] && ("BINARY".equalsIgnoreCase(column.getType()) || upper.startsWith("BINARY("))) {
                byte[] bytes = (byte[]) value;
                if (column.getLength() > bytes.length) {
                    byte[] padded = new byte[column.getLength()];
                    System.arraycopy(bytes, 0, padded, 0, bytes.length);
                    return padded;
                }
                return bytes;
            }
            // MySQL Binlog 的 JSON 列是 MySQL 内部二进制格式，需要按 JsonBinary 解析成文本
            if (value instanceof byte[] && (upper.startsWith("JSON") || "JSON".equalsIgnoreCase(column.getType()))) {
                return JsonBinary.parseAsString((byte[]) value);
            }
            // Binlog 连接器按有符号数返回 UNSIGNED 整数，需要按列定义还原为无符号值
            if (value instanceof Number && upper.contains("UNSIGNED")) {
                return normalizeUnsigned(definition, (Number) value);
            }
            if (upper.startsWith("ENUM(")) {
                List<String> members = parseTypeMembers(definition);
                int index = value instanceof Number ? ((Number) value).intValue() : Integer.parseInt(value.toString());
                return index >= 1 && index <= members.size() ? members.get(index - 1) : "";
            }
            if (upper.startsWith("SET(")) {
                long mask = value instanceof Number ? ((Number) value).longValue() : Long.parseLong(value.toString());
                List<String> members = parseTypeMembers(definition);
                List<String> selected = new ArrayList<>();
                for (int i = 0; i < members.size(); i++) {
                    if ((mask & (1L << i)) != 0) {
                        selected.add(members.get(i));
                    }
                }
                return String.join(",", selected);
            }
        } catch (Exception e) {
            log.debug("解析 {} 列值失败: {}", column.getName(), e.getMessage());
        }
        return value;
    }

    private static boolean isTemporalType(String upperType) {
        if (upperType == null) {
            return false;
        }
        return upperType.startsWith("DATETIME") ||
            upperType.startsWith("TIMESTAMP") ||
            upperType.startsWith("TIME") ||
            upperType.equals("DATE") ||
            upperType.startsWith("DATE(");
    }

    private Object decodeTemporalMicros(String upperType, long micros) {
        long seconds = Math.floorDiv(micros, 1_000_000L);
        long nanoAdjustment = Math.floorMod(micros, 1_000_000L) * 1_000L;
        if (upperType.startsWith("TIMESTAMP")) {
            return LocalDateTime.ofInstant(
                Instant.ofEpochSecond(seconds, nanoAdjustment),
                resolveSourceTimeZone()
            );
        }
        if (upperType.startsWith("DATETIME")) {
            return LocalDateTime.ofEpochSecond(seconds, (int) nanoAdjustment, ZoneOffset.UTC);
        }
        if (upperType.startsWith("TIME")) {
            return LocalDateTime.ofEpochSecond(seconds, (int) nanoAdjustment, ZoneOffset.UTC).toLocalTime();
        }
        if (upperType.equals("DATE") || upperType.startsWith("DATE(")) {
            return LocalDate.ofEpochDay(Math.floorDiv(seconds, 86_400L));
        }
        return LocalDateTime.ofEpochSecond(seconds, (int) nanoAdjustment, ZoneOffset.UTC);
    }

    /**
     * 解析 JDBC URL 的连接时区；未配置或驱动使用 LOCAL 时回退到 JVM 默认时区。
     */
    private ZoneId resolveSourceTimeZone() {
        ZoneId zone = sourceTimeZone;
        if (zone != null) {
            return zone;
        }
        ZoneId resolved = null;
        String url = datasourceInfo == null ? null : datasourceInfo.getUrl();
        if (url != null) {
            Matcher matcher = JDBC_URL_TIMEZONE_PATTERN.matcher(url);
            if (matcher.find()) {
                String raw = URLDecoder.decode(matcher.group(1), StandardCharsets.UTF_8).trim();
                if (!raw.isEmpty() && !"LOCAL".equalsIgnoreCase(raw) && !"SERVER".equalsIgnoreCase(raw)) {
                    try {
                        resolved = ZoneId.of(raw);
                    } catch (Exception ignored) {
                        // 无法识别的时区标识回退 JVM 默认时区
                    }
                }
            }
        }
        if (resolved == null) {
            resolved = ZoneId.systemDefault();
        }
        sourceTimeZone = resolved;
        return resolved;
    }

    /**
     * 将 Binlog 中的有符号值还原为 MySQL UNSIGNED 整数。
     */
    private Object normalizeUnsigned(String definition, Number value) {
        String base = definition.trim().toLowerCase();
        long raw = value.longValue();
        if (base.startsWith("tinyint")) {
            return (int) (raw & 0xFFL);
        }
        if (base.startsWith("smallint")) {
            return (int) (raw & 0xFFFFL);
        }
        if (base.startsWith("mediumint")) {
            return (int) (raw & 0xFFFFFFL);
        }
        if (base.startsWith("int")) {
            return raw & 0xFFFFFFFFL;
        }
        if (base.startsWith("bigint")) {
            java.math.BigInteger result = java.math.BigInteger.valueOf(raw);
            return raw < 0 ? result.add(java.math.BigInteger.ONE.shiftLeft(64)) : result;
        }
        return value;
    }

    /**
     * 解析 {@code enum('a','b')} / {@code set('x','y')} 中的成员列表。
     */
    private List<String> parseTypeMembers(String definition) {
        List<String> members = new ArrayList<>();
        int open = definition.indexOf('(');
        int close = definition.lastIndexOf(')');
        String body = open >= 0 && close > open ? definition.substring(open + 1, close) : definition;
        Matcher matcher = Pattern.compile("'((?:[^']|'')*)'").matcher(body);
        while (matcher.find()) {
            members.add(matcher.group(1).replace("''", "'"));
        }
        return members;
    }

    /**
     * 处理INSERT事件
     */
    private void handleWriteRowsEvent(Event event) {
        WriteRowsEventData data = event.getData();
        TableMeta tableInfo = tableMapCache.get(data.getTableId());

        if (tableInfo != null) {
            for (Object[] row : data.getRows()) {
                BinlogEvent binlogEvent = createBinlogEvent(BinlogEvent.EventType.INSERT, tableInfo, event);
                binlogEvent.setAfterData(convertRowToMap(tableInfo, row, data.getIncludedColumns()));
                eventHandler.handleEvent(binlogEvent);
            }
        }
    }

    /**
     * 处理UPDATE事件
     */
    private void handleUpdateRowsEvent(Event event) {
        UpdateRowsEventData data = event.getData();
        TableMeta tableInfo = tableMapCache.get(data.getTableId());

        if (tableInfo != null) {
            for (Map.Entry<Serializable[], Serializable[]> row : data.getRows()) {
                BinlogEvent binlogEvent = createBinlogEvent(BinlogEvent.EventType.UPDATE, tableInfo, event);
                binlogEvent.setBeforeData(convertRowToMap(tableInfo, row.getKey(), data.getIncludedColumns()));
                binlogEvent.setAfterData(convertRowToMap(tableInfo, row.getValue(), data.getIncludedColumns()));
                eventHandler.handleEvent(binlogEvent);
            }
        }
    }

    /**
     * 处理DELETE事件
     */
    private void handleDeleteRowsEvent(Event event) {
        DeleteRowsEventData data = event.getData();
        TableMeta tableInfo = tableMapCache.get(data.getTableId());

        if (tableInfo != null) {
            for (Object[] row : data.getRows()) {
                BinlogEvent binlogEvent = createBinlogEvent(BinlogEvent.EventType.DELETE, tableInfo, event);
                binlogEvent.setBeforeData(convertRowToMap(tableInfo, row, data.getIncludedColumns()));
                eventHandler.handleEvent(binlogEvent);
            }
        }
    }

    /**
     * 处理QUERY事件
     */
    private void handleQueryEvent(QueryEventData data) {
        // 注释：这里可以处理DDL语句或其他查询
        // 当前实现中，我们主要关注数据变更事件，QUERY事件可以用于监控DDL变更
        log.debug("处理QUERY事件: {}", data.getSql());
        if (!isQueryDDL(data.getSql().toLowerCase())) {
            return;
        }

        DdlTarget target = parseDdlTarget(data.getSql());
        // 视图、存储过程、函数、触发器、事件及数据库级 DDL 不参与下游同步
        if (isSchemaObjectDdl(data.getSql()) || isDatabaseDdl(data.getSql())) {
            log.debug("库级对象或数据库 DDL 不参与同步，跳过下发: {}", data.getSql());
            return;
        }
        // DDL 语句中显式限定的库名优先于 USE 指定的默认库：
        // 例如 USE hk_test; ALTER TABLE hk_dba.t ... 应按 hk_dba 过滤和下发。
        String database = target != null && target.schema != null ? target.schema : data.getDatabase();

        // 按数据库/表过滤，避免同步其它库的 DDL 到目标端
        if (
            databaseNamePattern != null &&
            database != null &&
            !databaseNamePattern.matcher(database).matches()
        ) {
            return;
        }
        if (tableNamePattern != null) {
            String table = target == null ? null : target.table;
            if (table == null || !tableNamePattern.matcher(table).matches()) {
                return;
            }
        }
        // DDL 后表结构已变化，清空 TABLE_MAP 缓存，后续行事件重新读取最新元数据
        tableMapCache.clear();
        if (collectDdl) {
            BinlogEvent binlogEvent = new BinlogEvent(BinlogEvent.EventType.QUERY, database, null);
            binlogEvent.setBinlogFileName(getLastBinlogFile());
            binlogEvent.setBinlogPosition(getLastBinlogPosition());
            binlogEvent.setQuery(data.getSql());
            eventHandler.handleEvent(binlogEvent);
        } else {
            log.debug("DDL 采集已关闭，跳过下发: {}", data.getSql());
        }

        // DDL 是自动提交的，可视为事务边界
        String file = getLastBinlogFile();
        if (file == null || file.isEmpty()) {
            file = client.getBinlogFilename();
        }
        long position = getLastBinlogPosition();
        if (file != null && !file.isEmpty() && position > 0) {
            committedBinlogFile = file;
            committedBinlogPosition = position;
            eventHandler.checkpoint(file, String.valueOf(position));
        }
    }

    /**
     * 从 DDL 语句中解析目标库和表，用于库/表过滤。
     *
     * <p>支持 {@code db.tbl} 与 {@code `db`.`tbl`} 两种限定形式；未限定库名时返回的
     * {@link DdlTarget#schema} 为 {@code null}，由调用方回退到 {@code USE} 指定的默认库。</p>
     */
    private DdlTarget parseDdlTarget(String sql) {
        if (sql == null) {
            return null;
        }
        DdlTarget target = parseDdlTargetByJsqlParser(sql);
        // JSqlParser 未覆盖的 MySQL 方言写法回退到正则解析，保证过滤行为尽量不丢失
        return target != null ? target : parseDdlTargetByRegex(sql);
    }

    /**
     * 使用 JSqlParser 解析 DDL，读取目标表及其显式限定的库名。
     *
     * @return 解析结果；非表级 DDL 或解析失败时返回 {@code null}
     */
    private DdlTarget parseDdlTargetByJsqlParser(String sql) {
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            Table table;
            if (statement instanceof Alter) {
                table = ((Alter) statement).getTable();
            } else if (statement instanceof CreateTable) {
                table = ((CreateTable) statement).getTable();
            } else if (statement instanceof Drop) {
                Drop drop = (Drop) statement;
                if (drop.getType() == null || !"TABLE".equalsIgnoreCase(drop.getType().trim())) {
                    return null;
                }
                table = drop.getName();
            } else if (statement instanceof Truncate) {
                Truncate truncate = (Truncate) statement;
                table = truncate.getTable();
                if (table == null && truncate.getTables() != null && !truncate.getTables().isEmpty()) {
                    table = truncate.getTables().get(0);
                }
            } else if (statement instanceof RenameTableStatement) {
                Set<Map.Entry<Table, Table>> tableNames = ((RenameTableStatement) statement).getTableNames();
                if (tableNames == null || tableNames.isEmpty()) {
                    return null;
                }
                table = tableNames.iterator().next().getKey();
            } else {
                return null;
            }
            return toDdlTarget(table);
        } catch (Exception e) {
            log.debug("JSqlParser 解析 DDL 失败，回退正则解析: {}", e.getMessage());
            return null;
        }
    }

    private DdlTarget toDdlTarget(Table table) {
        if (table == null) {
            return null;
        }
        String tableName = table.getUnquotedName();
        if (tableName == null || tableName.isEmpty()) {
            return null;
        }
        // MySQL 的 db.tbl 在 JSqlParser 中按 schema.table 解析；兼容按 database 解析的写法
        String schema = table.getUnquotedSchemaName();
        if (schema == null || schema.isEmpty()) {
            schema = table.getUnquotedDatabaseName();
        }
        return new DdlTarget(schema == null || schema.isEmpty() ? null : schema, tableName);
    }

    /**
     * JSqlParser 解析失败时的兜底实现。
     */
    private DdlTarget parseDdlTargetByRegex(String sql) {
        Matcher matcher = DDL_TABLE_PATTERN.matcher(sql);
        if (!matcher.find()) {
            matcher = DDL_RENAME_TABLE_PATTERN.matcher(sql);
            if (!matcher.find()) {
                matcher = DDL_TRUNCATE_PATTERN.matcher(sql);
                if (!matcher.find()) {
                    return null;
                }
            }
        }
        String table = unquoteIdentifier(matcher.group(2));
        if (table == null || table.isEmpty()) {
            return null;
        }
        return new DdlTarget(unquoteIdentifier(matcher.group(1)), table);
    }

    /**
     * 去掉标识符两侧的反引号 / 双引号 / 单引号。
     */
    private String unquoteIdentifier(String identifier) {
        if (identifier == null) {
            return null;
        }
        String trimmed = identifier.trim();
        if (trimmed.length() < 2) {
            return trimmed;
        }
        char first = trimmed.charAt(0);
        char last = trimmed.charAt(trimmed.length() - 1);
        if (
            (first == '`' && last == '`') ||
            (first == '"' && last == '"') ||
            (first == '\'' && last == '\'')
        ) {
            String quote = String.valueOf(first);
            return trimmed.substring(1, trimmed.length() - 1).replace(quote + quote, quote);
        }
        return trimmed;
    }

    private boolean isQueryDDL(String sql) {
        return (
            sql.startsWith("alter ") ||
            sql.startsWith("create ") ||
            sql.startsWith("truncate ") ||
            sql.startsWith("rename ") ||
            sql.startsWith("drop ")
//            sql.startsWith("begin") ||
//            sql.startsWith("commit")
        );
    }

    private boolean isSchemaObjectDdl(String sql) {
        return sql != null && DDL_SCHEMA_OBJECT_PATTERN.matcher(sql).find();
    }

    private boolean isDatabaseDdl(String sql) {
        return sql != null && DDL_DATABASE_PATTERN.matcher(sql).find();
    }

    /**
     * 处理XID事件（事务提交）
     */
    private void handleXidEvent(XidEventData data) {
        // XID 事件表示事务提交：刷新事件缓冲，并把事务边界持久化为恢复位点
        log.debug("处理commit (XID)事件，事务ID: {}", data.getXid());
        eventHandler.flush();
        String file = getLastBinlogFile();
        if (file == null || file.isEmpty()) {
            file = client.getBinlogFilename();
        }
        long position = getLastBinlogPosition();
        if (file != null && !file.isEmpty() && position > 0) {
            committedBinlogFile = file;
            committedBinlogPosition = position;
            eventHandler.checkpoint(file, String.valueOf(position));
        }
    }

    /**
     * 处理ROTATE事件（Binlog文件切换）
     */
    private void handleRotateEvent(RotateEventData data) {
        log.info("Binlog文件切换: {} -> {}", lastBinlogFile, data.getBinlogFilename());
        lastBinlogFile = data.getBinlogFilename();
    }

    /**
     * 处理FORMAT_DESCRIPTION事件
     */
    private void handleFormatDescriptionEvent(FormatDescriptionEventData data) {
        log.debug("处理FORMAT_DESCRIPTION事件，Binlog版本: {}", data.getBinlogVersion());
    }

    /**
     * 创建BinlogEvent对象
     */
    private BinlogEvent createBinlogEvent(BinlogEvent.EventType eventType, TableMeta tableInfo, Event event) {
        BinlogEvent binlogEvent = new BinlogEvent(eventType, tableInfo.getSchema(), tableInfo.getTable());
        binlogEvent.setTableMeta(tableInfo);
        // 行事件只能携带最近的事务边界；事务中间的位置不能作为重启位点
        String file = committedBinlogFile != null && !committedBinlogFile.isEmpty()
            ? committedBinlogFile
            : getLastBinlogFile();
        long position = committedBinlogPosition > 0 ? committedBinlogPosition : getLastBinlogPosition();
        binlogEvent.setBinlogFileName(file);
        binlogEvent.setBinlogPosition(position);
        binlogEvent.setTimestamp(event.getHeader().getTimestamp());
        binlogEvent.setServerId(event.getHeader().getServerId());
        return binlogEvent;
    }

    /**
     * 将行数据转换为Map
     */
    private JSONObject convertRowToMap(TableMeta tableInfo, Object[] row, BitSet includedColumns) {
        JSONObject result = new JSONObject();
        int i = includedColumns.nextSetBit(0);
        while (i != -1) {
            if (tableInfo.columns().isEmpty()) {
                System.out.println(tableInfo);
            }
            ColumnMeta columnMeta = tableInfo.columns().get(i);
            result.put(columnMeta.getName(), decodeColumnValue(columnMeta, row[i]));
            i = includedColumns.nextSetBit(i + 1);
        }
        return result;
    }

    /**
     * 创建错误事件
     */
    private BinlogEvent createErrorEvent(Event event, Exception e) {
        BinlogEvent errorEvent = new BinlogEvent(BinlogEvent.EventType.UNKNOWN, null, null);
        errorEvent.setTimestamp(event.getHeader().getTimestamp());
        return errorEvent;
    }

    /**
     * 判断反序列化异常是否由「从事务中间开始读取、缺少 TABLE_MAP」导致。
     */
    private boolean isMissingTableMap(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof MissingTableMapEventException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains("No TableMapEventData")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 更新最后处理的位置
     */
    private void updateLastPosition(Event event) {
        EventHeaderV4 header = event.getHeader();
        lastBinlogPosition = header.getPosition();
    }

    // Getter方法
    public boolean isRunning() {
        return running;
    }

    public String getLastBinlogFile() {
        return lastBinlogFile;
    }

    public long getLastBinlogPosition() {
        return lastBinlogPosition;
    }

    public DatasourceInfo getDatasourceInfo() {
        return datasourceInfo;
    }

    public Pattern getDatabaseNamePattern() {
        return databaseNamePattern;
    }

    public void setDatabaseNamePattern(Pattern databaseNamePattern) {
        this.databaseNamePattern = databaseNamePattern;
    }

    public Pattern getTableNamePattern() {
        return tableNamePattern;
    }

    public void setTableNamePattern(Pattern tableNamePattern) {
        this.tableNamePattern = tableNamePattern;
    }

    public void setCollectDdl(boolean collectDdl) {
        this.collectDdl = collectDdl;
    }

    public boolean isCollectDdl() {
        return collectDdl;
    }

    public long getServerId() {
        return serverId;
    }

    /**
     * 设置伪装成从库的 server-id。必须在 {@link #start()} 之前调用。
     *
     * @param serverId MySQL server_id，取值范围 1 ~ 4294967295
     */
    public void setServerId(long serverId) {
        if (serverId <= 0 || serverId > MAX_SERVER_ID) {
            throw new IllegalArgumentException("serverId 必须在 1 ~ " + MAX_SERVER_ID + " 之间，当前值: " + serverId);
        }
        this.serverId = serverId;
        this.client.setServerId(serverId);
    }

    /**
     * 设置连续重连失败的最大次数，超过后 {@link #start()} 抛出异常。
     *
     * @param maxAttempts 最大重连次数，0 表示不重连；默认 {@value #DEFAULT_RECONNECT_MAX_ATTEMPTS}
     */
    public void setReconnectMaxAttempts(int maxAttempts) {
        if (maxAttempts < 0) {
            throw new IllegalArgumentException("reconnectMaxAttempts 不能小于 0，当前值: " + maxAttempts);
        }
        this.reconnectMaxAttempts = maxAttempts;
    }

    /**
     * 设置两次重连之间的等待时间。
     *
     * @param intervalMs 等待时间（毫秒），小于 0 时按 0 处理；默认 {@value #DEFAULT_RECONNECT_INTERVAL_MS}
     */
    public void setReconnectIntervalMs(long intervalMs) {
        this.reconnectIntervalMs = Math.max(0L, intervalMs);
    }

    public int getReconnectMaxAttempts() {
        return reconnectMaxAttempts;
    }

    public long getReconnectIntervalMs() {
        return reconnectIntervalMs;
    }
}
