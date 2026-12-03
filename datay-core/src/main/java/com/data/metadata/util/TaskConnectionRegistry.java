package com.data.metadata.util;

import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 任务级 JDBC 连接登记表。
 *
 * <p>Hikari 连接池是进程级共享的，任务失败/超时后 {@link java.util.concurrent.ExecutorService#shutdownNow()}
 * 只能中断工作线程；如果驱动正阻塞在 socket 读写（例如 MySQL 查询、锁等待）而不响应中断，
 * 该线程会继续持有连接。下一次重试复用同一个连接池时，残留连接会占用池容量，最终出现
 * “Connection is not available, request timed out”。</p>
 *
 * <p>本类在任务工作线程及其派生线程中登记从连接池借出的连接。任务结束（尤其是失败/取消）时，
 * 只强制关闭本任务仍在使用的连接，不会影响其他并发任务共享同一个 Hikari 连接池。</p>
 */
public final class TaskConnectionRegistry {

    /**
     * 任务工作线程及其子线程共享的登记表。CdcSnapshotReader 等组件会在工作线程内创建新的线程池，
     * 使用 InheritableThreadLocal 让这些派生线程也能登记连接。
     */
    private static final InheritableThreadLocal<TaskConnectionRegistry> CURRENT = new InheritableThreadLocal<>();

    /** 已关闭连接超过该数量时触发一次清理，避免长时间任务累积大量已归还连接的代理对象。 */
    private static final int PRUNE_THRESHOLD = 512;

    private final Set<TrackedConnection> connections = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicInteger registrationsSincePrune = new AtomicInteger();

    /**
     * 将登记表绑定到当前线程。为 {@code null} 时解除绑定。
     */
    public static void bind(TaskConnectionRegistry registry) {
        if (registry == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(registry);
        }
    }

    /**
     * 解除当前线程的登记表绑定，避免线程池复用时把后续任务连接登记到旧任务。
     */
    public static void unbind() {
        CURRENT.remove();
    }

    /**
     * 登记一个刚从连接池借出的连接。没有绑定任务登记表时原样返回（例如 Web 请求、元数据查询）。
     */
    public static Connection track(HikariDataSource dataSource, Connection connection) throws SQLException {
        if (connection == null) {
            return null;
        }
        TaskConnectionRegistry registry = CURRENT.get();
        if (registry == null) {
            return connection;
        }
        registry.register(dataSource, connection);
        return connection;
    }

    private void register(HikariDataSource dataSource, Connection connection) throws SQLException {
        if (closed.get()) {
            // 任务已经结束但仍有线程尝试借连接：立即归还，避免在重试期间继续占用连接池。
            closeQuietly(dataSource, connection);
            throw new SQLException("任务已结束，拒绝创建新的数据库连接");
        }

        TrackedConnection tracked = new TrackedConnection(dataSource, connection);
        connections.add(tracked);

        // closeAll 可能在上面的 closed 检查之后并发执行并清空集合；这里补一次检查，
        // 避免竞态下新借出的连接逃过任务结束清理。
        if (closed.get()) {
            if (connections.remove(tracked)) {
                closeQuietly(dataSource, connection);
            }
            throw new SQLException("任务已结束，拒绝创建新的数据库连接");
        }

        // 每个连接都检查 size 会造成 O(n) 开销，累计一定次数后再清理已归还的连接。
        if (connections.size() >= PRUNE_THRESHOLD && registrationsSincePrune.incrementAndGet() >= 64) {
            registrationsSincePrune.set(0);
            pruneClosed();
        }
    }

    private void pruneClosed() {
        for (TrackedConnection tracked : connections) {
            if (isClosed(tracked.connection())) {
                connections.remove(tracked);
            }
        }
    }

    /**
     * 强制关闭本任务仍处于打开状态的连接。连接已正常归还时该操作为空操作。
     *
     * <p>先让 Hikari 将连接标记为驱逐，再调用 {@link Connection#abort(ExecutorService)} 强制断开底层
     * socket。这样即使驱动不响应线程中断，阻塞中的读取也会尽快失败，连接随后可以从池中移除。</p>
     */
    public synchronized void closeAll() {
        if (closed.get()) {
            return;
        }
        closed.set(true);

        List<TrackedConnection> snapshot = new ArrayList<>(connections);
        connections.clear();
        if (snapshot.isEmpty()) {
            return;
        }

        boolean interrupted = Thread.interrupted();
        ExecutorService assassin = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "task-jdbc-connection-abort");
            thread.setDaemon(true);
            return thread;
        });

        try {
            for (TrackedConnection tracked : snapshot) {
                Connection connection = tracked.connection();
                if (isClosed(connection)) {
                    continue;
                }

                // 标记驱逐，避免 abort 后的坏连接被 Hikari 再次借给其他任务。
                try {
                    tracked.dataSource().evictConnection(connection);
                } catch (Throwable ignored) {
                    // 非 Hikari 代理或连接已关闭，继续尝试直接关闭。
                }

                try {
                    connection.abort(assassin);
                } catch (Throwable ignored) {
                    // 驱动不支持 abort 时由下面的 close() 兜底。
                }

                // 标记代理已关闭；即使连接已被驱逐，代理 close() 也只是幂等地清理状态。
                closeQuietly(connection);
            }

            assassin.shutdown();
            try {
                assassin.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        } finally {
            assassin.shutdownNow();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void closeQuietly(HikariDataSource dataSource, Connection connection) {
        try {
            if (dataSource != null) {
                dataSource.evictConnection(connection);
            }
        } catch (Throwable ignored) {
            // ignore
        }
        closeQuietly(connection);
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (Throwable ignored) {
            // ignore
        }
    }

    private static boolean isClosed(Connection connection) {
        try {
            return connection == null || connection.isClosed();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private record TrackedConnection(HikariDataSource dataSource, Connection connection) {}
}
