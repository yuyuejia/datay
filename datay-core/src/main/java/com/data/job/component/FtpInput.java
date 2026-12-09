package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.duckdb.DuckDbExtensions;
import com.data.expression.ParameterUtil;
import com.data.job.ComponentField;
import com.data.job.ComponentFieldOption;
import com.data.job.ComponentFieldType;
import com.data.job.ComponentRegister;
import com.data.job.DebugLimitReachedException;
import com.data.job.DuckDBEngine;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import com.data.metadata.util.DBUtils;
import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.commons.net.ftp.FTPSClient;
import org.apache.commons.net.util.TrustManagerUtils;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.zip.GZIPInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * FTP 文件输入组件。
 * <p>从 FTP / FTPS 服务器按目录、精确文件名或正则批量匹配文件，下载到本地临时目录后
 * 交给 DuckDB 流式解析为 JSON 行数据并发送到下游。</p>
 *
 * <p>支持 CSV、Excel（xlsx）、Parquet、JSON 和文本文件；文件格式可通过扩展名自动推断，
 * 也可以显式指定。每个匹配文件独立输出，FlowFile 上会携带文件名、远程路径、大小等属性。</p>
 */
@ComponentRegister(
    value = "FtpInput",
    name = "FTP文件输入",
    group = "数据输入",
    desc = "从 FTP / FTPS 按目录、文件名或正则批量读取 CSV / Excel / Parquet / JSON / 文本文件，解析为行数据后发送到下游。",
    order = 45
)
public class FtpInput extends FlowComponent {

    private static final int DEFAULT_PORT = 21;
    private static final int DEFAULT_CONNECT_TIMEOUT = 30000;
    private static final int DEFAULT_READ_TIMEOUT = 60000;
    private static final int DEFAULT_BATCH_SIZE = 10000;
    private static final int MAX_RECURSIVE_DEPTH = 32;

    @ComponentField(
        label = "协议",
        type = ComponentFieldType.SELECT,
        group = "连接配置",
        order = 10,
        defaultValue = "FTP",
        options = {
            @ComponentFieldOption(value = "FTP", label = "FTP"),
            @ComponentFieldOption(value = "FTPS", label = "FTPS（TLS）")
        },
        help = "FTPS 默认使用显式 TLS；隐式 TLS 请在高级配置中开启。"
    )
    private String protocol = "FTP";

    @ComponentField(
        label = "FTP 主机",
        type = ComponentFieldType.INPUT,
        group = "连接配置",
        order = 20,
        required = true,
        placeholder = "例如 192.168.1.10 或 ftp.example.com"
    )
    private String host;

    @ComponentField(
        label = "端口",
        type = ComponentFieldType.NUMBER,
        group = "连接配置",
        order = 30,
        defaultValue = "21",
        min = 1,
        max = 65535,
        help = "FTP 默认 21；FTPS 隐式模式通常为 990。"
    )
    private Integer port = DEFAULT_PORT;

    @ComponentField(
        label = "用户名",
        type = ComponentFieldType.INPUT,
        group = "连接配置",
        order = 40,
        placeholder = "留空使用匿名登录"
    )
    private String username;

    @ComponentField(
        label = "密码",
        type = ComponentFieldType.PASSWORD,
        group = "连接配置",
        order = 50,
        secret = true
    )
    private String password;

    @ComponentField(
        label = "远程目录",
        type = ComponentFieldType.INPUT,
        group = "文件匹配",
        order = 10,
        required = true,
        defaultValue = "/",
        placeholder = "/data/#{NOW - 1d, yyyyMMdd}",
        help = "支持动态参数，例如 /data/#{NOW - 1d, yyyyMMdd} 或 /data/${bizDate}。"
    )
    private String remoteDir = "/";

    @ComponentField(
        label = "匹配方式",
        type = ComponentFieldType.SELECT,
        group = "文件匹配",
        order = 20,
        defaultValue = "ALL",
        options = {
            @ComponentFieldOption(value = "ALL", label = "全部文件"),
            @ComponentFieldOption(value = "NAME", label = "精确文件名"),
            @ComponentFieldOption(value = "REGEX", label = "正则批量匹配")
        }
    )
    private String matchMode = "ALL";

