import { type Ref, computed, defineComponent, inject, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import DataSourceService from './data-source.service';
import { findDbType } from './db-types';
import { useDateFormat } from '@/shared/composables';
import { type IDataSource } from '@/shared/model/data-source.model';
import { useAlertService } from '@/shared/alert/alert.service';

import DataSourceModal from './data-source-modal.vue';

export default defineComponent({
  name: 'DataSourceDetails',
  components: { DataSourceModal },
  setup() {
    const dateFormat = useDateFormat();
    const dataSourceService = inject('dataSourceService', () => new DataSourceService());
    const alertService = inject('alertService', () => useAlertService(), true);

    const route = useRoute();
    const router = useRouter();

    const previousState = () => router.go(-1);
    const dataSource: Ref<IDataSource> = ref({});

    // 通过类型元数据判断是否需要账号密码（DuckDB / DuckLake / SQLite 等本地文件类型无需凭证）
    const requiresCredentials = computed(() => findDbType(dataSource.value.type)?.credentials !== false);

    const retrieveDataSource = async dataSourceId => {
      try {
        const res = await dataSourceService().find(dataSourceId);
        dataSource.value = res;
      } catch (error) {
        alertService.showHttpError(error.response);
      }
    };

    if (route.params?.dataSourceId) {
      retrieveDataSource(route.params.dataSourceId);
    }

    const modalShow = ref(false);

    const openEditModal = () => {
      modalShow.value = true;
    };

    const onModalSaved = () => {
      if (dataSource.value.id) {
        retrieveDataSource(dataSource.value.id);
      }
    };

    const typeLabel = (type?: string | null): string => {
      return findDbType(type)?.name ?? (type ? type.toUpperCase() : '');
    };

    return {
      ...dateFormat,
      alertService,
      dataSource,
      previousState,
      requiresCredentials,
      typeLabel,
      modalShow,
      openEditModal,
      onModalSaved,
    };
  },
});
