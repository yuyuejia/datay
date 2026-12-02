package com.data.job;

import com.alibaba.fastjson2.JSON;
import org.junit.jupiter.api.Test;

import javax.sql.rowset.serial.SerialBlob;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class DebugResultTest {

    @Test
    public void testToSerializableKeepsSimpleValues() {
        assertNull(DebugResult.toSerializable(null));
        assertEquals(1, DebugResult.toSerializable(1));
        assertEquals("abc", DebugResult.toSerializable("abc"));
        assertEquals(true, DebugResult.toSerializable(true));
    }

    @Test
    public void testToSerializableByteArray() {
        byte[] bytes = {1, 2, 3};
        assertEquals(Base64.getEncoder().encodeToString(bytes), DebugResult.toSerializable(bytes));
    }

    @Test
    public void testToSerializableBlob() throws Exception {
        byte[] bytes = {4, 5, 6};
        assertEquals(Base64.getEncoder().encodeToString(bytes), DebugResult.toSerializable(new SerialBlob(bytes)));
    }

    @Test
    public void testDebugTableNamesAttributeIsNotTruncated() {
        List<String> tableNames = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            tableNames.add("table_" + i);
        }
        String debugTableNames = JSON.toJSONString(tableNames);
        assertTrue(debugTableNames.length() > 1000, "构造的表名清单应超过普通属性长度上限");

        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute(FlowFile.ATTRIBUTE_DEBUG_TABLE_NAMES, debugTableNames);
        flowFile.setAttribute("_normalAttribute", "x".repeat(1500));
        flowFile.setJsonArray(new com.alibaba.fastjson2.JSONArray());

        DebugResult result = new DebugResult();
        result.append(flowFile, 100);

        assertEquals(debugTableNames, result.getAttributes().get(FlowFile.ATTRIBUTE_DEBUG_TABLE_NAMES));
        assertFalse(result.getAttributes().get(FlowFile.ATTRIBUTE_DEBUG_TABLE_NAMES).contains("..."));
        assertTrue(result.getAttributes().get("_normalAttribute").endsWith("..."), "普通属性仍应保持原有截断逻辑");
    }
}