    @ComponentField(
        label = "文件名",
        type = ComponentFieldType.INPUT,
        group = "文件匹配",
        order = 30,
        required = true,
        dependsOn = "matchMode",
        visibleWhen = { "NAME" },
        placeholder = "例如 orders_#{NOW - 1d, yyyyMMdd}.csv",
        help = "支持动态参数，例如 orders_#{NOW - 1d, yyyyMMdd}.csv。"
    )
    private String fileName;

    @ComponentField(
        label = "文件正则",
        type = ComponentFieldType.INPUT,
        group = "文件匹配",
        order = 40,
        required = true,
        dependsOn = "matchMode",
        visibleWhen = { "REGEX" },
        placeholder = "例如 ^orders_#{NOW - 1d, yyyyMMdd}_.*\\.csv$",
        help = "Java 正则，匹配文件名；递归开启时匹配相对目录路径。支持动态参数。"
    )
    private String fileRegex;

    @ComponentField(
        label = "递归子目录",
        type = ComponentFieldType.SWITCH,
        group = "文件匹配",
        order = 50,
        defaultValue = "false"
    )
    private boolean recursive = false;

    @ComponentField(
        label = "文件格式",
        type = ComponentFieldType.SELECT,
        group = "解析配置",
        order = 10,
        defaultValue = "auto",
        options = {
            @ComponentFieldOption(value = "auto", label = "自动（按扩展名）"),
            @ComponentFieldOption(value = "csv", label = "CSV / TSV"),
            @ComponentFieldOption(value = "excel", label = "Excel（xlsx）"),
            @ComponentFieldOption(value = "parquet", label = "Parquet"),
            @ComponentFieldOption(value = "json", label = "JSON / JSONL"),
            @ComponentFieldOption(value = "text", label = "文本文件（按行）")
        },
        help = "文本文件按行解析，每行写入 content 字段，空行会跳过。"
    )
    private String fileFormat = "auto";

    @ComponentField(
        label = "CSV 分隔符",
        type = ComponentFieldType.INPUT,
        group = "解析配置",
        order = 20,
        defaultValue = ",",
        placeholder = ",",
        help = "支持单个字符，也支持输入 \\t 表示制表符。"
    )
    private String csvDelimiter = ",";

    @ComponentField(
        label = "CSV 首行作为表头",
        type = ComponentFieldType.SWITCH,
        group = "解析配置",
        order = 30,
        defaultValue = "true"
    )
    private boolean csvHasHeader = true;

    @ComponentField(
        label = "Excel Sheet",
        type = ComponentFieldType.INPUT,
        group = "解析配置",
        order = 40,
        placeholder = "留空读取第一个 sheet"
    )
    private String excelSheet;

    @ComponentField(
        label = "控制通道编码",
        type = ComponentFieldType.INPUT,
        group = "高级配置",
        order = 310,
        defaultValue = "UTF-8",
        help = "用于解析中文目录和文件名；服务器使用 GBK 时可改为 GBK。"
    )
    private String controlEncoding = "UTF-8";

    @ComponentField(
        label = "被动模式",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 320,
        defaultValue = "true",
        help = "公网或防火墙环境通常需要开启被动模式。"
    )
    private boolean passiveMode = true;

    @ComponentField(
        label = "隐式 TLS",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 330,
        defaultValue = "false",
        dependsOn = "protocol",
        visibleWhen = { "FTPS" },
        help = "仅 FTPS 生效。隐式 TLS 一般使用 990 端口。"
    )
    private boolean ftpsImplicit = false;

    @ComponentField(
        label = "信任所有证书",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 340,
        defaultValue = "false",
        dependsOn = "protocol",
        visibleWhen = { "FTPS" },
        help = "仅 FTPS 生效，用于自签名证书环境；生产环境建议关闭。"
    )
    private boolean trustAllCerts = false;

    @ComponentField(
        label = "连接超时（毫秒）",
        type = ComponentFieldType.NUMBER,
        group = "高级配置",
        order = 350,
        defaultValue = "30000",
        min = 1
    )
    private Integer connectTimeout = DEFAULT_CONNECT_TIMEOUT;

