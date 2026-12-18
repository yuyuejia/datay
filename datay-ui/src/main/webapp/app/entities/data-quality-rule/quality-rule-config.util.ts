export interface IRuleConfigBinding {
  ruleId?: string;
  ruleType?: string;
  config?: Record<string, any>;
}

export interface IRuleConfigSource {
  id?: string;
  ruleType?: string;
  defaultConfig?: string;
}

export const parseRuleConfig = (value?: string): Record<string, any> => {
  if (!value) return {};
  try {
    return JSON.parse(value);
  } catch {
    return {};
  }
};

/**
 * 自定义 SQL 以规则库当前定义为准；规则被删除后匹配不到原规则时保留任务快照。
 */
export const resolveRuleConfig = (rule: IRuleConfigBinding, matchedRule?: IRuleConfigSource): Record<string, any> => {
  const config = { ...(rule.config || {}) };
  const matchedSameRule = Boolean(matchedRule) && (!rule.ruleId || matchedRule?.id === rule.ruleId);
  if (matchedSameRule && (rule.ruleType === 'CUSTOM_SQL' || matchedRule?.ruleType === 'CUSTOM_SQL')) {
    const defaults = parseRuleConfig(matchedRule?.defaultConfig);
    if (Object.prototype.hasOwnProperty.call(defaults, 'sql')) {
      config.sql = defaults.sql;
    }
  }
  return config;
};
