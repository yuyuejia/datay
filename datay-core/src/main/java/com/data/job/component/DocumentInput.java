package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.file.FileStorageStrategy;
import com.data.file.FileStorageStrategyFactory;
import com.data.job.ComponentRegister;
import com.data.job.FlowComponent;
import com.data.job.FlowFile;
import com.data.metadata.TableMeta;
import com.data.metadata.util.JsonTableMetaUtils;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

/**
 * 文档输入组件。
 *
 * <p>从文件管理（本地 / MinIO）读取文件或目录，解析为统一的文本记录：
 * {@code doc_id}、{@code title}、{@code source}、{@code content}、{@code mime_type}。
 *
 * <p>当选择目录时，会递归读取目录下所有受支持的文档（TXT / Markdown / HTML），
 * 每个文档输出一个 FlowFile，供下游文本切分与 Embedding 使用。
 *
 * <p>文件存储连接参数与租户路径由平台翻译器注入，任务 JSON 中只保存文件管理相对路径。
 */
@ComponentRegister(
    value = "DocumentInput",
    name = "文档输入",
    group = "数据输入",
    desc = "从文件管理读取文件或目录（TXT / Markdown / HTML），目录会递归读取所有支持的文档。",
    order = 35
)
public class DocumentInput extends FlowComponent {

    private static final int DEFAULT_MAX_FILES = 1000;
    private static final String DEFAULT_EXTENSIONS = ".txt,.log,.md,.markdown,.html,.htm";
    private static final Set<String> SUPPORTED_DOCUMENT_EXTENSIONS = Set.of(
        ".txt", ".log", ".md", ".markdown", ".mdx", ".html", ".htm"
    );
    private static final int DEBUG_SAMPLE_DOCUMENTS = 3;

    /** 文件管理相对路径，用于展示、doc_id 与日志。 */
    private String sourcePath;

    /** 平台翻译器注入的租户物理路径，例如 tenants/0/docs。 */
    private String storagePath;

    /** FILE / DIRECTORY / AUTO。 */
    private String pathKind = "FILE";

    private boolean recursive = true;

    private String fileExtensions = DEFAULT_EXTENSIONS;

    private int maxFiles = DEFAULT_MAX_FILES;

    private String format = "AUTO";

    private String encoding = "UTF-8";

    private int maxSizeMb = 20;

    private String docId;

    private String title;

    private String contentField = "content";

    private String docIdField = "doc_id";

    private String titleField = "title";

    private String sourceField = "source";

    private String mimeTypeField = "mime_type";

    // 文件存储配置：由平台翻译器注入
    private String storageType;
    private String localBasePath;
    private String minioEndpoint;
    private String minioAccessKey;
    private String minioSecretKey;
    private String minioBucketName;

    public DocumentInput() {
        setType(ComponentType.SOURCE);
    }

    @Override
    public void execute(FlowFile flowFile) {
        if (flowFile.getAttribute("_end") != null) {
            writeRecords(flowFile);
            return;
        }

        readFileStorageDocuments();
    }

