import { defineStore } from 'pinia';

import AssetTagService, { type AssetTag } from './asset-tag.service';

const service = new AssetTagService();

interface AssetTagState {
  tags: AssetTag[];
  loading: boolean;
  loaded: boolean;
}

export const useAssetTagStore = defineStore('assetTags', {
  state: (): AssetTagState => ({
    tags: [],
    loading: false,
    loaded: false,
  }),
  actions: {
    async load(force = false) {
      if (this.loaded && !force) {
        return;
      }
      this.loading = true;
      try {
        this.tags = await service.list();
        this.loaded = true;
      } finally {
        this.loading = false;
      }
    },
    async reload() {
      await this.load(true);
    },
    reset() {
      this.tags = [];
      this.loaded = false;
      this.loading = false;
    },
  },
});
