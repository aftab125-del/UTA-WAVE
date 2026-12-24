package com.uta.wave.ui.settings

import android.content.Context
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uta.wave.data.update.AppUpdateManager
import com.uta.wave.ui.theme.CardBorder
import com.uta.wave.ui.theme.ElectricViolet
import com.uta.wave.ui.theme.SurfaceElevated
import com.uta.wave.ui.theme.TextPrimary
import com.uta.wave.ui.theme.TextSecondary
import com.uta.wave.ui.theme.ThemePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ServiceHealthItem(
    val category: String,
    val name: String,
    val endpoint: String,
    val state: HealthState = HealthState.CHECKING,
    val latencyMs: Long? = null,
    val detail: String = "Checking..."
) {
    enum class HealthState { CHECKING, ONLINE, OFFLINE }
}

internal object ServiceHealthPolicy {
    fun isHealthyHttpStatus(code: Int): Boolean = code in 200..399

    fun shouldRetryHeadWithRangeGet(code: Int): Boolean = code == 405 || code == 501

    fun defaultServices(): List<ServiceHealthItem> = listOf(
        ServiceHealthItem("Streaming Catalog", "YouTube Music", "https://music.youtube.com"),
        ServiceHealthItem("Streaming Catalog", "YouTube InnerTube Player", "https://www.youtube.com/generate_204"),
        ServiceHealthItem("Motion Canvas", "Apple Music & Archive", "https://itunes.apple.com/search?term=music&limit=1"),
        ServiceHealthItem("Motion Canvas", "Tidal Catalog", "https://listen.tidal.com"),
        ServiceHealthItem("Synchronized Lyrics", "LRCLIB", "https://lrclib.net/api/search?q=test"),
        ServiceHealthItem("Synchronized Lyrics", "BetterLyrics", "https://lyrics-api.boidu.dev"),
        ServiceHealthItem("Synchronized Lyrics", "SimpMusic Lyrics", "https://api-lyrics.simpmusic.org"),
        ServiceHealthItem("Synchronized Lyrics", "KuGou Lyrics", "https://lyrics.kugou.com"),
        ServiceHealthItem("Scrobbling & Discovery", "ListenBrainz", "https://api.listenbrainz.org/1/validate-token"),
        ServiceHealthItem("Fingerprint", "Shazam Match API", "https://www.shazam.com"),
        ServiceHealthItem("Releases", "GitHub Releases API", "https://raw.githubusercontent.com/aftab125-del/UTA-WAVE/main/version.json")
    )

    internal fun probeEndpoint(client: OkHttpClient, endpoint: String): Pair<Boolean, String> {
        return try {
            val headReq = Request.Builder()
                .url(endpoint)
                .head()
                .header("User-Agent", "UTA-wave-HealthCheck/1.2")
                .build()
            val headCode = client.newCall(headReq).execute().use { it.code }
            if (shouldRetryHeadWithRangeGet(headCode)) {
                val getReq = Request.Builder()
                    .url(endpoint)
                    .get()
                    .header("Range", "bytes=0-0")
                    .header("User-Agent", "UTA-wave-HealthCheck/1.2")
                    .build()
                client.newCall(getReq).execute().use { getResp ->
                    isHealthyHttpStatus(getResp.code) to "HTTP ${getResp.code}"
                }
            } else {
                isHealthyHttpStatus(headCode) to "HTTP $headCode"
            }
        } catch (_: Exception) {
            false to "Unreachable"
        }
    }
}

private val UptimeOkHttp by lazy {
    OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()
}

