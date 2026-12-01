package com.inflow.premium.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object ImageLoader {
    private val cache = object : LruCache<String, Bitmap>(20 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()
    @Volatile
    private var diskDir: File? = null
    @Volatile
    private var client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(4, 60, TimeUnit.SECONDS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val thumbsDir = File(appCtx.cacheDir, "img_thumbs").apply { mkdirs() }
        diskDir = thumbsDir
        val httpCacheDir = File(appCtx.cacheDir, "img_http").apply { mkdirs() }
        client = OkHttpClient.Builder()
            .cache(Cache(httpCacheDir, 24L * 1024L * 1024L))
            .connectionPool(ConnectionPool(4, 60, TimeUnit.SECONDS))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun evictIdleConnections() {
        try {
            client.connectionPool.evictAll()
        } catch (_: Throwable) {
        }
    }

    private fun hashKey(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun diskFileFor(url: String): File? {
        val dir = diskDir ?: return null
        return File(dir, "${hashKey(url)}.img")
    }

    private fun loadFromDisk(url: String): Bitmap? {
        val file = diskFileFor(url) ?: return null
        if (!file.exists() || file.length() <= 0L) return null
        return try {
            // Touch lastModified for LRU awareness
            file.setLastModified(System.currentTimeMillis())
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Throwable) {
            null
        }
    }

    private fun saveToDisk(url: String, bmp: Bitmap) {
        val file = diskFileFor(url) ?: return
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { out ->
                val fmt = if (bmp.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                val q = if (fmt == Bitmap.CompressFormat.PNG) 100 else 85
                bmp.compress(fmt, q, out)
            }
            tmp.renameTo(file)
            trimDiskCacheIfNeeded()
        } catch (_: Throwable) {
        }
    }

    private fun trimDiskCacheIfNeeded() {
        val dir = diskDir ?: return
        val files = dir.listFiles() ?: return
        val maxBytes = 40L * 1024L * 1024L
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= maxBytes * 3 / 4) return
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxDim: Int = 512): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun optimizeUrl(baseUrl: String, trimmed: String): String {
        val cleanBase = baseUrl.trimEnd('/')
        // Route raw HQ logos through the server's ~45KB cached thumbnail endpoint instead of downloading 16MB PNGs
        if (trimmed.startsWith("/static/uploads/") && trimmed.lowercase().contains("logo")) {
            return "$cleanBase/api/mobile/logo-thumb?path=${Uri.encode(trimmed)}"
        }
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("/") -> "$cleanBase$trimmed"
            else -> "$cleanBase/$trimmed"
        }
    }

    fun load(
        scope: CoroutineScope,
        baseUrl: String,
        rawUrl: String?,
        imageView: ImageView,
        fallbackView: View? = null
    ) {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isBlank()) {
            imageView.setImageDrawable(null)
            imageView.visibility = View.GONE
            fallbackView?.visibility = View.VISIBLE
            return
        }
        val fullUrl = optimizeUrl(baseUrl, trimmed)

        imageView.tag = fullUrl
        val cached = cache.get(fullUrl)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            imageView.visibility = View.VISIBLE
            fallbackView?.visibility = View.GONE
            return
        }

        imageView.visibility = View.GONE
        fallbackView?.visibility = View.VISIBLE

        scope.launch {
            // Deduplicate concurrent requests for the same URL
            val existing = inFlight[fullUrl]
            val bmp: Bitmap? = if (existing != null) {
                existing.await()
            } else {
                val deferred = CompletableDeferred<Bitmap?>()
                val prev = inFlight.putIfAbsent(fullUrl, deferred)
                if (prev != null) {
                    prev.await()
                } else {
                    try {
                        val loaded = withContext(Dispatchers.IO) {
                            loadFromDisk(fullUrl) ?: try {
                                val req = Request.Builder().url(fullUrl).build()
                                client.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) return@withContext null
                                    val bytes = resp.body?.bytes() ?: return@withContext null
                                    decodeSampledBitmap(bytes, maxDim = 512)?.also {
                                        saveToDisk(fullUrl, it)
                                    }
                                }
                            } catch (_: Throwable) {
                                null
                            }
                        }
                        if (loaded != null) {
                            cache.put(fullUrl, loaded)
                        }
                        deferred.complete(loaded)
                        loaded
                    } catch (_: Throwable) {
                        deferred.complete(null)
                        null
                    } finally {
                        inFlight.remove(fullUrl, deferred)
                    }
                }
            }

            if (bmp != null && imageView.tag == fullUrl) {
                imageView.setImageBitmap(bmp)
                imageView.visibility = View.VISIBLE
                fallbackView?.visibility = View.GONE
            }
        }
    }
}