    private void readFileStorageDocuments() {
        String relativePath = sourcePath == null ? "" : sourcePath.trim();
        if (relativePath.isEmpty()) {
            throw new IllegalArgumentException("DocumentInput 未从文件管理选择文件或目录");
        }
        String physicalPath = storagePath == null || storagePath.isBlank() ? relativePath : storagePath.trim();
        try {
            FileStorageStrategy storage = createStorageStrategy();
            String kind = resolvePathKind(storage, physicalPath);
            if ("DIRECTORY".equals(kind)) {
                readDirectory(storage, relativePath, physicalPath);
            } else {
                readSingleFile(storage, relativePath, physicalPath);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("DocumentInput 读取文件管理文档失败: " + e.getMessage(), e);
        }
    }

    private void readSingleFile(FileStorageStrategy storage, String relativePath, String physicalPath) throws Exception {
        FileStorageStrategy.FileInfo info = findFileInfo(storage, physicalPath);
        if (info != null && info.isDirectory()) {
            readDirectory(storage, relativePath, physicalPath);
            return;
        }
        String fileName = info != null ? info.name() : fileName(relativePath);
        long size = info != null ? info.size() : -1;
        checkSize(size, relativePath);
        String raw = readStorageFile(storage, physicalPath);
        String resolvedFormat = resolveFormat(fileName);
        Charset charset = resolveCharset();
        ParsedDocument document = parse(relativePath, raw, resolvedFormat, charset);
        JSONObject record = buildRecord(relativePath, document, true);
        writeDocument(record, fileName);
        logInfo("DocumentInput 读取完成：" + relativePath + "，format=" + resolvedFormat + "，chars=" + document.content().length());
    }

    private void readDirectory(FileStorageStrategy storage, String relativePath, String physicalPath) throws Exception {
        List<FileStorageStrategy.FileInfo> files = collectFiles(storage, physicalPath);
        if (files.isEmpty()) {
            logWarn("DocumentInput 目录下没有可读取的文档：" + relativePath);
            return;
        }
        int limit = files.size();
        if (getContext() != null && getContext().isDebugMode() && limit > DEBUG_SAMPLE_DOCUMENTS) {
            limit = DEBUG_SAMPLE_DOCUMENTS;
            logInfo("调试模式：仅读取目录下前 " + limit + " 个文档（共 " + files.size() + " 个）");
        }
        logInfo("DocumentInput 开始读取目录：" + relativePath + "，文件数=" + files.size());
        int index = 0;
        for (FileStorageStrategy.FileInfo info : files) {
            if (index >= limit) {
                break;
            }
            index++;
            checkSize(info.size(), info.path());
            String raw = readStorageFile(storage, info.path());
            String displayPath = joinPath(relativePath, relativeWithin(physicalPath, info.path()));
            String resolvedFormat = resolveFormat(info.name());
            ParsedDocument document = parse(displayPath, raw, resolvedFormat, resolveCharset());
            JSONObject record = buildRecord(displayPath, document, false);
            writeDocument(record, info.name());
            logInfo("DocumentInput 读取文档：" + displayPath + "，format=" + resolvedFormat);
        }
        logInfo("DocumentInput 目录读取完成：" + relativePath + "，实际读取=" + index);
    }

    private FileStorageStrategy.FileInfo findFileInfo(FileStorageStrategy storage, String physicalPath) {
        String normalized = trimTrailingSlash(physicalPath);
        int slash = normalized.lastIndexOf('/');
        if (slash < 0) {
            return null;
        }
        String parent = normalized.substring(0, slash);
        String name = normalized.substring(slash + 1);
        try {
            for (FileStorageStrategy.FileInfo info : storage.list(parent)) {
                if (info.name().equals(name) || trimTrailingSlash(info.path()).equals(normalized)) {
                    return info;
                }
            }
        } catch (Exception ignored) {
            // 文件可能在根目录或存储实现不返回父目录列表，按普通文件处理
        }
        return null;
    }

    private List<FileStorageStrategy.FileInfo> collectFiles(FileStorageStrategy storage, String physicalPath) {
        Set<String> extensions = resolveExtensions();
        List<FileStorageStrategy.FileInfo> files = new ArrayList<>();
        Deque<String> directories = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        directories.add(trimTrailingSlash(physicalPath));

        while (!directories.isEmpty() && files.size() < Math.max(1, maxFiles)) {
            String directory = directories.poll();
            if (directory == null || !visited.add(directory)) {
                continue;
            }
            List<FileStorageStrategy.FileInfo> children;
            try {
                children = storage.list(directory);
            } catch (Exception e) {
                if (files.isEmpty()) {
                    throw e;
                }
                continue;
            }
            for (FileStorageStrategy.FileInfo child : children) {
                if (child.isDirectory()) {
                    if (recursive) {
                        directories.add(trimTrailingSlash(child.path()));
                    }
                    continue;
                }
                if (supportedExtension(child.name(), extensions)) {
                    files.add(child);
                    if (files.size() >= Math.max(1, maxFiles)) {
                        break;
                    }
                }
            }
        }
        files.sort(Comparator.comparing(FileStorageStrategy.FileInfo::path));
        return files;
    }

    private Set<String> resolveExtensions() {
        String raw = fileExtensions == null || fileExtensions.isBlank() ? DEFAULT_EXTENSIONS : fileExtensions;
        Set<String> extensions = new LinkedHashSet<>();
        for (String item : raw.split(",")) {
            String value = item.trim().toLowerCase(Locale.ROOT);
            if (value.isEmpty()) {
                continue;
            }
            extensions.add(value.startsWith(".") ? value : "." + value);
        }
        return extensions;
    }

    private static boolean supportedExtension(String name, Set<String> extensions) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        String extension = lower.substring(dot);
        return SUPPORTED_DOCUMENT_EXTENSIONS.contains(extension) && extensions.contains(extension);
    }

    private FileStorageStrategy createStorageStrategy() {
        if ("minio".equalsIgnoreCase(storageType)) {
            return FileStorageStrategyFactory.createMinioStrategy(
                minioEndpoint,
                minioAccessKey,
                minioSecretKey,
                minioBucketName
            );
        }
        return FileStorageStrategyFactory.createLocalStrategy(
            localBasePath == null || localBasePath.isBlank() ? "./data/files" : localBasePath
        );
    }

