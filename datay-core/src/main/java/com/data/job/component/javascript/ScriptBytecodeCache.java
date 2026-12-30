package com.data.job.component.javascript;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** 只共享编译产物。类加载器和脚本状态仍属于各自的引擎。 */
final class ScriptBytecodeCache {
    private record Key(String className, String sourceDigest) {}
    private record Entry(Map<String, byte[]> classes, long size) {}

    private final int maxEntries;
    private final long maxBytes;
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<Key, FutureTask<Map<String, byte[]>>> compiling = new HashMap<>();
    private long bytes;

    ScriptBytecodeCache(int maxEntries, long maxBytes) {
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
    }

    Map<String, byte[]> getOrCompile(String className, String source,
                                     Callable<Map<String, byte[]>> compiler) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
        Key key = new Key(className, HexFormat.of().formatHex(digest));
        FutureTask<Map<String, byte[]>> task;
        synchronized (this) {
            Entry hit = entries.get(key);
            if (hit != null) {
                return hit.classes();
            }
            task = compiling.computeIfAbsent(key, k -> new FutureTask<>(() -> {
                // 编译器交出字节数组所有权，缓存和加载器都只读，包含延迟加载的辅助类。
                Map<String, byte[]> classes = Map.copyOf(compiler.call());
                long size = classes.values().stream().mapToLong(b -> b.length).sum();
                if (size <= maxBytes) {
                    put(k, new Entry(classes, size));
                }
                return classes;
            }));
        }

        // 同一任务只有一个调用者执行编译。不同源码可以并行编译，等待者中断不取消编译。
        task.run();
        try {
            return task.get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw e;
        } finally {
            if (task.isDone()) {
                synchronized (this) {
                    compiling.remove(key, task);
                }
            }
        }
    }

    private synchronized void put(Key key, Entry entry) {
        entries.put(key, entry);
        bytes += entry.size();
        var oldest = entries.values().iterator();
        while (entries.size() > maxEntries || bytes > maxBytes) {
            bytes -= oldest.next().size();
            oldest.remove();
        }
    }
}
