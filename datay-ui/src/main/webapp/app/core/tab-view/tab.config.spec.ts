import { describe, expect, it } from 'vitest';

import { TAB_DEFINITIONS, findTabDefinitionByPath } from './tab.config';

describe('Tab Config', () => {
  it('should register data map as a fixed tab', () => {
    expect(TAB_DEFINITIONS.DataMap).toEqual({
      path: '/data-map',
      title: '数据地图',
      componentName: 'DataMap',
      closable: false,
    });
  });

  it('should register the alert center as a closable tab', () => {
    expect(TAB_DEFINITIONS.AlertCenter).toEqual({
      path: '/alert-center',
      title: '告警中心',
      componentName: 'AlertCenter',
      closable: true,
    });
  });

  it('should resolve the alert center route to its tab definition', () => {
    expect(findTabDefinitionByPath('/alert-center')?.name).toBe('AlertCenter');
  });

  it('should register the cluster management page as a closable tab', () => {
    expect(TAB_DEFINITIONS.ClusterManagement).toEqual({
      path: '/cluster',
      title: '集群管理',
      componentName: 'ClusterManagement',
      closable: true,
    });
    expect(findTabDefinitionByPath('/cluster')?.name).toBe('ClusterManagement');
  });

  it('should register data migration as a closable tab under the integration menu', () => {
    expect(TAB_DEFINITIONS.DataSync).toEqual({
      path: '/data-sync',
      title: '数据迁移',
      componentName: 'DataSync',
      closable: true,
    });
  });

  it('should resolve the data migration route to its tab definition', () => {
    expect(findTabDefinitionByPath('/data-sync')?.name).toBe('DataSync');
  });

  it('should register batch and real-time ETL task tabs', () => {
    expect(TAB_DEFINITIONS.ETLTask).toEqual({
      path: '/etl-task',
      title: '批量任务',
      componentName: 'ETLTask',
      closable: true,
    });
    expect(TAB_DEFINITIONS.ETLTaskRealtime).toEqual({
      path: '/etl-task-realtime',
      title: '实时任务',
      componentName: 'ETLTask',
      closable: true,
    });
  });

  it('should resolve real-time ETL task routes to the real-time tab', () => {
    expect(findTabDefinitionByPath('/etl-task-realtime')?.name).toBe('ETLTaskRealtime');
    expect(findTabDefinitionByPath('/etl-task-realtime/123/design')?.name).toBe('ETLTaskRealtime');
  });
});
