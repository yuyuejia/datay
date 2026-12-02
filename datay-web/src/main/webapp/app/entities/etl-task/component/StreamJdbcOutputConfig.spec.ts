import { mount } from '@vue/test-utils';
import { nextTick } from 'vue';
import { describe, expect, it, vi } from 'vitest';

import StreamJdbcOutputConfig from './StreamJdbcOutputConfig.vue';

vi.mock('@/components/DataSourceSelector.vue', () => ({
  default: { name: 'DataSourceSelector', template: '<div class="data-source-selector-stub" />' },
}));

vi.mock('@/components/DataSourceTableSelector.vue', () => ({
  default: { name: 'DataSourceTableSelector', template: '<div class="data-source-table-selector-stub" />' },
}));

const mountConfig = (config: Record<string, unknown> = {}) =>
  mount(StreamJdbcOutputConfig, {
    props: {
      node: { id: 'n1', data: { config } },
    },
  });

const namingStrategySelect = (wrapper: ReturnType<typeof mountConfig>) => {
  const values = new Set(['SOURCE', 'UPPER', 'LOWER']);
  const select = wrapper.findAllComponents({ name: 'ElSelect' }).find(item => values.has(String(item.props('modelValue'))));
  expect(select).toBeTruthy();
  return select!;
};

describe('StreamJdbcOutputConfig 命名策略', () => {
  it('未配置时默认 SOURCE，并在保存配置时输出', async () => {
    const wrapper = mountConfig();
    const select = namingStrategySelect(wrapper);

    expect(select.props('modelValue')).toBe('SOURCE');

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({ namingStrategy: 'SOURCE' });
  });

  it('切换命名策略后保存配置会使用新值', async () => {
    const wrapper = mountConfig({ namingStrategy: 'LOWER' });
    const select = namingStrategySelect(wrapper);

    expect(select.props('modelValue')).toBe('LOWER');

    select.vm.$emit('update:modelValue', 'UPPER');
    await nextTick();

    expect(select.props('modelValue')).toBe('UPPER');

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({ namingStrategy: 'UPPER' });
  });
});
