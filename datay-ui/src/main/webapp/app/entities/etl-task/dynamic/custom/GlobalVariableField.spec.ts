import { mount } from '@vue/test-utils';

import GlobalVariableField from './GlobalVariableField.vue';

const createWrapper = (modelValue: any) =>
  mount(GlobalVariableField, {
    props: { modelValue },
    global: {
      stubs: {
        'el-input': { name: 'ElInput', props: ['modelValue'], template: '<input />' },
        'el-button': { name: 'ElButton', template: '<button><slot /></button>' },
      },
    },
  });

describe('GlobalVariableField', () => {
  it('支持对象配置并规范化为键值对', async () => {
    const wrapper = createWrapper({ token: '${access_token}' });

    await (wrapper.vm as any).addRow();

    expect(wrapper.emitted('change')?.[0]?.[0]).toEqual({
      value: [
        { name: 'token', value: '${access_token}' },
        { name: '', value: '' },
      ],
    });
  });

  it('删除变量行后回传数组', async () => {
    const wrapper = createWrapper([
      { name: 'token', value: '${access_token}' },
      { name: 'tenantId', value: '${tenant_id}' },
    ]);

    await (wrapper.vm as any).removeRow(0);

    expect(wrapper.emitted('change')?.[0]?.[0]).toEqual({
      value: [{ name: 'tenantId', value: '${tenant_id}' }],
    });
  });
});
