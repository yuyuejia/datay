import { type MountingOptions, flushPromises, shallowMount } from '@vue/test-utils';
import sinon, { type SinonStubbedInstance } from 'sinon';

import DataApi from './data-api.vue';
import DataApiService from './data-api.service';
import DataSourceService from '@/entities/data-source/data-source.service';
import ETLTaskDirectoryService from '@/entities/etl-task/etl-task-directory.service';
import AlertService from '@/shared/alert/alert.service';

type DataApiComponentType = InstanceType<typeof DataApi>;

const bModalStub = {
  render: () => {},
  methods: {
    hide: () => {},
    show: () => {},
  },
};

describe('Component Tests', () => {
  let alertService: AlertService;

  describe('DataApi Management Component', () => {
    let dataApiServiceStub: SinonStubbedInstance<DataApiService>;
    let dataSourceServiceStub: SinonStubbedInstance<DataSourceService>;
    let etlTaskDirectoryServiceStub: SinonStubbedInstance<ETLTaskDirectoryService>;
    let mountOptions: MountingOptions<DataApiComponentType>['global'];

    beforeEach(() => {
      dataApiServiceStub = sinon.createStubInstance<DataApiService>(DataApiService);
      dataApiServiceStub.retrieve.resolves({ headers: {}, data: [] });
      dataSourceServiceStub = sinon.createStubInstance<DataSourceService>(DataSourceService);
      dataSourceServiceStub.retrieve.resolves({ data: [] });
      etlTaskDirectoryServiceStub = sinon.createStubInstance<ETLTaskDirectoryService>(ETLTaskDirectoryService);
      etlTaskDirectoryServiceStub.retrieve.resolves({ data: [] });

      alertService = new AlertService();

      mountOptions = {
        stubs: {
          jhiItemCount: true,
          bPagination: true,
          AppModal: bModalStub as any,
          'font-awesome-icon': true,
          'router-link': true,
          'el-table': true,
          'el-table-column': true,
          'el-tag': true,
          'el-button': true,
        },
        provide: {
          alertService,
          dataApiService: () => dataApiServiceStub,
          dataSourceService: () => dataSourceServiceStub,
          etlTaskDirectoryService: () => etlTaskDirectoryServiceStub,
        },
      };
    });

    describe('Mount', () => {
      it('Should call load all on init', async () => {
        // GIVEN
        dataApiServiceStub.retrieve.resolves({ headers: {}, data: [{ id: 123, code: 'order_query' }] });

        // WHEN
        const wrapper = shallowMount(DataApi, { global: mountOptions });
        const comp = wrapper.vm;
        await flushPromises();

        // THEN
        expect(dataApiServiceStub.retrieve.calledOnce).toBeTruthy();
        expect(comp.dataApis[0]).toEqual(expect.objectContaining({ id: 123 }));
      });
    });

    describe('Handles', () => {
      let comp: DataApiComponentType;

      beforeEach(async () => {
        const wrapper = shallowMount(DataApi, { global: mountOptions });
        comp = wrapper.vm;
        await flushPromises();
        dataApiServiceStub.retrieve.reset();
        dataApiServiceStub.retrieve.resolves({ headers: {}, data: [] });
      });

      it('Should call delete service on confirmDelete', async () => {
        // GIVEN
        dataApiServiceStub.delete.resolves({});

        // WHEN
        comp.prepareRemove({ id: 123 });
        comp.removeDataApi();
        await comp.$nextTick();

        // THEN
        expect(dataApiServiceStub.delete.called).toBeTruthy();
      });

      it('should export the API document', async () => {
        const blob = new Blob(['# order query'], { type: 'text/markdown' });
        dataApiServiceStub.exportDocument.resolves({ blob, filename: 'order_query-api.md' });
        const originalCreateObjectURL = window.URL.createObjectURL;
        const originalRevokeObjectURL = window.URL.revokeObjectURL;
        const createObjectURL = sinon.stub().returns('blob:test');
        const revokeObjectURL = sinon.stub();
        window.URL.createObjectURL = createObjectURL as any;
        window.URL.revokeObjectURL = revokeObjectURL as any;
        const click = sinon.stub(HTMLAnchorElement.prototype, 'click');

        try {
          await comp.exportDoc({ id: 'api-1', code: 'order_query' }, 'markdown');

          expect(dataApiServiceStub.exportDocument.calledWith('api-1', 'markdown')).toBeTruthy();
          expect(createObjectURL.calledOnce).toBeTruthy();
          expect(revokeObjectURL.calledOnce).toBeTruthy();
          expect(click.calledOnce).toBeTruthy();
        } finally {
          window.URL.createObjectURL = originalCreateObjectURL;
          window.URL.revokeObjectURL = originalRevokeObjectURL;
          click.restore();
        }
      });

      it('should pass the selected directory when filtering services', async () => {
        // GIVEN
        dataApiServiceStub.retrieve.resolves({ headers: {}, data: [] });

        // WHEN
        comp.selectedDirectoryId = 'dir-1';
        await flushPromises();
        await comp.$nextTick();

        // THEN
        expect(dataApiServiceStub.retrieve.lastCall.firstArg).toMatchObject({
          directoryId: 'dir-1',
        });
      });
    });
  });
});
