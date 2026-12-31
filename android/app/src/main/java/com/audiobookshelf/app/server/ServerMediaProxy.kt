package com.audiobookshelf.app.server

import android.net.Uri
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.audiobookshelf.app.device.DeviceManager
import com.getcapacitor.Bridge
import com.getcapacitor.BridgeWebViewClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** Capacitor's WebView client, also serving `http://localhost/_abs_server_/...` from the active server */
class ServerMediaProxyClient(bridge: Bridge) : BridgeWebViewClient(bridge) {
  override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
    val url = request.url
    val isProxyRequest = url.scheme == "http" && url.host == "localhost" && url.port == -1 &&
            url.encodedPath?.startsWith("${ServerMediaProxy.PREFIX}/") == true
    return if (isProxyRequest) ServerMediaProxy.handle(request) else super.shouldInterceptRequest(view, request)
  }
}

object ServerMediaProxy {
  const val PREFIX = "/_abs_server_"
  private const val TAG = "ServerMediaProxy"

  private val KEPT_RESPONSE_HEADERS = listOf("Content-Length", "Cache-Control", "ETag")

  private val client = OkHttpClient.Builder()
          .addNetworkInterceptor(CustomHeadersInterceptor())
          .connectTimeout(30, TimeUnit.SECONDS)
          .readTimeout(60, TimeUnit.SECONDS)
          .writeTimeout(60, TimeUnit.SECONDS)
          .build()

  fun handle(request: WebResourceRequest): WebResourceResponse {
    val method = request.method
    if (method != "GET" && method != "HEAD") return errorResponse(405, "Method Not Allowed")
    val config = DeviceManager.serverConnectionConfig ?: return errorResponse(502, "Bad Gateway")
    val target = targetUrl(config.address, request.url) ?: return errorResponse(400, "Bad Request")

    return try {
      val builder = Request.Builder()
              .url(target)
              .header("Authorization", "Bearer ${config.token}")
              .forServerConnection(config)
      if (method == "HEAD") builder.head() else builder.get()
      val requestHeaders = request.requestHeaders.orEmpty()
      // Range is not forwarded, the WebView applies it to the intercepted stream itself
      requestHeaders.entries.firstOrNull { it.key.equals("Accept", ignoreCase = true) }?.let { builder.header("Accept", it.value) }
      val response = client.newCall(builder.build()).execute()
      try {
        toWebResponse(response)
      } catch (e: Exception) {
        response.close()
        throw e
      }
    } catch (e: Exception) {
      Log.w(TAG, "Server media request failed: ${e.javaClass.simpleName}")
      errorResponse(502, "Bad Gateway")
    }
  }

  /** Maps a proxy request to the server URL, or null if it would leave the server address */
  private fun targetUrl(serverAddress: String, requestUrl: Uri): HttpUrl? {
    val server = serverAddress.toHttpUrlOrNull() ?: return null
    val path = requestUrl.encodedPath?.removePrefix(PREFIX) ?: return null
    if (!path.startsWith("/") || path.startsWith("//") || path.contains('\\')) return null
    val query = requestUrl.encodedQuery?.let { "?$it" }.orEmpty()
    val target = "${server.toString().trimEnd('/')}$path$query".toHttpUrlOrNull() ?: return null

    return target.takeIf { CustomHeaders.isOnServer(it, serverAddress) }
  }

  private fun toWebResponse(response: Response): WebResourceResponse {
    val code = response.code
    // WebResourceResponse does not accept 3xx status codes
    if (code in 300..399) {
      response.close()
      return errorResponse(502, "Bad Gateway")
    }

    val contentType = response.header("Content-Type")
    val mimeType = contentType?.substringBefore(';')?.trim()?.ifEmpty { null } ?: "application/octet-stream"
    val encoding = contentType?.split(';')?.drop(1)
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')?.trim('"')?.ifEmpty { null }

    val headers = HashMap<String, String>()
    for (name in KEPT_RESPONSE_HEADERS) {
      response.header(name)?.let { headers[name] = it }
    }
    // OkHttp leaves Content-Length on a gzip HEAD response
    if (response.header("Content-Encoding")?.equals("gzip", ignoreCase = true) == true) {
      headers.remove("Content-Length")
    }

    val body: InputStream = if (response.request.method == "HEAD") {
      response.close()
      ByteArrayInputStream(ByteArray(0))
    } else {
      response.body?.byteStream() ?: ByteArrayInputStream(ByteArray(0))
    }
    val reason = response.message.ifBlank { if (code in 200..299) "OK" else "Status $code" }
    return WebResourceResponse(mimeType, encoding, code, reason, headers, body)
  }

  private fun errorResponse(code: Int, reason: String): WebResourceResponse =
          WebResourceResponse("text/plain", "UTF-8", code, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))
}
