package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        assertTrue(
            ComponentFactory.getFields("SplitRecord").stream().anyMatch(field -> "recordSeparator".equals(field.getKey()))
        );
        assertTrue(
            ComponentFactory.getFields("SplitRecord").stream().anyMatch(field -> "hasHeader".equals(field.getKey()))
        );
        List<String> fieldKeys = ComponentFactory.getFields("SplitRecord").stream().map(field -> field.getKey()).toList();
        assertEquals(
            List.of("textFormatInfo", "recordSeparator", "trim", "skipEmpty", "batchSize", "hasHeader", "jsonArrayFormatInfo"),
            fieldKeys
        );
        assertEquals("INFO", ComponentFactory.getFields("SplitRecord").get(0).getType());
        assertEquals("NUMBER", ComponentFactory.getFields("SplitRecord").get(4).getType());
        assertEquals("1", ComponentFactory.getFields("SplitRecord").get(4).getDefaultValue());
        assertEquals("INFO", ComponentFactory.getFields("SplitRecord").get(6).getType());

        Map<String, Object> params = new HashMap<>();
        params.put(".id", "split2");
        params.put(".name", "SplitRecord");
        params.put("recordSeparator", "~");
        params.put("trim", true);
        params.put("skipEmpty", false);
        params.put("batchSize", 10);
        params.put("hasHeader", true);

        Component created = ComponentFactory.create("SplitRecord", params);

        assertInstanceOf(SplitRecord.class, created);
        SplitRecord splitRecord = (SplitRecord) created;
        assertEquals("~", splitRecord.getRecordSeparator());
        assertTrue(splitRecord.isTrim());
        assertFalse(splitRecord.isSkipEmpty());
        assertEquals(10, splitRecord.getBatchSize());
        assertTrue(splitRecord.isHasHeader());
    }

    @Test
    void batchesTextRecordsByConfiguredBatchSize() {
        CapturingSplitRecord splitter = splitter();
        splitter.setBatchSize(2);
        splitter.execute(textFlowFile("l1\nl2\nl3\nl4\nl5\n"));

        assertEquals(List.of("l1\nl2", "l3\nl4", "l5"), texts(splitter.written));
        assertBatchAttributes(splitter.written, new int[] { 0, 2, 4 }, 5, new int[] { 2, 2, 1 });
        assertEquals(FlowFile.DataFormat.TEXT, splitter.written.get(0).getDataFormat());

        CapturingSplitRecord custom = splitter();
        custom.setRecordSeparator("||");
        custom.setBatchSize(2);
        custom.execute(textFlowFile("a||b||c"));
        assertEquals(List.of("a||b", "c"), texts(custom.written));
    }

    @Test
    void batchesCsvRecordsAndKeepsHeaderInEachOutput() {
        CapturingSplitRecord splitter = splitter();
        splitter.setHasHeader(true);
        splitter.setBatchSize(2);
        splitter.execute(csvFlowFile("id,name\n1,alice\n2,bob\n3,carol\n4,dave\n5,erin\n"));

        assertEquals(
            List.of(
                "id,name\n1,alice\n2,bob",
                "id,name\n3,carol\n4,dave",
                "id,name\n5,erin"
            ),
            csvTexts(splitter.written)
        );
        assertBatchAttributes(splitter.written, new int[] { 0, 2, 4 }, 5, new int[] { 2, 2, 1 });
        assertEquals(FlowFile.DataFormat.CSV, splitter.written.get(0).getDataFormat());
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
        splitter.execute(textFlowFile("a\nb"));
        assertEquals(List.of("a", "b"), texts(splitter.written));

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
    void splitsTextByLineAndCopiesAttributes() {
        CapturingSplitRecord splitter = splitter();
        FlowFile input = textFlowFile("第一行\n第二行\n第三行\n");
        input.setAttribute("source", "unit-test");
        input.setStatus("offset", 10L);

        splitter.execute(input);

        assertEquals(3, splitter.written.size());
        String[] expected = { "第一行", "第二行", "第三行" };
        for (int i = 0; i < expected.length; i++) {
            FlowFile out = splitter.written.get(i);
            assertEquals(FlowFile.DataFormat.TEXT, out.getDataFormat());
            assertEquals(expected[i], out.getTextData());
            assertEquals("unit-test", out.getAttribute("source"));
            assertEquals(i, out.getAttribute("_recordIndex"));
            assertEquals(3, out.getAttribute("_recordTotal"));
            assertEquals(10L, out.getStatusMap().get("offset"));
        }
    }

    @Test
    void supportsCrlfCrAndCustomSeparators() {
        CapturingSplitRecord splitter = splitter();
        splitter.execute(textFlowFile("a\r\nb\rc\n"));
        assertEquals(List.of("a", "b", "c"), texts(splitter.written));

        CapturingSplitRecord custom = splitter();
        custom.setRecordSeparator("||");
        custom.execute(textFlowFile("a||b||"));
        assertEquals(List.of("a", "b"), texts(custom.written));

        CapturingSplitRecord tab = splitter();
        tab.setRecordSeparator("\\t");
        tab.execute(textFlowFile("a\tb\tc"));
        assertEquals(List.of("a", "b", "c"), texts(tab.written));
    }

    @Test
    void trimsAndSkipsEmptyLinesAccordingToConfig() {
        CapturingSplitRecord splitter = splitter();
        splitter.execute(textFlowFile("  a  \n\n   \nb\n"));
        assertEquals(List.of("  a  ", "b"), texts(splitter.written));

        CapturingSplitRecord trimmed = splitter();
        trimmed.setTrim(true);
        trimmed.execute(textFlowFile("  a  \n\n   \nb\n"));
        assertEquals(List.of("a", "b"), texts(trimmed.written));

        CapturingSplitRecord keepEmpty = splitter();
        keepEmpty.setSkipEmpty(false);
        keepEmpty.execute(textFlowFile("a\n\nb\n"));
        assertEquals(List.of("a", "", "b"), texts(keepEmpty.written));
    }

    @Test
    void splitsCsvAndKeepsHeaderInEveryOutput() {
        CapturingSplitRecord splitter = splitter();
        splitter.setHasHeader(true);
        FlowFile input = csvFlowFile("id,name\n1,alice\n2,bob\n");
        input.setAttribute("source", "csv-test");

        splitter.execute(input);

        assertEquals(2, splitter.written.size());
        FlowFile first = splitter.written.get(0);
        FlowFile second = splitter.written.get(1);
        assertEquals(FlowFile.DataFormat.CSV, first.getDataFormat());
        assertEquals("id,name\n1,alice", first.getCsvData());
        assertEquals("id,name\n2,bob", second.getCsvData());
        assertEquals("csv-test", first.getAttribute("source"));
        assertEquals(0, first.getAttribute("_recordIndex"));
        assertEquals(2, first.getAttribute("_recordTotal"));
        assertEquals(1, second.getAttribute("_recordIndex"));
    }

    @Test
    void splitsCsvWithoutHeaderAsPlainLines() {
        CapturingSplitRecord splitter = splitter();
        splitter.execute(csvFlowFile("id,name\n1,alice\n2,bob\n"));

        assertEquals(List.of("id,name", "1,alice", "2,bob"), csvTexts(splitter.written));
    }

    @Test
    void splitsJsonArrayByElement() {
        CapturingSplitRecord splitter = splitter();
        FlowFile input = new FlowFile();
        input.setJsonArray(JSONArray.parseArray("[{\"id\":1},{\"id\":2},{\"id\":3}]"));
        input.setAttribute("source", "json-test");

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
        }
    }

    @Test
    void passesThroughEndMarkerJsonObjectAndBinary() {
        CapturingSplitRecord splitter = splitter();
        FlowFile end = new FlowFile();
        end.setAttribute("_end", true);
        splitter.execute(end);
        assertEquals(1, splitter.written.size());
        assertSame(end, splitter.written.get(0));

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
    }

    @Test
    void skipsEmptyInput() {
        CapturingSplitRecord textSplitter = splitter();
        textSplitter.execute(textFlowFile(""));
        assertTrue(textSplitter.written.isEmpty());

        CapturingSplitRecord csvSplitter = splitter();
        csvSplitter.setHasHeader(true);
        csvSplitter.execute(csvFlowFile("id,name\n"));
        assertTrue(csvSplitter.written.isEmpty());

        CapturingSplitRecord jsonSplitter = splitter();
        FlowFile emptyArray = new FlowFile();
        emptyArray.setJsonArray(new JSONArray());
        jsonSplitter.execute(emptyArray);
        assertTrue(jsonSplitter.written.isEmpty());

        CapturingSplitRecord emptySplitter = splitter();
        emptySplitter.execute(new FlowFile());
        assertTrue(emptySplitter.written.isEmpty());
    }

    private static CapturingSplitRecord splitter() {
        CapturingSplitRecord splitter = new CapturingSplitRecord();
        splitter.setId("splitter");
        splitter.setName("SplitRecord");
        splitter.setTaskLogger(new TaskLogger("test-job", "test-instance"));
        return splitter;
    }

    private static FlowFile textFlowFile(String text) {
        FlowFile flowFile = new FlowFile();
        flowFile.setTextData(text);
        return flowFile;
    }

    private static FlowFile csvFlowFile(String csv) {
        FlowFile flowFile = new FlowFile();
        flowFile.setCsvData(csv);
        return flowFile;
    }

    private static List<String> texts(List<FlowFile> flowFiles) {
        return flowFiles.stream().map(FlowFile::getTextData).toList();
    }

    private static List<String> csvTexts(List<FlowFile> flowFiles) {
        return flowFiles.stream().map(FlowFile::getCsvData).toList();
    }

    private static void assertBatchAttributes(
        List<FlowFile> flowFiles,
        int[] expectedIndexes,
        int expectedTotal,
        int[] expectedCounts
    ) {
        assertEquals(expectedIndexes.length, flowFiles.size());
        for (int i = 0; i < flowFiles.size(); i++) {
            FlowFile out = flowFiles.get(i);
            assertEquals(expectedIndexes[i], out.getAttribute("_recordIndex"));
            assertEquals(expectedTotal, out.getAttribute("_recordTotal"));
            assertEquals(expectedCounts[i], out.getAttribute("_recordCount"));
        }
    }

    private static class CapturingSplitRecord extends SplitRecord {

        private final List<FlowFile> written = new ArrayList<>();

        @Override
        public void writeRecords(FlowFile flowFile) {
            written.add(flowFile);
        }
    }
}
