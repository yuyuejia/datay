import { shallowMount } from '@vue/test-utils';
import SyncProgressPanel from './SyncProgressPanel.vue';
import type { SyncProgressState } from '@/shared/job/sync-progress';

const progress = (overrides: Partial<SyncProgressState> = {}): SyncProgressState => ({
  available: true,
  readRows: 31000,
  knownReadRows: 31000,
  knownTotalRows: 50000,
  percent: 62,
  currentTable: 'multi_read_source',
  totalTables: 7,
  knownTableCount: 1,
  isPartialTotal: true,
  ...overrides,
});

const progressStub = {
  name: 'ElProgress',
  props: {
    percentage: { type: Number, default: 0 },
    indeterminate: { type: Boolean, default: false },
    status: { type: String, default: undefined },
    showText: { type: Boolean, default: true },
    duration: { type: Number, default: 3 },
    strokeWidth: { type: Number, default: 6 },
    format: { type: Function, default: undefined },
  },
  template: '<div class="progress-stub" :data-percentage="percentage" :data-indeterminate="indeterminate" :data-status="status"></div>',
};

const mountPanel = (state: SyncProgressState, status?: string) =>
  shallowMount(SyncProgressPanel, {
    props: {
      progress: state,
      status,
    },
    global: {
      stubs: {
        'el-progress': progressStub,
      },
    },
  });

describe('SyncProgressPanel', () => {
  it('renders a percentage progress bar and synced row count', () => {
    const wrapper = mountPanel(progress(), 'RUNNING');
    const bar = wrapper.find('.progress-stub');

    expect(wrapper.text()).toContain('已同步 31,000 条');
    expect(wrapper.text()).toContain('31,000 / 50,000 条');
    expect(wrapper.text()).toContain('按有总数统计的表');
    expect(wrapper.text()).toContain('当前表：multi_read_source');
    expect(bar.attributes('data-percentage')).toBe('62');
    expect(bar.attributes('data-indeterminate')).toBe('false');
  });

  it('caps running progress at 99 percent', () => {
    const wrapper = mountPanel(progress({ percent: 100, knownReadRows: 50000 }), 'RUNNING');

    expect(wrapper.find('.progress-stub').attributes('data-percentage')).toBe('99');
  });

  it('shows 100 percent after the task succeeds', () => {
    const wrapper = mountPanel(progress({ percent: 62 }), 'SUCCESSFUL');

    expect(wrapper.find('.progress-stub').attributes('data-percentage')).toBe('100');
    expect(wrapper.find('.progress-stub').attributes('data-status')).toBe('success');
  });

  it('shows only the synced row count when total rows are unknown', () => {
    const wrapper = mountPanel(
      progress({
        readRows: 1234,
        knownReadRows: 0,
        knownTotalRows: null,
        percent: null,
        currentTable: null,
        totalTables: null,
        knownTableCount: 0,
        isPartialTotal: false,
      }),
      'RUNNING',
    );

    expect(wrapper.text()).toContain('已同步 1,234 条');
    expect(wrapper.text()).not.toContain('/');
    expect(wrapper.find('.progress-stub').attributes('data-indeterminate')).toBe('true');
  });

  it('does not render an indeterminate bar after a terminal failure', () => {
    const wrapper = mountPanel(
      progress({
        readRows: 10,
        knownReadRows: 0,
        knownTotalRows: null,
        percent: null,
        knownTableCount: 0,
        isPartialTotal: false,
      }),
      'FAILED',
    );

    expect(wrapper.find('.progress-stub').exists()).toBe(false);
    expect(wrapper.text()).toContain('已同步 10 条');
  });

  it('renders nothing when the log has no sync progress', () => {
    const wrapper = mountPanel(progress({ available: false }), 'RUNNING');

    expect(wrapper.find('.sync-progress-panel').exists()).toBe(false);
  });
});
