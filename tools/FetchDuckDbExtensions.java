import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 下载 DuckDB 官方扩展，生成可人工分发的离线包目录。
 *
 * <p>用法：</p>
 * <pre>
 * java tools/FetchDuckDbExtensions.java
 * java tools/FetchDuckDbExtensions.java --version 1.5.6 --platforms all --out ./duckdb-extensions
 * java tools/FetchDuckDbExtensions.java --platforms linux-amd64,linux-arm64
 * java tools/FetchDuckDbExtensions.java --extensions httpfs,iceberg,ducklake --force
 * </pre>
 *
 * <p>输出布局与 DuckDB 默认扩展目录一致：</p>
 * <pre>
 * duckdb-extensions/
 *   v1.5.6/
 *     linux_amd64/
 *       httpfs.duckdb_extension.gz
 *       ...
 * </pre>
 */
public final class FetchDuckDbExtensions {

    private static final String DEFAULT_VERSION = "1.5.6";
    private static final String DEFAULT_OUT = "duckdb-extensions";
    private static final String DEFAULT_BASE_URL = "https://extensions.duckdb.org";

    private static final List<String> ALL_PLATFORMS = List.of(
        "osx_amd64",
        "osx_arm64",
        "linux_amd64",
        "linux_arm64",
        "windows_amd64"
    );

    private static final List<String> ALL_EXTENSIONS = List.of(
        "httpfs",
        "iceberg",
        "avro",
        "ducklake",
        "mysql_scanner",
        "postgres_scanner",
        "sqlite_scanner",
        "excel",
        "quack"
    );

    private static final List<String> PLATFORM_ALIASES = List.of(
        "osx_amd64",
        "osx_arm64",
        "linux_amd64",
        "linux_arm64",
        "windows_amd64"
    );

    private FetchDuckDbExtensions() {}

    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        if (options.help) {
            printUsage();
            return;
        }

        String version = normalizeVersion(options.version);
        Path output = Paths.get(options.out).toAbsolutePath().normalize();
        List<String> platforms = expandPlatforms(options.platforms);
        List<String> extensions = expandExtensions(options.extensions);

        System.out.printf(
            "下载 DuckDB 扩展：version=%s, platforms=%s, extensions=%d, out=%s%n",
            version,
            platforms,
            extensions.size(),
            output
        );

        HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

