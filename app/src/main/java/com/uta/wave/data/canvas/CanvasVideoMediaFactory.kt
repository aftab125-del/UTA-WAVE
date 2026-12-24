package com.uta.wave.data.canvas

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.uta.wave.data.innertube.PlayerClient
import com.uta.wave.data.innertube.StreamNetworkConfig
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Provides an isolated 64 MB disk-cached Media3 MediaSource.Factory for Live Canvas loops,
 * injecting matching InnerTube media headers for `googlevideo.com` URLs so streams play reliably
 * without evicting audio tracks from `player_media_cache`.
 */
@OptIn(UnstableApi::class)
object CanvasVideoMediaFactory {

    private const val CANVAS_CACHE_BYTES = 64L * 1024L * 1024L

    @Volatile
    private var videoCache: SimpleCache? = null

    private val okHttpClient: OkHttpClient by lazy {
        StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
        ).build()
    }

    private fun getOrCreateCache(context: Context): SimpleCache? {
        videoCache?.let { return it }
        return synchronized(this) {
            videoCache?.let { return@synchronized it }
            runCatching {
                val appCtx = context.applicationContext
                val dir = File(appCtx.cacheDir, "canvas_video_cache")
                SimpleCache(
                    dir,
                    LeastRecentlyUsedCacheEvictor(CANVAS_CACHE_BYTES),
                    StandaloneDatabaseProvider(appCtx)
                ).also { videoCache = it }
            }.getOrNull()
        }
    }

    fun buildMediaSourceFactory(context: Context): MediaSource.Factory {
        val appCtx = context.applicationContext
        val okHttpFactory = OkHttpDataSource.Factory(okHttpClient)
        val headerInjectingFactory = ResolvingDataSource.Factory(
            okHttpFactory,
            object : ResolvingDataSource.Resolver {
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                    val url = dataSpec.uri.toString()
                    if (!url.contains("googlevideo.com", ignoreCase = true)) {
                        return dataSpec
                    }
                    val headers = PlayerClient.forStreamUrl(url).mediaHeaders()
                    return dataSpec.buildUpon()
                        .setHttpRequestHeaders(headers)
                        .build()
                }
            }
        )

        val defaultUpstream = DefaultDataSource.Factory(appCtx, headerInjectingFactory)
        val cache = getOrCreateCache(appCtx)
        val cachedFactory: DataSource.Factory = if (cache != null) {
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(defaultUpstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else {
            defaultUpstream
        }

        return DefaultMediaSourceFactory(appCtx).setDataSourceFactory(cachedFactory)
    }
}
