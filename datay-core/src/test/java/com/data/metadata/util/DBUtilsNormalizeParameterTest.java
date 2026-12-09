package com.data.metadata.util;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * 时间类型参数归一化的回归测试。
 *
 * <p>Oracle 的 JDBC 元数据会返回带精度的类型名（如 {@code TIMESTAMP(6)}），
 * 用于绑定参数的类型判断必须能识别这类类型名，否则 ISO 时间字符串会被直接绑定到
 * TIMESTAMP 列，触发 {@code ORA-01843}。</p>
 */
public class DBUtilsNormalizeParameterTest {

    @Test
    public void timestampWithPrecisionShouldBeParsedAsLocalDateTime() {
        Object value = DBUtils.normalizeParameter("TIMESTAMP(6)", "2024-01-01T10:00:00");
        LocalDateTime dateTime = assertInstanceOf(LocalDateTime.class, value);
        assertEquals(LocalDateTime.of(2024, 1, 1, 10, 0, 0), dateTime);

        Object withFraction = DBUtils.normalizeParameter("TIMESTAMP(9)", "2024-01-01T10:00:00.123456789");
        assertEquals(LocalDateTime.of(2024, 1, 1, 10, 0, 0, 123456789), withFraction);
    }

    @Test
    public void plainTimestampShouldStillBeParsedAsLocalDateTime() {
        Object value = DBUtils.normalizeParameter("TIMESTAMP", "2024-01-01T10:00:00");
        assertEquals(LocalDateTime.of(2024, 1, 1, 10, 0, 0), value);
    }

    @Test
    public void dateShouldDropTimePart() {
        Object value = DBUtils.normalizeParameter("DATE", "2024-01-01T10:00:00");
        assertEquals(LocalDate.of(2024, 1, 1), value);
    }

    @Test
    public void timestampWithTimeZoneShouldNotBeConvertedToLocalDateTime() {
        // 带时区的字符串包含偏移信息，不能截断成本地时间；保持原值交给目标驱动处理。
        Object value = DBUtils.normalizeParameter("TIMESTAMP(6) WITH TIME ZONE", "2024-01-01T10:00:00+08:00");
        assertInstanceOf(String.class, value);
    }
}
