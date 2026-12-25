package com.audiobookshelf.app.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import com.audiobookshelf.app.BuildConfig
import com.audiobookshelf.app.R
import com.audiobookshelf.app.server.CustomHeaders
import com.audiobookshelf.app.server.CustomHeadersInterceptor
import com.audiobookshelf.app.server.WebViewCookieJar
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val TAG = "CoverImageLoader"

// A cover on a server with custom headers. Glide's own loader would resend them on redirects.
private data class ServerCover(val url: String)

private val coverClient by lazy { OkHttpClient.Builder().addNetworkInterceptor(CustomHeadersInterceptor()).cookieJar(WebViewCookieJar).build() }

private class ServerCoverFetcher(private val url: String) : DataFetcher<InputStream> {
  private var call: Call? = null
  private var response: Response? = null

  override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
    try {
      val newCall = coverClient.newCall(Request.Builder().url(url).build())
      call = newCall
      val result = newCall.execute()
      response = result
      if (!result.isSuccessful) throw IOException("HTTP ${result.code}")
      callback.onDataReady(result.body!!.byteStream())
    } catch (e: IOException) {
      callback.onLoadFailed(e)
    }
  }

  override fun cleanup() {
    response?.close()
  }

  override fun cancel() {
    call?.cancel()
  }

  override fun getDataClass() = InputStream::class.java

  override fun getDataSource() = DataSource.REMOTE
}

private object ServerCoverLoader : ModelLoader<ServerCover, InputStream>, ModelLoaderFactory<ServerCover, InputStream> {
  override fun buildLoadData(model: ServerCover, width: Int, height: Int, options: Options): ModelLoader.LoadData<InputStream> =
          ModelLoader.LoadData(ObjectKey(model.url), ServerCoverFetcher(model.url))

  override fun handles(model: ServerCover) = true

  override fun build(multiFactory: MultiModelLoaderFactory) = this

  override fun teardown() {}
}

private var isCoverLoaderRegistered = false

@Synchronized
private fun registerServerCoverLoader(context: Context) {
  if (isCoverLoaderRegistered) return
  Glide.get(context).registry.append(ServerCover::class.java, InputStream::class.java, ServerCoverLoader)
  isCoverLoaderRegistered = true
}

/** Glide model for [uri], loaded with OkHttp if its server has custom headers */
fun coverModel(context: Context, uri: Uri): Any {
  val url = uri.toString()
  if (CustomHeaders.forUrl(url).isEmpty()) return uri
  registerServerCoverLoader(context)
  return ServerCover(url)
}

/** Loads [uri] as a bitmap via Glide, falling back to the app icon if the load fails. */
suspend fun resolveUriAsBitmap(context: Context, uri: Uri): Bitmap? {
  return withContext(Dispatchers.IO) {
    try {
      Glide.with(context)
        .asBitmap()
        .load(coverModel(context, uri))
        .placeholder(R.drawable.icon)
        .error(R.drawable.icon)
        .submit()
        .get()
    } catch (e: Exception) {
      Log.e(TAG, "Failed to load cover bitmap for uri: $uri", e)

      Glide.with(context)
        .asBitmap()
        .load(Uri.parse("android.resource://${BuildConfig.APPLICATION_ID}/" + R.drawable.icon))
        .submit()
        .get()
    }
  }
}
