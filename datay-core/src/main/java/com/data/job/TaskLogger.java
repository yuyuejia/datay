package com.data.job;

import cn.hutool.core.io.FileUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 任务日志写入器。
 *
 * <p>任务执行线程只负责把日志放入有界队列，真正的文件写入和控制台输出都由后台守护线程完成，
 * 避免 stdout/stderr 背压或慢磁盘阻塞组件执行、异常传播和取消流程。队列满时丢弃最旧日志，
 * 优先保留最新的失败现场。</p>
 */
public class TaskLogger {

    private static final Logger log = LoggerFactory.getLogger(TaskLogger.class);

    public static final String LOG_FILE_PREFIX = "./log/";
    public static final String LOG_FILE_SUFFIX = ".log";

    /** 文件日志队列容量，可通过 {@code -Ddatay.tasklog.queue.capacity} 调整。 */
    private static final int FILE_QUEUE_CAPACITY = Math.max(
        16,
        Integer.getInteger("datay.tasklog.queue.capacity", 10000)
    );
    /** 控制台日志队列容量；控制台只是镜像输出，容量更小，阻塞时快速丢弃。 */
    private static final int CONSOLE_QUEUE_CAPACITY = Math.max(
        16,
        Integer.getInteger("datay.tasklog.console.queue.capacity", 4096)
    );
    /** 写线程空闲退出时间，避免未显式关闭的 TaskLogger 长期占用线程。 */
    private static final long WRITER_IDLE_TIMEOUT_MS = Math.max(
        100L,
        Long.getLong("datay.tasklog.writer.idle.ms", 5000L)
    );
    /** 关闭/刷盘时等待后台写线程的最长时间。 */
    private static final long CLOSE_WAIT_TIMEOUT_MS = Math.max(
        100L,
        Long.getLong("datay.tasklog.close.wait.ms", 5000L)
    );
    private static final int WRITE_BATCH_SIZE = 256;

    private static final ThreadLocal<SimpleDateFormat> TIME_FORMAT = ThreadLocal.withInitial(
        () -> new SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
    );

    private volatile OutputStream logWriter;

    private final String jobCode;
    private final String jobInstanceCode;

    private final ArrayBlockingQueue<byte[]> fileQueue = new ArrayBlockingQueue<>(FILE_QUEUE_CAPACITY);
    private final AsyncLogOutputStream logStream = new AsyncLogOutputStream();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong droppedFileLines = new AtomicLong();

    /** 保护队列计数、写线程生命周期和关闭状态的锁；不包裹文件 IO。 */
    private final Object lifecycleLock = new Object();
    private Thread writerThread;
    private long pendingEntries = 0L;

    public TaskLogger(String jobCode, String jobInstanceCode) {
        this.jobCode = jobCode;
        this.jobInstanceCode = jobInstanceCode;
        initLogFile();
    }

    public void initLogFile() {
        String fileName = getLogFileName();
        File file = FileUtil.file(fileName);
        try {
            if (!file.exists()) {
                file.getParentFile().mkdirs();
                file.createNewFile();
            }
            this.logWriter = Files.newOutputStream(
                file.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND
            );
        } catch (IOException e) {
            log.error("create file error:", e);
        }
    }

    private String getLogFileName() {
        // 获取当前工作目录的绝对路径
        String currentDir = System.getProperty("user.dir");
        // 构建绝对路径的日志文件路径
        return currentDir + "/log/" + jobCode + "/" + jobInstanceCode + TaskLogger.LOG_FILE_SUFFIX;
    }

    /**
     * 异步写入任务日志：只做入队，不在调用线程执行控制台或磁盘 IO。
     */
    public void writeLog(String logMessage) {
        if (closed.get()) {
            return;
        }
        String line =
            TIME_FORMAT.get().format(new Date()) + " - " + logMessage + "\n";
        enqueueFile(line.getBytes(StandardCharsets.UTF_8));
        ConsoleLogWriter.enqueue(line);
    }

