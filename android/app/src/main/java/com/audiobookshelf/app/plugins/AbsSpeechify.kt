package com.audiobookshelf.app.plugins

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.audiobookshelf.app.BuildConfig
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request

/** Hands an ebook (downloaded from the server, or an on-device copy) to the Speechify app. */
@CapacitorPlugin(name = "AbsSpeechify")
class AbsSpeechify : Plugin() {
  private val speechifyPackage = "com.cliffweitzman.speechify2"

  private val client = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(5, TimeUnit.MINUTES)
    .build()

  @PluginMethod
  fun open(call: PluginCall) {
    val filename = File(call.getString("filename") ?: "").name
    val url = call.getString("url")
    val token = call.getString("token")
    val contentUrl = call.getString("contentUrl")
    if (filename.isEmpty() || (url == null && contentUrl == null)) return call.reject("Missing ebook file")

    thread {
      try {
        // Only the latest book is kept
        val dir = File(context.filesDir, "downloads/speechify")
        dir.deleteRecursively()
        dir.mkdirs()
        val file = File(dir, filename)

        if (contentUrl != null) {
          val input = context.contentResolver.openInputStream(Uri.parse(contentUrl))
            ?: throw Exception("Could not read the downloaded ebook")
          input.use { src -> file.outputStream().use { src.copyTo(it) } }
        } else {
          val request = Request.Builder().url(url!!)
          if (token != null) request.addHeader("Authorization", "Bearer $token")
          client.newCall(request.build()).execute().use { response ->
            if (!response.isSuccessful) throw Exception("Download failed: HTTP ${response.code}")
            val body = response.body ?: throw Exception("Download failed: empty response")
            body.byteStream().use { src -> file.outputStream().use { src.copyTo(it) } }
          }
        }

        send(call, file)
      } catch (e: Exception) {
        call.reject(e.message ?: "Could not open in Speechify")
      }
    }
  }

  private fun send(call: PluginCall, file: File) {
    val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
    val mime = when (file.extension.lowercase()) {
      "epub" -> "application/epub+zip"
      "pdf" -> "application/pdf"
      else -> "application/octet-stream"
    }
    val share = Intent(Intent.ACTION_SEND).apply {
      type = mime
      putExtra(Intent.EXTRA_STREAM, uri)
      clipData = ClipData.newRawUri(file.name, uri)
    }
    val view = Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, mime) }

    for (intent in listOf(share, view)) {
      intent.setPackage(speechifyPackage)
      intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      try {
        activity.startActivity(intent)
        return call.resolve()
      } catch (e: ActivityNotFoundException) {
        // try the next way of handing the file over
      }
    }
    call.reject("Speechify is not installed, or does not accept this file")
  }
}
