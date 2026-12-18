package com.data.datafusion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.data.datafusion.domain.DataQualityRule;
import com.data.datafusion.domain.ETLNode;
import com.data.datafusion.service.DataQualityRuleService;
import com.data.datafusion.service.FileStorageConfigService;
import com.data.datafusion.service.FileStorageConfigService.FileStorageConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DataQualityCheckNodeTranslatorTest {

    private static final String OLD_SQL = "SELECT COUNT(*) AS invalid_rows FROM orders WHERE id = 0";

    private static final String NEW_SQL = "SELECT COUNT(*) AS invalid_rows FROM orders WHERE amount < 0";

    @Mock
    private FileStorageConfigService fileStorageConfigService;

    @Mock
    private DataQualityRuleService ruleService;

    private DataQualityCheckNodeTranslator translator;

    @BeforeEach
    void setUp() {
        translator = new DataQualityCheckNodeTranslator(fileStorageConfigService, ruleService);
        FileStorageConfig storage = new FileStorageConfig();
        storage.type = "local";
        storage.localBasePath = "./data/files";
        when(fileStorageConfigService.getConfig()).thenReturn(storage);
    }

    @Test
    void shouldRefreshCustomSqlRuleFromLibraryDuringTranslation() {
        DataQualityRule rule = ruleWithSql(NEW_SQL);
        when(ruleService.findEntity("rule-custom")).thenReturn(Optional.of(rule));

        Map<String, Object> unit = translate(ruleConfig(OLD_SQL));

        JSONArray rules = (JSONArray) unit.get("rules");
        JSONObject custom = rules.getJSONObject(0);
        assertThat(custom.getJSONObject("config").getStr("sql")).isEqualTo(NEW_SQL);
        assertThat(String.valueOf(unit.get("rules"))).contains(NEW_SQL).doesNotContain(OLD_SQL);
    }

    @Test
    void shouldKeepSnapshotWhenRuleWasDeleted() {
        when(ruleService.findEntity("rule-custom")).thenReturn(Optional.empty());

        Map<String, Object> unit = translate(ruleConfig(OLD_SQL));

        assertThat(String.valueOf(unit.get("rules"))).contains(OLD_SQL).doesNotContain(NEW_SQL);
    }

    private Map<String, Object> translate(String ruleConfigJson) {
        ETLNode node = new ETLNode();
        node.setCode("dq");
        node.setType("DataQualityCheck");
        JSONObject config = JSONUtil.parseObj(
            "{\"checkMode\":\"FULL\",\"rules\":[" + ruleConfigJson + "]}"
        );
        Map<String, Object> unit = new LinkedHashMap<>();
        translator.translate(new ETLNodeTranslationContext(node, config, unit));
        return unit;
    }

    private String ruleConfig(String sql) {
        return (
            "{\"ruleId\":\"rule-custom\",\"ruleCode\":\"DQ_CUSTOM_SQL_TEST\",\"ruleName\":\"订单自定义 SQL\"," +
            "\"ruleLevel\":\"TABLE\",\"ruleType\":\"CUSTOM_SQL\",\"severity\":\"ERROR\"," +
            "\"config\":{\"sql\":\"" +
            sql +
            "\"}}"
        );
    }

    private DataQualityRule ruleWithSql(String sql) {
        DataQualityRule rule = new DataQualityRule();
        rule.setId("rule-custom");
        rule.setRuleCode("DQ_CUSTOM_SQL_TEST");
        rule.setRuleName("订单自定义 SQL");
        rule.setRuleLevel("TABLE");
        rule.setRuleType("CUSTOM_SQL");
        rule.setSeverity("ERROR");
        rule.setDefaultConfig("{\"sql\":\"" + sql + "\"}");
        return rule;
    }
}
