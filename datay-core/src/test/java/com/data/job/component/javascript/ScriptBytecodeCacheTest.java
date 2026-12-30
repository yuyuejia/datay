package com.data.job.component.javascript;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ScriptBytecodeCacheTest {
    private static Map<String, byte[]> load(ScriptBytecodeCache cache, String name, String source) throws Exception {
        return cache.getOrCompile(name, source, () -> Map.of(name, new byte[2], name + "$1", new byte[1]));
    }

    @Test
    void evictsLeastRecentlyUsedByCountAndDistinguishesClassNames() throws Exception {
        ScriptBytecodeCache cache = new ScriptBytecodeCache(2, 100);
        var a = load(cache, "A", "src");
        var b = load(cache, "B", "src");
        assertNotSame(a, b);
        assertSame(a, load(cache, "A", "src"));
        load(cache, "C", "src");
        assertSame(a, load(cache, "A", "src"));
        assertNotSame(b, load(cache, "B", "src"));
        assertThrows(UnsupportedOperationException.class, a::clear);
    }

    @Test
    void countsHelperBytesAndBypassesOversizedEntries() throws Exception {
        ScriptBytecodeCache cache = new ScriptBytecodeCache(10, 5);
        var a = load(cache, "A", "1");
        var b = load(cache, "A", "2");
        var large = cache.getOrCompile("L", "src", () -> Map.of("L", new byte[6]));
        assertSame(b, load(cache, "A", "2"));
        assertNotSame(a, load(cache, "A", "1"));
        assertNotSame(large, load(cache, "L", "src"));
    }

    @Test
    void preservesCompilerExceptionAndAllowsRetry() throws Exception {
        ScriptBytecodeCache cache = new ScriptBytecodeCache(1, 10);
        var failure = new JavaScriptEngine.CompilationException("invalid");
        assertSame(failure, assertThrows(JavaScriptEngine.CompilationException.class,
                () -> cache.getOrCompile("A", "src", () -> { throw failure; })));
        assertNotNull(load(cache, "A", "src"));
    }

    @Test
    @Timeout(15)
    void interruptedWaiterDoesNotDropOngoingCompilation() throws Exception {
        ScriptBytecodeCache cache = new ScriptBytecodeCache(2, 10);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var first = pool.submit(() -> cache.getOrCompile("A", "src", () -> {
                started.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
                return Map.of("A", new byte[1]);
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            // 两次等待都必须加入同一个编译任务，不能因前一次中断而另起编译。
            for (int i = 0; i < 2; i++) {
                Thread.currentThread().interrupt();
                assertThrows(InterruptedException.class, () -> load(cache, "A", "src"));
            }
            release.countDown();
            assertSame(first.get(), load(cache, "A", "src"));
        } finally {
            Thread.interrupted();
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(15)
    void independentSourcesCompileConcurrently() throws Exception {
        ScriptBytecodeCache cache = new ScriptBytecodeCache(2, 10);
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Map<String, byte[]>> compiler = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                return Map.of("A", new byte[1]);
            };
            var results = pool.invokeAll(List.of(
                    () -> cache.getOrCompile("A", "1", compiler),
                    () -> cache.getOrCompile("A", "2", compiler)));
            for (var result : results) {
                assertNotNull(result.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