    @ComponentField(
        label = "读取超时（毫秒）",
        type = ComponentFieldType.NUMBER,
        group = "高级配置",
        order = 360,
        defaultValue = "60000",
        min = 1
    )
    private Integer readTimeout = DEFAULT_READ_TIMEOUT;

    @ComponentField(
        label = "无匹配文件时失败",
        type = ComponentFieldType.SWITCH,
        group = "高级配置",
        order = 370,
        defaultValue = "false",
        help = "关闭时仅记录告警并正常结束；开启后任务失败。"
    )
    private boolean failWhenNoMatch = false;

    @ComponentField(
        label = "文件内容编码",
        type = ComponentFieldType.INPUT,
        group = "高级配置",
        order = 380,
        defaultValue = "UTF-8",
        help = "非 UTF-8 的 CSV / JSON 会先转换为 UTF-8 再解析；Excel / Parquet 忽略该配置。"
    )
    private String fileEncoding = "UTF-8";

    @ComponentField(
        label = "每批行数",
        type = ComponentFieldType.NUMBER,
        group = "高级配置",
        order = 390,
        defaultValue = "10000",
        min = 1
    )
    private Integer batchSize = DEFAULT_BATCH_SIZE;

    public FtpInput() {
        setType(ComponentType.SOURCE);
    }

    @Override
    public void execute(FlowFile flowFile) {
        String sourceDesc = describeSource(remoteDir);
        try {
            validateConfig();
            String resolvedRemoteDir = resolveParameter(remoteDir, flowFile, "远程目录");
            String resolvedFileName = resolveParameter(fileName, flowFile, "文件名");
            String resolvedFileRegex = resolveParameter(fileRegex, flowFile, "文件正则");
            validateResolvedMatchConfig(resolvedFileName, resolvedFileRegex);
            Pattern pattern = compilePattern(resolvedFileRegex);
            Charset controlCharset = resolveCharset(controlEncoding, "控制通道编码");
            Charset contentCharset = resolveCharset(fileEncoding, "文件内容编码");
            sourceDesc = describeSource(resolvedRemoteDir);

            FTPClient client = createClient();
            Path tempDir = null;
            try {
                connect(client, controlCharset);
                logInfo("FtpInput 已连接 " + sourceDesc);

                String baseDir = normalizeDir(resolvedRemoteDir);
                List<RemoteFile> matched = new ArrayList<>();
                for (RemoteFile remoteFile : listFiles(client, baseDir, baseDir, 0)) {
                    if (matches(remoteFile, pattern, resolvedFileName)) {
                        matched.add(remoteFile);
                    }
                }
                matched.sort(Comparator.comparing(file -> file.relativePath, String.CASE_INSENSITIVE_ORDER));

                if (matched.isEmpty()) {
                    handleNoMatch(resolvedRemoteDir, resolvedFileName, resolvedFileRegex);
                    return;
                }

                List<RemoteFile> assigned = splitByWorker(matched);
                if (assigned.isEmpty()) {
                    logInfo("FtpInput 当前并发线程无需处理文件，匹配总数: " + matched.size()
                        + "，workerIndex: " + getWorkerIndex() + "/" + Math.max(1, getParallelism()));
                    return;
                }

                tempDir = Files.createTempDirectory("ftpip-");
                try (Connection duckdbConn = DuckDBEngine.getInstance().getConnection(getContext().getJobInstanceCode())) {
                    ensureDuckDbExtensions(duckdbConn, assigned);
                    for (RemoteFile remoteFile : assigned) {
                        if (Thread.currentThread().isInterrupted()) {
                            logWarn("FtpInput 执行被中断，停止读取剩余文件");
                            break;
                        }
                        processFile(client, duckdbConn, remoteFile, tempDir, contentCharset);
                    }
                }

                logInfo("FtpInput 完成，本次线程处理文件数: " + assigned.size());
            } finally {
                deleteTempDir(tempDir);
                disconnect(client);
            }
        } catch (DebugLimitReachedException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("FtpInput 读取失败（" + sourceDesc + "）: " + firstLine(e.getMessage()), e);
        }
    }

