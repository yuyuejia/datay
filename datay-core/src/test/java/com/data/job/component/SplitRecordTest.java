package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.Component;
import com.data.job.ComponentFactory;
import com.data.job.FlowFile;
import com.data.job.TaskLogger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SplitRecordTest {

    @Test
    void registersComponentAndBindsConfig() {
        SplitRecord component = new SplitRecord();
        assertEquals(Component.ComponentType.OPERATOR, component.getType());
        assertNotNull(ComponentFactory.getDescriptor("SplitRecord"));
        assertEquals("记录拆分", ComponentFactory.getDescriptor("SplitRecord").getName());
        List<String> fieldKeys = ComponentFactory.getFields("SplitRecord").stream().map(field -> field.getKey()).toList();
        assertEquals(List.of("batchSize"), fieldKeys);
        assertEquals("NUMBER", ComponentFactory.getFields("SplitRecord").get(0).getType());
        assertEquals("1", ComponentFactory.getFields("SplitRecord").get(0).getDefaultValue());

        Map<String, Object> params = new HashMap<>();
        params.put(".id", "split2");
        params.put(".name", "SplitRecord");
        params.put("batchSize", 10);

        Component created = ComponentFactory.create("SplitRecord", params);

        assertInstanceOf(SplitRecord.class, created);
        SplitRecord splitRecord = (SplitRecord) created;
        assertEquals(10, splitRecord.getBatchSize());
    }

    @Test
    void splitsJsonArrayByElement() {
        CapturingSplitRecord splitter = splitter();
        FlowFile input = new FlowFile();
        input.setJsonArray(JSONArray.parseArray("[{\"id\":1},{\"id\":2},{\"id\":3}]"));
        input.setAttribute("source", "json-test");
        input.setStatus("offset", 10L);

        splitter.execute(input);

        assertEquals(3, splitter.written.size());
        for (int i = 0; i < 3; i++) {
            FlowFile out = splitter.written.get(i);
            assertEquals(FlowFile.DataFormat.JSON_ARRAY, out.getDataFormat());
            JSONArray array = out.getJsonArray();
            assertNotNull(array);
            assertEquals(1, array.size());
            JSONObject record = array.getJSONObject(0);
            assertEquals(i + 1, record.getIntValue("id"));
            assertEquals("json-test", out.getAttribute("source"));
            assertEquals(i, out.getAttribute("_recordIndex"));
            assertEquals(3, out.getAttribute("_recordTotal"));
            assertEquals(1, out.getAttribute("_recordCount"));
            assertEquals(10L, out.getStatusMap().get("offset"));
        }
    }

    @Test
    void batchesJsonArrayByConfiguredBatchSize() {
        CapturingSplitRecord splitter = splitter();
        splitter.setBatchSize(2);
        FlowFile input = new FlowFile();
        input.setJsonArray(JSONArray.parseArray("[{\"id\":1},{\"id\":2},{\"id\":3},{\"id\":4},{\"id\":5}]"));

        splitter.execute(input);

        assertEquals(3, splitter.written.size());
        int[] expectedSizes = { 2, 2, 1 };
        int[] expectedIndexes = { 0, 2, 4 };
        for (int i = 0; i < expectedSizes.length; i++) {
            FlowFile out = splitter.written.get(i);
            assertEquals(FlowFile.DataFormat.JSON_ARRAY, out.getDataFormat());
            assertEquals(expectedSizes[i], out.getJsonArray().size());
            assertEquals(expectedIndexes[i], out.getAttribute("_recordIndex"));
            assertEquals(5, out.getAttribute("_recordTotal"));
            assertEquals(expectedSizes[i], out.getAttribute("_recordCount"));
        }
        assertEquals(1, splitter.written.get(0).getJsonArray().getJSONObject(0).getIntValue("id"));
        assertEquals(2, splitter.written.get(0).getJsonArray().getJSONObject(1).getIntValue("id"));
        assertEquals(5, splitter.written.get(2).getJsonArray().getJSONObject(0).getIntValue("id"));
    }

    @Test
    void batchSizeDefaultsToOneAndNormalizesInvalidValues() {
        CapturingSplitRecord splitter = splitter();
        assertEquals(1, splitter.getBatchSize());

        FlowFile input = new FlowFile();
        input.setJsonArray(JSONArray.parseArray("[{\"id\":1},{\"id\":2}]"));
        splitter.execute(input);
        assertEquals(2, splitter.written.size());
        assertEquals(1, splitter.written.get(0).getJsonArray().size());
        assertEquals(1, splitter.written.get(1).getJsonArray().size());

        splitter.setBatchSize(0);
        assertEquals(1, splitter.getBatchSize());
        splitter.setBatchSize(-3);
        assertEquals(1, splitter.getBatchSize());
        splitter.setBatchSize("abc");
        assertEquals(1, splitter.getBatchSize());
        splitter.setBatchSize("10");
        assertEquals(10, splitter.getBatchSize());
    }

    @Test
    void passesThroughUnsupportedFormatsAndEndMarker() {
        CapturingSplitRecord textSplitter = splitter();
        FlowFile text = new FlowFile();
        text.setTextData("第一行\n第二行");
        text.setAttribute("source", "text-test");
        textSplitter.execute(text);
        assertEquals(1, textSplitter.written.size());
        assertSame(text, textSplitter.written.get(0));
        assertEquals(FlowFile.DataFormat.TEXT, textSplitter.written.get(0).getDataFormat());
        assertEquals("第一行\n第二行", textSplitter.written.get(0).getTextData());
        assertEquals("text-test", textSplitter.written.get(0).getAttribute("source"));

        CapturingSplitRecord csvSplitter = splitter();
        FlowFile csv = new FlowFile();
        csv.setCsvData("id,name\n1,alice\n2,bob");
        csvSplitter.execute(csv);
        assertEquals(1, csvSplitter.written.size());
        assertSame(csv, csvSplitter.written.get(0));
        assertEquals(FlowFile.DataFormat.CSV, csvSplitter.written.get(0).getDataFormat());

        CapturingSplitRecord objectSplitter = splitter();
        FlowFile object = new FlowFile();
        object.setJsonObject(JSONObject.parseObject("{\"id\":1}"));
        objectSplitter.execute(object);
        assertEquals(1, objectSplitter.written.size());
        assertSame(object, objectSplitter.written.get(0));
        assertEquals(FlowFile.DataFormat.JSON_OBJECT, objectSplitter.written.get(0).getDataFormat());

        CapturingSplitRecord binarySplitter = splitter();
        FlowFile binary = new FlowFile();
        binary.setBinaryData(new byte[] { 1, 2, 3 });
        binarySplitter.execute(binary);
        assertEquals(1, binarySplitter.written.size());
        assertSame(binary, binarySplitter.written.get(0));
        assertEquals(FlowFile.DataFormat.BINARY, binarySplitter.written.get(0).getDataFormat());

        CapturingSplitRecord endSplitter = splitter();
        FlowFile end = new FlowFile();
        end.setAttribute("_end", true);
        endSplitter.execute(end);
        assertEquals(1, endSplitter.written.size());
        assertSame(end, endSplitter.written.get(0));
    }

    @Test
    void skipsEmptyJsonArray() {
        CapturingSplitRecord jsonSplitter = splitter();
        FlowFile emptyArray = new FlowFile();
        emptyArray.setJsonArray(new JSONArray());
        jsonSplitter.execute(emptyArray);
        assertTrue(jsonSplitter.written.isEmpty());
    }

    private static CapturingSplitRecord splitter() {
        CapturingSplitRecord splitter = new CapturingSplitRecord();
        splitter.setId("splitter");
        splitter.setName("SplitRecord");
        splitter.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        return splitter;
    }

    private static class CapturingSplitRecord extends SplitRecord {

        private final List<FlowFile> written = new ArrayList<>();

        @Override
        public void writeRecords(FlowFile flowFile) {
            written.add(flowFile);
        }
    }
}
