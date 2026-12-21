import { mount } from '@vue/test-utils';
import { describe, expect, it } from 'vitest';

import JsScriptComponentConfig from './JsScriptComponentConfig.vue';

const mountConfig = (config: Record<string, unknown> = {}) =>
  mount(JsScriptComponentConfig, {
    props: {
      node: { id: 'n1', data: { config } },
    },
  });

describe('JsScriptComponentConfig', () => {
  it('回显已保存的脚本并在保存时原样输出', async () => {
    const scriptCode = 'function process(flowFile, context) {\n  return flowFile;\n}';
    const wrapper = mountConfig({ scriptCode });

    await (wrapper.vm as any).saveConfig();

    expect(wrapper.emitted('save')?.[0]?.[0]).toMatchObject({ scriptCode });
  });

  it('加载默认模板后保存包含 JS 脚本契约的完整模板', async () => {
    const wrapper = mountConfig();

    const loadButton = wrapper.findAll('button').find(button => button.text() === '加载默认模板');
    expect(loadButton).toBeTruthy();
    await loadButton!.trigger('click');
    await (wrapper.vm as any).saveConfig();

    const saved = wrapper.emitted('save')?.[0]?.[0] as { scriptCode: string };
    expect(saved.scriptCode).toContain('function process(flowFile, context)');
    expect(saved.scriptCode).toContain('return flowFile;');
    expect(saved.scriptCode).toContain('upsertColumnMeta');
  });
});
