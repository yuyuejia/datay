package com.data.metadata.util;

import org.duckdb.DuckDBAppender;
import org.duckdb.DuckDBConnection;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DATE 字段写入回归测试。
 *
 * <p>Oracle 等 JDBC 驱动把 {@code DATE} 返回为 {@link java.sql.Timestamp}（本地墙上时间）。
 * 旧实现会把 Timestamp 当成 MySQL Binlog 的 {@link java.util.Date}（按 UTC 记录）处理，
 * 在 +08:00 时区下导致凌晨时间日期回退一天，例如 {@code 2026-12-02 01:02:03}
 * 被写成 {@code 2026-12-01}。</p>
 */
class DuckDBDateAppendTest {

    @Test
    void writesJdbcTimestampAsWallClockDate() throws Exception {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            assertEquals("2026-12-02", appendAndReadDate(Timestamp.valueOf(LocalDateTime.of(2026, 12, 2, 1, 2, 3))));
            assertEquals("2026-12-01", appendAndReadDate(Timestamp.valueOf(LocalDateTime.of(2026, 12, 1, 12, 34, 56))));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void writesLocalDateTimeAsWallClockDate() throws Exception {
        assertEquals("2026-12-02", appendAndReadDate(LocalDateTime.of(2026, 12, 2, 1, 2, 3)));
    }

    @Test
    void writesDateTimeStringAsDate() throws Exception {
        assertEquals("2026-12-02", appendAndReadDate("2026-12-02 01:02:03"));
        assertEquals("2026-12-02", appendAndReadDate("2026-12-02T01:02:03"));
    }

    @Test
    void keepsBinlogDateUtcSemantics() throws Exception {
        // MySQL Binlog 的 java.util.Date 内部按 UTC 记录墙上时间，仍应按 UTC 还原。
        Date binlogDate = Date.from(LocalDateTime.of(2026, 12, 2, 1, 2, 3).toInstant(ZoneOffset.UTC));
        assertEquals("2026-12-02", appendAndReadDate(binlogDate));
    }

    private String appendAndReadDate(Object value) throws Exception {
        Class.forName("org.duckdb.DuckDBDriver");
        try (Connection conn = DriverManager.getConnection("jdbc:duckdb::memory:")) {
            try (Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE t (d DATE)");
            }
            try (DuckDBAppender appender = ((DuckDBConnection) conn).createAppender("main", "t")) {
                appender.beginRow();
                DBUtils.appendValue(appender, "DATE", value);
                appender.endRow();
            }
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT CAST(d AS VARCHAR) FROM t")) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }
}
