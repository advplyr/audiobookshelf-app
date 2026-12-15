<template>
  <div class="w-full h-full py-6 px-4 overflow-y-auto">
    <p class="mb-4 text-base text-fg">{{ $strings.HeaderDownloads }} ({{ downloadItemParts.length }})</p>

    <p v-if="waitingForNetwork" class="mb-4 text-sm text-warning">{{ $strings.MessageDownloadWaitingForNetwork }}</p>
    <p v-else-if="retrying" class="mb-4 text-sm text-warning">{{ $strings.MessageDownloadRetrying }}</p>

    <div v-if="!downloadItemParts.length" class="py-6 text-center text-lg">No download item parts</div>
    <template v-for="downloadItem in downloadItems">
      <div :key="downloadItem.id" class="w-full mb-6">
        <div class="flex items-center mb-3">
          <div class="flex-grow min-w-0 pr-2">
            <p class="font-semibold truncate">{{ downloadItem.itemTitle }}</p>
            <p v-if="isFailed(downloadItem)" class="text-sm text-error">{{ $strings.MessageDownloadFailed }}</p>
          </div>
          <template v-if="isAndroid">
            <ui-btn v-if="isFailed(downloadItem)" small color="primary" class="mx-1" :disabled="!!processingIds[downloadItem.id]" @click="retryClick(downloadItem)">{{ $strings.ButtonRetry }}</ui-btn>
            <ui-btn small color="error" class="mx-1" :disabled="!!processingIds[downloadItem.id]" @click="removeClick(downloadItem)">{{ isFailed(downloadItem) ? $strings.ButtonRemove : $strings.ButtonCancel }}</ui-btn>
          </template>
        </div>

        <template v-for="(itemPart, num) in downloadItem.downloadItemParts">
          <div :key="`${itemPart.downloadItemId}-${itemPart.id}`" class="w-full">
            <div class="flex">
              <div class="w-14">
                <span v-if="itemPart.completed" class="material-symbols text-success">check_circle</span>
                <span v-else-if="itemPart.failed" class="material-symbols text-error">error</span>
                <span v-else class="font-semibold text-fg">{{ Math.round(itemPart.progress) }}%</span>
              </div>
              <div class="flex-grow px-2">
                <p class="break-all">{{ itemPart.filename }}</p>
                <p v-if="itemPart.failed && !itemPart.completed" class="text-xs text-error">{{ $strings.LabelFailed }} ({{ Math.round(itemPart.progress) }}%)</p>
              </div>
            </div>

            <div v-if="num + 1 < downloadItem.downloadItemParts.length" class="flex border-t border-border my-3" />
          </div>
        </template>
      </div>
    </template>
  </div>
</template>

<script>
import { Dialog } from '@capacitor/dialog'
import { AbsDownloader } from '@/plugins/capacitor'
import cellularPermissionHelpers from '@/mixins/cellularPermissionHelpers'

export default {
  mixins: [cellularPermissionHelpers],
  data() {
    return {
      processingIds: {}
    }
  },
  computed: {
    downloadItems() {
      return this.$store.state.globals.itemDownloads
    },
    downloadItemParts() {
      let parts = []
      this.downloadItems.forEach((di) => parts.push(...di.downloadItemParts))
      return parts
    },
    waitingForNetwork() {
      return this.$store.state.globals.downloadsWaitingForNetwork
    },
    retrying() {
      return this.$store.state.globals.downloadsRetrying
    },
    isAndroid() {
      return this.$platform === 'android'
    }
  },
  methods: {
    isFailed(downloadItem) {
      return this.$store.getters['globals/isDownloadItemFailed'](downloadItem)
    },
    async retryClick(downloadItem) {
      if (!(await this.checkCellularPermission('download'))) return
      this.$set(this.processingIds, downloadItem.id, true)
      try {
        const res = await AbsDownloader.retryDownloadItem({ downloadItemId: downloadItem.id })
        if (res?.error) this.$toast.error(res.error)
      } finally {
        this.$delete(this.processingIds, downloadItem.id)
      }
    },
    async removeClick(downloadItem) {
      if (!this.isFailed(downloadItem)) {
        const { value } = await Dialog.confirm({
          title: this.$strings.HeaderConfirm,
          message: `${this.$strings.ButtonCancel} "${downloadItem.itemTitle}"?`
        })
        if (!value) return
      }
      this.$set(this.processingIds, downloadItem.id, true)
      const res = await AbsDownloader.cancelDownloadItem({ downloadItemId: downloadItem.id })
      this.$delete(this.processingIds, downloadItem.id)
      if (res?.error) this.$toast.error(res.error)
      else this.$store.commit('globals/removeItemDownload', downloadItem.id)
    }
  },
  mounted() {},
  beforeDestroy() {}
}
</script>
