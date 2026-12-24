package com.audiobookshelf.app.server

import java.net.CookieHandler
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/** WebView cookies for OkHttp. A custom Cookie header takes their place. */
object WebViewCookieJar : CookieJar {
  override fun loadForRequest(url: HttpUrl): List<Cookie> {
    if (CustomHeaders.forUrl(url).keys.any { it.equals("Cookie", ignoreCase = true) }) return emptyList()
    val headers = CookieHandler.getDefault()?.get(url.toUri(), emptyMap()) ?: return emptyList()
    return headers["Cookie"].orEmpty().flatMap { it.split(';') }.mapNotNull { Cookie.parse(url, it.trim()) }
  }

  override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
    if (cookies.isEmpty()) return
    CookieHandler.getDefault()?.put(url.toUri(), mapOf("Set-Cookie" to cookies.map { it.toString() }))
  }
}
