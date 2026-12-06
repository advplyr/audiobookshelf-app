import { registerPlugin, WebPlugin } from '@capacitor/core';

class AbsDownloaderWeb extends WebPlugin {
  constructor() {
    super()
  }

  async retryDownloadItem() {
    return { error: 'Not supported on web' }
  }

  async cancelDownloadItem() {
    return { error: 'Not supported on web' }
  }
}

const AbsDownloader = registerPlugin('AbsDownloader', {
  web: () => new AbsDownloaderWeb()
})

export { AbsDownloader }