package com.uta.wave.data.innertube

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.IOException
import java.util.concurrent.TimeUnit

private class WaveNewPipeDownloader : Downloader() {
    private val client by lazy {
        StreamNetworkConfig.applyToOkHttp(
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
        ).build()
    }

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val builder = okhttp3.Request.Builder()
            .method(request.httpMethod(), request.dataToSend()?.toRequestBody())
            .url(request.url())
            .addHeader(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )

        request.headers().forEach { (headerName, values) ->
            if (values.size > 1) {
                builder.removeHeader(headerName)
                values.forEach { builder.addHeader(headerName, it) }
            } else if (values.size == 1) {
                builder.header(headerName, values[0])
            }
        }

        client.newCall(builder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", request.url())
            }
            val body = response.body?.string().orEmpty()
            val latestUrl = response.request.url.toString()
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                body,
                latestUrl
            )
        }
    }
}

object NewPipeExtractorBridge {
    @Volatile
    private var initialized = false

    @Synchronized
    private fun ensureInitialized() {
        if (initialized) return
        NewPipe.init(WaveNewPipeDownloader())
        initialized = true
    }

    fun resolveAudioStreamUrl(
        videoId: String,
        qualityTag: String,
        forceOpus: Boolean
    ): String? {
        if (videoId.isBlank()) return null
        return try {
            ensureInitialized()
            val info = StreamInfo.getInfo(
                NewPipe.getService(0),
                "https://www.youtube.com/watch?v=$videoId"
            )
            val candidates = info.audioStreams.mapNotNull { audio ->
                val contentUrl = audio.content.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val mime = audio.format?.mimeType ?: "audio/webm"
                val bitrate = audio.averageBitrate.takeIf { it > 0 }?.toLong() ?: 128_000L
                val itag = audio.itagItem?.id ?: 0
                InnerTubeClient.StreamCandidate(
                    url = contentUrl,
                    mime = mime,
                    bitrate = bitrate,
                    itag = itag
                )
            }
            InnerTubeClient.selectBestStreamCandidateStatic(
                candidates = candidates,
                qualityTag = qualityTag,
                forceOpus = forceOpus
            )
        } catch (_: Exception) {
            null
        }
    }
}
