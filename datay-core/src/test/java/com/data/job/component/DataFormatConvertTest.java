package com.data.job.component;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component;
import com.data.job.Component.ComponentType;
import com.data.job.ComponentFactory;
import com.data.job.Connection;
import com.data.job.FlowFile;
import com.data.metadata.ColumnMeta;
import com.data.metadata.TableMeta;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class DataFormatConvertTest extends ComponentTestBase {

    private static final String SAMPLE_TEXT =
        "152526000006;xxxx;2026-11-23 17:50:00~" +
        "152526000006;10000000801MN0021024A07;0021;一采区790中段东风井二氧化氮;PPm;004;" +
        "2026-11-22 23:59:56;;2026-11-22 23:59:56;0;2026-11-22 23:59:56;;;;;;" +
        "2026-11-23 17:49:58;46e66cd9718248e96926d5b130a74398;2~" +
        "152526000006;10000000801MN004028A07;0004;一采区710中段三线一氧化碳;PPm;001;" +
        "2026-11-23 16:22:03;61.00;2026-11-23 16:55:11;25.00;2026-11-23 16:22:03;51.36;;;;;" +
        "2026-11-23 17:49:42;2026-11-23 16:22:14;2026-11-23 17:49:58;" +
        "64ac95a7d97889cdc178c7715856157e;2~|| ";

    private DataFormatConvert component;
    private LinkedBlockingQueue<Object> outputQueue;

    @BeforeEach
    public void setUp() {
        component = new DataFormatConvert();
        initComponent(component, "dfc1", "DataFormatConvert");

        component.getOutput().add(new Connection("dfc1", "t1", 0, null));
        outputQueue = new LinkedBlockingQueue<>();
        context.getConnections().put("dfc1_t1", outputQueue);
    }

    private FlowFile csvFlowFile(String csv) {
        FlowFile flowFile = new FlowFile();
        flowFile.setCsvData(csv);
        flowFile.setAttribute("_dataFormat", "CSV");
        return flowFile;
    }

    private FlowFile textFlowFile(String text) {
        FlowFile flowFile = new FlowFile();
        flowFile.setTextData(text);
        flowFile.setAttribute("_dataFormat", "TEXT");
        return flowFile;
    }

    private FlowFile jsonArrayFlowFile(String json) {
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(JSONArray.parseArray(json));
        return flowFile;
    }

    private FlowFile jsonObjectFlowFile(String json) {
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonObject(JSONObject.parseObject(json));
        return flowFile;
    }

    private FlowFile pollOutput() {
        Object value = outputQueue.poll();
        assertInstanceOf(FlowFile.class, value);
        return (FlowFile) value;
    }

    @Test
    @Timeout(60000)
    public void testComponentTypeAndRegistration() {
        assertEquals(ComponentType.OPERATOR, component.getType());
        assertNotNull(ComponentFactory.getDescriptor("DataFormatConvert"));
        assertEquals("数据格式转换", ComponentFactory.getDescriptor("DataFormatConvert").getName());
        assertTrue(
            ComponentFactory.getFields("DataFormatConvert").stream().anyMatch(field -> "sourceFormat".equals(field.getKey()))
        );
    }

    @Test
    @Timeout(60000)
    public void testFactoryBindsConfig() {
        Map<String, Object> params = new HashMap<>();
        params.put(".id", "dfc2");
        params.put(".name", "DataFormatConvert");
        params.put("hasHeader", false);
        params.put("delimiter", ";");

        Component created = ComponentFactory.create("DataFormatConvert", params);

        assertInstanceOf(DataFormatConvert.class, created);
        DataFormatConvert convert = (DataFormatConvert) created;
        assertFalse(convert.isHasHeader());
        assertEquals(";", convert.getDelimiter());
    }

    @Test
    @Timeout(60000)
    public void testCsvWithHeaderToJsonArray() {
        FlowFile input = csvFlowFile("id,name,age\n1,alice,20\n2,bob,30\n");
        component.execute(input);

        FlowFile output = pollOutput();
        assertEquals(FlowFile.DataFormat.JSON_ARRAY, output.getDataFormat());
        assertEquals("JSON_ARRAY", output.getAttribute("_dataFormat"));

        JSONArray records = output.getJsonArray();
        assertNotNull(records);
        assertEquals(2, records.size());
        assertEquals("1", records.getJSONObject(0).getString("id"));
        assertEquals("alice", records.getJSONObject(0).getString("name"));
        assertEquals("30", records.getJSONObject(1).getString("age"));
    }

    @Test
    @Timeout(60000)
    public void testCsvWithoutHeaderUsesConfiguredColumnNames() {
        component.setHasHeader(false);
        component.setColumnNames("id,name");

        FlowFile input = csvFlowFile("1,alice\n2,bob\n");
        component.execute(input);

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(2, records.size());
        assertEquals("1", records.getJSONObject(0).getString("id"));
        assertEquals("bob", records.getJSONObject(1).getString("name"));
    }

    @Test
    @Timeout(60000)
    public void testCsvWithoutHeaderUsesDefaultColumnNames() {
        component.setHasHeader(false);

        FlowFile input = csvFlowFile("1,alice\n");
        component.execute(input);

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals("1", record.getString("col_1"));
        assertEquals("alice", record.getString("col_2"));
    }

    @Test
    @Timeout(60000)
    public void testQuotedFieldsWithCommaAndNewline() {
        component.execute(csvFlowFile("id,note\n1,\"hello, world\"\n2,\"line1\nline2\"\n"));

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(2, records.size());
        assertEquals("hello, world", records.getJSONObject(0).getString("note"));
        assertEquals("line1\nline2", records.getJSONObject(1).getString("note"));
    }

    @Test
    @Timeout(60000)
    public void testEscapedQuote() {
        component.execute(csvFlowFile("id,note\n1,\"a \"\"quoted\"\" value\"\n"));

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals("a \"quoted\" value", record.getString("note"));
    }

    @Test
    @Timeout(60000)
    public void testCustomDelimiterAndTrimFields() {
        component.setDelimiter(";");
        component.setTrimFields(true);

        component.execute(csvFlowFile("id; name \n1; alice \n"));

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals("1", record.getString("id"));
        assertEquals("alice", record.getString("name"));
    }

    @Test
    @Timeout(60000)
    public void testTabDelimiter() {
        component.setDelimiter("\\t");

        component.execute(csvFlowFile("id\tname\n1\talice\n"));

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals("alice", record.getString("name"));
    }

    @Test
    @Timeout(60000)
    public void testCustomRecordSeparator() {
        component.setHasHeader(false);
        component.setDelimiter(";");
        component.setRecordSeparator("~");

        component.execute(textFlowFile("a;b~c;d~"));

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(2, records.size());
        assertEquals("a", records.getJSONObject(0).getString("col_1"));
        assertEquals("d", records.getJSONObject(1).getString("col_2"));
    }

    @Test
    @Timeout(60000)
    public void testRecordTerminator() {
        component.setHasHeader(false);
        component.setDelimiter(";");
        component.setRecordSeparator("~");
        component.setRecordTerminator("||");

        component.execute(textFlowFile("a;b~c;d~||"));

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(2, records.size());
        assertEquals("c", records.getJSONObject(1).getString("col_1"));
    }

    @Test
    @Timeout(60000)
    public void testJsonFieldTextConversion() {
        JSONArray messages = new JSONArray();
        JSONObject first = new JSONObject();
        first.put("_value", "a;b~c;d~|| ");
        messages.add(first);
        JSONObject second = new JSONObject();
        second.put("_value", "e;f~");
        messages.add(second);

        FlowFile input = new FlowFile();
        input.setJsonArray(messages);

        component.setSourceField("_value");
        component.setHasHeader(false);
        component.setDelimiter(";");
        component.setRecordSeparator("~");
        component.setRecordTerminator("||");
        component.execute(input);

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(3, records.size());
        assertEquals("a", records.getJSONObject(0).getString("col_1"));
        assertEquals("d", records.getJSONObject(1).getString("col_2"));
        assertEquals("e", records.getJSONObject(2).getString("col_1"));
        assertEquals("f", records.getJSONObject(2).getString("col_2"));
    }

    @Test
    @Timeout(60000)
    public void testGenerateFlowFileTextToJsonArray() {
        String inputData = SAMPLE_TEXT;

        GenerateFlowFile generator = new GenerateFlowFile();
        initComponent(generator, "gen1", "GenerateFlowFile");
        generator.getOutput().add(new Connection("gen1", "dfc1", 0, null));
        LinkedBlockingQueue<Object> generatedQueue = new LinkedBlockingQueue<>();
        context.getConnections().put("gen1_dfc1", generatedQueue);
        generator.setDataFormat("TEXT");
        generator.setInputData(inputData);
        generator.execute(createStartFlowFile());

        Object generated = generatedQueue.poll();
        assertInstanceOf(FlowFile.class, generated);
        FlowFile generatedFlowFile = (FlowFile) generated;
        assertEquals(FlowFile.DataFormat.TEXT, generatedFlowFile.getDataFormat());
        assertEquals(inputData, generatedFlowFile.getTextData());

        component.setHasHeader(false);
        component.setDelimiter(";");
        component.setRecordSeparator("~");
        component.setRecordTerminator("||");
        component.execute(generatedFlowFile);

        FlowFile output = pollOutput();
        assertEquals(FlowFile.DataFormat.JSON_ARRAY, output.getDataFormat());

        JSONArray records = output.getJsonArray();
        assertEquals(3, records.size());

        JSONObject first = records.getJSONObject(0);
        assertEquals("152526000006", first.getString("col_1"));
        assertEquals("xxxx", first.getString("col_2"));
        assertEquals("2026-11-23 17:50:00", first.getString("col_3"));
        assertEquals("", first.getString("col_4"));
        assertEquals(21, first.size());

        JSONObject second = records.getJSONObject(1);
        assertEquals("152526000006", second.getString("col_1"));
        assertEquals("10000000801MN0021024A07", second.getString("col_2"));
        assertEquals("0021", second.getString("col_3"));
        assertEquals("一采区790中段东风井二氧化氮", second.getString("col_4"));
        assertEquals("2026-11-22 23:59:56", second.getString("col_7"));
        assertEquals("", second.getString("col_8"));
        assertEquals("2026-11-22 23:59:56", second.getString("col_11"));
        assertEquals("", second.getString("col_16"));
        assertEquals("2026-11-23 17:49:58", second.getString("col_17"));
        assertEquals("46e66cd9718248e96926d5b130a74398", second.getString("col_18"));
        assertEquals("2", second.getString("col_19"));
        assertEquals("", second.getString("col_20"));
        assertEquals("", second.getString("col_21"));
        assertEquals(21, second.size());

        JSONObject third = records.getJSONObject(2);
        assertEquals("152526000006", third.getString("col_1"));
        assertEquals("10000000801MN004028A07", third.getString("col_2"));
        assertEquals("0004", third.getString("col_3"));
        assertEquals("一采区710中段三线一氧化碳", third.getString("col_4"));
        assertEquals("61.00", third.getString("col_8"));
        assertEquals("25.00", third.getString("col_10"));
        assertEquals("51.36", third.getString("col_12"));
        assertEquals("", third.getString("col_16"));
        assertEquals("2026-11-23 17:49:42", third.getString("col_17"));
        assertEquals("64ac95a7d97889cdc178c7715856157e", third.getString("col_20"));
        assertEquals("2", third.getString("col_21"));
        assertEquals(21, third.size());

        TableMeta metadata = (TableMeta) output.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(metadata);
        assertEquals(21, metadata.columns().size());
    }

    @Test
    @Timeout(60000)
    public void testSkipEmptyLines() {
        component.setSkipEmptyLines(true);

        component.execute(csvFlowFile("id,name\n1,alice\n\n2,bob\n"));

        assertEquals(2, pollOutput().getJsonArray().size());
    }

    @Test
    @Timeout(60000)
    public void testBomAndDuplicateHeaders() {
        component.execute(csvFlowFile("\uFEFFid,id,name\n1,2,alice\n"));

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals("1", record.getString("id"));
        assertEquals("2", record.getString("id_2"));
        assertEquals("alice", record.getString("name"));
    }

    @Test
    @Timeout(60000)
    public void testInferTypes() {
        component.setInferTypes(true);

        component.execute(csvFlowFile("id,price,active\n1,12.5,true\n"));

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals(Long.valueOf(1L), record.getLong("id"));
        assertEquals(new BigDecimal("12.5"), record.getBigDecimal("price"));
        assertTrue(record.getBooleanValue("active"));
    }

    @Test
    @Timeout(60000)
    public void testInferTypesKeepsLeadingZerosAsString() {
        component.setInferTypes(true);

        component.execute(csvFlowFile("code\n00123\n"));

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals("00123", record.getString("code"));
    }

    @Test
    @Timeout(60000)
    public void testTextCsvInput() {
        component.execute(textFlowFile("id,name\n1,alice\n"));

        JSONObject record = pollOutput().getJsonArray().getJSONObject(0);
        assertEquals("alice", record.getString("name"));
    }

    @Test
    @Timeout(60000)
    public void testTextJsonArrayInput() {
        component.execute(textFlowFile("[{\"id\":1},{\"id\":2}]"));

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(2, records.size());
        assertEquals(2, records.getJSONObject(1).getIntValue("id"));
    }

    @Test
    @Timeout(60000)
    public void testTextJsonObjectInput() {
        component.execute(textFlowFile("{\"id\":1,\"name\":\"alice\"}"));

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(1, records.size());
        assertEquals("alice", records.getJSONObject(0).getString("name"));
    }

    @Test
    @Timeout(60000)
    public void testJsonArrayPassThroughKeepsMetadata() {
        FlowFile input = jsonArrayFlowFile("[{\"id\":1}]");
        TableMeta metadata = new TableMeta("orders");
        metadata.addColumn(new ColumnMeta("id", "BIGINT"));
        input.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, metadata);

        component.execute(input);

        FlowFile output = pollOutput();
        assertEquals(1, output.getJsonArray().size());
        assertSame(metadata, output.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA));
    }

    @Test
    @Timeout(60000)
    public void testJsonObjectWrappedIntoArray() {
        component.execute(jsonObjectFlowFile("{\"id\":1,\"name\":\"alice\"}"));

        JSONArray records = pollOutput().getJsonArray();
        assertEquals(1, records.size());
        assertEquals("alice", records.getJSONObject(0).getString("name"));
    }

    @Test
    @Timeout(60000)
    public void testAttributesAndStatusAreCopied() {
        FlowFile input = csvFlowFile("id\n1\n");
        input.setAttribute("custom", "value");
        input.setStatus("offset", 10);

        component.execute(input);

        FlowFile output = pollOutput();
        assertEquals("value", output.getAttribute("custom"));
        assertEquals(10, output.getStatusMap().get("offset"));
    }

    @Test
    @Timeout(60000)
    public void testTableMetadataRebuiltForCsv() {
        FlowFile input = csvFlowFile("id,name\n1,alice\n");
        TableMeta existing = new TableMeta("orders");
        existing.setSchema("s1");
        existing.addColumn(new ColumnMeta("old_column", "VARCHAR"));
        input.setAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA, existing);

        component.execute(input);

        TableMeta metadata = (TableMeta) pollOutput().getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(metadata);
        assertEquals("orders", metadata.getTable());
        assertEquals("s1", metadata.getSchema());
        assertTrue(metadata.columns().stream().anyMatch(column -> "id".equals(column.getName())));
        assertTrue(metadata.columns().stream().anyMatch(column -> "name".equals(column.getName())));
        assertFalse(metadata.columns().stream().anyMatch(column -> "old_column".equals(column.getName())));
    }

    @Test
    @Timeout(60000)
    public void testHeaderOnlyCsvBuildsTableMetadata() {
        FlowFile input = csvFlowFile("id,name\n");

        component.execute(input);

        FlowFile output = pollOutput();
        assertTrue(output.getJsonArray().isEmpty());
        TableMeta metadata = (TableMeta) output.getAttribute(FlowFile.ATTRIBUTE_TABLE_METADATA);
        assertNotNull(metadata);
        assertEquals(2, metadata.columns().size());
    }

    @Test
    @Timeout(60000)
    public void testEndSignalIsNotForwarded() {
        component.execute(createEndFlowFile());

        assertTrue(outputQueue.isEmpty());
    }

    @Test
    @Timeout(60000)
    public void testEmptyInputProducesNoOutput() {
        component.execute(new FlowFile());

        assertTrue(outputQueue.isEmpty());
    }

    @Test
    @Timeout(60000)
    public void testUnclosedQuoteFails() {
        assertThrows(IllegalArgumentException.class, () -> component.execute(csvFlowFile("id,name\n1,\"alice\n")));
    }
}
