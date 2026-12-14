import { registerPlugin } from '@capacitor/core'

const AbsSpeechify = registerPlugin('AbsSpeechify')

const SUPPORTED_EXTS = ['.epub', '.pdf']

function canOpenInSpeechify(ebookFile) {
  const ext = ebookFile?.metadata?.ext || `.${ebookFile?.ebookFormat || ''}`
  return SUPPORTED_EXTS.includes(ext.toLowerCase())
}

// vm: the calling component. ebookFile: an on-device ebook (has contentUrl) or a server library file.
async function openInSpeechify(vm, libraryItemId, ebookFile) {
  const ext = ebookFile.metadata?.ext || `.${ebookFile.ebookFormat}`
  const filename = ebookFile.metadata?.filename || `ebook${ext}`
  const options = { filename }

  vm.$toast.info(`Opening ${filename} in Speechify...`)
  try {
    if (ebookFile.contentUrl) {
      options.contentUrl = ebookFile.contentUrl
    } else {
      // Refreshes an expired access token before the native download uses it
      await vm.$nativeHttp.get('/api/me')
      options.url = `${vm.$store.getters['user/getServerAddress']}/api/items/${libraryItemId}/ebook/${ebookFile.ino}`
      options.token = vm.$store.getters['user/getToken']
    }
    await AbsSpeechify.open(options)
  } catch (error) {
    console.error('Failed to open in Speechify', error)
    vm.$toast.error(error.message || 'Could not open in Speechify')
  }
}

export { AbsSpeechify, canOpenInSpeechify, openInSpeechify }
