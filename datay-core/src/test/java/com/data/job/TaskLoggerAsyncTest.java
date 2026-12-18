package com.data.job;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TaskLoggerAsyncTest {

    @Test
    void writeLogDoesNotBlockWhenConsoleOutputBlocks() throws Exception {
        String jobCode = "task-logger-async-test-" + System.nanoTime();
        String instanceCode = "instance";
        Path logFile = Path.of(System.getProperty("user.dir"), "log", jobCode, instanceCode + TaskLogger.LOG_FILE_SUFFIX);
        TaskLogger taskLogger = new TaskLogger(jobCode, instanceCode);

        PrintStream originalOut = System.out;
        CountDownLatch consoleEntered = new CountDownLatch(1);
        CountDownLatch releaseConsole = new CountDownLatch(1);
        PrintStream blockingOut = new PrintStream(
            new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    block();
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    block();
                }

                private void block() throws IOException {
                    consoleEntered.countDown();
                    try {
                        releaseConsole.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            },
            true,
            StandardCharsets.UTF_8
        );

        try {
            System.setOut(blockingOut);
            taskLogger.writeLog("console-blocked-line");
            assertTrue(consoleEntered.await(2, TimeUnit.SECONDS), "控制台写线程应已进入阻塞输出");

            long start = System.nanoTime();
            for (int i = 0; i < 100; i++) {
                taskLogger.writeLog("main-line-" + i);
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsedMs < 1000, "控制台阻塞不应阻塞任务线程，实际耗时: " + elapsedMs + "ms");

            taskLogger.writeThrowable(new IllegalStateException("boom"));
            taskLogger.flush();

            String content = Files.readString(logFile);
            assertTrue(content.contains("main-line-99"), "日志文件应异步写入全部日志");
            assertTrue(content.contains("IllegalStateException: boom"), "异常堆栈应异步写入日志文件");
        } finally {
            releaseConsole.countDown();
            // 让控制台线程先把测试期间的队列输出消费到已放行的阻塞流（丢弃），避免污染测试输出
            Thread.sleep(100);
            System.setOut(originalOut);
            try {
                taskLogger.closeLogFile();
            } catch (Exception ignored) {
                // ignore
            }
            blockingOut.close();
            Files.deleteIfExists(logFile);
            try {
                Files.deleteIfExists(logFile.getParent());
            } catch (Exception ignored) {
                // ignore
            }
        }
    }
}
