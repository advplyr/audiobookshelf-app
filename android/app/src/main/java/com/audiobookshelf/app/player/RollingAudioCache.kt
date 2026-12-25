package com.audiobookshelf.app.player

import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import com.audiobookshelf.app.data.DownloadUsingCellularSetting
import com.audiobookshelf.app.data.StreamingUsingCellularSetting
import com.audiobookshelf.app.device.DeviceManager
import com.audiobookshelf.app.data.PlaybackSession
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.database.StandaloneDatabaseProvider
import com.google.android.exoplayer2.extractor.ExtractorOutput
import com.google.android.exoplayer2.extractor.ExtractorsFactory
import com.google.android.exoplayer2.extractor.SeekMap
import com.google.android.exoplayer2.source.BundledExtractorsAdapter
import com.google.android.exoplayer2.source.ProgressiveMediaExtractor
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.upstream.DataReader
import com.google.android.exoplayer2.upstream.DataSource
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.DefaultLoadErrorHandlingPolicy
import com.google.android.exoplayer2.upstream.HttpDataSource
import com.google.android.exoplayer2.upstream.FileDataSource
import com.google.android.exoplayer2.upstream.LoadErrorHandlingPolicy
import com.google.android.exoplayer2.upstream.cache.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel

/** A bounded, opportunistic disk cache for direct-play streams only. */
internal class RollingAudioCache(
    context: Context,
    session: PlaybackSession,
    private val mediaItems: List<MediaItem>,
    private val upstream: DataSource.Factory
) {
  companion object {
    private const val CHUNK = 1024L * 1024
    private const val MIN_FREE_BYTES = 64L * 1024 * 1024
    private const val AHEAD_MS = 120 * 60 * 1000L
    private const val BEHIND_MS = 10 * 60 * 1000L
    private var sharedStore: CacheStore? = null

    // Empty allowlist means the latest playback is not a direct stream.
    // Do not initialize a disk cache for devices that have never streamed.
    @Synchronized
    fun clearForUncachedPlayback(context: Context) {
      if (sharedStore == null && !File(context.cacheDir, "streaming-audio").exists()) return
      val store = getStore(context)
      synchronized(store.disk) { store.evictor.select(store.disk, emptySet(), null) }
    }

    // One SimpleCache per process. In-flight reads can finish when a service is
    // replaced, without racing a second instance opening the same directory.
    @Synchronized
    private fun getStore(context: Context): CacheStore =
        sharedStore ?: run {
          val selected = DeviceManager.deviceData.deviceSettings?.streamingCacheMB ?: 50
          val limit = (selected.takeIf { it in listOf(25, 50, 100, 250, 500) } ?: 50).toLong() * 1_000_000
          val evictor = BookCacheEvictor(limit)
          val disk = SimpleCache(
              File(context.cacheDir, "streaming-audio"),
              evictor,
              StandaloneDatabaseProvider(context.applicationContext)
          )
          try {
            disk.checkInitialization()
          } catch (e: IOException) {
            disk.release()
            throw e
          }
          CacheStore(disk, evictor, limit).also { sharedStore = it }
        }
  }

  private class CacheStore(val disk: SimpleCache, val evictor: BookCacheEvictor, val limit: Long)

  // A failed HTTP read is not evidence that the audio format needs transcoding.
  // Let ExoPlayer retain its position and retry the same source instead.
  class RetryPolicy : DefaultLoadErrorHandlingPolicy(Int.MAX_VALUE) {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
      val error = info.exception
      val causes = generateSequence<Throwable>(error) { it.cause }.take(16).toList()
      val http = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
      // CacheDataSource marks itself to bypass the cache on its next open.
      // Give a failed local read/write a chance to take that normal path.
      if (info.errorCount <= 2 && causes.any {
            it is Cache.CacheException || it is FileDataSource.FileDataSourceException
          }) return 0L
      val certificateFailure = causes.any {
        it is SSLHandshakeException || it is SSLPeerUnverifiedException
      }
      val transient = !certificateFailure && if (http != null) {
        http.responseCode == 408 || http.responseCode == 429 ||
                http.responseCode in 500..599
      } else {
        causes.filterIsInstance<HttpDataSource.HttpDataSourceException>().any {
          it.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                  it.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        }
      }
      if (transient) {
        // Back off while disconnected; a successful load resets ExoPlayer's count.
        return minOf(30_000L, 1_000L shl (info.errorCount - 1).coerceIn(0, 5))
      }
      // Keep the original finite retry budget for format, permission and other
      // permanent errors, despite the extended loader retry allowance above.
      return if (info.errorCount > DEFAULT_MIN_LOADABLE_RETRY_COUNT) C.TIME_UNSET
      else super.getRetryDelayMsFor(info)
    }
  }

  // SimpleCache invokes the callbacks under its own monitor. Selection uses
  // that same monitor so an old writer cannot repopulate a discarded book.
  private class BookCacheEvictor(private val maxBytes: Long) : CacheEvictor {
    private var allowed: Set<String>? = null // null during index restoration
    private var window: Map<String, List<LongRange>> = emptyMap()
    private var owner: Any? = null

    fun accepts(key: String): Boolean = allowed?.contains(key) ?: true
    fun isOwner(token: Any): Boolean = owner === token

    fun select(cache: Cache, keys: Set<String>, token: Any?) {
      owner = token
      allowed = keys
      window = emptyMap()
      for (key in cache.keys) {
        if (!accepts(key)) cache.removeResource(key)
      }
      trim(cache, 0)
    }

    fun setWindow(ranges: Map<String, List<LongRange>>) {
      window = ranges
    }

    private fun inWindow(span: CacheSpan): Boolean =
        window[span.key]?.any { span.position <= it.last &&
            span.position + span.length > it.first } == true

    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() {}
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
      if (accepts(key) && length > 0) trim(cache, length)
    }
    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
      if (!accepts(span.key)) cache.removeSpan(span)
      else trim(cache, 0)
    }
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {}
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {}

    private fun trim(cache: Cache, incoming: Long) {
      val target = (maxBytes - incoming).coerceAtLeast(0)
      if (cache.cacheSpace <= target) return
      // Scan only under storage pressure. Prefer retaining the listening window.
      val spans = cache.keys.flatMap { cache.getCachedSpans(it) }
          .sortedWith(compareBy<CacheSpan> { inWindow(it) }.thenBy { it.lastTouchTimestamp })
      for (span in spans) {
        if (cache.cacheSpace <= target) break
        cache.removeSpan(span)
      }
    }
  }

  private val store = getStore(context)
  private val disk = store.disk
  private val evictor = store.evictor
  private val owner = Any()
  private val cacheDirectory = context.cacheDir
  @Volatile private var prefetchDisabled = false
  @Volatile private var rangeUnsupported = false
  private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

  private fun canPrefetch(): Boolean {
    // The normal player retains its existing streaming permission handling.
    // Automatic additional transfers must never override a metered-data choice.
    if (connectivity.activeNetwork == null) return false
    if (!connectivity.isActiveNetworkMetered) return true
    val settings = DeviceManager.deviceData.deviceSettings ?: return false
    return settings.streamingUsingCellular == StreamingUsingCellularSetting.ALWAYS &&
        settings.downloadUsingCellular == DownloadUsingCellularSetting.ALWAYS
  }
  private val scope = listOf(session.serverConnectionConfigId, session.serverAddress, session.userId)
  private val sessionId = session.id
  private data class Track(val uri: Uri, val key: String, val size: Long, val duration: Long)
  private fun key(parts: List<Any?>): String =
      MessageDigest.getInstance("SHA-256")
          .digest(parts.joinToString("") { value ->
            val text = value?.toString()
            if (text == null) "-1:" else "${text.length}:$text"
          }.toByteArray(Charsets.UTF_8))
          .joinToString("") { "%02x".format(it.toInt() and 0xff) }

  private fun sessionKey(uri: Uri): String = key(scope + listOf("session", sessionId, uri))

  private val tracks = mediaItems.mapIndexed { index, item ->
    val uri = requireNotNull(item.localConfiguration).uri
    val track = session.audioTracks[index]
    val metadata = track.metadata
    val size = metadata?.size ?: C.LENGTH_UNSET.toLong()
    // Server playback URLs may change on every play request. Use the original
    // file identity only when the server also supplies revision metadata.
    val cacheKey = if (scope.all { !it.isNullOrBlank() } &&
        !session.libraryItemId.isNullOrBlank() && !track.contentUrl.isBlank() &&
        (metadata?.mtimeMs ?: 0.0) > 0 && size > 0 && metadata != null) {
      key(scope + listOf("file-v1", session.libraryItemId, session.episodeId,
          track.contentUrl, metadata.relPath, size, metadata.mtimeMs, metadata.ctimeMs))
    } else {
      sessionKey(uri)
    }
    Track(uri, cacheKey, size, track.durationMs)
  }
  private val tracksByKey = tracks.associateBy { it.key }
  private val seekMaps = ConcurrentHashMap<Int, SeekMap>()
  private val smallBook = tracks.all { it.size > 0 } &&
      tracks.sumOf { it.size } <= store.limit * 7 / 8

  init {
    synchronized(disk) {
      evictor.select(disk, tracks.filter { it.size > 0 }.map { it.key }.toSet(), owner)
    }
    // Clear redirects created by previous versions of this cache.
    for (track in tracks) {
      if (ContentMetadata.getRedirectedUri(disk.getContentMetadata(track.key)) != null)
        disk.applyContentMetadataMutations(track.key,
            ContentMetadataMutations.setRedirectedUri(ContentMetadataMutations(), null))
    }
  }

  // Exo normally reserves an entire uncached tail. Limit reservations when the
  // file length is known so playback and prefetch can cache disjoint ranges.
  private val boundedCache = object : Cache by disk {
    // SimpleCache discards its metadata when the last span is evicted.
    // The server's known file length remains available for future reads.
    override fun getContentMetadata(key: String): ContentMetadata {
      val metadata = disk.getContentMetadata(key)
      val size = tracksByKey[key]?.size ?: return metadata
      return if (size > 0 && ContentMetadata.getContentLength(metadata) == C.LENGTH_UNSET.toLong())
        DefaultContentMetadata.EMPTY.copyWithMutationsApplied(
            ContentMetadataMutations.setContentLength(ContentMetadataMutations(), size))
      else metadata
    }
    // URLs are session-specific, even when the underlying file is unchanged.
    // Do not persist redirect addresses or allow a retired loader to change metadata.
    override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
      synchronized(disk) {
        if (evictor.isOwner(owner) && evictor.accepts(key)) {
          disk.applyContentMetadataMutations(key, ContentMetadataMutations.setRedirectedUri(mutations, null))
        }
      }
    }

    override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? =
        synchronized(disk) {
          // Preserve cache reads even when storage is tight. Declining a new
          // write reservation lets CacheDataSource stream normally instead.
          if (evictor.isOwner(owner) && evictor.accepts(key) &&
              (disk.isCached(key, position, 1) ||
                  (!rangeUnsupported && cacheDirectory.usableSpace >= MIN_FREE_BYTES)))
            disk.startReadWriteNonBlocking(key, position, if (length == C.LENGTH_UNSET.toLong()) CHUNK else minOf(length, CHUNK))
          else null
        }
  }

  // Both foreground playback and prefetch use the same range capability check.
  private fun networkSource(): DataSource {
    val source = upstream.createDataSource()
    return object : DataSource by source {
      override fun open(dataSpec: DataSpec): Long {
        val length = source.open(dataSpec)
        val size = tracksByKey[dataSpec.key]?.size ?: 0L
        if (source is HttpDataSource && source.responseCode == 200 &&
            (dataSpec.position > 0 || dataSpec.length in 1L until size)) {
          rangeUnsupported = true
        }
        return length
      }
    }
  }

  private val factory = CacheDataSource.Factory()
      .setCache(boundedCache)
      .setUpstreamDataSourceFactory { networkSource() }
      .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

  fun mediaSource(index: Int, extractors: ExtractorsFactory, retry: LoadErrorHandlingPolicy): ProgressiveMediaSource {
    val track = tracks[index]
    // Without a trustworthy file length, leave normal streaming alone rather
    // than creating an open-ended cache write that could exceed the budget.
    if (track.size <= 0) {
      return ProgressiveMediaSource.Factory(upstream, extractors)
          .setLoadErrorHandlingPolicy(retry).createMediaSource(mediaItems[index])
    }
    // Wrap the adapter rather than the individual extractors, preserving Exo's
    // format detection and its special MP3 seeking behaviour.
    val extractorFactory = ProgressiveMediaExtractor.Factory {
      val adapter = BundledExtractorsAdapter(extractors)
      object : ProgressiveMediaExtractor by adapter {
        override fun init(reader: DataReader, uri: Uri, headers: Map<String, List<String>>,
                          position: Long, length: Long, output: ExtractorOutput) {
          val wrapped = object : ExtractorOutput by output {
            override fun seekMap(seekMap: SeekMap) {
              output.seekMap(seekMap)
              seekMaps[index] = seekMap
            }
          }
          adapter.init(reader, uri, headers, position, length, wrapped)
        }
      }
    }
    val item = mediaItems[index].buildUpon().setCustomCacheKey(track.key).build()
    return ProgressiveMediaSource.Factory(factory, extractorFactory)
        .setLoadErrorHandlingPolicy(retry).createMediaSource(item)
  }

  private data class Range(val track: Track, val start: Long, val end: Long)

  // MP3 index seeking grows its map during playback, so it cannot reliably
  // locate audio two hours ahead. Leave those partial files to the player.
  private fun usableSeekMap(index: Int): SeekMap? =
      seekMaps[index]?.takeIf { it.isSeekable && it.javaClass.simpleName != "IndexSeeker" }

  private fun range(index: Int, start: Long, end: Long, padding: Long = 0): Range? {
    val track = tracks[index]
    val size = ContentMetadata.getContentLength(boundedCache.getContentMetadata(track.key))
    if (size <= 0 || track.duration <= 0 || end <= start) return null
    val map = usableSeekMap(index)
    if (map != null) {
      val from = if (start == 0L) 0L else map.getSeekPoints(start * 1000).first.position
      val to = if (end >= track.duration) size else
        map.getSeekPoints(end * 1000).second.position + padding
      return Range(track, from.coerceIn(0, size), to.coerceIn(0, size))
    }
    // A future track has no extractor yet. A prefix based on its average rate
    // is only speculative; playback itself never seeks using this estimate.
    if (start == 0L) {
      val to = if (end >= track.duration) size else
        (size.toDouble() * end / track.duration).toLong() + padding
      return Range(track, 0, to.coerceIn(0, size))
    }
    return null
  }

  // Estimate contiguous media time, stopping at the first missing byte range.
  // Never interpret the total cache size (which may include other books) as
  // playable time. A partial file without a reliable map is unknown.
  fun cachedAheadMs(player: ExoPlayer): Long? {
    val index = player.currentMediaItemIndex
    if (player.playbackState == Player.STATE_ENDED) return 0L
    if (index !in tracks.indices || player.playbackState == Player.STATE_IDLE) return null
    var total = 0L
    for (i in index until tracks.size) {
      val track = tracks[i]
      val size = ContentMetadata.getContentLength(boundedCache.getContentMetadata(track.key))
      if (size <= 0 || track.duration <= 0) return if (i == index) null else total
      val start = if (i == index) player.currentPosition.coerceIn(0, track.duration) else 0L
      if (start >= track.duration) continue
      val map = usableSeekMap(i)
      if (disk.getCachedLength(track.key, 0, size) == size) {
        total += track.duration - start
        continue
      }
      if (map == null) {
        return if (i == index) null else total
      }
      val from = map.getSeekPoints(start * 1000).first.position
      if (from < 0 || from >= size) return total
      val bytes = disk.getCachedLength(track.key, from, size - from)
      if (bytes <= 0) return total
      if (from + bytes >= size) {
        total += track.duration - start
        continue
      }
      // Seek maps describe approximate byte boundaries, not decoded samples.
      // Leave a margin at the edge of a partial span.
      val safeEnd = from + bytes - 64 * 1024
      var low = start
      var high = track.duration
      while (high - low > 1000) {
        val mid = low + (high - low) / 2
        if (map.getSeekPoints(mid * 1000).second.position <= safeEnd) low = mid
        else high = mid
      }
      return total + low - start
    }
    return total
  }

  fun isNetworkAvailable(): Boolean = connectivity.activeNetwork != null

  /** Read player state on its application thread; plan and transfer on IO. */
  suspend fun prefetch(player: ExoPlayer) {
    val buffer = ByteArray(64 * 1024)
    // Reuse the player's events to wake a sleeping worker after seeks or resume.
    val wake = Channel<Unit>(Channel.CONFLATED)
    val listener = object : Player.Listener {
      override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
            events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
            events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
          wake.trySend(Unit)
        }
      }
    }
    suspend fun waitForWork(ms: Long) {
      withTimeoutOrNull(ms) { wake.receive() }
    }

    player.addListener(listener)
    try {
      while (currentCoroutineContext().isActive && !prefetchDisabled && !rangeUnsupported) {
        if (!canPrefetch()) {
          waitForWork(3000)
          continue
        }
        val index = player.currentMediaItemIndex
        if (player.playbackState != Player.STATE_READY || !player.playWhenReady ||
            index !in tracks.indices ||
            (player.bufferedPosition - player.currentPosition < 15_000 &&
                tracks[index].duration - player.currentPosition > 15_000)) {
          // An ended item may be seeked and replayed without a new session.
          waitForWork(if (player.playWhenReady && player.playbackState == Player.STATE_READY) 500 else 5000)
          continue
        }

        val position = player.currentPosition
        val result = withContext(Dispatchers.IO) {
          currentCoroutineContext().ensureActive()
          try {
            if (cacheDirectory.usableSpace < MIN_FREE_BYTES) return@withContext false
            val ranges = planRanges(index, position)
            synchronized(disk) {
              if (!evictor.isOwner(owner)) return@withContext false
              evictor.setWindow(ranges.groupBy { it.track.key }
                  .mapValues { (_, entries) -> entries.map { it.start until it.end } })
            }
            ranges.any { fillOne(it, buffer) }
          } catch (e: HttpDataSource.InvalidResponseCodeException) {
            // Authentication, missing files and unsupported ranges require a
            // new playback session, not a recurring background request.
            if (e.responseCode in 400..499 && e.responseCode != 408 && e.responseCode != 429) {
              prefetchDisabled = true
            }
            false
          } catch (_: IOException) {
            false // The player owns error reporting; prefetch is best effort.
          }
        }
        if (result) delay(100) else waitForWork(5000)
      }
    } finally {
      player.removeListener(listener)
    }
  }

  private fun planRanges(index: Int, position: Long): List<Range> {
    val ranges = mutableListOf<Range>()
    var remaining = AHEAD_MS
    // If the complete title fits with headroom, do not artificially stop
    // at the usual forward partition. The time target still applies.
    var byteBudget = if (smallBook) store.limit * 7 / 8 else store.limit * 3 / 4
    for (i in index until tracks.size) {
      val duration = tracks[i].duration
      val from = if (i == index) position.coerceIn(0, duration.coerceAtLeast(0)) else 0L
      if (duration <= from) continue
      val end = minOf(duration, from + remaining)
      val planned = range(i, from, end, CHUNK) ?: break
      val capped = planned.copy(end = minOf(planned.end, planned.start + byteBudget))
      if (capped.end > capped.start) {
        ranges.add(capped)
        byteBudget -= capped.end - capped.start
      }
      remaining -= (end - from).coerceAtLeast(0)
      if (remaining <= 0 || byteBudget <= 0) break
    }
    // Forward audio has priority. Include preceding files in the rewind
    // window when their ranges are known, without inventing a seek map.
    var rewindTime = BEHIND_MS
    var rewindBytes = store.limit / 8
    for (i in index downTo 0) {
      val end = if (i == index) position.coerceIn(0, tracks[i].duration.coerceAtLeast(0)) else tracks[i].duration
      if (end <= 0) continue
      val start = (end - rewindTime).coerceAtLeast(0)
      range(i, start, end)?.let {
        val capped = it.copy(start = maxOf(it.start, it.end - rewindBytes))
        if (capped.end > capped.start) {
          ranges.add(capped)
          rewindBytes -= capped.end - capped.start
        }
      }
      rewindTime -= end - start
      if (rewindTime <= 0 || rewindBytes <= 0) break
    }

    return ranges
  }

  private suspend fun fillOne(range: Range, buffer: ByteArray): Boolean {
    var position = range.start
    while (position < range.end) {
      currentCoroutineContext().ensureActive()
      val span = disk.getCachedLength(range.track.key, position, range.end - position)
      if (span > 0) {
        position += span
        continue
      }
      // Foreground loading may discover a shorter resource after planning.
      val size = ContentMetadata.getContentLength(boundedCache.getContentMetadata(range.track.key))
      val length = minOf(-span, CHUNK, range.end - position, size - position)
      if (length <= 0) return false
      // Acquire the actual write reservation once and keep it through commit.
      // Unlike a CacheDataSource bypass, this never downloads a locked range
      // merely to throw it away.
      val hole = boundedCache.startReadWriteNonBlocking(range.track.key, position, length)
      if (hole == null) {
        if (!synchronized(disk) { evictor.isOwner(owner) && evictor.accepts(range.track.key) }) return false
        position += length
        continue
      }
      if (hole.isCached) {
        position = minOf(range.end, hole.position + hole.length)
        continue
      }
      try {
        val count = if (hole.isOpenEnded) length else minOf(length, hole.length)
        if (count <= 0) return false
        return downloadRange(range.track, position, count, buffer)
      } finally {
        disk.releaseHoleSpan(hole)
      }
    }
    return false
  }

  private suspend fun downloadRange(track: Track, position: Long, length: Long, buffer: ByteArray): Boolean {
    val spec = DataSpec.Builder().setUri(track.uri).setKey(track.key)
        .setPosition(position).setLength(length).build()
    val source = networkSource()
    val sink = CacheDataSink(disk, C.LENGTH_UNSET.toLong())
    try {
      currentCoroutineContext().ensureActive()
      if (prefetchDisabled || rangeUnsupported || !canPrefetch()) return false
      if (!synchronized(disk) { evictor.isOwner(owner) && evictor.accepts(track.key) }) return false
      source.open(spec)
      if (rangeUnsupported) return false
      try {
        sink.open(spec)
        var left = length
        while (left > 0) {
          currentCoroutineContext().ensureActive()
          if (!canPrefetch() || !synchronized(disk) { evictor.isOwner(owner) }) break
          val read = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
          if (read <= 0) break
          sink.write(buffer, 0, read)
          left -= read
        }
      } finally {
        sink.close()
      }
    } finally {
      source.close()
    }
    return disk.getCachedLength(track.key, position, length) > 0
  }
}