    private void processFile(FTPClient client,
                             Connection duckdbConn,
                             RemoteFile remoteFile,
                             Path tempDir,
                             Charset contentCharset) throws IOException, SQLException {
        String format = resolveFormat(remoteFile.name);
        Path downloaded = Files.createTempFile(tempDir, "ftpip-", suffixFor(remoteFile.name));
        Path readable = downloaded;
        try {
            logInfo("FtpInput 下载文件: " + remoteFile.path + "，格式: " + format + "，大小: " + remoteFile.size + " B");
            download(client, remoteFile, downloaded);

            if (needsEncodingConvert(format, contentCharset)) {
                readable = convertToUtf8(downloaded, remoteFile.name, contentCharset, tempDir);
            }

            int rows = "text".equals(format)
                ? readTextAndSend(readable, remoteFile, contentCharset)
                : readAndSend(duckdbConn, readable, remoteFile, format);
            logInfo("FtpInput 文件读取完成: " + remoteFile.path + "，记录数: " + rows);
        } finally {
            Files.deleteIfExists(readable);
            if (!readable.equals(downloaded)) {
                Files.deleteIfExists(downloaded);
            }
        }
    }

    private void connect(FTPClient client, Charset controlCharset) throws IOException {
        int actualPort = portValue();
        client.setControlEncoding(controlCharset.name());
        client.setConnectTimeout(connectTimeoutValue());
        client.setDataTimeout(Duration.ofMillis(readTimeoutValue()));
        client.connect(host.trim(), actualPort);
        if (!FTPReply.isPositiveCompletion(client.getReplyCode())) {
            throw new IOException("FTP 连接被拒绝，reply=" + client.getReplyString());
        }

        String user = isBlank(username) ? "anonymous" : username.trim();
        String pass = isBlank(password) ? "anonymous@" : password;
        if (!client.login(user, pass)) {
            throw new IOException("FTP 登录失败，reply=" + client.getReplyString());
        }

        if (!client.setFileType(FTP.BINARY_FILE_TYPE)) {
            throw new IOException("FTP 设置二进制传输模式失败，reply=" + client.getReplyString());
        }
        if (passiveMode) {
            client.enterLocalPassiveMode();
        } else {
            client.enterLocalActiveMode();
        }
        if (client instanceof FTPSClient ftpsClient) {
            ftpsClient.execPBSZ(0);
            ftpsClient.execPROT("P");
        }
    }

    private FTPClient createClient() {
        if (!"FTPS".equalsIgnoreCase(protocol)) {
            return new FTPClient();
        }
        FTPSClient client = new FTPSClient(ftpsImplicit);
        if (trustAllCerts) {
            client.setTrustManager(TrustManagerUtils.getAcceptAllTrustManager());
        }
        return client;
    }

    private List<RemoteFile> listFiles(FTPClient client,
                                       String baseDir,
                                       String dir,
                                       int depth) throws IOException {
        if (depth > MAX_RECURSIVE_DEPTH) {
            throw new IOException("FTP 目录层级超过上限 " + MAX_RECURSIVE_DEPTH + "，请检查是否存在循环链接: " + dir);
        }
        FTPFile[] entries = client.listFiles(dir);
        if (entries == null) {
            throw new IOException("无法列取 FTP 目录: " + dir + "，reply=" + client.getReplyString());
        }

        List<RemoteFile> files = new ArrayList<>();
        for (FTPFile entry : entries) {
            String name = entry.getName();
            if (isBlank(name) || ".".equals(name) || "..".equals(name)) {
                continue;
            }
            if (entry.isSymbolicLink()) {
                continue;
            }
            String path = joinPath(dir, name);
            if (entry.isDirectory()) {
                if (recursive) {
                    files.addAll(listFiles(client, baseDir, path, depth + 1));
                }
            } else {
                long modified = entry.getTimestampInstant() == null ? 0L : entry.getTimestampInstant().toEpochMilli();
                files.add(new RemoteFile(path, name, relativePath(baseDir, path), entry.getSize(), modified));
            }
        }
        return files;
    }

    private boolean matches(RemoteFile remoteFile, Pattern pattern, String resolvedFileName) {
        if ("NAME".equalsIgnoreCase(matchMode)) {
            return remoteFile.name.equals(resolvedFileName == null ? null : resolvedFileName.trim());
        }
        if ("REGEX".equalsIgnoreCase(matchMode)) {
            String target = recursive ? remoteFile.relativePath : remoteFile.name;
            return pattern.matcher(target).find();
        }
        return true;
    }

