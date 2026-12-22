import { shallowMount } from '@vue/test-utils';
import sinon, { type SinonStubbedInstance } from 'sinon';

import DataSourceModal from './data-source-modal.vue';
import DataSourceService from './data-source.service';
import { findDbType } from './db-types';
import AlertService from '@/shared/alert/alert.service';

describe('DataSourceModal Component', () => {
  let dataSourceServiceStub: SinonStubbedInstance<DataSourceService>;
  let alertService: AlertService;

  beforeEach(() => {
    dataSourceServiceStub = sinon.createStubInstance<DataSourceService>(DataSourceService);
    alertService = new AlertService();
  });

  afterEach(() => {
    sinon.restore();
  });

  it('Should rebuild DuckDB file url when the file path input emits a string', () => {
    const wrapper = shallowMount(DataSourceModal, {
      props: { show: false },
      global: {
        stubs: {
          'font-awesome-icon': true,
          'app-modal': true,
        },
        provide: {
          alertService,
          dataSourceService: () => dataSourceServiceStub,
        },
      },
    });
    const comp = wrapper.vm;

    comp.selectDbType(findDbType('DUCKDB')!);
    comp.filePath = './data/ecommerce_e2e_dw.duckdb';
    // Element Plus el-input 的 input 事件参数是字符串，不是 DOM Event。
    comp.updateUrl('./data/ecommerce_e2e_dw.duckdb');

    expect(comp.dataSource.url).toEqual('jdbc:duckdb:./data/ecommerce_e2e_dw.duckdb');
  });

  it('Should default InfluxDB to the latest version when selecting the type', () => {
    const wrapper = shallowMount(DataSourceModal, {
      props: { show: false },
      global: {
        stubs: {
          'font-awesome-icon': true,
          'app-modal': true,
        },
        provide: {
          alertService,
          dataSourceService: () => dataSourceServiceStub,
        },
      },
    });
    const comp = wrapper.vm;

    comp.selectDbType(findDbType('INFLUXDB')!);

    expect(comp.dataSource.version).toEqual('3.x');
    expect(comp.selectedDbType?.showVersionSelector).toBe(true);
  });
});
