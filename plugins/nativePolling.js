import { CapacitorHttp } from '@capacitor/core'
import { Polling } from 'engine.io-client/build/esm/transports/polling.js'
import { mergeHeaders, shouldDisableRedirects } from '@/utils/customHeaders'

// socket.io long-polling over CapacitorHttp, to send custom headers
class NativePolling extends Polling {
  doPoll() {
    if (this.readyState === 'closed') return

    CapacitorHttp.get({
      url: this.uri(),
      headers: mergeHeaders(this.opts.extraHeaders, { Accept: '*/*' }),
      disableRedirects: shouldDisableRedirects(this.opts.extraHeaders),
      readTimeout: 60000,
      responseType: 'text'
    })
      .then((res) => {
        if (this.readyState === 'closed') return
        if (res.status !== 200) {
          this.onError('poll failed', res.status)
          return
        }
        const data = typeof res.data === 'string' ? res.data : JSON.stringify(res.data)
        this.onData(data)
      })
      .catch((err) => {
        this.onError('poll error', err?.message || 'unknown')
      })
  }

  doWrite(data, fn) {
    CapacitorHttp.post({
      url: this.uri(),
      headers: mergeHeaders(this.opts.extraHeaders, { 'Content-Type': 'text/plain;charset=UTF-8' }),
      disableRedirects: shouldDisableRedirects(this.opts.extraHeaders),
      data,
      responseType: 'text'
    })
      .then((res) => {
        if (res.status !== 200) {
          this.onError('write failed', res.status)
          return
        }
        fn()
      })
      .catch((err) => {
        this.onError('write error', err?.message || 'unknown')
      })
  }
}

export default NativePolling