    private void download(FTPClient client,
                          RemoteFile remoteFile,
                          Path target) throws IOException {
        try (OutputStream outputStream = Files.newOutputStream(target)) {
            if (!client.retrieveFile(remoteFile.path, outputStream)) {
                throw new IOException("FTP 下载失败: " + remoteFile.path + "，reply=" + client.getReplyString());
            }
        }
    }

    private int readAndSend(Connection duckdbConn,
                            Path localFile,
                            RemoteFile remoteFile,
                            String format) throws SQLException {
        String readFunction = buildReadFunction(localFile, remoteFile.name, format);
        String sql = "SELECT * FROM " + readFunction;
        int fetchSize = batchSizeValue();

        try (Statement statement = duckdbConn.createStatement()) {
            statement.setFetchSize(fetchSize);
            try (ResultSet resultSet = statement.executeQuery(sql)) {
                ResultSetMetaData metaData = resultSet.getMetaData();
                TableMeta tableMeta = DBUtils.getTableMetaFromResultSet(metaData);
                tableMeta.setTable(extractTableName(remoteFile.name));
                tableMeta.setDbType("duckdb");

                List<JSONObject> batch = new ArrayList<>(Math.min(fetchSize, 1024));
                int total = 0;
                int columnCount = metaData.getColumnCount();

                while (resultSet.next()) {
                    JSONObject record = new JSONObject();
                    for (int i = 1; i <= columnCount; i++) {
                        record.put(metaData.getColumnName(i), resultSet.getObject(i));
                    }
                    batch.add(record);
                    total++;

                    if (batch.size() >= fetchSize) {
                        sendBatch(batch, tableMeta, remoteFile);
                        batch.clear();
                    }
                }

                if (!batch.isEmpty()) {
                    sendBatch(batch, tableMeta, remoteFile);
                }
                return total;
            }
        }
    }

