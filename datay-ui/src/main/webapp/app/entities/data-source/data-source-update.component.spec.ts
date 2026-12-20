import { vitest } from 'vitest';
import { type MountingOptions, flushPromises, shallowMount } from '@vue/test-utils';
import sinon, { type SinonStubbedInstance } from 'sinon';
import { type RouteLocation } from 'vue-router';

import dayjs from 'dayjs';
import DataSourceUpdate from './data-source-update.vue';
import DataSourceService from './data-source.service';
import { DATE_TIME_LONG_FORMAT } from '@/shared/composables/date-format';
import AlertService from '@/shared/alert/alert.service';

type DataSourceUpdateComponentType = InstanceType<typeof DataSourceUpdate>;

let route: Partial<RouteLocation>;
const routerGoMock = vitest.fn();

vitest.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => ({ go: routerGoMock }),
}));

const dataSourceSample = { id: 123 };

describe('Component Tests', () => {
  let mountOptions: MountingOptions<DataSourceUpdateComponentType>['global'];
  let alertService: AlertService;

  describe('DataSource Management Update Component', () => {
    let comp: DataSourceUpdateComponentType;
    let dataSourceServiceStub: SinonStubbedInstance<DataSourceService>;

    beforeEach(() => {
      route = {};
      dataSourceServiceStub = sinon.createStubInstance<DataSourceService>(DataSourceService);
      dataSourceServiceStub.retrieve.onFirstCall().resolves(Promise.resolve([]));

      alertService = new AlertService();

      mountOptions = {
        stubs: {
          'font-awesome-icon': true,
          'b-input-group': true,
          'b-input-group-prepend': true,
          'b-form-datepicker': true,
          'b-form-input': true,
        },
        provide: {
          alertService,
          dataSourceService: () => dataSourceServiceStub,
        },
      };
    });

    afterEach(() => {
      vitest.resetAllMocks();
    });

    describe('load', () => {
      beforeEach(() => {
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
      });
      it('Should convert date from string', () => {
        // GIVEN
        const date = new Date('2019-10-15T11:42:02Z');

        // WHEN
        const convertedDate = comp.convertDateTimeFromServer(date);

        // THEN
        expect(convertedDate).toEqual(dayjs(date).format(DATE_TIME_LONG_FORMAT));
      });

      it('Should not convert date if date is not present', () => {
        expect(comp.convertDateTimeFromServer(null)).toBeNull();
      });
    });

    describe('save', () => {
      it('Should call update service on save for existing entity', async () => {
        // GIVEN
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = dataSourceSample;
        dataSourceServiceStub.update.resolves(dataSourceSample);

        // WHEN
        comp.save();
        await comp.$nextTick();

        // THEN
        expect(dataSourceServiceStub.update.calledWith(dataSourceSample)).toBeTruthy();
        expect(comp.isSaving).toEqual(false);
      });

      it('Should call create service on save for new entity', async () => {
        // GIVEN
        const entity = {};
        dataSourceServiceStub.create.resolves(entity);
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = entity;

        // WHEN
        comp.save();
        await comp.$nextTick();

        // THEN
        expect(dataSourceServiceStub.create.calledWith(entity)).toBeTruthy();
        expect(comp.isSaving).toEqual(false);
      });
    });

    describe('Before route enter', () => {
      it('Should retrieve data', async () => {
        // GIVEN
        dataSourceServiceStub.find.resolves(dataSourceSample);
        dataSourceServiceStub.retrieve.resolves([dataSourceSample]);

        // WHEN
        route = {
          params: {
            dataSourceId: `${dataSourceSample.id}`,
          },
        };
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        await comp.$nextTick();

        // THEN
        expect(comp.dataSource).toMatchObject(dataSourceSample);
      });
    });

    describe('Previous state', () => {
      it('Should go previous state', async () => {
        dataSourceServiceStub.find.resolves(dataSourceSample);
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        await comp.$nextTick();

        comp.previousState();
        await comp.$nextTick();

        expect(routerGoMock).toHaveBeenCalledWith(-1);
      });
    });

    describe('Test connection', () => {
      it('Should show detailed reason when test fails', async () => {
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = {
          type: 'MYSQL',
          url: 'jdbc:mysql://127.0.0.1:3306/demo',
          hostname: '127.0.0.1',
          port: '3306',
          database: 'demo',
          username: 'root',
        };
        const message = '连接测试失败：Connection refused（请检查端口是否开放、数据库服务是否已启动）';
        dataSourceServiceStub.testConnection.resolves({ success: false, message });
        const showErrorDetail = vitest.spyOn(alertService, 'showErrorDetail');

        await comp.testConnection();

        expect(showErrorDetail).toHaveBeenCalledWith('连接测试失败', message);
        expect(comp.isTestingConnection).toEqual(false);
      });
    });

    describe('Custom url sync', () => {
      it('Should sync host and port from custom Redis url before testing connection', async () => {
        // GIVEN
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = {
          type: 'REDIS',
          connectionMode: 'custom',
          url: 'redis://redis.internal:16379/2',
          hostname: '127.0.0.1',
          port: '6379',
        };
        comp.onTypeChange();
        dataSourceServiceStub.testConnection.resolves({ success: true, message: '连接测试成功' });

        // WHEN
        await comp.testConnection();

        // THEN
        expect(dataSourceServiceStub.testConnection.calledOnce).toBeTruthy();
        const submitted = dataSourceServiceStub.testConnection.firstCall.args[0];
        expect(submitted.url).toEqual('redis://redis.internal:16379/2');
        expect(submitted.hostname).toEqual('redis.internal');
        expect(submitted.port).toEqual('16379');
      });

      it('Should clear stale standalone port when custom Redis url omits port', async () => {
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = {
          type: 'REDIS',
          connectionMode: 'custom',
          url: 'redis://redis.internal/2',
          hostname: '127.0.0.1',
          port: '6379',
        };
        comp.onTypeChange();
        dataSourceServiceStub.testConnection.resolves({ success: true, message: '连接测试成功' });

        await comp.testConnection();

        const submitted = dataSourceServiceStub.testConnection.firstCall.args[0];
        expect(submitted.url).toEqual('redis://redis.internal/2');
        expect(submitted.hostname).toEqual('redis.internal');
        expect(submitted.port).toEqual('');
      });
    });

    describe('Connection mode URL preservation', () => {
      it('Should preserve quack url and parse host/port when editing', async () => {
        dataSourceServiceStub.find.resolves({
          id: '1',
          name: 'quack-ds',
          type: 'DUCKDB',
          connectionMode: 'custom',
          url: 'quack:remote.example:9494',
          hostname: 'stale-host',
          port: '1234',
        });
        route = { params: { dataSourceId: '1' } };
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        await flushPromises();
        dataSourceServiceStub.testConnection.resolves({ success: true, message: '连接测试成功' });

        await comp.testConnection();

        const submitted = dataSourceServiceStub.testConnection.firstCall.args[0];
        expect(submitted.url).toEqual('quack:remote.example:9494');
        expect(submitted.hostname).toEqual('remote.example');
        expect(submitted.port).toEqual('9494');
      });

      it('Should rebuild DuckDB file url when the file path input emits a string', async () => {
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = {
          type: 'DUCKDB',
          connectionMode: 'custom',
          url: 'jdbc:duckdb:',
        };
        comp.onTypeChange();

        comp.filePath = './data/ecommerce_e2e_dw.duckdb';
        // Element Plus el-input 的 input 事件参数是字符串，不是 DOM Event。
        comp.updateUrl('./data/ecommerce_e2e_dw.duckdb');

        expect(comp.dataSource.url).toEqual('jdbc:duckdb:./data/ecommerce_e2e_dw.duckdb');
      });

      it('Should preserve custom Polaris url when editing and testing', async () => {
        dataSourceServiceStub.find.resolves({
          id: '1',
          name: 'polaris-ds',
          type: 'POLARIS',
          connectionMode: 'custom',
          url: 'polaris://polaris.example.com:8181/warehouse',
          hostname: 'stale-host',
          port: '1234',
          database: 'old-warehouse',
          username: 'client',
          password: 'secret',
        });
        route = { params: { dataSourceId: '1' } };
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        await flushPromises();
        dataSourceServiceStub.testConnection.resolves({ success: true, message: '连接测试成功' });

        await comp.testConnection();

        const submitted = dataSourceServiceStub.testConnection.firstCall.args[0];
        expect(submitted.url).toEqual('polaris://polaris.example.com:8181/warehouse');
        expect(submitted.hostname).toEqual('polaris.example.com');
        expect(submitted.port).toEqual('8181');
        expect(submitted.database).toEqual('warehouse');
      });

      it('Should keep schemaName when saving Milvus datasource', async () => {
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = {
          id: '1',
          type: 'MILVUS',
          url: 'milvus://127.0.0.1:19530',
          hostname: '127.0.0.1',
          port: '19530',
          schemaName: 'my_db',
        };
        comp.onTypeChange();
        dataSourceServiceStub.update.resolves(comp.dataSource);

        comp.save();
        await comp.$nextTick();

        const submitted = dataSourceServiceStub.update.firstCall.args[0];
        expect(submitted.schemaName).toEqual('my_db');
      });

      it('Should clear stale fields when switching datasource type', async () => {
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = {
          type: 'MYSQL',
          url: 'jdbc:mysql://old-host:3306/old_db',
          hostname: 'old-host',
          port: '3306',
          database: 'old_db',
        };
        comp.onTypeChange();

        comp.dataSource.type = 'REDIS';
        comp.onTypeChange();

        expect(comp.dataSource.hostname).toEqual('');
        expect(comp.dataSource.port).toEqual('6379');
        expect(comp.dataSource.database).toEqual('');
        expect(comp.dataSource.url).not.toContain('mysql');
      });
    });

    describe('Url mode switch', () => {
      it('Should preserve the custom url when switching to simple and back to custom', async () => {
        // GIVEN
        const wrapper = shallowMount(DataSourceUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSource = {
          type: 'MYSQL',
          url: 'jdbc:mysql://custom-host:3307/customdb?useSSL=false',
          hostname: '127.0.0.1',
          port: '3306',
          database: 'demo',
        };
        await comp.$nextTick();
        const customUrl = comp.dataSource.url;

        // WHEN switch to simple mode
        comp.onUrlModeChange('simple');
        await comp.$nextTick();
        // THEN the url is regenerated from the simple fields
        expect(comp.dataSource.url).not.toEqual(customUrl);

        // WHEN switch back to custom mode
        comp.onUrlModeChange('custom');
        await comp.$nextTick();
        // THEN the custom url is restored
        expect(comp.dataSource.url).toEqual(customUrl);
      });
    });
  });
});