        int threadCount = Math.max(1, Math.min(4, platforms.size() * extensions.size()));
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        List<Future<Downloaded>> futures = new ArrayList<>();
        try {
            for (String platform : platforms) {
                for (String extension : extensions) {
                    DownloadRequest request = new DownloadRequest(
                        version,
                        platform,
                        extension,
                        output,
                        options.baseUrl,
                        options.force
                    );
                    futures.add(pool.submit(() -> download(client, request)));
                }
            }

            List<Downloaded> results = new ArrayList<>();
            for (Future<Downloaded> future : futures) {
                try {
                    results.add(future.get());
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    results.add(Downloaded.failed("?", "?", cause.getMessage(), 0));
                }
            }
            results.sort(
                Comparator.comparing(Downloaded::platform).thenComparing(Downloaded::extension)
            );
            writeManifest(output, version, options.baseUrl, platforms, extensions, results);
            writeReadme(output, version);

            long success = results.stream().filter(Downloaded::ok).count();
            long failed = results.size() - success;
            long totalBytes = results.stream().filter(Downloaded::ok).mapToLong(Downloaded::size).sum();
            System.out.printf(
                "完成：成功 %d 个，失败 %d 个，总大小 %.2f MB%n",
                success,
                failed,
                totalBytes / 1024.0 / 1024.0
            );
            if (failed > 0) {
                System.exit(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static Downloaded download(HttpClient client, DownloadRequest request) {
        Path target = request.output
            .resolve(request.version)
            .resolve(request.platform)
            .resolve(request.extension + ".duckdb_extension.gz");
        String url = String.format(
            "%s/%s/%s/%s.duckdb_extension.gz",
            trimTrailingSlash(request.baseUrl),
            request.version,
            request.platform,
            request.extension
        );
        try {
            if (Files.isRegularFile(target) && !request.force) {
                long size = Files.size(target);
                if (size > 0) {
                    String sha256 = sha256(target);
                    System.out.printf("跳过已存在: %s%n", target);
                    return Downloaded.ok(request.platform, request.extension, target, size, sha256, url, "cached");
                }
            }

            Files.createDirectories(target.getParent());
            Path part = target.resolveSibling(target.getFileName() + ".part");
            if (Files.exists(part)) {
                Files.delete(part);
            }

            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();
            HttpResponse<InputStream> response = client.send(
                httpRequest,
                HttpResponse.BodyHandlers.ofInputStream()
            );
            if (response.statusCode() != 200) {
                try (InputStream ignored = response.body()) {
                    // close
                }
                return Downloaded.failed(
                    request.platform,
                    request.extension,
                    "HTTP " + response.statusCode() + ": " + url,
                    0
                );
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (InputStream in = response.body(); var out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (read == 0) {
                        continue;
                    }
                    out.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                    size += read;
                }
            }
            if (size == 0) {
                Files.deleteIfExists(part);
                return Downloaded.failed(request.platform, request.extension, "下载内容为空: " + url, 0);
            }
            moveAtomically(part, target);
            String sha256 = toHex(digest.digest());
            System.out.printf("下载完成: %s (%.2f MB)%n", target, size / 1024.0 / 1024.0);
            return Downloaded.ok(request.platform, request.extension, target, size, sha256, url, "downloaded");
        } catch (Exception e) {
            return Downloaded.failed(request.platform, request.extension, e.getMessage(), 0);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void writeManifest(
        Path output,
        String version,
        String baseUrl,
        List<String> platforms,
        List<String> extensions,
        List<Downloaded> results
    ) throws IOException {
        Files.createDirectories(output);
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        json.append("  \"version\": ").append(jsonString(version)).append(",\n");
        json.append("  \"generatedAt\": ").append(jsonString(Instant.now().toString())).append(",\n");
        json.append("  \"baseUrl\": ").append(jsonString(baseUrl)).append(",\n");
        json.append("  \"platforms\": ").append(jsonArray(platforms)).append(",\n");
        json.append("  \"extensions\": ").append(jsonArray(extensions)).append(",\n");
        json.append("  \"files\": [\n");
        boolean firstFile = true;
        for (Downloaded item : results) {
            if (!item.ok()) {
                continue;
            }
            if (!firstFile) {
                json.append(",\n");
            }
            firstFile = false;
            json.append("    {");
            json.append("\"platform\": ").append(jsonString(item.platform())).append(", ");
            json.append("\"extension\": ").append(jsonString(item.extension())).append(", ");
            json.append("\"path\": ")
                .append(jsonString(output.relativize(item.path()).toString().replace('\\', '/')))
                .append(", ");
            json.append("\"size\": ").append(item.size()).append(", ");
            json.append("\"sha256\": ").append(jsonString(item.sha256())).append(", ");
            json.append("\"url\": ").append(jsonString(item.url()));
            json.append("}");
        }
        json.append("\n  ],\n");
        json.append("  \"failures\": [\n");
        boolean firstFailure = true;
        for (Downloaded item : results) {
            if (item.ok()) {
                continue;
            }
            if (!firstFailure) {
                json.append(",\n");
            }
            firstFailure = false;
            json.append("    {");
            json.append("\"platform\": ").append(jsonString(item.platform())).append(", ");
            json.append("\"extension\": ").append(jsonString(item.extension())).append(", ");
            json.append("\"message\": ").append(jsonString(item.message()));
            json.append("}");
        }
        json.append("\n  ]\n");
        json.append("}\n");
        Files.writeString(output.resolve("manifest.json"), json.toString());
    }

    private static void writeReadme(Path output, String version) throws IOException {
        String readme = """
            # DuckDB 扩展离线包

            本目录由 `tools/FetchDuckDbExtensions.java` 生成，用于在内网或离线环境安装 DuckDB 扩展。

            ## 目录结构

            ```text
            duckdb-extensions/
              %s/
                osx_amd64/
                osx_arm64/
                linux_amd64/
                linux_arm64/
                windows_amd64/
                  <extension>.duckdb_extension.gz
            ```

            ## 使用方式

            DataY 会在真正使用某个扩展时，优先从本目录查找对应平台和版本的离线包；
            找不到时才联网下载。

            默认目录为工作目录下的 `./duckdb-extensions`，也可以通过环境变量指定：

            ```bash
            export DATAY_DUCKDB_EXTENSIONS_DIR=/opt/datay/duckdb-extensions
            ```

            禁止联网回退：

            ```bash
            export DATAY_DUCKDB_EXTENSIONS_FALLBACK_REMOTE=false
            ```

            Docker 部署时挂载目录：

            ```bash
            -v /opt/datay/duckdb-extensions:/app/duckdb-extensions:ro
            -e DATAY_DUCKDB_EXTENSIONS_DIR=/app/duckdb-extensions
            ```

            目录中的版本号必须与运行环境的 `PRAGMA version` 一致。
            """.formatted(version);
        Files.writeString(output.resolve("README.md"), readme);
    }

    private static String normalizeVersion(String version) {
        String value = version == null ? "" : version.trim();
        if (value.isEmpty()) {
            value = DEFAULT_VERSION;
        }
        return value.startsWith("v") ? value : "v" + value;
    }

    private static List<String> expandPlatforms(String raw) {
        List<String> values = split(raw);
        if (values.isEmpty() || values.contains("all")) {
            return ALL_PLATFORMS;
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            String platform = normalizePlatform(value);
            if (!ALL_PLATFORMS.contains(platform)) {
                throw new IllegalArgumentException(
                    "不支持的平台: " + value + "，可选值: all," + String.join(",", ALL_PLATFORMS)
                );
            }
            if (!result.contains(platform)) {
                result.add(platform);
            }
        }
        return result;
    }

    private static String normalizePlatform(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (normalized) {
            case "macos", "mac", "darwin" -> "osx_arm64";
            case "macos_amd64", "mac_intel", "osx_intel" -> "osx_amd64";
            case "macos_arm64", "mac_arm64" -> "osx_arm64";
            case "linux", "linux_x64", "linux_amd64" -> "linux_amd64";
            case "windows", "win", "win64", "windows_x64", "windows_amd64" -> "windows_amd64";
            default -> PLATFORM_ALIASES.contains(normalized) ? normalized : normalized;
        };
    }

    private static List<String> expandExtensions(String raw) {
        List<String> values = split(raw);
        if (values.isEmpty() || values.contains("all")) {
            return ALL_EXTENSIONS;
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            String extension = normalizeExtension(value);
            if (!ALL_EXTENSIONS.contains(extension)) {
                throw new IllegalArgumentException(
                    "不支持的扩展: " + value + "，可选值: all," + String.join(",", ALL_EXTENSIONS)
                );
            }
            if (!result.contains(extension)) {
                result.add(extension);
            }
        }
        return result;
    }

    private static String normalizeExtension(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (normalized) {
            case "mysql" -> "mysql_scanner";
            case "postgres", "postgresql" -> "postgres_scanner";
            case "sqlite" -> "sqlite_scanner";
            default -> normalized;
        };
    }

    private static List<String> split(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (String value : Arrays.asList(raw.split("[,;\\s]+"))) {
            if (!value.isBlank()) {
                values.add(value.trim());
            }
        }
        return new ArrayList<>(values);
    }

    private static String trimTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return toHex(digest.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            result.append(String.format("%02x", b));
        }
        return result.toString();
    }

    private static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder result = new StringBuilder(value.length() + 2);
        result.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (c < 0x20) {
                        result.append(String.format("\\u%04x", (int) c));
                    } else {
                        result.append(c);
                    }
                }
            }
        }
        result.append('"');
        return result.toString();
    }

