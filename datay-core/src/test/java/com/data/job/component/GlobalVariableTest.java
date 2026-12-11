package com.data.job.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.data.job.ComponentFactory;
import com.data.job.Connection;
import com.data.job.FlowFile;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.Test;

/**
 * 全局变量组件测试。
 */
public class GlobalVariableTest extends ComponentTestBase {

    @Test
    public void shouldSetGlobalVariableFromUpstreamJsonObject() {
        GlobalVariable component = newComponent();
        component.setVariables(List.of(Map.of("name", "token", "value", "${access_token}")));

        JSONObject data = new JSONObject();
        data.put("access_token", "abc123");
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonObject(data);

        component.execute(flowFile);

        assertTrue(context.containsGlobalVariable("token"));
        assertEquals("abc123", context.getGlobalVariable("token"));
    }

    @Test
    public void shouldSetGlobalVariableFromFirstRowOfJsonArray() {
        GlobalVariable component = newComponent();
        component.setVariables(List.of(Map.of("name", "token", "value", "${access_token}")));

        JSONObject first = new JSONObject();
        first.put("access_token", "first-token");
        JSONObject second = new JSONObject();
        second.put("access_token", "second-token");
        JSONArray data = new JSONArray();
        data.add(first);
        data.add(second);

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonArray(data);

        component.execute(flowFile);

        assertEquals("first-token", context.getGlobalVariable("token"));
    }

    @Test
    public void shouldResolveAttributeAndBuiltInParameters() {
        GlobalVariable component = newComponent();
        component.setVariables(
            List.of(
                Map.of("name", "tenant", "value", "${attr:tenant_id}"),
                Map.of("name", "requestId", "value", "#{UUID}")
            )
        );

        FlowFile flowFile = new FlowFile();
        flowFile.setAttribute("tenant_id", "tenant-01");

        component.execute(flowFile);

        assertEquals("tenant-01", context.getGlobalVariable("tenant"));
        assertNotNull(context.getGlobalVariable("requestId"));
        assertTrue(((String) context.getGlobalVariable("requestId")).contains("-"));
    }

    @Test
    public void shouldFailWhenVariableValueHasUnresolvedParameter() {
        GlobalVariable component = newComponent();
        component.setVariables(List.of(Map.of("name", "token", "value", "${missing}")));

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonObject(new JSONObject());

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> component.execute(flowFile));
        assertTrue(exception.getMessage().contains("token"));
        assertTrue(exception.getMessage().contains("${missing}"));
    }

    @Test
    public void shouldRejectDuplicateVariableNames() {
        GlobalVariable component = newComponent();
        component.setVariables(
            List.of(
                Map.of("name", "token", "value", "a"),
                Map.of("name", "token", "value", "b")
            )
        );

        FlowFile flowFile = new FlowFile();
        flowFile.setJsonObject(new JSONObject());

        assertThrows(IllegalArgumentException.class, () -> component.execute(flowFile));
    }

    @Test
    public void shouldNormalizeObjectConfiguration() {
        GlobalVariable component = newComponent();
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("token", "${access_token}");
        component.setVariables(variables);

        JSONObject data = new JSONObject();
        data.put("access_token", "object-token");
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonObject(data);

        component.execute(flowFile);

        assertEquals("object-token", context.getGlobalVariable("token"));
    }

    @Test
    public void shouldInjectVariablesFromTaskUnitJson() {
        JSONArray variables = JSONArray.parseArray("[{\"name\":\"token\",\"value\":\"${access_token}\"}]");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(".id", "gv");
        params.put(".name", "GlobalVariable");
        params.put("variables", variables);

        GlobalVariable component = (GlobalVariable) ComponentFactory.create("GlobalVariable", params);

        assertEquals(1, component.getVariableDefinitions().size());
        assertEquals("token", component.getVariableDefinitions().get(0).getName());
        assertEquals("${access_token}", component.getVariableDefinitions().get(0).getValue());
    }

    @Test
    public void shouldForwardUpstreamFlowFileToDownstream() {
        GlobalVariable component = newComponent();
        component.setVariables(List.of(Map.of("name", "token", "value", "${access_token}")));

        LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        context.getConnections().put("gv_consumer", queue);
        component.setOutput(List.of(new Connection("gv", "consumer", 0)));

        JSONObject data = new JSONObject();
        data.put("access_token", "forward-token");
        FlowFile flowFile = new FlowFile();
        flowFile.setJsonObject(data);

        component.execute(flowFile);

        assertNotNull(queue.peek());
        assertEquals("forward-token", context.getGlobalVariable("token"));
    }

    private GlobalVariable newComponent() {
        GlobalVariable component = new GlobalVariable();
        initComponent(component, "gv", "GlobalVariable");
        return component;
    }
}
