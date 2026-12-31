package com.audiobookshelf.app.server

import com.audiobookshelf.app.data.ServerConnectionConfig
import com.audiobookshelf.app.device.DeviceManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/** Carries the id of the server connection a request was built for */
class ServerConnectionTag(val configId: String)

fun Request.Builder.forServerConnection(config: ServerConnectionConfig?): Request.Builder =
        if (config == null) this else tag(ServerConnectionTag::class.java, ServerConnectionTag(config.id))

/** Adds custom headers to server requests. A network interceptor, so it also runs on redirects. */
class CustomHeadersInterceptor : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val headers = CustomHeaders.forUrl(request.url, request.tag(ServerConnectionTag::class.java)?.configId)
    if (headers.isEmpty()) return chain.proceed(request)

    // The app's own headers win on a case-insensitive name clash
    val present = request.headers.names().mapTo(HashSet()) { it.lowercase() }
    val builder = request.newBuilder()
    headers.forEach { (name, value) ->
      if (present.add(name.lowercase())) builder.addHeader(name, value)
    }
    return chain.proceed(builder.build())
  }
}

object CustomHeaders {
  private val HEADER_NAME = Regex("[!#\$%&'*+\\-.^_`|~0-9A-Za-z]+")

  /** The config's custom headers, without the ones OkHttp would reject */
  private fun valid(config: ServerConnectionConfig?): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    config?.customHeaders?.forEach { (name, rawValue) ->
      val value: String? = rawValue // Jackson can leave a null value in the map
      if (value != null && HEADER_NAME.matches(name) && value.all { it == '\t' || it in ' '..'~' }) {
        result[name] = value
      }
    }
    return result
  }

  /** The tagged config, else the active one, else the first on the same server */
  private fun configFor(url: HttpUrl, configId: String? = null): ServerConnectionConfig? {
    val matching = DeviceManager.deviceData.serverConnectionConfigs.filter { isOnServer(url, it.address) }
    return matching.firstOrNull { it.id == configId }
            ?: matching.firstOrNull { it.id == DeviceManager.serverConnectionConfigId }
            ?: matching.firstOrNull()
  }

  fun forUrl(url: HttpUrl, configId: String? = null): Map<String, String> = valid(configFor(url, configId))

  fun forUrl(url: String): Map<String, String> = url.toHttpUrlOrNull()?.let { forUrl(it) } ?: emptyMap()

  fun isOnServer(url: HttpUrl, address: String): Boolean {
    val server = address.toHttpUrlOrNull() ?: return false
    if (server.scheme != url.scheme || server.host != url.host || server.port != url.port) return false
    val base = server.encodedPath.trimEnd('/')
    return base.isEmpty() || url.encodedPath == base || url.encodedPath.startsWith("$base/")
  }
}