    private static String jsonArray(List<String> values) {
        StringBuilder result = new StringBuilder();
        result.append('[');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                result.append(", ");
            }
            result.append(jsonString(values.get(i)));
        }
        result.append(']');
        return result.toString();
    }

    private static void printUsage() {
        System.out.println("""
            Usage: java tools/FetchDuckDbExtensions.java [options]

              --version <version>        DuckDB 版本，默认 1.5.6
              --platforms <list>        平台列表，默认 all；可选 all,osx_amd64,osx_arm64,
                                        linux_amd64,linux_arm64,windows_amd64
              --extensions <list>        扩展列表，默认全部；支持 mysql/postgres/sqlite 别名
              --out <dir>                输出目录，默认 duckdb-extensions
              --base-url <url>           扩展仓库地址，默认 https://extensions.duckdb.org
              --force                    覆盖已存在文件
              --help                     显示帮助
            """);
    }

    private record Options(
        String version,
        String platforms,
        String extensions,
        String out,
        String baseUrl,
        boolean force,
        boolean help
    ) {
        static Options parse(String[] args) {
            String version = DEFAULT_VERSION;
            String platforms = "all";
            String extensions = "all";
            String out = DEFAULT_OUT;
            String baseUrl = DEFAULT_BASE_URL;
            boolean force = false;
            boolean help = false;

            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                String key = arg;
                String inlineValue = null;
                int equals = arg.indexOf('=');
                if (equals > 0) {
                    key = arg.substring(0, equals);
                    inlineValue = arg.substring(equals + 1);
                }
                switch (key) {
                    case "--version" -> {
                        version = value(args, i, inlineValue, key);
                        if (inlineValue == null) {
                            i++;
                        }
                    }
                    case "--platforms" -> {
                        platforms = value(args, i, inlineValue, key);
                        if (inlineValue == null) {
                            i++;
                        }
                    }
                    case "--extensions" -> {
                        extensions = value(args, i, inlineValue, key);
                        if (inlineValue == null) {
                            i++;
                        }
                    }
                    case "--out" -> {
                        out = value(args, i, inlineValue, key);
                        if (inlineValue == null) {
                            i++;
                        }
                    }
                    case "--base-url" -> {
                        baseUrl = value(args, i, inlineValue, key);
                        if (inlineValue == null) {
                            i++;
                        }
                    }
                    case "--force" -> force = true;
                    case "--help", "-h" -> help = true;
                    default -> throw new IllegalArgumentException("未知参数: " + arg);
                }
            }
            return new Options(version, platforms, extensions, out, baseUrl, force, help);
        }

        private static String value(String[] args, int index, String inlineValue, String key) {
            if (inlineValue != null) {
                return inlineValue;
            }
            if (index + 1 >= args.length) {
                throw new IllegalArgumentException("参数 " + key + " 缺少值");
            }
            return args[index + 1];
        }
    }

    private record DownloadRequest(
        String version,
        String platform,
        String extension,
        Path output,
        String baseUrl,
        boolean force
    ) {}

    private record Downloaded(
        String platform,
        String extension,
        Path path,
        long size,
        String sha256,
        String url,
        String message,
        boolean ok
    ) {
        static Downloaded ok(
            String platform,
            String extension,
            Path path,
            long size,
            String sha256,
            String url,
            String message
        ) {
            return new Downloaded(platform, extension, path, size, sha256, url, message, true);
        }

        static Downloaded failed(String platform, String extension, String message, long size) {
            return new Downloaded(platform, extension, null, size, null, null, message, false);
        }
    }
}
