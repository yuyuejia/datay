package com.data.metadata.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.data.metadata.ColumnMeta;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * IoTDB 表模型与树模型共享的整数参数绑定边界测试。
 */
class IotdbIntegerBindingTest {

    private static final List<AbstractIotdbConverter> CONVERTERS = List.of(
        new IotdbConverter(),
        new IotdbTreeConverter()
    );

    @Test
    void acceptsExactIntegerBoundariesForTableAndTree() throws Exception {
        for (AbstractIotdbConverter converter : CONVERTERS) {
            assertBound(converter, "INT32", Integer.MIN_VALUE, "setInt", Integer.MIN_VALUE);
            assertBound(converter, "INT32", Integer.MAX_VALUE, "setInt", Integer.MAX_VALUE);
            assertBound(converter, "INT32", new BigDecimal("2147483647"), "setInt", Integer.MAX_VALUE);
            assertBound(converter, "INT32", new BigInteger("-2147483648"), "setInt", Integer.MIN_VALUE);
            assertBound(converter, "INT32", 1.0d, "setInt", 1);

            assertBound(converter, "INT64", Long.MIN_VALUE, "setLong", Long.MIN_VALUE);
            assertBound(converter, "INT64", Long.MAX_VALUE, "setLong", Long.MAX_VALUE);
            assertBound(converter, "INT64", new BigDecimal("9223372036854775807"), "setLong", Long.MAX_VALUE);
            assertBound(converter, "INT64", new BigInteger("-9223372036854775808"), "setLong", Long.MIN_VALUE);
        }
    }

    @Test
    void rejectsLossyIntegerConversionsForTableAndTree() {
        for (AbstractIotdbConverter converter : CONVERTERS) {
            assertRejected(converter, "INT32", new BigDecimal("2147483648"), "超出范围");
            assertRejected(converter, "INT32", new BigDecimal("-2147483649"), "超出范围");
            assertRejected(converter, "INT32", new BigDecimal("1.5"), "小数");
            assertRejected(converter, "INT32", 2147483648L, "超出范围");
            assertRejected(converter, "INT32", 1.5d, "小数");

            assertRejected(converter, "INT64", new BigDecimal("9223372036854775808"), "超出范围");
            assertRejected(converter, "INT64", new BigDecimal("-9223372036854775809"), "超出范围");
            assertRejected(converter, "INT64", new BigDecimal("1.5"), "小数");
            assertRejected(converter, "INT64", BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE), "超出范围");
            assertRejected(converter, "INT64", Double.NaN, "有限数值");
            assertRejected(converter, "INT64", Double.POSITIVE_INFINITY, "有限数值");
        }
    }

    @Test
    void preservesFloatAndDoubleIntegerValuesExactly() throws Exception {
        for (AbstractIotdbConverter converter : CONVERTERS) {
            assertBound(converter, "INT32", 1073741824f, "setInt", 1073741824);
            assertBound(converter, "INT32", 1073741824d, "setInt", 1073741824);
            assertBound(converter, "INT64", 1152921504606846976d, "setLong", 1152921504606846976L);
            assertBound(converter, "INT64", 1152921504606846976f, "setLong", 1152921504606846976L);
        }
    }

    private static void assertBound(
        AbstractIotdbConverter converter,
        String type,
        Object value,
        String expectedMethod,
        Object expectedValue
    ) throws SQLException {
        BindRecorder recorder = new BindRecorder();
        ColumnMeta column = new ColumnMeta("amount", type);
        converter.bindParameter(recorder.statement(), 1, column, value);
        assertEquals(expectedMethod, recorder.method);
        assertEquals(expectedValue, recorder.value);
    }

    private static void assertRejected(
        AbstractIotdbConverter converter,
        String type,
        Object value,
        String expectedReason
    ) {
        BindRecorder recorder = new BindRecorder();
        ColumnMeta column = new ColumnMeta("amount", type);
        SQLException error = assertThrows(
            SQLException.class,
            () -> converter.bindParameter(recorder.statement(), 1, column, value)
        );
        assertTrue(error.getMessage().contains("amount"), "错误信息应包含列名：" + error.getMessage());
        assertTrue(error.getMessage().contains(expectedReason), "错误信息应说明原因：" + error.getMessage());
    }

    private static final class BindRecorder {

        private String method;
        private Object value;

        private PreparedStatement statement() {
            return (PreparedStatement) Proxy.newProxyInstance(
                IotdbIntegerBindingTest.class.getClassLoader(),
                new Class<?>[] { PreparedStatement.class },
                (proxy, invoked, args) -> {
                    if (invoked.getName().startsWith("set") && args != null && args.length >= 2) {
                        method = invoked.getName();
                        value = args[1];
                        return null;
                    }
                    return defaultValue(invoked.getReturnType());
                }
            );
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return false;
            }
            if (type == int.class) {
                return 0;
            }
            if (type == long.class) {
                return 0L;
            }
            return null;
        }
    }
}
