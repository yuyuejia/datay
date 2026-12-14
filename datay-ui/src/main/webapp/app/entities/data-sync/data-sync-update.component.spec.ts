import { vitest } from 'vitest';
import { type MountingOptions, shallowMount } from '@vue/test-utils';
import sinon, { type SinonStubbedInstance } from 'sinon';
import { type RouteLocation } from 'vue-router';

import dayjs from 'dayjs';
import DataSyncUpdate from './data-sync-update.vue';
import DataSyncService from './data-sync.service';
import { DATE_TIME_LONG_FORMAT } from '@/shared/composables/date-format';
import AlertService from '@/shared/alert/alert.service';

type DataSyncUpdateComponentType = InstanceType<typeof DataSyncUpdate>;

let route: Partial<RouteLocation>;
const routerGoMock = vitest.fn();

vitest.mock('vue-router', () => ({
  useRoute: () => route,
  useRouter: () => ({ go: routerGoMock }),
}));

const dataSyncSample = { id: 123, jobName: 'test-job', type: 'FULL_SYNC' };

describe('Component Tests', () => {
  let mountOptions: MountingOptions<DataSyncUpdateComponentType>['global'];
  let alertService: AlertService;

  describe('DataSync Management Update Component', () => {
    let comp: DataSyncUpdateComponentType;
    let dataSyncServiceStub: SinonStubbedInstance<DataSyncService>;

    beforeEach(() => {
      route = {};
      dataSyncServiceStub = sinon.createStubInstance<DataSyncService>(DataSyncService);
      dataSyncServiceStub.retrieve.onFirstCall().resolves(Promise.resolve([]));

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
          dataSyncService: () => dataSyncServiceStub,
        },
      };
    });

    afterEach(() => {
      vitest.resetAllMocks();
    });

    describe('Naming strategy', () => {
      beforeEach(() => {
        const wrapper = shallowMount(DataSyncUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSync = { ...dataSyncSample, namingStrategy: 'SOURCE' };
      });

      it('Should keep mixed-case source table name when strategy is SOURCE', () => {
        comp.updateSelectedTables([{ table: 'OrderDetail' }]);

        expect(comp.selectedTables).toHaveLength(1);
        expect(comp.selectedTables[0].desTableName).toBe('OrderDetail');
      });

      it('Should update target table names when strategy changes', () => {
        comp.updateSelectedTables([{ table: 'OrderDetail' }, { table: 'order_item' }]);

        comp.dataSync.namingStrategy = 'UPPER';
        comp.handleNamingStrategyChange();
        expect(comp.selectedTables.map(row => row.desTableName)).toEqual(['ORDERDETAIL', 'ORDER_ITEM']);

        comp.dataSync.namingStrategy = 'LOWER';
        comp.handleNamingStrategyChange();
        expect(comp.selectedTables.map(row => row.desTableName)).toEqual(['orderdetail', 'order_item']);

        comp.dataSync.namingStrategy = 'SOURCE';
        comp.handleNamingStrategyChange();
        expect(comp.selectedTables.map(row => row.desTableName)).toEqual(['OrderDetail', 'order_item']);
      });

      it('Should keep a loaded auto-generated target following the source when strategy changes', () => {
        comp.dataSync.namingStrategy = 'UPPER';
        comp.updateSelectedTables([{ table: 'orders', desTableName: 'ORDERS' }]);

        expect(comp.selectedTables[0].desTableName).toBe('ORDERS');

        comp.dataSync.namingStrategy = 'SOURCE';
        comp.handleNamingStrategyChange();
        expect(comp.selectedTables[0].desTableName).toBe('orders');
      });

      it('Should apply strategy to a manually entered target table name', () => {
        comp.updateSelectedTables([{ table: 'orders' }]);
        const row = comp.selectedTables[0];

        comp.handleTargetTableNameChange(row, 'MyOrders');
        expect(row.desTableName).toBe('MyOrders');

        comp.dataSync.namingStrategy = 'UPPER';
        comp.handleNamingStrategyChange();
        expect(row.desTableName).toBe('MYORDERS');

        comp.dataSync.namingStrategy = 'LOWER';
        comp.handleNamingStrategyChange();
        expect(row.desTableName).toBe('myorders');

        comp.dataSync.namingStrategy = 'SOURCE';
        comp.handleNamingStrategyChange();
        expect(row.desTableName).toBe('MyOrders');
      });

      it('Should save manually entered mixed-case target table name when strategy is SOURCE', async () => {
        dataSyncServiceStub.create.resolves({});
        comp.dataSync = { jobName: 'test-job', type: 'FULL_SYNC', namingStrategy: 'SOURCE' };
        comp.updateSelectedTables([{ table: 'orders' }]);
        comp.handleTargetTableNameChange(comp.selectedTables[0], 'MyOrders');

        comp.save();
        await comp.$nextTick();

        const saved = dataSyncServiceStub.create.firstCall.args[0];
        expect(saved.selectedTables[0].desTableName).toBe('MyOrders');
      });

      it('Should save partition column into columeConfig', async () => {
        dataSyncServiceStub.create.resolves({});
        comp.dataSync = { jobName: 'test-job', type: 'FULL_SYNC', namingStrategy: 'SOURCE' };
        comp.updateSelectedTables([{ table: 'orders' }]);
        comp.selectedTables[0].partitionColumn = 'update_time';

        comp.save();
        await comp.$nextTick();

        const saved = dataSyncServiceStub.create.firstCall.args[0];
        const tableConfig = JSON.parse(saved.selectedTables[0].columeConfig);
        expect(tableConfig.partitionColumn).toBe('update_time');
      });

      it('Should omit partition column from columeConfig when not configured', async () => {
        dataSyncServiceStub.create.resolves({});
        comp.dataSync = { jobName: 'test-job', type: 'FULL_SYNC', namingStrategy: 'SOURCE' };
        comp.updateSelectedTables([{ table: 'orders' }]);

        comp.save();
        await comp.$nextTick();

        const saved = dataSyncServiceStub.create.firstCall.args[0];
        const tableConfig = JSON.parse(saved.selectedTables[0].columeConfig);
        expect(tableConfig).not.toHaveProperty('partitionColumn');
      });

      it('Should parse partition column from existing table config', () => {
        comp.updateSelectedTables([
          { table: 'orders', columeConfig: JSON.stringify({ partitionColumn: 'created_at', fieldMapping: [], dbOptions: {} }) },
        ]);

        expect(comp.selectedTables[0].partitionColumn).toBe('created_at');
      });
    });

    describe('load', () => {
      beforeEach(() => {
        const wrapper = shallowMount(DataSyncUpdate, { global: mountOptions });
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
        const wrapper = shallowMount(DataSyncUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSync = dataSyncSample;
        dataSyncServiceStub.update.resolves(dataSyncSample);

        // WHEN
        comp.save();
        await comp.$nextTick();

        // THEN
        expect(dataSyncServiceStub.update.calledWith(dataSyncSample)).toBeTruthy();
        expect(comp.isSaving).toEqual(false);
      });

      it('Should call create service on save for new entity', async () => {
        // GIVEN
        const entity = { jobName: 'test-job', type: 'FULL_SYNC' };
        dataSyncServiceStub.create.resolves(entity);
        const wrapper = shallowMount(DataSyncUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSync = entity;

        // WHEN
        comp.save();
        await comp.$nextTick();

        // THEN
        expect(dataSyncServiceStub.create.calledWith(entity)).toBeTruthy();
        expect(entity.readParallelism).toEqual(1);
        expect(entity.writeParallelism).toEqual(1);
        expect(comp.isSaving).toEqual(false);
      });

      it('Should not call create service when job name is empty', async () => {
        // GIVEN
        const entity = { jobName: '   ', type: 'FULL_SYNC' };
        const wrapper = shallowMount(DataSyncUpdate, { global: mountOptions });
        comp = wrapper.vm;
        comp.dataSync = entity;

        // WHEN
        comp.save();
        await comp.$nextTick();

        // THEN
        expect(dataSyncServiceStub.create.called).toBeFalsy();
        expect(comp.isSaving).toEqual(false);
      });
    });

    describe('Before route enter', () => {
      it('Should retrieve data', async () => {
        // GIVEN
        dataSyncServiceStub.find.resolves(dataSyncSample);
        dataSyncServiceStub.retrieve.resolves([dataSyncSample]);

        // WHEN
        route = {
          params: {
            dataSyncId: `${dataSyncSample.id}`,
          },
        };
        const wrapper = shallowMount(DataSyncUpdate, { global: mountOptions });
        comp = wrapper.vm;
        await comp.$nextTick();

        // THEN
        expect(comp.dataSync).toMatchObject(dataSyncSample);
      });
    });

    describe('Previous state', () => {
      it('Should go previous state', async () => {
        dataSyncServiceStub.find.resolves(dataSyncSample);
        const wrapper = shallowMount(DataSyncUpdate, { global: mountOptions });
        comp = wrapper.vm;
        await comp.$nextTick();

        comp.previousState();
        await comp.$nextTick();

        expect(routerGoMock).toHaveBeenCalledWith(-1);
      });
    });
  });
});
