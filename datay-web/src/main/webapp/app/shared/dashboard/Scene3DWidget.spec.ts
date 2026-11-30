import { flushPromises, mount } from '@vue/test-utils';
import { afterEach, describe, expect, it, vi } from 'vitest';

import Scene3DWidget from './Scene3DWidget.vue';
import { normalizeScene3DSpec } from './scene3d/defaults';
import type { DashboardWidget } from './types';

const WIDGET: DashboardWidget = {
  id: 'scene1',
  type: 'scene3d',
  layout: { x: 0, y: 0, w: 800, h: 600 },
  scene3d: normalizeScene3DSpec({
    bookmarks: [
      { id: 'overview', label: '全景', position: [44, 38, 50], target: [0, 2, 0] },
      { id: 'core', label: '核心装置区', position: [20, 16, 24], target: [-1, 3, 0] },
    ],
  }),
};

describe('Scene3DWidget', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('renders a static fallback when WebGL is unavailable', async () => {
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
    const wrapper = mount(Scene3DWidget, { props: { widget: WIDGET } });
    await flushPromises();

    expect(wrapper.find('.scene3d-fallback').exists()).toBe(true);
    expect(wrapper.text()).toContain('当前环境不支持 WebGL');
    expect(wrapper.findAll('.scene3d-fallback-poi').length).toBeGreaterThan(0);
  });

  it('renders camera bookmark tabs from the scene spec', async () => {
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
    const wrapper = mount(Scene3DWidget, { props: { widget: WIDGET } });
    await flushPromises();

    expect(wrapper.findAll('.scene3d-tab').map(tab => tab.text())).toEqual(['全景', '核心装置区']);
    expect(wrapper.find('.scene3d-tab.is-active').text()).toBe('全景');
  });
});
