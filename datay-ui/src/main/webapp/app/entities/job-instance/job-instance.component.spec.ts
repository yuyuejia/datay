import { type MountingOptions, flushPromises, shallowMount } from '@vue/test-utils';
import sinon, { type SinonStubbedInstance } from 'sinon';
import { vi } from 'vitest';

import JobInstance from './job-instance.vue';
import JobInstanceService from './job-instance.service';
import AlertService from '@/shared/alert/alert.service';

type JobInstanceComponentType = InstanceType<typeof JobInstance>;

const bModalStub = {
  render: () => {},
  methods: {
    hide: () => {},
    show: () => {},
  },
};

describe('Component Tests', () => {
  let alertService: AlertService;

  describe('JobInstance Management Component', () => {
    let jobInstanceServiceStub: SinonStubbedInstance<JobInstanceService>;
    let mountOptions: MountingOptions<JobInstanceComponentType>['global'];

    beforeEach(() => {
      jobInstanceServiceStub = sinon.createStubInstance<JobInstanceService>(JobInstanceService);
      jobInstanceServiceStub.retrieve.resolves({ headers: {} });

      alertService = new AlertService();

      mountOptions = {
        stubs: {
          jhiItemCount: true,
          bPagination: true,
          AppModal: bModalStub as any,
          'font-awesome-icon': true,
          'b-badge': true,
          'jhi-sort-indicator': true,
          'b-button': true,
          'router-link': true,
        },
        provide: {
          alertService,
          jobInstanceService: () => jobInstanceServiceStub,
        },
      };
    });

    describe('Mount', () => {
      it('Should call load all on init', async () => {
        // GIVEN
        jobInstanceServiceStub.retrieve.resolves({ headers: {}, data: [{ id: 123 }] });

        // WHEN
        const wrapper = shallowMount(JobInstance, { global: mountOptions });
        const comp = wrapper.vm;
        await comp.$nextTick();

        // THEN
        expect(jobInstanceServiceStub.retrieve.calledOnce).toBeTruthy();
        expect(comp.jobInstances[0]).toEqual(expect.objectContaining({ id: 123 }));
      });

      it('should use the default create time descending sort', async () => {
        // WHEN
        const wrapper = shallowMount(JobInstance, { global: mountOptions });
        const comp = wrapper.vm;
        await comp.$nextTick();

        // THEN
        expect(jobInstanceServiceStub.retrieve.lastCall.firstArg).toMatchObject({
          sort: ['createTime,desc', 'id'],
        });
      });
    });
    describe('Sync progress', () => {
      const syncLog = [
        '2026-12-09 21:28:00 - [StreamJdbcInput-1] - [INFO] 表 multi_read_source 待读取 50000 行，不超过 splitSize 100000，整表读取\n',
        '2026-12-09 21:28:00 - [StreamJdbcInput-1] - [INFO] 已处理 10000 条记录, table: multi_read_source',
      ].join('');

      it('parses progress for a normal task log', async () => {
        jobInstanceServiceStub.getTaskLog.resolves({
          success: true,
          content: syncLog,
          newOffset: 100,
          hasMore: false,
        });

        const wrapper = shallowMount(JobInstance, { global: mountOptions });
        const comp = wrapper.vm;
        await flushPromises();

        await comp.prepareViewLog({
          jobCode: 'job',
          instanceCode: 'instance',
          type: 'ETL',
          status: 'SUCCESSFUL',
        } as any);
        await flushPromises();

        expect(comp.syncProgress?.available).toBe(true);
        expect(comp.syncProgress?.readRows).toBe(10000);
        expect(comp.syncProgress?.knownTotalRows).toBe(50000);
        expect(comp.syncProgress?.percent).toBe(20);
        expect(comp.logAutoRefresh).toBe(false);

        comp.closeLogDialog();
        expect(comp.syncProgress).toBeNull();
      });

      it('enables auto refresh for a running instance and stops it when closed', async () => {
        jobInstanceServiceStub.getTaskLog.resolves({
          success: true,
          content: syncLog,
          newOffset: 100,
          hasMore: false,
        });
        jobInstanceServiceStub.find.resolves({ id: 'running-instance', status: 'RUNNING' } as any);

        const wrapper = shallowMount(JobInstance, { global: mountOptions });
        const comp = wrapper.vm;
        await flushPromises();

        await comp.prepareViewLog({
          id: 'running-instance',
          jobCode: 'job',
          instanceCode: 'running-instance',
          type: 'ETL',
          status: 'RUNNING',
        } as any);
        await flushPromises();

        expect(comp.logAutoRefresh).toBe(true);

        comp.closeLogDialog();
        expect(comp.logAutoRefresh).toBe(false);
      });

      it('stops auto refresh after the instance reaches a terminal status', async () => {
        vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
        jobInstanceServiceStub.getTaskLog.resolves({
          success: true,
          content: syncLog,
          newOffset: 100,
          hasMore: false,
        });
        jobInstanceServiceStub.find.resolves({ id: 'running-instance', status: 'SUCCESSFUL' } as any);

        const wrapper = shallowMount(JobInstance, { global: mountOptions });
        const comp = wrapper.vm;
        try {
          await flushPromises();
          await comp.prepareViewLog({
            id: 'running-instance',
            jobCode: 'job',
            instanceCode: 'running-instance',
            type: 'ETL',
            status: 'RUNNING',
          } as any);
          await flushPromises();

          expect(comp.logAutoRefresh).toBe(true);

          await vi.advanceTimersByTimeAsync(3000);
          await flushPromises();

          expect(jobInstanceServiceStub.find.called).toBeTruthy();
          expect(comp.logAutoRefresh).toBe(false);
        } finally {
          comp.closeLogDialog();
          vi.useRealTimers();
        }
      });

      it('parses progress for each DAG sub-task log', async () => {
        jobInstanceServiceStub.getSubInstances.resolves([
          {
            jobCode: 'sub-job',
            instanceCode: 'sub-instance',
            type: 'ETL',
            status: 'SUCCESSFUL',
          },
        ]);
        jobInstanceServiceStub.getTaskLog.resolves({
          success: true,
          content: syncLog,
          newOffset: 100,
          hasMore: false,
        });

        const wrapper = shallowMount(JobInstance, { global: mountOptions });
        const comp = wrapper.vm;
        await flushPromises();

        await comp.prepareViewLog({
          jobCode: 'dag-job',
          instanceCode: 'dag-instance',
          type: 'DAG',
          status: 'SUCCESSFUL',
        } as any);
        await flushPromises();

        expect(comp.subTaskLogs).toHaveLength(1);
        expect(comp.subTaskLogs[0].syncProgress?.available).toBe(true);
        expect(comp.subTaskLogs[0].syncProgress?.readRows).toBe(10000);
        expect(comp.subTaskLogs[0].syncProgress?.percent).toBe(20);
        expect(comp.logAutoRefresh).toBe(false);

        comp.closeLogDialog();
        expect(comp.subTaskLogs).toEqual([]);
      });
    });
    describe('Handles', () => {
      let comp: JobInstanceComponentType;

      beforeEach(async () => {
        const wrapper = shallowMount(JobInstance, { global: mountOptions });
        comp = wrapper.vm;
        await comp.$nextTick();
        jobInstanceServiceStub.retrieve.reset();
        jobInstanceServiceStub.retrieve.resolves({ headers: {}, data: [] });
      });

      it('should load a page', async () => {
        // GIVEN
        jobInstanceServiceStub.retrieve.resolves({ headers: {}, data: [{ id: 123 }] });

        // WHEN
        comp.page = 2;
        await comp.$nextTick();

        // THEN
        expect(jobInstanceServiceStub.retrieve.called).toBeTruthy();
        expect(comp.jobInstances[0]).toEqual(expect.objectContaining({ id: 123 }));
      });

      it('should not load a page if the page is the same as the previous page', () => {
        // WHEN
        comp.page = 1;

        // THEN
        expect(jobInstanceServiceStub.retrieve.called).toBeFalsy();
      });

      it('should re-initialize the page', async () => {
        // GIVEN
        comp.page = 2;
        await comp.$nextTick();
        jobInstanceServiceStub.retrieve.reset();
        jobInstanceServiceStub.retrieve.resolves({ headers: {}, data: [{ id: 123 }] });

        // WHEN
        comp.clear();
        await comp.$nextTick();

        // THEN
        expect(comp.page).toEqual(1);
        expect(jobInstanceServiceStub.retrieve.callCount).toEqual(1);
        expect(comp.jobInstances[0]).toEqual(expect.objectContaining({ id: 123 }));
      });

      it('should pass the selected time range to retrieve', async () => {
        // GIVEN
        const start = new Date('2026-12-01T08:00:00');
        const end = new Date('2026-12-02T20:00:00');
        comp.timeRange = [start, end];

        // WHEN
        comp.page = 2;
        await comp.$nextTick();

        // THEN
        expect(jobInstanceServiceStub.retrieve.lastCall.firstArg).toMatchObject({
          startTime: start.getTime(),
          endTime: end.getTime(),
        });
      });

      it('should calculate the sort attribute for a non-id attribute', async () => {
        // WHEN
        comp.propOrder = 'name';
        await comp.$nextTick();

        // THEN
        expect(jobInstanceServiceStub.retrieve.lastCall.firstArg).toMatchObject({
          sort: ['name,desc', 'id'],
        });
      });

      it('Should call delete service on confirmDelete', async () => {
        // GIVEN
        jobInstanceServiceStub.delete.resolves({});

        // WHEN
        comp.prepareRemove({ id: 123 });

        comp.removeJobInstance();
        await comp.$nextTick(); // clear components

        // THEN
        expect(jobInstanceServiceStub.delete.called).toBeTruthy();

        // THEN
        await comp.$nextTick(); // handle component clear watch
        expect(jobInstanceServiceStub.retrieve.callCount).toEqual(1);
      });
    });
  });
});
