import { flushPromises, mount, shallowMount } from '@vue/test-utils';

import { readDashboardPreviewDraft } from '@/shared/dashboard/preview-draft';
import AnalysisDashboardDesigner from './analysis-dashboard-designer.vue';

const { push, createMock, updateMock, loadAllMock } = vi.hoisted(() => ({
  push: vi.fn(),
  createMock: vi.fn(),
  updateMock: vi.fn(),
  loadAllMock: vi.fn(),
}));

vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => ({ push }),
}));

vi.mock('@/shared/dataset/dataset.service', () => ({
  default: class {
    all = vi.fn().mockResolvedValue([]);

    static parseFields(dataset: any) {
      if (!dataset?.fields) {
        return {};
      }
      return typeof dataset.fields === 'string' ? JSON.parse(dataset.fields) : dataset.fields;
    }

    static columns(fields: any) {
      return (fields?.columns ?? []).map((column: any) => (typeof column === 'string' ? { name: column } : column));
    }
  },
}));

vi.mock('@/shared/dashboard/dashboard.service', () => ({
  default: class {
    get = vi.fn();
    validateSpec = vi.fn(async (spec: unknown) => spec);
    create = createMock;
    update = updateMock;
  },
}));

vi.mock('@/entities/data-source/ai-assistant.service', () => ({
  default: class {
    listAssistants = vi.fn().mockResolvedValue([]);
    generate = vi.fn();
  },
}));

vi.mock('@/shared/dashboard/useDashboardData', async () => {
  const { ref } = await import('vue');
  return {
    useDashboardData: () => ({
      datasetData: ref({}),
      rawDatasetData: ref({}),
      widgetData: ref({}),
      loadingDatasets: ref({}),
      datasetErrors: ref({}),
      widgetErrors: ref({}),
      serverPaginationWidgets: ref({}),
      dataVersion: ref(0),
      loading: ref(false),
      loadAll: loadAllMock,
      loadWidgetPage: vi.fn().mockResolvedValue(undefined),
      loadingWidgets: ref({}),
      widgetResetKeys: ref({}),
      linkage: ref(null),
      linkageWidgetIds: ref({}),
      applyLinkage: vi.fn(() => false),
      clearLinkage: vi.fn(),
    }),
  };
});

type WidgetLayout = { x: number; y: number; w: number; h: number };

type DesignerVm = {
  name: string;
  editingId?: string;
  spec: {
    title?: string;
    description?: string;
    layout?: {
      mode?: 'standard' | 'screen';
      columns?: number;
      rowHeight?: number;
      gap?: number;
      screen?: {
        width: number;
        height: number;
        fitMode?: 'contain' | 'stretch' | 'cover';
        theme?: 'light' | 'dark';
        themePreset?: string;
        tokens?: { primary?: string; palette?: string[] };
        canvas?: { unit: 'grid' | 'px'; padding: number; gap: number };
        autoRefreshSeconds?: number;
        background?: {
          type: 'color' | 'gradient' | 'image';
          color?: string;
          gradient?: { from: string; to: string; angle: number };
          imagePath?: string;
          imageContentType?: string;
        };
      };
    };
    widgets: Array<{
      id: string;
      title: string;
      type?: string;
      datasetId?: string;
      encode?: any;
      echartsOption?: any;
      chart?: any;
      formatRules?: any[];
      html?: string;
      style?: any;
      props?: any;
      layout: WidgetLayout;
    }>;
    filters: Array<{ id: string; type?: string; defaultValue?: any; defaultPreset?: string; dateGranularity?: string; targets: any[] }>;
    datasets: Array<{ id: string; type?: string; refId?: string }>;
  };
  canUndo: boolean;
  canRedo: boolean;
  aiPanelVisible: boolean;
  propertyTab: string;
  customOptionText: string;
  customOptionError: string;
  widgetValueFields: string[];
  chartType: string;
  chartSubtype: string;
  chartOrientation: string;
  chartCombo: boolean;
  hasChartAxes: boolean;
  setChartType: (type: string) => void;
  chartLegendVisible: boolean;
  chartDataLabelVisible: boolean;
  chartMapRoam: boolean;
  chartAxesVisible: boolean;
  chartGridLinesVisible: boolean;
  addWidget: (type: string, chartType?: string) => void;
  addFormatRule: () => void;
  removeFormatRule: (index: number) => void;
  applyCustomOption: () => void;
  resetCustomOption: () => void;
  addFilter: () => void;
  filterDefaultText: string;
  filterDefaultDraft: string;
  filterDefaultPresetPreview: string;
  onFilterDefaultPresetChange: (value: unknown) => void;
  commitFilterDefault: () => void;
  filterValues: Record<string, any>;
  onFilterSearch: (values: Record<string, any>) => Promise<void>;
  onLayoutChange: (id: string, layout: WidgetLayout) => void;
  selectWidget: (id: string) => void;
  removeWidget: (id: string) => void;
  containerOptions: Array<{ id: string; title?: string }>;
  widgetContainerId: string;
  widgetZIndex: number;
  selectedWidgetId: string;
  applyAiSpec: (spec: any) => Promise<boolean>;
  openPreview: () => void;
  save: () => Promise<void>;
  undo: () => void;
  redo: () => void;
  isScreenMode: boolean;
  isPixelCanvas: boolean;
  canvasUnit: 'grid' | 'px';
  canvasPadding: number;
  canvasGap: number;
  cardPreset: string;
  cardFillType: string;
  cardFillColor: string;
  titleShow: boolean;
  kpiLabel: string;
  kpiValueFontSize: number;
  kpiValueFontFamily: 'system' | 'number-digital' | 'number-condensed';
  kpiUnitText: string;
  kpiAnimate: boolean;
  chartStylePreset: 'default' | 'tech' | 'minimal' | 'dark';
  chartLegendPosition: 'top' | 'bottom' | 'left' | 'right';
  chartLegendFontSize: number;
  chartXAxisTitle: string;
  chartYAxisTitle: string;
  chartXAxisVisible: boolean;
  chartYAxisVisible: boolean;
  chartXAxisLabelFontSize: number;
  chartYAxisLabelFontSize: number;
  chartGridLineStyle: 'solid' | 'dashed' | 'dotted';
  chartAxisTick: boolean;
  chartBarRadius: number;
  chartLabelFontSize: number;
  chartPercentOfTotal: boolean;
  customSections: string[];
  interactionClickAction: 'none' | 'detail' | 'linkage';
  interactionTargetIds: string[];
  interactionTargets: Array<{ config: { widgetId: string; fieldMap?: Array<{ sourceField: string; targetField: string }> }; widget: any }>;
  titleWidgetText: string;
  titleWidgetSubText: string;
  titleWidgetAlign: 'left' | 'center' | 'right';
  titleWidgetFrame: 'none' | 'tech-frame' | 'bracket';
  clockFormat: 'date' | 'datetime' | 'time' | 'date-week';
  chartStyleGradient: boolean;
  mapScatterEnabled: boolean;
  mapScatterDatasetId: string;
  mapLinesEnabled: boolean;
  themePreset: string;
  themePrimary: string;
  moveWidgetLayer: (id: string, direction: 'up' | 'down') => void;
  layoutMode: 'standard' | 'screen';
  dashboardSettingsVisible: boolean;
  openDashboardSettings: () => Promise<void>;
  screenWidth: number;
  screenHeight: number;
  screenFitMode: 'contain' | 'stretch' | 'cover';
  screenTheme: 'light' | 'dark';
  autoRefreshSeconds: number;
  backgroundType: 'color' | 'gradient' | 'image';
  backgroundColor: string;
  gradientFrom: string;
  gradientTo: string;
  gradientAngle: number;
  canvasZoom: 'fit' | number;
  zoomPercent: number;
  isCanvasOverflow: boolean;
  zoomIn: () => void;
  zoomOut: () => void;
  fitCanvas: () => void;
  onCanvasScaleChange: (scale: number) => void;
  $nextTick: () => Promise<void>;
};

