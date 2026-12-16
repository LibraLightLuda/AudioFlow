@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.audioflow

import androidx.core.content.edit

import android.content.Context
import android.media.MediaCodecList
import android.net.ConnectivityManager
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.media3.common.MimeTypes

internal class VideoPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("original-video", Context.MODE_PRIVATE)
    var maximum: Boolean
        get() = prefs.getBoolean("maximum", false)
        set(value) = prefs.edit { putBoolean("maximum", value) }
    var rotate: Boolean
        get() = prefs.getBoolean("rotate", true)
        set(value) = prefs.edit { putBoolean("rotate", value) }
}

@Composable
internal fun VideoSettings() {
    val context = LocalContext.current
    val prefs = remember(context) { VideoPreferences(context) }
    var maximum by remember { mutableStateOf(prefs.maximum) }
    var rotate by remember { mutableStateOf(prefs.rotate) }
    for (high in listOf(false, true)) {
        ListItem(
            headlineContent = { Text(if (high) "항상 최고 화질" else "자동") },
            supportingContent = { Text(if (high) "기기에서 재생할 수 있는 가장 높은 화질을 선택해요. 모바일 데이터 사용량이 늘어날 수 있어요."
                else "영상을 열 때 화면 크기에 맞춰 선택해요. 데이터 요금이 적용되는 연결에서는 최대 720p를 우선해요.") },
            trailingContent = { RadioButton(maximum == high, onClick = null) },
            modifier = Modifier.selectable(maximum == high, role = Role.RadioButton) {
                prefs.maximum = high
                maximum = high
            },
        )
    }
    ListItem(headlineContent = { Text("전체화면 자동 회전") },
        supportingContent = { Text("가로 영상만 가로로 전환하고, 전체화면을 닫으면 원래 화면 방향으로 돌아가요.") },
        trailingContent = { Switch(rotate, { prefs.rotate = it; rotate = it }) })
}

internal fun autoVideoTarget(shortSide: Int, metered: Boolean): Int =
    if (metered) minOf(shortSide, 720) else shortSide

internal fun Context.videoTarget(maximum: Boolean): Int {
    if (maximum) return Int.MAX_VALUE
    val display = resources.displayMetrics
    return autoVideoTarget(minOf(display.widthPixels, display.heightPixels),
        getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)
}

internal fun chooseResolution(available: List<Int>, target: Int): Int =
    available.filter { it <= target }.maxOrNull() ?: available.min()

// Prefer a widely supported codec at equal resolution, never a lower tier just for muxed audio.
internal fun rankedVariants(streams: List<OriginalVideoStreams>) =
    streams.sortedWith(compareByDescending<OriginalVideoStreams> { it.resolution }
        .thenByDescending { it.fps }
        .thenByDescending { it.codec.startsWith("avc") }
        .thenByDescending { it.audio == null })

internal fun deviceVariants(streams: List<OriginalVideoStreams>): List<OriginalVideoStreams> {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder }
    return rankedVariants(streams).filter { stream ->
        val mime = MimeTypes.getVideoMediaMimeType(stream.codec)
        mime == null || decoders.any { decoder ->
            decoder.supportedTypes.contains(mime) && runCatching {
                val caps = decoder.getCapabilitiesForType(mime).videoCapabilities ?: return@runCatching false
                if (stream.width <= 0) true
                else if (stream.fps > 0) caps.areSizeAndRateSupported(stream.width, stream.height, stream.fps.toDouble())
                else caps.isSizeSupported(stream.width, stream.height)
            }.getOrDefault(false)
        }
    }.ifEmpty { throw CatalogException("기기에서 지원하는 영상 화질을 찾지 못했어요.") }
}
