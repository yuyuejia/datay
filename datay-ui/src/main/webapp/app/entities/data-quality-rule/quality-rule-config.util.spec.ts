import { describe, expect, it } from 'vitest';

import { resolveRuleConfig } from './quality-rule-config.util';

describe('quality-rule-config.util', () => {
  const oldSql = 'SELECT COUNT(*) AS invalid_rows FROM orders WHERE id = 0';
  const newSql = 'SELECT COUNT(*) AS invalid_rows FROM orders WHERE amount < 0';

  it('uses latest custom sql from matched rule library rule', () => {
    const config = resolveRuleConfig(
      { ruleId: 'rule-1', ruleType: 'CUSTOM_SQL', config: { sql: oldSql } },
      { id: 'rule-1', ruleType: 'CUSTOM_SQL', defaultConfig: JSON.stringify({ sql: newSql }) },
    );

    expect(config.sql).toBe(newSql);
  });

  it('keeps task snapshot sql when matched fallback rule is not the original rule', () => {
    const config = resolveRuleConfig(
      { ruleId: 'deleted-rule', ruleType: 'CUSTOM_SQL', config: { sql: oldSql } },
      { id: 'builtin-rule', ruleType: 'CUSTOM_SQL', defaultConfig: JSON.stringify({ sql: '' }) },
    );

    expect(config.sql).toBe(oldSql);
  });

  it('does not change non-custom-sql rule config', () => {
    const config = resolveRuleConfig(
      { ruleId: 'rule-range', ruleType: 'RANGE', config: { min: 10, max: 20 } },
      { id: 'rule-range', ruleType: 'RANGE', defaultConfig: JSON.stringify({ min: 0, max: 100 }) },
    );

    expect(config).toEqual({ min: 10, max: 20 });
  });
});
