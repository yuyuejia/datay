package com.data.datafusion.service;

import com.data.datafusion.service.dto.DataCompareResultDTO;
import com.data.datafusion.service.dto.DataCompareTableResultDTO;
import com.data.file.FileStorageStrategy;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 把一次数据比对执行结果中的多表文件按表打包成 ZIP。
 *
 * <p>汇总文件本身结构一致，但差异文件列结构随表变化，因此多表下载不合并 CSV，
 * 而是为每张表保留原始文件，避免列并集产生大量空列。</p>
 */
@Service
public class DataCompareResultFilePackager {

    private static final Logger LOG = LoggerFactory.getLogger(DataCompareResultFilePackager.class);

    private static final Pattern UNSAFE_FILENAME_CHARS = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");

    private static final int MAX_TABLE_NAME_LENGTH = 80;

    private final FileStorageStrategy fileStorageStrategy;

    public DataCompareResultFilePackager(FileStorageStrategy fileStorageStrategy) {
        this.fileStorageStrategy = fileStorageStrategy;
    }

    /**
     * 解析本次执行中可下载的文件，并按表顺序生成 ZIP 内文件名。
     *
     * @param result  比对结果
     * @param summary true 获取汇总文件，false 获取差异文件
     * @return 实际存在的文件列表；没有可下载文件时返回空列表
     */
    public List<PackagedFile> resolveFiles(DataCompareResultDTO result, boolean summary) {
        List<DataCompareTableResultDTO> tables = new ArrayList<>();
        if (result.getTables() != null) {
            tables.addAll(result.getTables());
            tables.sort(Comparator.comparing(table -> table.getIndex() == null ? Integer.MAX_VALUE : table.getIndex()));
        }

        List<PackagedFile> files = new ArrayList<>();
        Set<String> entryNames = new HashSet<>();
        if (tables.isEmpty()) {
            addFile(files, entryNames, result.getResultPath(), result.getSummaryPath(), summary, null, 1);
        } else {
            int position = 1;
            for (DataCompareTableResultDTO table : tables) {
                addFile(
                    files,
                    entryNames,
                    table.getResultPath(),
                    table.getSummaryPath(),
                    summary,
                    table,
                    table.getIndex() == null ? position : table.getIndex() + 1
                );
                position++;
            }
        }
        return files;
    }

    /**
     * 将已解析的文件流式写入 ZIP。调用方负责处理 IO 异常并关闭输出流。
     */
    public void writeZip(List<PackagedFile> files, OutputStream outputStream) throws IOException {
        try (ZipOutputStream zipOutputStream = new ZipOutputStream(outputStream, StandardCharsets.UTF_8)) {
            for (PackagedFile file : files) {
                zipOutputStream.putNextEntry(new ZipEntry(file.entryName()));
                try (InputStream inputStream = fileStorageStrategy.download(file.path())) {
                    if (inputStream == null) {
                        throw new IOException("数据比对结果文件不存在: " + file.path());
                    }
                    inputStream.transferTo(zipOutputStream);
                }
                zipOutputStream.closeEntry();
            }
            zipOutputStream.finish();
        }
    }

    private void addFile(
        List<PackagedFile> files,
        Set<String> entryNames,
        String resultPath,
        String summaryPath,
        boolean summary,
        DataCompareTableResultDTO table,
        int sequence
    ) {
        String path = summary ? summaryPath : resultPath;
        if (path == null || path.isBlank()) {
            return;
        }
        boolean exists;
        try {
            exists = fileStorageStrategy.exists(path);
        } catch (RuntimeException e) {
            LOG.warn("检查数据比对结果文件失败，跳过打包: path={}, error={}", path, e.getMessage());
            return;
        }
        if (!exists) {
            LOG.warn("数据比对结果文件不存在，跳过打包: path={}", path);
            return;
        }

        String originalName = safeFileName(fileName(path), summary ? "summary.csv" : "diff_result.csv");
        String desiredName;
        if (table == null) {
            desiredName = originalName;
        } else {
            String leftTable = safeFileName(table.getLeftTable(), "left_table", MAX_TABLE_NAME_LENGTH);
            String rightTable = safeFileName(table.getRightTable(), "right_table", MAX_TABLE_NAME_LENGTH);
            desiredName = String.format("%03d_%s__%s_%s", sequence, leftTable, rightTable, originalName);
        }
        String uniqueName = uniqueEntryName(desiredName, entryNames);
        entryNames.add(uniqueName);
        files.add(new PackagedFile(uniqueName, path));
    }

    private static String fileName(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String safeFileName(String value, String fallback) {
        return safeFileName(value, fallback, Integer.MAX_VALUE);
    }

    private static String safeFileName(String value, String fallback, int maxLength) {
        String safe = value == null ? "" : UNSAFE_FILENAME_CHARS.matcher(value.trim()).replaceAll("_");
        safe = safe.replaceAll("^[. ]+", "_").replaceAll("[. ]+$", "");
        if (safe.isEmpty()) {
            safe = fallback;
        }
        return safe.length() > maxLength ? safe.substring(0, maxLength) : safe;
    }

    private static String uniqueEntryName(String desiredName, Set<String> usedNames) {
        if (!usedNames.contains(desiredName)) {
            return desiredName;
        }
        int dot = desiredName.lastIndexOf('.');
        String base = dot > 0 ? desiredName.substring(0, dot) : desiredName;
        String extension = dot > 0 ? desiredName.substring(dot) : "";
        int counter = 2;
        String candidate;
        do {
            candidate = base + "_" + counter + extension;
            counter++;
        } while (usedNames.contains(candidate));
        return candidate;
    }

    public record PackagedFile(String entryName, String path) {}
}