    /**
     * 异步写入异常堆栈，替代直接调用 {@link Throwable#printStackTrace()} 写 stderr。
     */
    public void writeThrowable(Throwable throwable) {
        if (throwable == null || closed.get()) {
            return;
        }
        StringWriter stringWriter = new StringWriter();
        throwable.printStackTrace(new PrintWriter(stringWriter));
        String stackTrace = stringWriter.toString();
        if (stackTrace.endsWith("\n")) {
            stackTrace = stackTrace.substring(0, stackTrace.length() - 1);
        }
        writeLog(stackTrace);
    }

    /**
     * 等待当前已提交的日志写入文件（用于测试或任务结束前需要读取完整日志的场景）。
     * 等待有超时上限，不会无限阻塞调用线程。
     */
    public void flush() {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLOSE_WAIT_TIMEOUT_MS);
        synchronized (lifecycleLock) {
            while (pendingEntries > 0) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    return;
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(lifecycleLock, remainingNanos);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * 关闭日志文件。先尽量把队列里已有日志写完；若后台写线程被慢 IO 卡住，最多等待限定时间，
     * 不无限阻塞任务收尾。
     */
    public void closeLogFile() {
        Thread thread;
        synchronized (lifecycleLock) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            thread = writerThread;
            lifecycleLock.notifyAll();
        }

        if (thread != null && thread != Thread.currentThread()) {
            // 唤醒正在 poll 等待的写线程，让它进入关闭排空流程
            thread.interrupt();
            try {
                thread.join(CLOSE_WAIT_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        if (thread != null && thread.isAlive()) {
            log.warn("任务日志落盘超时，仍有日志未写完: {}", getLogFileName());
            return;
        }

        synchronized (lifecycleLock) {
            OutputStream out = this.logWriter;
            this.logWriter = null;
            if (out != null) {
                try {
                    out.close();
                } catch (IOException e) {
                    log.warn("关闭任务日志文件失败: {}", getLogFileName(), e);
                }
            }
        }
    }

    /**
     * 返回兼容旧调用方的日志输出流（SQL 脚本、Shell 输出直接写入该流）。
     * 写入同样进入异步队列，不会阻塞调用线程。
     */
    public OutputStream getLogWriter() {
        return logStream;
    }

    private void enqueueFile(byte[] data) {
        if (data == null || data.length == 0) {
            return;
        }
        synchronized (lifecycleLock) {
            if (closed.get() || logWriter == null) {
                return;
            }
            boolean offered = fileQueue.offer(data);
            if (offered) {
                pendingEntries++;
            } else {
                // 队列满时丢弃最旧日志，保证最新的失败信息仍能保留在队列中
                byte[] oldest = fileQueue.poll();
                if (oldest != null) {
                    pendingEntries = Math.max(0L, pendingEntries - 1);
                    droppedFileLines.incrementAndGet();
                }
                if (fileQueue.offer(data)) {
                    pendingEntries++;
                } else {
                    droppedFileLines.incrementAndGet();
                }
            }
            ensureWriterStartedLocked();
        }
    }

    private void ensureWriterStartedLocked() {
        if (writerThread != null) {
            return;
        }
        Thread thread = new Thread(() -> writerLoop(), "task-log-writer-" + jobCode + "-" + jobInstanceCode);
        thread.setDaemon(true);
        writerThread = thread;
        thread.start();
    }

    private void writerLoop() {
        boolean interrupted = false;
        try {
            while (true) {
                byte[] entry;
                if (closed.get()) {
                    entry = fileQueue.poll();
                    if (entry == null) {
                        break;
                    }
                } else {
                    try {
                        entry = fileQueue.poll(WRITER_IDLE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                        continue;
                    }
                    if (entry == null) {
                        synchronized (lifecycleLock) {
                            if (fileQueue.isEmpty() && !closed.get()) {
                                writerThread = null;
                                return;
                            }
                        }
                        continue;
                    }
                }

                int writtenEntries = writeBatch(entry);
                synchronized (lifecycleLock) {
                    pendingEntries = Math.max(0L, pendingEntries - writtenEntries);
                    lifecycleLock.notifyAll();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            synchronized (lifecycleLock) {
                if (writerThread == Thread.currentThread()) {
                    writerThread = null;
                }
                lifecycleLock.notifyAll();
            }
        }
    }

    /**
     * 写一批日志并 flush 一次，减少每条日志一次系统调用的开销。
     *
     * @return 本批从队列中移除并处理的条目数
     */
    private int writeBatch(byte[] first) {
        int count = 1;
        OutputStream out = logWriter;
        if (out == null) {
            byte[] next;
            while (count < WRITE_BATCH_SIZE && (next = fileQueue.poll()) != null) {
                count++;
            }
            return count;
        }

        try {
            writeDroppedNotice(out);
            out.write(first);
            byte[] next;
            while (count < WRITE_BATCH_SIZE && (next = fileQueue.poll()) != null) {
                out.write(next);
                count++;
            }
            out.flush();
        } catch (IOException e) {
            log.error("写任务日志失败: {}", getLogFileName(), e);
            // 出错后继续尝试处理后续条目，避免队列计数无法归零
            byte[] next;
            while (count < WRITE_BATCH_SIZE && (next = fileQueue.poll()) != null) {
                count++;
            }
        }
        return count;
    }

    private void writeDroppedNotice(OutputStream out) throws IOException {
        long dropped = droppedFileLines.getAndSet(0);
        if (dropped <= 0) {
            return;
        }
        String notice =
            TIME_FORMAT.get().format(new Date()) +
            " - [WARN] 日志写入过慢，已丢弃最早的 " +
            dropped +
            " 行日志\n";
        out.write(notice.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 供 getLogWriter() 返回的异步输出流：只复制字节并入队，不做任何阻塞 IO。
     */
    private final class AsyncLogOutputStream extends OutputStream {

        @Override
        public void write(int b) {
            write(new byte[] { (byte) b }, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (b == null || len <= 0) {
                return;
            }
            byte[] copy = new byte[len];
            System.arraycopy(b, off, copy, 0, len);
            enqueueFile(copy);
        }

        @Override
        public void flush() {
            // 异步写线程按批 flush，这里不阻塞调用方
        }

        @Override
        public void close() {
            // 生命周期由 TaskLogger.closeLogFile() 管理
        }
    }

    /**
     * 全局控制台异步输出线程。控制台 stdout 阻塞时只会阻塞该线程并丢弃控制台镜像日志，
     * 不会影响任务日志文件落盘和任务主链路。
     */
    private static final class ConsoleLogWriter {

        private static final ArrayBlockingQueue<String> QUEUE = new ArrayBlockingQueue<>(CONSOLE_QUEUE_CAPACITY);
        private static final AtomicBoolean STARTED = new AtomicBoolean(false);
        private static final AtomicLong DROPPED = new AtomicLong();

        private ConsoleLogWriter() {}

        static void enqueue(String line) {
            if (line == null) {
                return;
            }
            boolean offered = QUEUE.offer(line);
            if (!offered) {
                if (QUEUE.poll() != null) {
                    DROPPED.incrementAndGet();
                }
                if (QUEUE.offer(line)) {
                    // 已保留最新日志
                } else {
                    DROPPED.incrementAndGet();
                }
            }
            if (STARTED.compareAndSet(false, true)) {
                Thread thread = new Thread(ConsoleLogWriter::run, "task-log-console");
                thread.setDaemon(true);
                thread.start();
            }
        }

        private static void run() {
            while (true) {
                try {
                    String line = QUEUE.take();
                    long dropped = DROPPED.getAndSet(0);
                    if (dropped > 0) {
                        System.out.print("[WARN] 控制台日志输出过慢，已丢弃 " + dropped + " 行日志\n");
                    }
                    System.out.print(line);
                } catch (InterruptedException ignored) {
                    // 守护线程不响应外部中断，继续消费
                } catch (Throwable ignored) {
                    // 控制台输出异常不能影响任务执行
                }
            }
        }
    }
}