    private String readStorageFile(FileStorageStrategy storage, String path) throws IOException {
        try (InputStream inputStream = storage.download(path)) {
            return new String(inputStream.readAllBytes(), resolveCharset());
        }
    }

    private JSONObject buildRecord(String source, ParsedDocument document, boolean allowConfiguredDocId) {
        JSONObject record = new JSONObject();
        record.put(resolveContentField(), document.content());
        String resolvedDocId = resolveDocId(source, allowConfiguredDocId);
        record.put(resolveDocIdField(), resolvedDocId);
        record.put(resolveTitleField(), resolveTitle(source, document, allowConfiguredDocId));
        record.put(resolveSourceField(), source);
        record.put(resolveMimeTypeField(), document.mimeType());
        return record;
    }

    private void writeDocument(JSONObject record, String tableName) {
        JSONArray output = new JSONArray();
        output.add(record);
        FlowFile outFile = new FlowFile();
        outFile.setJsonArray(output);
        TableMeta tableMeta = JsonTableMetaUtils.build(output, "document");
        if (tableMeta != null) {
            tableMeta.setTable(tableName);
            tableMeta.setDbType("document");
            outFile.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, tableMeta);
        }
        writeRecords(outFile);
    }

    private String resolvePathKind(FileStorageStrategy storage, String physicalPath) {
        String kind = pathKind == null ? "AUTO" : pathKind.trim().toUpperCase(Locale.ROOT);
        if ("FILE".equals(kind) || "DIRECTORY".equals(kind)) {
            return kind;
        }
        if (physicalPath.endsWith("/") || physicalPath.endsWith("\\")) {
            return "DIRECTORY";
        }
        try {
            List<FileStorageStrategy.FileInfo> children = storage.list(trimTrailingSlash(physicalPath));
            return children.isEmpty() ? "FILE" : "DIRECTORY";
        } catch (Exception e) {
            return "FILE";
        }
    }

    private ParsedDocument parse(String location, String raw, String resolvedFormat, Charset charset) {
        if ("HTML".equals(resolvedFormat)) {
            return parseHtml(location, raw, charset);
        }
        if ("MARKDOWN".equals(resolvedFormat)) {
            String title = extractMarkdownTitle(raw);
            return new ParsedDocument(raw, title, "text/markdown; charset=" + charset.name().toLowerCase(Locale.ROOT));
        }
        return new ParsedDocument(raw, null, "text/plain; charset=" + charset.name().toLowerCase(Locale.ROOT));
    }

    private ParsedDocument parseHtml(String location, String raw, Charset charset) {
        Document document = Jsoup.parse(raw, location);
        document.select("script,style,noscript,iframe,svg,canvas").remove();
        String title = firstNonBlank(document.title(), elementText(document.selectFirst("h1")));
        Element body = document.body();
        if (body != null) {
            body.select("br").append("\n");
            body.select("p,div,section,article,li,h1,h2,h3,h4,h5,h6,tr,blockquote,pre").append("\n");
        }
        String text = body == null ? document.text() : body.wholeText();
        text = normalizeHtmlText(text);
        return new ParsedDocument(text, title, "text/html; charset=" + charset.name().toLowerCase(Locale.ROOT));
    }

    private static String normalizeHtmlText(String text) {
        if (text == null) {
            return "";
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        normalized = normalized.replaceAll("[\\t\\x0B\\f]+", " ");
        normalized = normalized.replaceAll(" *\\n *", "\n");
        normalized = normalized.replaceAll("\\n{3,}", "\n\n");
        return normalized.trim();
    }

    private String resolveFormat(String fileName) {
        String value = format == null ? "AUTO" : format.trim().toUpperCase(Locale.ROOT);
        if (!"AUTO".equals(value)) {
            return value;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        int query = lower.indexOf('?');
        if (query >= 0) {
            lower = lower.substring(0, query);
        }
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return "HTML";
        }
        if (lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".mdx")) {
            return "MARKDOWN";
        }
        return "TEXT";
    }

    private String resolveDocId(String source, boolean allowConfiguredDocId) {
        if (allowConfiguredDocId && docId != null && !docId.trim().isEmpty()) {
            return docId.trim();
        }
        return source;
    }

    private String resolveTitle(String source, ParsedDocument document, boolean allowConfiguredTitle) {
        if (allowConfiguredTitle && title != null && !title.trim().isEmpty()) {
            return title.trim();
        }
        if (document.title() != null && !document.title().isBlank()) {
            return document.title().trim();
        }
        return fileName(source);
    }

    private Charset resolveCharset() {
        if (encoding == null || encoding.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        return Charset.forName(encoding.trim());
    }

    private void checkSize(long size, String path) {
        long maxBytes = Math.max(1, maxSizeMb) * 1024L * 1024L;
        if (size > maxBytes) {
            throw new IllegalArgumentException("文档超过大小限制 " + maxSizeMb + "MB: " + path);
        }
    }

    private static String extractMarkdownTitle(String text) {
        if (text == null) {
            return null;
        }
        for (String line : text.split("\\n", -1)) {
            String value = line.trim();
            if (value.startsWith("# ") && value.length() > 2) {
                return value.substring(2).trim();
            }
        }
        return null;
    }

    private static String elementText(Element element) {
        return element == null ? null : element.text();
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    private static String fileName(String location) {
        String value = location == null ? "" : location;
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        String name = slash >= 0 ? value.substring(slash + 1) : value;
        return name.isBlank() ? value : name;
    }

    private static String trimTrailingSlash(String path) {
        if (path == null) {
            return "";
        }
        String value = path.replace('\\', '/');
        while (value.endsWith("/") && value.length() > 1) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static String relativeWithin(String root, String path) {
        String normalizedRoot = trimTrailingSlash(root);
        String normalizedPath = trimTrailingSlash(path);
        if (normalizedPath.startsWith(normalizedRoot + "/")) {
            return normalizedPath.substring(normalizedRoot.length() + 1);
        }
        return fileName(normalizedPath);
    }

    private static String joinPath(String root, String child) {
        String normalizedRoot = root == null ? "" : root.replace('\\', '/');
        while (normalizedRoot.endsWith("/")) {
            normalizedRoot = normalizedRoot.substring(0, normalizedRoot.length() - 1);
        }
        String normalizedChild = child == null ? "" : child.replace('\\', '/');
        while (normalizedChild.startsWith("/")) {
            normalizedChild = normalizedChild.substring(1);
        }
        return normalizedRoot.isEmpty() ? normalizedChild : normalizedRoot + "/" + normalizedChild;
    }

    private String resolveContentField() {
        return contentField == null || contentField.isBlank() ? "content" : contentField.trim();
    }

    private String resolveDocIdField() {
        return docIdField == null || docIdField.isBlank() ? "doc_id" : docIdField.trim();
    }

    private String resolveTitleField() {
        return titleField == null || titleField.isBlank() ? "title" : titleField.trim();
    }

    private String resolveSourceField() {
        return sourceField == null || sourceField.isBlank() ? "source" : sourceField.trim();
    }

    private String resolveMimeTypeField() {
        return mimeTypeField == null || mimeTypeField.isBlank() ? "mime_type" : mimeTypeField.trim();
    }

    private record ParsedDocument(String content, String title, String mimeType) {}

    public void setSourcePath(String sourcePath) {
        this.sourcePath = sourcePath;
    }

    public void setStoragePath(String storagePath) {
        this.storagePath = storagePath;
    }

    public void setPathKind(String pathKind) {
        this.pathKind = pathKind;
    }

    public void setRecursive(boolean recursive) {
        this.recursive = recursive;
    }

    public void setFileExtensions(String fileExtensions) {
        this.fileExtensions = fileExtensions;
    }

    public void setMaxFiles(int maxFiles) {
        this.maxFiles = maxFiles;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public void setEncoding(String encoding) {
        this.encoding = encoding;
    }

    public void setMaxSizeMb(int maxSizeMb) {
        this.maxSizeMb = maxSizeMb;
    }

    public void setDocId(String docId) {
        this.docId = docId;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public void setContentField(String contentField) {
        this.contentField = contentField;
    }

    public void setDocIdField(String docIdField) {
        this.docIdField = docIdField;
    }

    public void setTitleField(String titleField) {
        this.titleField = titleField;
    }

    public void setSourceField(String sourceField) {
        this.sourceField = sourceField;
    }

    public void setMimeTypeField(String mimeTypeField) {
        this.mimeTypeField = mimeTypeField;
    }

    public void setStorageType(String storageType) {
        this.storageType = storageType;
    }

    public void setLocalBasePath(String localBasePath) {
        this.localBasePath = localBasePath;
    }

    public void setMinioEndpoint(String minioEndpoint) {
        this.minioEndpoint = minioEndpoint;
    }

    public void setMinioAccessKey(String minioAccessKey) {
        this.minioAccessKey = minioAccessKey;
    }

    public void setMinioSecretKey(String minioSecretKey) {
        this.minioSecretKey = minioSecretKey;
    }

    public void setMinioBucketName(String minioBucketName) {
        this.minioBucketName = minioBucketName;
    }

}