    private int readTextAndSend(Path localFile, RemoteFile remoteFile, Charset charset) throws IOException {
        TableMeta tableMeta = new TableMeta();
        tableMeta.setTable(extractTableName(remoteFile.name));
        tableMeta.setDbType("duckdb");
        tableMeta.addColumn(new ColumnMeta("content", "TEXT"));

        int fetchSize = batchSizeValue();
        List<JSONObject> batch = new ArrayList<>(Math.min(fetchSize, 1024));
        int total = 0;
        try (BufferedReader reader = openTextReader(localFile, remoteFile.name, charset)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                JSONObject record = new JSONObject();
                record.put("content", line);
                batch.add(record);
                total++;

                if (batch.size() >= fetchSize) {
                    sendBatch(batch, tableMeta, remoteFile);
                    batch.clear();
                }
            }
        }
        if (!batch.isEmpty()) {
            sendBatch(batch, tableMeta, remoteFile);
        }
        return total;
    }

    private BufferedReader openTextReader(Path localFile, String remoteName, Charset charset) throws IOException {
        if (remoteName != null && remoteName.toLowerCase(Locale.ROOT).endsWith(".gz")) {
            return new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(localFile)), charset));
        }
        return Files.newBufferedReader(localFile, charset);
    }

    private void sendBatch(List<JSONObject> records, TableMeta tableMeta, RemoteFile remoteFile) {
        if (records.isEmpty()) {
            return;
        }
        JSONArray array = new JSONArray();
        array.addAll(records);
        FlowFile output = new FlowFile();
        output.setJsonArray(array);
        output.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        output.setAttribute(FlowFile.ATTRIBUTE_TABLE, tableMeta.getTable());
        output.setAttribute("_source", "FtpInput");
        output.setAttribute("_fileName", remoteFile.name);
        output.setAttribute("_remotePath", remoteFile.path);
        output.setAttribute("_filePath", remoteFile.path);
        output.setAttribute("_fileSize", remoteFile.size);
        output.setAttribute("_fileLastModified", remoteFile.modified);
        writeRecords(output);
    }

    private void handleNoMatch(String resolvedRemoteDir, String resolvedFileName, String resolvedFileRegex) {
        String message = "FtpInput 未匹配到文件，目录: " + resolvedRemoteDir + "，匹配方式: " + matchMode
            + (isBlank(resolvedFileName) ? "" : "，文件名: " + resolvedFileName)
            + (isBlank(resolvedFileRegex) ? "" : "，正则: " + resolvedFileRegex);
        if (failWhenNoMatch) {
            throw new IllegalArgumentException(message);
        }
        logWarn(message + "，任务继续执行");
    }

    private List<RemoteFile> splitByWorker(List<RemoteFile> matched) {
        int parallelism = Math.max(1, getParallelism());
        if (parallelism == 1) {
            return matched;
        }
        int workerIndex = getWorkerIndex();
        List<RemoteFile> assigned = new ArrayList<>();
        for (int i = 0; i < matched.size(); i++) {
            if (i % parallelism == workerIndex) {
                assigned.add(matched.get(i));
            }
        }
        return assigned;
    }

    private void ensureDuckDbExtensions(Connection connection, List<RemoteFile> files) {
        boolean hasExcel = files.stream().anyMatch(file -> "excel".equals(resolveFormat(file.name)));
        if (!hasExcel) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            DuckDbExtensions.install(statement, "excel");
            statement.execute("LOAD excel;");
        } catch (SQLException e) {
            logInfo("Excel 扩展安装失败（可能已安装）: " + e.getMessage());
        }
    }

    private String buildReadFunction(Path localFile, String remoteName, String format) {
        String path = escapeSqlString(localFile.toString());
        switch (format) {
            case "excel":
                return "read_xlsx('" + path + "'"
                    + (isBlank(excelSheet) ? "" : ", sheet = '" + escapeSqlString(excelSheet.trim()) + "'")
                    + ")";
            case "parquet":
                return "read_parquet('" + path + "')";
            case "json":
                return "read_json_auto('" + path + "')";
            case "csv":
            default:
                return "read_csv('" + path + "', header = " + csvHasHeader
                    + ", delim = '" + escapeSqlString(resolveDelimiter(remoteName)) + "'"
                    + ", auto_detect = true)";
        }
    }

    private String resolveFormat(String fileName) {
        String configured = fileFormat == null ? "auto" : fileFormat.trim().toLowerCase(Locale.ROOT);
        if (!"auto".equals(configured) && !configured.isEmpty()) {
            switch (configured) {
                case "csv":
                case "tsv":
                    return "csv";
                case "excel":
                case "xlsx":
                    return "excel";
                case "parquet":
                    return "parquet";
                case "json":
                case "jsonl":
                case "ndjson":
                    return "json";
                case "text":
                case "txt":
                case "log":
                    return "text";
                default:
                    throw new IllegalArgumentException("FtpInput 不支持的文件格式: " + fileFormat);
            }
        }

        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".parquet")) {
            return "parquet";
        }
        if (lower.endsWith(".xlsx")) {
            return "excel";
        }
        if (lower.endsWith(".xls")) {
            throw new IllegalArgumentException("FtpInput 仅支持 .xlsx 格式的 Excel 文件，请先将 .xls 文件另存为 .xlsx");
        }
        if (lower.endsWith(".json") || lower.endsWith(".jsonl") || lower.endsWith(".ndjson")
            || lower.endsWith(".json.gz") || lower.endsWith(".jsonl.gz") || lower.endsWith(".ndjson.gz")) {
            return "json";
        }
        if (lower.endsWith(".txt") || lower.endsWith(".text") || lower.endsWith(".log")
            || lower.endsWith(".txt.gz") || lower.endsWith(".text.gz") || lower.endsWith(".log.gz")) {
            return "text";
        }
        return "csv";
    }

    private boolean needsEncodingConvert(String format, Charset charset) {
        if (StandardCharsets.UTF_8.equals(charset)) {
            return false;
        }
        return "csv".equals(format) || "json".equals(format);
    }

    private Path convertToUtf8(Path source, String remoteName, Charset charset, Path tempDir) throws IOException {
        Path target = Files.createTempFile(tempDir, "ftpip-utf8-", suffixFor(remoteName));
        try (BufferedReader reader = Files.newBufferedReader(source, charset);
             BufferedWriter writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
            char[] buffer = new char[8192];
            int read;
            while ((read = reader.read(buffer)) >= 0) {
                writer.write(buffer, 0, read);
            }
        }
        return target;
    }

    private String resolveDelimiter(String remoteName) {
        String delimiter = isBlank(csvDelimiter) ? "," : csvDelimiter;
        if ("\\t".equals(delimiter)) {
            delimiter = "\t";
        }
        String lower = remoteName.toLowerCase(Locale.ROOT);
        if (",".equals(delimiter) && (lower.endsWith(".tsv") || lower.endsWith(".tsv.gz"))) {
            return "\t";
        }
        return delimiter;
    }

    private void validateConfig() {
        if (isBlank(host)) {
            throw new IllegalArgumentException("FtpInput 未配置 FTP 主机");
        }
        if (!"FTP".equalsIgnoreCase(protocol) && !"FTPS".equalsIgnoreCase(protocol)) {
            throw new IllegalArgumentException("FtpInput 仅支持 FTP 或 FTPS 协议: " + protocol);
        }
        if (portValue() < 1 || portValue() > 65535) {
            throw new IllegalArgumentException("FtpInput 端口必须在 1-65535 之间: " + port);
        }
        if ("NAME".equalsIgnoreCase(matchMode) && isBlank(fileName)) {
            throw new IllegalArgumentException("FtpInput 匹配方式为精确文件名时必须配置文件名");
        }
        if ("REGEX".equalsIgnoreCase(matchMode) && isBlank(fileRegex)) {
            throw new IllegalArgumentException("FtpInput 匹配方式为正则批量匹配时必须配置文件正则");
        }
        if (batchSizeValue() < 1) {
            throw new IllegalArgumentException("FtpInput 每批行数必须大于 0");
        }
    }

    private Pattern compilePattern(String resolvedFileRegex) {
        if (!"REGEX".equalsIgnoreCase(matchMode)) {
            return null;
        }
        try {
            return Pattern.compile(resolvedFileRegex.trim());
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("FtpInput 文件正则不合法: " + e.getDescription(), e);
        }
    }

    private void validateResolvedMatchConfig(String resolvedFileName, String resolvedFileRegex) {
        if ("NAME".equalsIgnoreCase(matchMode) && isBlank(resolvedFileName)) {
            throw new IllegalArgumentException("FtpInput 匹配方式为精确文件名时，文件名解析后为空");
        }
        if ("REGEX".equalsIgnoreCase(matchMode) && isBlank(resolvedFileRegex)) {
            throw new IllegalArgumentException("FtpInput 匹配方式为正则批量匹配时，文件正则解析后为空");
        }
    }

    private String resolveParameter(String value, FlowFile flowFile, String label) {
        if (value == null) {
            return null;
        }
        ParameterUtil.ReplacementResult result = ParameterUtil.replaceParametersStrict(
            value, flowFile, null, getContext()
        );
        if (result.hasUnresolved()) {
            throw new IllegalArgumentException("FtpInput " + label + "包含未解析的动态参数: "
                + String.join(", ", result.getUnresolvedParameters()));
        }
        return result.getText();
    }

    private Charset resolveCharset(String value, String label) {
        String charsetName = isBlank(value) ? StandardCharsets.UTF_8.name() : value.trim();
        try {
            return Charset.forName(charsetName);
        } catch (Exception e) {
            throw new IllegalArgumentException("FtpInput " + label + "不支持: " + charsetName, e);
        }
    }

    private int portValue() {
        return port == null ? DEFAULT_PORT : port;
    }

    private int connectTimeoutValue() {
        return connectTimeout == null || connectTimeout <= 0 ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
    }

    private int readTimeoutValue() {
        return readTimeout == null || readTimeout <= 0 ? DEFAULT_READ_TIMEOUT : readTimeout;
    }

    private int batchSizeValue() {
        return batchSize == null || batchSize <= 0 ? DEFAULT_BATCH_SIZE : batchSize;
    }

    private String describeSource(String dir) {
        return (isBlank(protocol) ? "FTP" : protocol.toUpperCase(Locale.ROOT))
            + " " + (host == null ? "" : host)
            + ":" + portValue()
            + "，目录: " + (dir == null ? "/" : dir);
    }

    private void disconnect(FTPClient client) {
        if (client == null) {
            return;
        }
        try {
            if (client.isConnected()) {
                client.logout();
            }
        } catch (IOException e) {
            logWarn("FtpInput 退出登录失败: " + firstLine(e.getMessage()));
        }
        try {
            if (client.isConnected()) {
                client.disconnect();
            }
        } catch (IOException e) {
            logWarn("FtpInput 断开连接失败: " + firstLine(e.getMessage()));
        }
    }

    private void deleteTempDir(Path tempDir) {
        if (tempDir == null) {
            return;
        }
        try (var paths = Files.walk(tempDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响任务结果
                }
            });
        } catch (IOException e) {
            logWarn("FtpInput 清理临时目录失败: " + firstLine(e.getMessage()));
        }
    }

    private static String normalizeDir(String dir) {
        String normalized = dir == null ? "/" : dir.trim().replace('\\', '/');
        if (normalized.isEmpty()) {
            normalized = "/";
        }
        while (normalized.startsWith("//")) {
            normalized = normalized.substring(1);
        }
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static String joinPath(String dir, String name) {
        return "/".equals(dir) ? "/" + name : dir + "/" + name;
    }

    private static String relativePath(String baseDir, String path) {
        String prefix = "/".equals(baseDir) ? "/" : baseDir + "/";
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    private static String suffixFor(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        String[] doubleExtensions = { ".csv.gz", ".tsv.gz", ".json.gz", ".jsonl.gz", ".ndjson.gz", ".txt.gz", ".text.gz", ".log.gz" };
        for (String extension : doubleExtensions) {
            if (lower.endsWith(extension)) {
                return fileName.substring(fileName.length() - extension.length());
            }
        }
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 ? fileName.substring(dot) : ".tmp";
    }

    private static String extractTableName(String fileName) {
        String name = fileName == null ? "ftp_input" : fileName;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        if (name.isEmpty()) {
            name = "ftp_input";
        }
        return name.replaceAll("[^a-zA-Z0-9_]", "_");
    }

    private static String escapeSqlString(String value) {
        return value == null ? "" : value.replace("'", "''");
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int newline = message.indexOf('\n');
        String line = newline >= 0 ? message.substring(0, newline) : message;
        return line.length() > 300 ? line.substring(0, 300) + "..." : line;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private record RemoteFile(String path, String name, String relativePath, long size, long modified) {
    }

    public void setProtocol(String protocol) {
        this.protocol = protocol;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public void setPort(Integer port) {
        this.port = port;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public void setControlEncoding(String controlEncoding) {
        this.controlEncoding = controlEncoding;
    }

    public void setPassiveMode(boolean passiveMode) {
        this.passiveMode = passiveMode;
    }

    public void setFtpsImplicit(boolean ftpsImplicit) {
        this.ftpsImplicit = ftpsImplicit;
    }

    public void setTrustAllCerts(boolean trustAllCerts) {
        this.trustAllCerts = trustAllCerts;
    }

    public void setConnectTimeout(Integer connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public void setReadTimeout(Integer readTimeout) {
        this.readTimeout = readTimeout;
    }

    public void setRemoteDir(String remoteDir) {
        this.remoteDir = remoteDir;
    }

    public void setMatchMode(String matchMode) {
        this.matchMode = matchMode;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }

    public void setFileRegex(String fileRegex) {
        this.fileRegex = fileRegex;
    }

    public void setRecursive(boolean recursive) {
        this.recursive = recursive;
    }

    public void setFailWhenNoMatch(boolean failWhenNoMatch) {
        this.failWhenNoMatch = failWhenNoMatch;
    }

    public void setFileFormat(String fileFormat) {
        this.fileFormat = fileFormat;
    }

    public void setCsvDelimiter(String csvDelimiter) {
        this.csvDelimiter = csvDelimiter;
    }

    public void setCsvHasHeader(boolean csvHasHeader) {
        this.csvHasHeader = csvHasHeader;
    }

    public void setExcelSheet(String excelSheet) {
        this.excelSheet = excelSheet;
    }

    public void setFileEncoding(String fileEncoding) {
        this.fileEncoding = fileEncoding;
    }

    public void setBatchSize(Integer batchSize) {
        this.batchSize = batchSize;
    }
}