describe('AnalysisDashboardDesigner history', () => {
  let wrapper: ReturnType<typeof shallowMount>;
  let vm: DesignerVm;

  beforeEach(async () => {
    vi.clearAllMocks();
    vi.spyOn(window.screen, 'width', 'get').mockReturnValue(2560);
    vi.spyOn(window.screen, 'height', 'get').mockReturnValue(1440);
    localStorage.clear();
    wrapper = shallowMount(AnalysisDashboardDesigner, {
      global: {
        provide: {
          alertService: { showError: vi.fn() },
        },
        stubs: {
          'font-awesome-icon': true,
        },
      },
    });
    vm = wrapper.vm as unknown as DesignerVm;
    await flushPromises();
    await vm.$nextTick();
  });

  afterEach(() => {
    wrapper.unmount();
    vi.restoreAllMocks();
  });

  it('组件库图标创建正确的默认配置', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];

    vm.addWidget('echarts', 'pie');
    vm.addWidget('kpi');
    vm.addWidget('table');
    vm.addWidget('html');
    await vm.$nextTick();

    const [pie, kpi, table, html] = vm.spec.widgets;

    expect(pie.datasetId).toBe('ds1');
    expect(pie.layout.w).toBe(8);
    expect(pie.layout.h).toBe(8);
    expect(pie.encode).toEqual({
      dimensions: [{ field: '', role: 'x' }],
      measures: [{ field: '', agg: 'sum', role: 'value' }],
      limit: 100,
      groupBy: true,
    });
    expect(pie.echartsOption.series[0].type).toBe('pie');
    expect(pie.echartsOption.xAxis).toBeUndefined();
    expect(pie.echartsOption.yAxis).toBeUndefined();

    expect(kpi.datasetId).toBe('ds1');
    expect(kpi.layout.w).toBe(6);
    expect(kpi.layout.h).toBe(4);
    expect(kpi.encode).toEqual({ measures: [{ field: '', agg: 'sum', role: 'value' }] });

    expect(table.datasetId).toBe('ds1');
    expect(table.layout.w).toBe(12);
    expect(table.layout.h).toBe(8);
    expect(table.encode).toEqual({ limit: 100 });

    expect(html.datasetId).toBeUndefined();
    expect(html.layout.w).toBe(12);
    expect(html.layout.h).toBe(4);
    expect(html.html).toContain('HTML');
  });

  it('地图组件使用省级名称字段与单值度量', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];

    vm.addWidget('echarts', 'map');
    await vm.$nextTick();

    const map = vm.spec.widgets[0];
    expect(map.chart).toMatchObject({ type: 'map', map: 'china' });
    expect(map.encode).toEqual({
      dimensions: [{ field: '', role: 'x' }],
      measures: [{ field: '', agg: 'sum', role: 'value' }],
      limit: 100,
      groupBy: true,
    });
    expect(map.echartsOption.series[0]).toMatchObject({ type: 'map', map: 'china', roam: false });
    expect(map.echartsOption.xAxis).toBeUndefined();
    expect(map.echartsOption.yAxis).toBeUndefined();

    vm.chartDataLabelVisible = true;
    vm.chartMapRoam = true;
    await vm.$nextTick();
    expect(map.echartsOption.series[0].label.show).toBe(true);
    expect(map.echartsOption.series[0].roam).toBe(true);
  });

  it('图表选项可控制图例、数据标签、坐标轴和网格线', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    vm.chartLegendVisible = false;
    vm.chartDataLabelVisible = true;
    vm.chartAxesVisible = false;
    vm.chartGridLinesVisible = false;
    await vm.$nextTick();

    const option = vm.spec.widgets[0].echartsOption;
    expect(option.legend.show).toBe(false);
    expect(option.series[0].label.show).toBe(true);
    expect(option.xAxis.show).toBe(false);
    expect(option.yAxis.show).toBe(false);
    expect(option.xAxis.splitLine.show).toBe(false);
    expect(option.yAxis.splitLine.show).toBe(false);
  });

  it('统一使用 24 列栅格并支持切换大屏分辨率', async () => {
    expect(vm.spec.layout?.columns).toBe(24);
    expect(vm.spec.layout?.mode).toBe('standard');

    vm.layoutMode = 'screen';
    await vm.$nextTick();

    expect(vm.isScreenMode).toBe(true);
    expect(vm.spec.layout?.mode).toBe('screen');
    expect(vm.screenFitMode).toBe('stretch');
    expect(vm.canvasZoom).toBe('fit');

    vm.screenWidth = 2560;
    vm.screenHeight = 1440;
    await vm.$nextTick();

    expect(vm.spec.layout?.screen).toMatchObject({ width: 2560, height: 1440 });

    vm.onCanvasScaleChange(0.5);
    await vm.$nextTick();
    expect(vm.zoomPercent).toBe(50);
    vm.zoomIn();
    await vm.$nextTick();
    expect(vm.zoomPercent).toBe(60);
    vm.fitCanvas();
    expect(vm.canvasZoom).toBe('fit');
  });

  it('大屏设置支持适配方式、主题、背景和自动刷新', async () => {
    vm.layoutMode = 'screen';
    await vm.$nextTick();

    vm.screenFitMode = 'cover';
    vm.screenTheme = 'dark';
    vm.autoRefreshSeconds = 30;
    vm.backgroundType = 'gradient';
    vm.gradientFrom = '#111111';
    vm.gradientTo = '#222222';
    vm.gradientAngle = 90;
    await vm.$nextTick();

    expect(vm.spec.layout?.screen).toMatchObject({
      fitMode: 'cover',
      theme: 'dark',
      autoRefreshSeconds: 30,
      background: { type: 'gradient', gradient: { from: '#111111', to: '#222222', angle: 90 } },
    });

    vm.backgroundType = 'color';
    vm.backgroundColor = '#123456';
    await vm.$nextTick();
    expect(vm.spec.layout?.screen?.background).toEqual({ type: 'color', color: '#123456' });

    vm.backgroundType = 'image';
    await vm.$nextTick();
    expect(vm.spec.layout?.screen?.background).toMatchObject({ type: 'image' });

    vm.autoRefreshSeconds = 0;
    await vm.$nextTick();
    expect(vm.spec.layout?.screen?.autoRefreshSeconds).toBe(0);
  });

  it('设置面板与组件配置互斥切换', async () => {
    expect(vm.dashboardSettingsVisible).toBe(false);
    await vm.openDashboardSettings();
    expect(vm.dashboardSettingsVisible).toBe(true);

    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('kpi');
    await vm.$nextTick();
    expect(vm.dashboardSettingsVisible).toBe(false);

    await vm.openDashboardSettings();
    expect(vm.dashboardSettingsVisible).toBe(true);
    await vm.openDashboardSettings();
    expect(vm.dashboardSettingsVisible).toBe(true);
  });

  it('大屏设置面板展示适配、主题、背景和自动刷新', async () => {
    await vm.openDashboardSettings();
    await vm.$nextTick();

    let text = wrapper.text();
    expect(text).toContain('主题');
    expect(text).toContain('背景');
    expect(text).toContain('自动刷新');
    expect(text).not.toContain('全屏适配方式');

    vm.layoutMode = 'screen';
    await vm.$nextTick();
    text = wrapper.text();
    expect(text).toContain('全屏适配方式');
    expect(text).toContain('主题');
    expect(text).toContain('背景');
    expect(text).toContain('自动刷新');
  });

  it('选中组件后点击看板设置仍能切换到设置面板', async () => {
    const fullWrapper = mount(AnalysisDashboardDesigner, {
      global: {
        provide: {
          alertService: { showError: vi.fn() },
        },
        stubs: {
          'font-awesome-icon': true,
          DesignerCanvas: true,
          DashboardStage: true,
          DashboardFilters: true,
          WidgetPaletteIcon: true,
        },
      },
    });
    await flushPromises();

    const fullVm = fullWrapper.vm as unknown as DesignerVm;
    fullVm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    fullVm.addWidget('kpi');
    await fullVm.$nextTick();
    expect(fullVm.spec.widgets).toHaveLength(1);

    const settingsButton = fullWrapper.find('button[title="看板设置：模式、分辨率与画布缩放"]');
    expect(settingsButton.exists()).toBe(true);
    await settingsButton.trigger('click');
    await fullVm.$nextTick();

    expect(fullVm.dashboardSettingsVisible).toBe(true);
    expect(fullWrapper.text()).toContain('看板设置');
    expect(fullWrapper.text()).not.toContain('组件配置');
    fullWrapper.unmount();
  });

  it('大屏模式下内容超出画布高度时给出提示', async () => {
    vm.layoutMode = 'screen';
    vm.spec.widgets = [
      {
        id: 'w1',
        title: '超高组件',
        type: 'table',
        layout: { x: 0, y: 0, w: 24, h: 80 },
      },
    ];
    await vm.$nextTick();
    expect(vm.isCanvasOverflow).toBe(true);
  });

  it('添加图表时按数据集字段设置默认分类字段和数值字段', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'amount', 'quantity'],
        rows: [
          { region: '华东', amount: 120.5, quantity: 8 },
          { region: '华南', amount: 80, quantity: 5 },
        ],
      },
    };
    await vm.$nextTick();

    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    expect(vm.spec.widgets[0].encode).toEqual({
      dimensions: [{ field: 'region', role: 'x' }],
      measures: [{ field: 'amount', agg: 'sum', role: 'y' }],
      limit: 100,
      groupBy: true,
    });
  });

  it('数据集结果稍后到达时补全默认分类字段和数值字段', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    expect(vm.spec.widgets[0].encode).toMatchObject({
      dimensions: [{ field: '', role: 'x' }],
      measures: [{ field: '', agg: 'sum', role: 'y' }],
    });

    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'amount'],
        rows: [{ region: '华东', amount: 120.5 }],
      },
    };
    await flushPromises();
    await vm.$nextTick();

    expect(vm.spec.widgets[0].encode).toMatchObject({
      dimensions: [{ field: 'region', role: 'x' }],
      measures: [{ field: 'amount', agg: 'sum', role: 'y' }],
    });
  });

  it('KPI 使用默认数值字段，表格不强加分类字段', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'amount'],
        rows: [{ region: '华东', amount: 120.5 }],
      },
    };
    await vm.$nextTick();

    vm.addWidget('kpi');
    vm.addWidget('table');
    await vm.$nextTick();

    expect(vm.spec.widgets[0].encode).toEqual({
      measures: [{ field: 'amount', agg: 'sum', role: 'value' }],
    });
    expect(vm.spec.widgets[1].encode).toEqual({ limit: 100 });
  });

  it('纵轴支持多个数值字段并生成多条系列', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'amount', 'quantity'],
        rows: [{ region: '华东', amount: 120.5, quantity: 8 }],
      },
    };
    await vm.$nextTick();
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    vm.widgetValueFields = ['amount', 'quantity'];
    await vm.$nextTick();

    expect(vm.spec.widgets[0].encode).toMatchObject({
      measures: [
        { name: 'amount', field: 'amount', agg: 'sum', role: 'y' },
        { name: 'quantity', field: 'quantity', agg: 'sum', role: 'y' },
      ],
    });

    vm.widgetValueFields = ['amount'];
    await vm.$nextTick();
    expect(vm.spec.widgets[0].encode.measures).toHaveLength(1);
  });

  it('自定义配置可应用和恢复 ECharts 配置', async () => {
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    vm.customOptionText = JSON.stringify({
      tooltip: { trigger: 'axis' },
      series: [{ type: 'bar', name: '自定义' }],
    });
    vm.applyCustomOption();
    await vm.$nextTick();

    expect(vm.customOptionError).toBe('');
    expect(vm.spec.widgets[0].echartsOption).toMatchObject({
      tooltip: { trigger: 'axis' },
      xAxis: { type: 'category' },
      yAxis: { type: 'value' },
      series: [{ type: 'bar', name: '自定义' }],
    });

    vm.customOptionText = '{ not-json';
    vm.applyCustomOption();
    await vm.$nextTick();
    expect(vm.customOptionError).not.toBe('');
    expect(vm.spec.widgets[0].echartsOption.series[0].name).toBe('自定义');

    vm.resetCustomOption();
    await vm.$nextTick();
    expect(vm.spec.widgets[0].echartsOption.series[0]).toMatchObject({ type: 'bar' });
    expect(vm.spec.widgets[0].echartsOption.series[0].name).toBeUndefined();
  });

  it('柱状图、折线图和面积图使用对应的默认图表类型和尺寸', async () => {
    vm.addWidget('echarts', 'bar');
    vm.addWidget('echarts', 'line');
    vm.addWidget('echarts', 'area');
    await vm.$nextTick();

    const [bar, line, area] = vm.spec.widgets;

    expect([bar, line, area].map(item => [item.layout.w, item.layout.h])).toEqual([
      [12, 8],
      [12, 8],
      [12, 8],
    ]);
    expect(bar.echartsOption.series[0]).toMatchObject({ type: 'bar' });
    expect(line.echartsOption.series[0]).toMatchObject({ type: 'line' });
    expect(area.echartsOption.series[0]).toMatchObject({ type: 'line' });
    expect(area.echartsOption.series[0].areaStyle).toBeDefined();
  });

  it('支持环形图、仪表盘以及横向和百分比堆积配置', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'amount'],
        rows: [{ region: '华东', amount: 120.5 }],
      },
    };
    await vm.$nextTick();
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    expect(vm.chartType).toBe('bar');
    expect(vm.chartSubtype).toBe('grouped');
    expect(vm.chartOrientation).toBe('vertical');

    vm.chartSubtype = 'stackedPercent';
    vm.chartOrientation = 'horizontal';
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.subtype).toBe('stackedPercent');
    expect(vm.spec.widgets[0].chart?.orientation).toBe('horizontal');

    vm.setChartType('donut');
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.type).toBe('donut');
    expect(vm.spec.widgets[0].encode?.measures?.[0]?.role).toBe('value');
    expect(vm.spec.widgets[0].echartsOption?.series?.[0]?.radius).toEqual(['42%', '68%']);
    expect(vm.hasChartAxes).toBe(false);

    vm.setChartType('gauge');
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.type).toBe('gauge');
    expect(vm.spec.widgets[0].encode?.dimensions).toBeUndefined();
    expect(vm.spec.widgets[0].encode?.groupBy).toBe(false);
    expect(vm.spec.widgets[0].echartsOption?.series?.[0]?.type).toBe('gauge');
    expect(vm.hasChartAxes).toBe(false);
  });

  it('双轴组合按度量生成柱状和折线系列', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'amount', 'quantity'],
        rows: [{ region: '华东', amount: 120.5, quantity: 8 }],
      },
    };
    await vm.$nextTick();
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();
    vm.widgetValueFields = ['amount', 'quantity'];
    await vm.$nextTick();

    vm.chartCombo = true;
    await vm.$nextTick();

    expect(vm.spec.widgets[0].chart?.series).toHaveLength(2);
    expect(vm.spec.widgets[0].chart?.series?.[0]).toMatchObject({ measure: 'amount', type: 'bar', axis: 'left' });
    expect(vm.spec.widgets[0].chart?.series?.[1]).toMatchObject({ measure: 'quantity', type: 'line', axis: 'right' });

    vm.chartCombo = false;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.series).toBeUndefined();
  });

  it('支持高级图表和透视表默认配置', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'channel', 'amount'],
        rows: [
          { region: '华东', channel: '官网', amount: 120.5 },
          { region: '华东', channel: 'APP', amount: 60 },
        ],
      },
    };
    await vm.$nextTick();

    vm.addWidget('echarts', 'scatter');
    vm.addWidget('echarts', 'heatmap');
    vm.addWidget('echarts', 'waterfall');
    vm.addWidget('echarts', 'sankey');
    vm.addWidget('echarts', 'graph');
    vm.addWidget('echarts', 'boxplot');
    vm.addWidget('pivot');
    await vm.$nextTick();

    const [scatter, heatmap, waterfall, sankey, graph, boxplot, pivot] = vm.spec.widgets;
    expect(scatter.chart).toMatchObject({ type: 'scatter' });
    expect(scatter.echartsOption?.series?.[0]?.type).toBe('scatter');
    expect(scatter.echartsOption?.xAxis).toMatchObject({ type: 'value' });

    expect(heatmap.chart).toMatchObject({ type: 'heatmap' });
    expect(heatmap.encode?.dimensions).toEqual([
      { field: 'region', role: 'x' },
      { field: 'channel', role: 'series' },
    ]);
    expect(heatmap.echartsOption?.series?.[0]?.type).toBe('heatmap');

    expect(pivot.type).toBe('pivot');
    expect(pivot.layout).toMatchObject({ w: 12, h: 8 });
    expect(pivot.encode?.dimensions).toEqual([
      { field: 'region', role: 'row' },
      { field: 'channel', role: 'column' },
    ]);
    expect(pivot.encode?.measures).toEqual([{ field: 'amount', agg: 'sum', role: 'value' }]);

    expect(waterfall.chart).toMatchObject({ type: 'waterfall' });
    expect(waterfall.encode?.groupBy).toBe(true);
    expect(sankey.chart).toMatchObject({ type: 'sankey' });
    expect(sankey.encode?.dimensions).toEqual([
      { field: 'region', role: 'x' },
      { field: 'channel', role: 'series' },
    ]);
    expect(graph.chart).toMatchObject({ type: 'graph' });
    expect(boxplot.chart).toMatchObject({ type: 'boxplot' });
    expect(boxplot.encode?.groupBy).toBe(false);

    vm.addFormatRule();
    await vm.$nextTick();
    expect(pivot.formatRules).toHaveLength(1);
    vm.removeFormatRule(0);
    await vm.$nextTick();
    expect(pivot.formatRules).toHaveLength(0);
  });

  it('新建柱状图始终展示双轴组合选项，少于两个度量时禁用', async () => {
    const fullWrapper = mount(AnalysisDashboardDesigner, {
      global: {
        provide: {
          alertService: { showError: vi.fn() },
        },
        stubs: {
          'font-awesome-icon': true,
          DesignerCanvas: true,
          DashboardStage: true,
          DashboardFilters: true,
          WidgetPaletteIcon: true,
        },
      },
    });
    await flushPromises();
    const fullVm = fullWrapper.vm as unknown as DesignerVm;
    fullVm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    fullVm.addWidget('echarts', 'bar');
    await fullVm.$nextTick();

    const findCombo = () => fullWrapper.findAll('.el-checkbox').find(item => item.text().includes('双轴组合'));
    expect(findCombo()).toBeTruthy();
    expect(findCombo()!.classes()).toContain('is-disabled');

    fullVm.widgetValueFields = ['amount', 'quantity'];
    await fullVm.$nextTick();
    expect(findCombo()!.classes()).not.toContain('is-disabled');

    fullWrapper.unmount();
  });

  it('撤销和重做组件的添加', async () => {
    expect(vm.canUndo).toBe(false);
    expect(vm.canRedo).toBe(false);

    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(1);
    expect(vm.canUndo).toBe(true);

    vm.undo();
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(0);
    expect(vm.canUndo).toBe(false);
    expect(vm.canRedo).toBe(true);

    vm.redo();
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(1);
    expect(vm.spec.widgets[0].title).toBe('柱状图');
    expect(vm.canRedo).toBe(false);
  });

  it('首次编辑后立即撤销可恢复原值', async () => {
    expect(vm.canUndo).toBe(false);

    vm.name = '未保存名称';
    await vm.$nextTick();
    expect(vm.canUndo).toBe(true);

    vm.undo();
    await vm.$nextTick();
    expect(vm.name).toBe('');
    expect(vm.canUndo).toBe(false);
    expect(vm.canRedo).toBe(true);

    vm.redo();
    await vm.$nextTick();
    expect(vm.name).toBe('未保存名称');
  });

  it('撤销和重做组件布局调整', async () => {
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();
    const widget = vm.spec.widgets[0];
    const original = { ...widget.layout };

    vm.onLayoutChange(widget.id, { ...original, x: original.x + 1 });
    await vm.$nextTick();
    expect(vm.spec.widgets[0].layout.x).toBe(original.x + 1);

    vm.undo();
    await vm.$nextTick();
    expect(vm.spec.widgets[0].layout).toEqual(original);

    vm.redo();
    await vm.$nextTick();
    expect(vm.spec.widgets[0].layout.x).toBe(original.x + 1);
  });

  it('撤销和重做筛选器的新增', async () => {
    vm.addFilter();
    await vm.$nextTick();
    expect(vm.spec.filters).toHaveLength(1);

    vm.undo();
    await vm.$nextTick();
    expect(vm.spec.filters).toHaveLength(0);

    vm.redo();
    await vm.$nextTick();
    expect(vm.spec.filters).toHaveLength(1);
  });

  it('新增筛选器统一生成 targets，SQL 数据集默认服务端下推', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['region', 'amount'],
        rows: [{ region: '华东', amount: 120 }],
      },
    };
    await vm.$nextTick();

    vm.addFilter();
    await vm.$nextTick();

    expect(vm.spec.filters[0].targets[0]).toMatchObject({ datasetId: 'ds1', field: 'region', mode: 'server' });
  });

  it('筛选器条件通过查询操作后才刷新预览', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addFilter();
    await vm.$nextTick();
    loadAllMock.mockClear();

    await vm.onFilterSearch({ filter1: '华东' });

    expect(vm.filterValues).toEqual({ filter1: '华东' });
    expect(loadAllMock).toHaveBeenCalledWith({ filter1: '华东' }, { force: true });
  });

  it('日期范围筛选器默认值保存为 {start,end} 对象', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'dateRange';

    vm.filterDefaultText = '2026-01-01,2026-01-31';

    expect(filter.defaultValue).toEqual({ start: '2026-01-01', end: '2026-01-31' });
    expect(vm.filterValues.filter1).toEqual({ start: '2026-01-01', end: '2026-01-31' });
    expect(vm.filterDefaultText).toBe('2026-01-01,2026-01-31');
  });

  it('日期范围筛选器只填开始日期时保存为 {start}', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'dateRange';

    vm.filterDefaultText = '2026-01-01';

    expect(filter.defaultValue).toEqual({ start: '2026-01-01' });
    expect(vm.filterDefaultText).toBe('2026-01-01');
  });

  it('日期范围默认值输入过程中可以正常输入逗号', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'dateRange';
    await vm.$nextTick();

    vm.filterDefaultDraft = '2026-01-01,';
    expect(vm.filterDefaultDraft).toBe('2026-01-01,');
    expect(filter.defaultValue).toBeUndefined();

    vm.filterDefaultDraft = '2026-01-01,2026-01-31';
    vm.commitFilterDefault();

    expect(filter.defaultValue).toEqual({ start: '2026-01-01', end: '2026-01-31' });
    expect(vm.filterDefaultDraft).toBe('2026-01-01,2026-01-31');
  });

  it('日期范围筛选器回显已有对象默认值', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'dateRange';
    filter.defaultValue = { start: '2026-01-01', end: '2026-01-31' };

    expect(vm.filterDefaultText).toBe('2026-01-01,2026-01-31');
  });

  it('日期范围筛选器按字段类型自动预选日期时间粒度', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL', refId: 'lib1' }];
    (vm as any).availableDatasets = [
      {
        id: 'lib1',
        name: '订单',
        type: 'SQL',
        fields: JSON.stringify({ columns: [{ name: 'created_at', type: 'timestamp' }] }),
      },
    ];
    (vm as any).datasetData = {
      ds1: { columns: ['created_at'], rows: [], columnLabels: {} },
    };
    await vm.$nextTick();

    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    (filter as any).type = 'dateRange';
    (vm as any).onFilterTypeChange();

    expect(filter.dateGranularity).toBe('datetime');
  });

  it('手动选择日期粒度后不再被字段类型自动覆盖', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL', refId: 'lib1' }];
    (vm as any).availableDatasets = [
      {
        id: 'lib1',
        name: '订单',
        type: 'SQL',
        fields: JSON.stringify({
          columns: [
            { name: 'created_at', type: 'timestamp' },
            { name: 'updated_at', type: 'timestamp' },
          ],
        }),
      },
    ];
    (vm as any).datasetData = {
      ds1: { columns: ['created_at', 'updated_at'], rows: [], columnLabels: {} },
    };
    await vm.$nextTick();

    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    (filter as any).type = 'dateRange';
    (vm as any).onFilterTypeChange();
    (vm as any).onFilterDateGranularityChange('date');

    (vm as any).onFilterTargetFieldSelect(filter.targets[0], 'updated_at');

    expect(filter.dateGranularity).toBe('date');
  });

  it('切换日期粒度时自动转换默认值', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'dateRange';
    filter.defaultValue = { start: '2026-01-01', end: '2026-01-31' };
    vm.filterValues.filter1 = { start: '2026-01-01', end: '2026-01-31' };

    (vm as any).onFilterDateGranularityChange('datetime');

    expect(filter.defaultValue).toEqual({ start: '2026-01-01 00:00:00', end: '2026-01-31 23:59:59' });
    expect(vm.filterValues.filter1).toEqual({ start: '2026-01-01 00:00:00', end: '2026-01-31 23:59:59' });

    (vm as any).onFilterDateGranularityChange('date');

    expect(filter.defaultValue).toEqual({ start: '2026-01-01', end: '2026-01-31' });
    expect(vm.filterValues.filter1).toEqual({ start: '2026-01-01', end: '2026-01-31' });
  });

  it('切换日期粒度时也转换当前预览值', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'dateRange';
    vm.filterValues.filter1 = { start: '2026-02-01', end: '2026-02-02' };

    (vm as any).onFilterDateGranularityChange('datetime');

    expect(vm.filterValues.filter1).toEqual({ start: '2026-02-01 00:00:00', end: '2026-02-02 23:59:59' });
  });

  it('日期时间筛选器默认值补齐时分秒并回显', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'dateRange';
    filter.dateGranularity = 'datetime';

    vm.filterDefaultText = '2026-01-01,2026-01-31';

    expect(filter.defaultValue).toEqual({ start: '2026-01-01 00:00:00', end: '2026-01-31 23:59:59' });
    expect(vm.filterDefaultText).toBe('2026-01-01 00:00:00,2026-01-31 23:59:59');
    expect((vm as any).filterDefaultHint).toEqual({
      label: '默认值（开始时间,结束时间）',
      placeholder: '2026-01-01 00:00:00,2026-12-31 23:59:59',
    });
  });

  it('数值范围筛选器默认值保存为 {min,max} 对象', async () => {
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    filter.type = 'numberRange';

    vm.filterDefaultText = '10,20';

    expect(filter.defaultValue).toEqual({ min: 10, max: 20 });
    expect(vm.filterValues.filter1).toEqual({ min: 10, max: 20 });
    expect(vm.filterDefaultText).toBe('10,20');
  });

  it('日期范围筛选器可选择动态默认值并按当前日期解析', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 11, 7, 10, 0, 0));
    try {
      vm.addFilter();
      await vm.$nextTick();
      const filter = vm.spec.filters[0];
      filter.type = 'dateRange';

      (vm as any).onFilterDefaultPresetChange('today');

      expect(filter.defaultPreset).toBe('today');
      expect(filter.defaultValue).toBeUndefined();
      expect(vm.filterValues.filter1).toEqual({ start: '2026-12-07', end: '2026-12-07' });
      expect((vm as any).filterDefaultPresetPreview).toBe('2026-12-07 ~ 2026-12-07');
      expect(vm.filterDefaultDraft).toBe('');
    } finally {
      vi.useRealTimers();
    }
  });

  it('动态默认值切回固定值时预填当前解析范围', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 11, 7, 10, 0, 0));
    try {
      vm.addFilter();
      await vm.$nextTick();
      const filter = vm.spec.filters[0];
      filter.type = 'dateRange';

      (vm as any).onFilterDefaultPresetChange('yesterday');
      (vm as any).onFilterDefaultPresetChange('');

      expect(filter.defaultPreset).toBeUndefined();
      expect(filter.defaultValue).toEqual({ start: '2026-12-06', end: '2026-12-06' });
      expect(vm.filterValues.filter1).toEqual({ start: '2026-12-06', end: '2026-12-06' });
      expect(vm.filterDefaultDraft).toBe('2026-12-06,2026-12-06');
    } finally {
      vi.useRealTimers();
    }
  });

  it('日期范围动态默认值在切换时间粒度时重新解析', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 11, 7, 10, 0, 0));
    try {
      vm.addFilter();
      await vm.$nextTick();
      const filter = vm.spec.filters[0];
      filter.type = 'dateRange';

      (vm as any).onFilterDefaultPresetChange('today');
      (vm as any).onFilterDateGranularityChange('datetime');

      expect(filter.defaultPreset).toBe('today');
      expect(vm.filterValues.filter1).toEqual({
        start: '2026-12-07 00:00:00',
        end: '2026-12-07 23:59:59',
      });
    } finally {
      vi.useRealTimers();
    }
  });

  it('SQL 数据集字段下拉支持 SQL 参数选项', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addFilter();
    await vm.$nextTick();

    const target = vm.spec.filters[0].targets[0];
    (vm as any).onFilterTargetFieldSelect(target, (vm as any).SQL_PARAM_OPTION);
    expect(target.pushdown).toMatchObject({ kind: 'sqlParam' });
    expect(target.field).toBeUndefined();

    (vm as any).onFilterTargetFieldSelect(target, 'region');
    expect(target.field).toBe('region');
    expect(target.pushdown).toBeUndefined();
  });

  it('清空起始或结束字段时不会显示 undefined 字符串', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    (filter as any).type = 'dateRange';
    (vm as any).onFilterTypeChange();

    const target = filter.targets[0];
    (vm as any).onFilterTargetFieldSelect(target, 'start_date');
    (vm as any).onFilterTargetEndFieldSelect(target, 'end_date');

    (vm as any).onFilterTargetFieldSelect(target, undefined);
    (vm as any).onFilterTargetEndFieldSelect(target, undefined);

    expect(target.field).toBeUndefined();
    expect(target.fieldEnd).toBeUndefined();
    expect((vm as any).filterTargetFieldValue(target)).toBe('');
    expect((vm as any).filterTargetEndFieldValue(target)).toBe('');
  });

  it('SQL 日期范围筛选支持分别绑定起始和结束字段', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    (filter as any).type = 'dateRange';
    (vm as any).onFilterTypeChange();

    const target = filter.targets[0];
    (vm as any).onFilterTargetFieldSelect(target, 'start_date');
    (vm as any).onFilterTargetEndFieldSelect(target, 'end_date');

    expect(target.field).toBe('start_date');
    expect(target.fieldEnd).toBe('end_date');

    (vm as any).onFilterTargetEndFieldSelect(target, 'start_date');
    expect(target.fieldEnd).toBe('start_date');

    (vm as any).onFilterTargetEndFieldSelect(target, '');
    expect(target.fieldEnd).toBeUndefined();
  });

  it('SQL 参数范围筛选保留结束参数名', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    (filter as any).type = 'dateRange';
    (vm as any).onFilterTypeChange();

    const target = filter.targets[0];
    target.pushdown = { kind: 'sqlParam', param: 'start_date', paramEnd: 'end_date' };
    (vm as any).onFilterTargetFieldSelect(target, (vm as any).SQL_PARAM_OPTION);

    expect(target.pushdown).toMatchObject({
      kind: 'sqlParam',
      param: 'start_date',
      paramEnd: 'end_date',
    });
    expect(target.field).toBeUndefined();
  });

  it('指标数据集日期范围支持选择结果字段或指标时间范围', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'METRIC' }];
    (vm as any).datasetData = {
      ds1: {
        columns: ['month_name', 'qs_sales_amount'],
        rows: [{ month_name: '2025-01', qs_sales_amount: 120 }],
      },
    };
    await vm.$nextTick();

    vm.addFilter();
    await vm.$nextTick();
    const filter = vm.spec.filters[0];
    (filter as any).type = 'dateRange';
    (vm as any).onFilterTypeChange();

    const target = filter.targets[0];
    expect(target.pushdown).toMatchObject({ kind: 'metricTime' });

    (vm as any).onFilterTargetFieldSelect(target, 'month_name');
    expect(target.field).toBe('month_name');
    expect(target.pushdown).toBeUndefined();

    (vm as any).onFilterTargetFieldSelect(target, (vm as any).METRIC_TIME_OPTION);
    expect(target.pushdown).toMatchObject({ kind: 'metricTime' });
    expect(target.field).toBeUndefined();

    const dimensionPushdown = {
      datasetId: 'ds1',
      mode: 'server',
      pushdown: { kind: 'metricDimension', dimensionModelCode: 'dim_date', dimensionFieldName: 'month_name' },
    };
    expect((vm as any).isMetricDateRangeTarget(dimensionPushdown)).toBe(false);
  });

  it('AI 模式复用设计器并默认打开助手', async () => {
    const aiWrapper = shallowMount(AnalysisDashboardDesigner, {
      props: { aiMode: true },
      global: {
        provide: {
          alertService: { showError: vi.fn() },
        },
        stubs: {
          'font-awesome-icon': true,
        },
      },
    });
    await flushPromises();
    await (aiWrapper.vm as unknown as DesignerVm).$nextTick();

    expect((aiWrapper.vm as unknown as DesignerVm).aiPanelVisible).toBe(true);
    expect((aiWrapper.vm as unknown as DesignerVm).spec.widgets).toHaveLength(0);
    aiWrapper.unmount();
  });

  it('AI 生成结果直接应用到手动设计器并支持撤销', async () => {
    await vm.applyAiSpec({
      title: 'AI 销售看板',
      description: 'AI 描述',
      layout: { mode: 'screen', columns: 12, rowHeight: 90, gap: 16, screen: { width: 1920, height: 1080 } },
      datasets: [{ id: 'ds1', refId: 'ref1', name: '销售', type: 'SQL' }],
      widgets: [
        {
          id: 'widget1',
          title: 'AI 图表',
          type: 'echarts',
          layout: { x: 0, y: 0, w: 6, h: 4 },
          datasetId: 'ds1',
        },
      ],
      filters: [],
    });
    await vm.$nextTick();

    expect(vm.name).toBe('AI 销售看板');
    expect(vm.spec.description).toBe('AI 描述');
    expect(vm.spec.layout?.columns).toBe(24);
    expect(vm.spec.layout?.screen).toMatchObject({ width: 2560, height: 1440 });
    expect(vm.spec.widgets).toHaveLength(1);
    expect(vm.spec.widgets[0].title).toBe('AI 图表');
    expect(vm.canUndo).toBe(true);

    vm.undo();
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(0);
  });

  it('保存看板后停留在当前页面，并继续以编辑模式保存', async () => {
    createMock.mockResolvedValue({ id: 'db1', name: '测试看板' });
    updateMock.mockResolvedValue({ id: 'db1', name: '测试看板' });
    vm.name = '测试看板';
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    await vm.save();

    expect(createMock).toHaveBeenCalledTimes(1);
    expect(push).not.toHaveBeenCalled();
    expect(vm.editingId).toBe('db1');

    await vm.save();

    expect(updateMock).toHaveBeenCalledTimes(1);
    expect(updateMock.mock.calls[0][0]).toBe('db1');
    expect(createMock).toHaveBeenCalledTimes(1);
    expect(push).not.toHaveBeenCalled();
  });

  it('保存时写入大屏适配、主题、背景与刷新设置', async () => {
    createMock.mockResolvedValue({ id: 'db1', name: '大屏看板' });
    vm.name = '大屏看板';
    vm.layoutMode = 'screen';
    vm.screenFitMode = 'stretch';
    vm.screenTheme = 'dark';
    vm.autoRefreshSeconds = 15;
    vm.backgroundType = 'gradient';
    vm.gradientFrom = '#111111';
    vm.gradientTo = '#222222';
    vm.gradientAngle = 45;
    vm.addWidget('kpi');
    await vm.$nextTick();

    await vm.save();

    const payload = createMock.mock.calls[0][0];
    const savedSpec = JSON.parse(payload.spec);
    expect(savedSpec.layout.screen).toMatchObject({
      fitMode: 'stretch',
      theme: 'dark',
      autoRefreshSeconds: 15,
      background: { type: 'gradient', gradient: { from: '#111111', to: '#222222', angle: 45 } },
    });
  });

  it('在新页签打开当前设计的预览', async () => {
    const openSpy = vi.spyOn(window, 'open').mockImplementation(() => ({}) as Window);
    vm.name = '未保存看板';
    vm.layoutMode = 'screen';
    vm.screenFitMode = 'stretch';
    vm.screenTheme = 'dark';
    vm.autoRefreshSeconds = 30;
    vm.backgroundType = 'color';
    vm.backgroundColor = '#123456';
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    vm.openPreview();

    expect(openSpy).toHaveBeenCalledTimes(1);
    const url = openSpy.mock.calls[0][0] as string;
    expect(url).toContain('/dashboard.html?draft=');
    const draftId = new URL(url, 'http://localhost').searchParams.get('draft');
    const draft = readDashboardPreviewDraft(draftId as string);
    expect(draft?.name).toBe('未保存看板');
    expect(draft?.spec.title).toBe('未保存看板');
    expect(draft?.spec.widgets).toHaveLength(1);
    expect(draft?.spec.layout?.screen).toMatchObject({
      fitMode: 'stretch',
      theme: 'dark',
      autoRefreshSeconds: 30,
      background: { type: 'color', color: '#123456' },
    });
  });

  it('支持快捷键撤销重做，且输入框内不拦截', async () => {
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(1);

    document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'z', ctrlKey: true, bubbles: true, cancelable: true }));
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(0);

    document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Z', ctrlKey: true, shiftKey: true, bubbles: true, cancelable: true }));
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(1);

    const input = document.createElement('input');
    document.body.appendChild(input);
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'z', ctrlKey: true, bubbles: true, cancelable: true }));
    await vm.$nextTick();
    expect(vm.spec.widgets).toHaveLength(1);
    input.remove();
  });

  it('切换到像素画布时换算已有组件布局', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.layoutMode = 'screen';
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();
    expect(vm.spec.widgets[0].layout).toEqual({ x: 0, y: 0, w: 12, h: 8 });

    vm.canvasUnit = 'px';
    await vm.$nextTick();

    expect(vm.spec.layout?.screen?.canvas).toMatchObject({ unit: 'px' });
    const layout = vm.spec.widgets[0].layout;
    expect(layout.w).toBeGreaterThan(500);
    expect(layout.w).toBeLessThanOrEqual(1920);
    expect(layout.h).toBeGreaterThan(200);
  });

  it('像素画布新增组件使用像素布局，并支持层级调整', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.layoutMode = 'screen';
    vm.canvasUnit = 'px';
    vm.canvasPadding = 0;
    vm.addWidget('kpi');
    vm.addWidget('kpi');
    await vm.$nextTick();

    const [first, second] = vm.spec.widgets;
    expect(first.layout.w).toBeGreaterThan(100);
    expect(second.layout.y).toBeGreaterThanOrEqual(first.layout.y + first.layout.h);

    vm.moveWidgetLayer(first.id, 'up');
    await vm.$nextTick();
    expect(first.zIndex ?? 0).toBeGreaterThan(second.zIndex ?? 0);
  });

  it('样式面板写入组件皮肤与主题 token', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('kpi');
    await vm.$nextTick();

    vm.cardPreset = 'tech-corner';
    vm.cardFillType = 'color';
    vm.cardFillColor = '#123456';
    vm.titleShow = false;
    await vm.$nextTick();

    const style = vm.spec.widgets[0].style;
    expect(style?.card?.preset).toBe('tech-corner');
    expect(style?.card?.fill).toEqual({ type: 'color', color: '#123456' });
    expect(style?.title?.show).toBe(false);

    vm.layoutMode = 'screen';
    vm.themePreset = 'tech-blue';
    vm.themePrimary = '#ff0000';
    await vm.$nextTick();

    expect(vm.spec.layout?.screen?.themePreset).toBe('tech-blue');
    expect(vm.spec.layout?.screen?.tokens?.primary).toBe('#ff0000');
  });

  it('用箭头调整层级时自动选中该组件，层级值随面板同步', async () => {
    vm.layoutMode = 'screen';
    vm.canvasUnit = 'px';
    vm.addWidget('html');
    vm.addWidget('html');
    await vm.$nextTick();

    const [first, second] = vm.spec.widgets;
    vm.selectWidget(second.id);
    vm.moveWidgetLayer(first.id, 'down');
    await vm.$nextTick();

    expect(vm.selectedWidgetId).toBe(first.id);
    expect(vm.widgetZIndex).toBe(first.zIndex ?? 0);
  });

  it('像素画布支持手动设置组件层级', async () => {
    vm.layoutMode = 'screen';
    vm.canvasUnit = 'px';
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    expect(vm.widgetZIndex).toBe(0);

    vm.widgetZIndex = 42;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].zIndex).toBe(42);

    vm.widgetZIndex = 1000;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].zIndex).toBe(999);
  });

  it('新看板默认使用 20px 行高', () => {
    expect(vm.spec.layout?.rowHeight).toBe(20);
  });

  it('新增容器组件，支持归入子组件并在移动时跟随', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.layoutMode = 'screen';
    vm.canvasUnit = 'px';
    vm.addWidget('container');
    vm.addWidget('kpi');
    await vm.$nextTick();

    const container = vm.spec.widgets.find(widget => widget.type === 'container');
    const child = vm.spec.widgets.find(widget => widget.type === 'kpi');
    expect(container).toBeDefined();
    expect(container?.datasetId).toBeUndefined();
    expect(container?.layout.w).toBeGreaterThan(0);
    expect(container?.layout.h).toBeGreaterThan(0);
    expect(child).toBeDefined();

    vm.selectWidget(child!.id);
    vm.widgetContainerId = container!.id;
    await vm.$nextTick();
    expect(child?.parentId).toBe(container?.id);
    // 子组件改为容器内 24 栅格坐标，旧绝对坐标回落到默认 12 × 6。
    expect(child!.layout).toEqual({ x: 0, y: 0, w: 12, h: 6 });

    vm.onChildResize(container!.id, child!.id, { x: 2, y: 1, w: 20, h: 4 });
    await vm.$nextTick();
    expect(child!.layout).toEqual({ x: 2, y: 1, w: 20, h: 4 });

    // 容器移动不改变子组件的相对布局。
    const before = { ...child!.layout };
    vm.onLayoutChange(container!.id, {
      ...container!.layout,
      x: container!.layout.x + 100,
      y: container!.layout.y + 50,
    });
    await vm.$nextTick();
    expect(child!.layout).toEqual(before);

    vm.removeWidget(container!.id);
    await vm.$nextTick();
    expect(vm.spec.widgets.some(widget => widget.id === child!.id)).toBe(false);
  });

  it('新增标题栏与日期时间组件，默认不带数据集', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('title');
    vm.addWidget('clock');
    await vm.$nextTick();

    const [title, clock] = vm.spec.widgets;
    expect(title.type).toBe('title');
    expect(title.datasetId).toBeUndefined();
    expect(title.props).toMatchObject({ text: '领导驾驶舱', align: 'center', frame: 'tech-frame' });
    expect(title.layout).toMatchObject({ w: 24, h: 2 });
    expect(clock.type).toBe('clock');
    expect(clock.datasetId).toBeUndefined();
    expect(clock.props).toMatchObject({ format: 'date-week' });
    expect(clock.layout).toMatchObject({ w: 4, h: 1 });
  });

  it('标题栏与日期时间属性写入 props', async () => {
    vm.addWidget('title');
    await vm.$nextTick();
    vm.titleWidgetText = '学生管理驾驶舱';
    vm.titleWidgetSubText = '实时概览';
    vm.titleWidgetAlign = 'left';
    vm.titleWidgetFrame = 'bracket';
    await vm.$nextTick();
    expect(vm.spec.widgets[0].props).toMatchObject({
      text: '学生管理驾驶舱',
      subText: '实时概览',
      align: 'left',
      frame: 'bracket',
    });

    vm.addWidget('clock');
    await vm.$nextTick();
    vm.clockFormat = 'datetime';
    await vm.$nextTick();
    expect(vm.spec.widgets[1].props).toMatchObject({ format: 'datetime' });
  });

  it('标准模式同样支持主题预设与 token', async () => {
    vm.layoutMode = 'standard';
    vm.themePreset = 'tech-blue';
    vm.themePrimary = '#ff0000';
    await vm.$nextTick();

    expect(vm.spec.layout?.mode).toBe('standard');
    expect(vm.spec.layout?.screen?.themePreset).toBe('tech-blue');
    expect(vm.spec.layout?.screen?.theme).toBe('dark');
    expect(vm.spec.layout?.screen?.tokens?.primary).toBe('#ff0000');
  });

  it('图表风格默认选项与预设写入 style.chart', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    expect(vm.chartStylePreset).toBe('default');

    vm.chartStylePreset = 'tech';
    vm.chartStyleGradient = false;
    await vm.$nextTick();

    expect(vm.spec.widgets[0].style?.chart).toMatchObject({ preset: 'tech', gradient: false });

    vm.chartStylePreset = 'default';
    await vm.$nextTick();
    // 预设回到默认时保留单独配置的渐变开关，只清掉预设本身。
    expect(vm.spec.widgets[0].style?.chart).toEqual({ gradient: false });
  });

  it('自定义配置写入轴标题、图例、轴线与柱条样式', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    vm.chartXAxisTitle = '月份';
    vm.chartYAxisTitle = '销售额';
    vm.chartXAxisLabelFontSize = 12;
    vm.chartYAxisVisible = false;
    vm.chartGridLineStyle = 'dotted';
    vm.chartAxisTick = true;
    vm.chartLegendPosition = 'bottom';
    vm.chartLegendFontSize = 13;
    vm.chartBarRadius = 6;
    await vm.$nextTick();

    expect(vm.spec.widgets[0].style?.chart).toMatchObject({
      xAxis: { title: '月份', labelFontSize: 12, tick: true },
      yAxis: { title: '销售额', show: false, gridStyle: 'dotted', tick: true },
      legendPosition: 'bottom',
      legendFontSize: 13,
      barRadius: 6,
    });

    vm.chartXAxisTitle = '';
    await vm.$nextTick();
    expect(vm.spec.widgets[0].style?.chart?.xAxis?.title).toBeUndefined();
  });

  it('交互页签配置联动目标并为跨数据集预填同名字段关联', async () => {
    vm.spec.datasets = [
      { id: 'ds1', type: 'SQL' },
      { id: 'ds2', type: 'SQL' },
    ];
    (vm as any).datasetData = {
      ds1: { columns: ['month', 'amount'], rows: [{ month: '2025-01', amount: 10 }] },
      ds2: { columns: ['month', 'total'], rows: [{ month: '2025-01', total: 20 }] },
    };
    await vm.$nextTick();

    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();
    vm.widgetCategoryField = 'month';
    vm.widgetValueFields = ['amount'];
    await vm.$nextTick();
    const source = vm.spec.widgets[0];

    vm.addWidget('echarts', 'line');
    await vm.$nextTick();
    const target = vm.spec.widgets[1];
    target.datasetId = 'ds2';
    await vm.$nextTick();

    vm.selectWidget(source.id);
    vm.interactionClickAction = 'linkage';
    vm.interactionTargetIds = [target.id];
    await vm.$nextTick();

    expect(source.interaction?.clickAction).toBe('linkage');
    expect(source.interaction?.targets).toEqual([{ widgetId: target.id, fieldMap: [{ sourceField: 'month', targetField: 'month' }] }]);

    vm.removeLinkageMapping(source.interaction!.targets![0], 0);
    await vm.$nextTick();
    expect(source.interaction?.targets?.[0]?.fieldMap).toEqual([]);

    vm.removeWidget(target.id);
    await vm.$nextTick();
    expect(source.interaction?.targets).toBeUndefined();
  });

  it('同数据集联动目标不写入字段关联', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    (vm as any).datasetData = {
      ds1: { columns: ['month', 'amount'], rows: [{ month: '2025-01', amount: 10 }] },
    };
    await vm.$nextTick();

    vm.addWidget('echarts', 'bar');
    vm.addWidget('echarts', 'line');
    await vm.$nextTick();
    const [source, target] = vm.spec.widgets;

    vm.selectWidget(source.id);
    vm.interactionClickAction = 'linkage';
    vm.interactionTargetIds = [target.id];
    await vm.$nextTick();

    expect(source.interaction?.targets).toEqual([{ widgetId: target.id }]);

    vm.interactionClickAction = 'detail';
    await vm.$nextTick();
    expect(source.interaction?.clickAction).toBeUndefined();
    expect(source.interaction?.targets).toHaveLength(1);
  });

  it('基础配置可开启占总比变换', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();

    vm.chartPercentOfTotal = true;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].encode?.transform).toEqual([{ type: 'percentOfTotal' }]);

    vm.chartPercentOfTotal = false;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].encode?.transform).toBeUndefined();
  });

  it('地图图层开关与字段映射写入 chart.layers', async () => {
    vm.spec.datasets = [
      { id: 'ds1', type: 'SQL' },
      { id: 'ds2', type: 'SQL' },
    ];
    vm.addWidget('echarts', 'map');
    await vm.$nextTick();

    vm.mapScatterEnabled = true;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.layers?.[0]).toMatchObject({ kind: 'effectScatter' });

    vm.mapScatterDatasetId = 'ds2';
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.layers?.[0].datasetId).toBe('ds2');

    vm.mapLinesEnabled = true;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.layers?.some((layer: any) => layer.kind === 'lines')).toBe(true);

    vm.mapLinesEnabled = false;
    await vm.$nextTick();
    expect(vm.spec.widgets[0].chart?.layers?.some((layer: any) => layer.kind === 'lines')).toBe(false);
  });

  it('KPI 样式写入标签、字体、单位与动效', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.addWidget('kpi');
    await vm.$nextTick();

    vm.kpiLabel = '学生总数';
    vm.kpiValueFontSize = 56;
    vm.kpiValueFontFamily = 'number-digital';
    vm.kpiUnitText = '人';
    vm.kpiAnimate = true;
    await vm.$nextTick();

    const kpi = vm.spec.widgets[0].style?.kpi;
    expect(kpi).toMatchObject({
      label: '学生总数',
      animate: true,
      value: { fontSize: 56, fontFamily: 'number-digital' },
      unit: { text: '人' },
    });
  });

  it('像素画布切回标准模式时换算回栅格布局', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.layoutMode = 'screen';
    vm.canvasUnit = 'px';
    vm.addWidget('echarts', 'bar');
    await vm.$nextTick();
    const pixelLayout = { ...vm.spec.widgets[0].layout };
    expect(pixelLayout.w).toBeGreaterThan(24);

    vm.layoutMode = 'standard';
    await vm.$nextTick();

    const gridLayout = vm.spec.widgets[0].layout;
    expect(gridLayout.w).toBeGreaterThanOrEqual(1);
    expect(gridLayout.w).toBeLessThanOrEqual(24);
    expect(gridLayout.x + gridLayout.w).toBeLessThanOrEqual(24);
  });

  it('像素画布允许组件重叠，不做栅格压实', async () => {
    vm.spec.datasets = [{ id: 'ds1', type: 'SQL' }];
    vm.layoutMode = 'screen';
    vm.canvasUnit = 'px';
    vm.addWidget('kpi');
    vm.addWidget('kpi');
    await vm.$nextTick();

    const [first, second] = vm.spec.widgets;
    vm.onLayoutChange(first.id, { x: 100, y: 100, w: 300, h: 200 });
    vm.onLayoutChange(second.id, { x: 100, y: 100, w: 300, h: 200 });

    expect(first.layout).toEqual({ x: 100, y: 100, w: 300, h: 200 });
    expect(second.layout).toEqual({ x: 100, y: 100, w: 300, h: 200 });
  });
});