@Composable
fun ServiceUptimeSettingsSection() {
    var refreshTrigger by remember { mutableIntStateOf(0) }
    val services = remember {
        mutableStateListOf<ServiceHealthItem>().apply {
            addAll(ServiceHealthPolicy.defaultServices())
        }
    }

    LaunchedEffect(refreshTrigger) {
        for (idx in services.indices) {
            val item = services[idx]
            services[idx] = item.copy(state = ServiceHealthItem.HealthState.CHECKING, latencyMs = null, detail = "Pinging...")
        }
        withContext(Dispatchers.IO) {
            for (idx in services.indices) {
                val item = services[idx]
                val started = System.currentTimeMillis()
                val (online, codeText) = ServiceHealthPolicy.probeEndpoint(UptimeOkHttp, item.endpoint)
                val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                withContext(Dispatchers.Main) {
                    services[idx] = item.copy(
                        state = if (online) ServiceHealthItem.HealthState.ONLINE else ServiceHealthItem.HealthState.OFFLINE,
                        latencyMs = if (online) elapsed else null,
                        detail = if (online) "$codeText · ${ThemePolicy.normalizeServiceLatencyMs(elapsed)}" else codeText
                    )
                }
            }
        }
    }

    val onlineCount = services.count { it.state == ServiceHealthItem.HealthState.ONLINE }
    val avgLatency = services.mapNotNull { it.latencyMs }.takeIf { it.isNotEmpty() }?.average()?.toLong()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(SurfaceElevated)
            .border(1.dp, CardBorder.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(ElectricViolet.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Speed, contentDescription = null, tint = ElectricViolet)
                }
                Column {
                    Text(
                        text = "$onlineCount / ${services.size} Services Online",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary
                    )
                    Text(
                        text = "Avg latency: ${ThemePolicy.normalizeServiceLatencyMs(avgLatency)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
            Button(
                onClick = { refreshTrigger++ },
                colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet, contentColor = Color.Black),
                shape = RoundedCornerShape(50)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Ping", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }

    val grouped = services.groupBy { it.category }
    grouped.forEach { (category, groupItems) ->
        Text(
            text = category.uppercase(),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp),
            color = ElectricViolet,
            modifier = Modifier.padding(top = 6.dp, start = 4.dp)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(SurfaceElevated)
                .border(1.dp, CardBorder.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
        ) {
            groupItems.forEachIndexed { idx, svc ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(svc.name, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(svc.detail, color = TextSecondary, fontSize = 11.5.sp)
                    }
                    when (svc.state) {
                        ServiceHealthItem.HealthState.CHECKING -> {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ElectricViolet)
                        }
                        ServiceHealthItem.HealthState.ONLINE -> {
                            Icon(Icons.Default.CheckCircle, contentDescription = "Online", tint = Color(0xFF10B981), modifier = Modifier.size(20.dp))
                        }
                        ServiceHealthItem.HealthState.OFFLINE -> {
                            Icon(Icons.Default.ErrorOutline, contentDescription = "Offline", tint = Color(0xFFF87171), modifier = Modifier.size(20.dp))
                        }
                    }
                }
                if (idx < groupItems.size - 1) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = Color.White.copy(alpha = 0.06f)
                    )
                }
            }
        }
    }
}

@Composable
fun BuildInfoAndChangelogCard(
    context: Context,
    onOpenServiceUptime: () -> Unit
) {
    val updateManager = remember { AppUpdateManager.getInstance(context) }
    val versionName = remember { updateManager.getCurrentVersionName() }
    val versionCode = remember { updateManager.getCurrentVersionCode() }
    var changelogExpanded by remember { mutableStateOf(true) }

    val changelogItems = remember {
        listOf(
            "Audio Engine: Parametric 12-band EQ, AutoEq profiles, spatial 3D/reverb/compressor/limiter & hi-res USB DAC hardware support",
            "Live Canvas & Lyrics: Keyless motion video canvas resolver, kinetic word/syllable flow & multi-provider lyrics waterfall",
            "Discovery & AI: Song DNA sonic radar, Music Flow mood mixes, BYOK Gemini/OpenRouter AI playlists & local dictionary",
            "Ecosystem & Continuity: Google Cast, Navidrome/Subsonic, Jellyfin, ListenBrainz user scrobbling, Spotify sync & Wave Connect (LAN + ADB USB)",
            "Platform & Customization: Android Auto tree & TV Leanback, 11 home widgets, deep links, crash screen, ZIP backup + CSV/M3U importer, Material You, Monochrome, DPI scaler, multi-alias launcher icons & Service Uptime"
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(SurfaceElevated)
            .border(1.dp, CardBorder.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenServiceUptime)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.CloudDone, contentDescription = null, tint = ElectricViolet, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Service Uptime Monitor", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("Check live health & latency for all streaming/lyrics APIs", color = TextSecondary, fontSize = 12.sp)
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = Color.White.copy(alpha = 0.06f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Info, contentDescription = null, tint = ElectricViolet, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Build & Architecture Info", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(
                    "v$versionName (Build $versionCode) • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) • ABI ${Build.SUPPORTED_ABIS.firstOrNull() ?: "universal"}",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = Color.White.copy(alpha = 0.06f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { changelogExpanded = !changelogExpanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.History, contentDescription = null, tint = ElectricViolet, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Release Changelog", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text("What is included in this release", color = TextSecondary, fontSize = 12.sp)
            }
            Icon(
                imageVector = if (changelogExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = TextSecondary
            )
        }

        AnimatedVisibility(visible = changelogExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                changelogItems.forEach { note ->
                    Text(
                        text = "• $note",
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                        color = TextSecondary
                    )
                }
            }
        }
    }
}
