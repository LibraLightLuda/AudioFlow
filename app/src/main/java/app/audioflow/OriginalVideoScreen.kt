@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.audioflow

import android.content.Context
import android.content.pm.ActivityInfo
import android.widget.Toast
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.media3.common.VideoSize
import androidx.media3.ui.AspectRatioFrameLayout
import android.view.LayoutInflater
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class VideoChoice(val resolution: Int, val source: () -> MediaSource)

private suspend fun originalVideoSources(id: String): List<VideoChoice> = withContext(Dispatchers.IO) {
    val streams = deviceVariants(YoutubeCatalog.resolveOriginalVideo(id))
    val factory = ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(PrivateNetwork.stream).setUserAgent(BROWSER_AGENT))
    streams.map { variant ->
        VideoChoice(variant.resolution) {
            val video = factory.createMediaSource(MediaItem.fromUri(variant.video))
            variant.audio?.let { MergingMediaSource(true, true, video, factory.createMediaSource(MediaItem.fromUri(it))) } ?: video
        }
    }
}

private fun newOriginalVideoPlayer(context: Context): ExoPlayer = ExoPlayer.Builder(context)
    .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
    .setHandleAudioBecomingNoisy(true)
    .setSeekBackIncrementMs(10_000)
    .setSeekForwardIncrementMs(10_000)
    .setLoadControl(DefaultLoadControl.Builder().setTargetBufferBytes(16 * 1024 * 1024)
        .setPrioritizeTimeOverSizeThresholds(false).build())
    .build()

@Composable
internal fun OriginalVideoScreen(
    activity: ComponentActivity, id: String, title: String, initialPosition: Long, speed: Float, initiallyPlaying: Boolean,
    load: suspend (String) -> List<VideoChoice> = ::originalVideoSources,
    close: (position: Long, resume: Boolean) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = remember(id) { newOriginalVideoPlayer(activity).apply { setPlaybackSpeed(speed) } }
    val pip = rememberVideoPictureInPicture(activity, player)
    var position by rememberSaveable { mutableLongStateOf(initialPosition) }
    var resumeVideo by rememberSaveable { mutableStateOf(initiallyPlaying) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var keepScreenOn by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(false) }
    var menuOpen by remember(fullscreen, pip.active) { mutableStateOf(false) }

    val prefs = remember(activity) { VideoPreferences(activity) }
    var maximum by rememberSaveable { mutableStateOf(prefs.maximum) }
    var manual by rememberSaveable { mutableStateOf<Int?>(null) }
    var choices by remember { mutableStateOf(emptyList<VideoChoice>()) }
    var current by remember { mutableStateOf<VideoChoice?>(null) }
    var frame by remember { mutableStateOf(VideoSize.UNKNOWN) }
    var zoom by rememberSaveable(fullscreen) { mutableStateOf(false) }
    var recovered by remember { mutableStateOf(false) }
    var fallback by remember { mutableStateOf<VideoChoice?>(null) }

    fun switchTo(choice: VideoChoice) {
        if (current == choice && error == null) return
        if (player.mediaItemCount > 0 && !loading) {
            position = player.currentPosition.coerceAtLeast(0)
            resumeVideo = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        }
        current = choice
        error = null
        player.setMediaSource(choice.source(), position)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) player.prepare()
        player.playWhenReady = resumeVideo && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    fun selectQuality(high: Boolean, fixed: Int?) {
        if (fixed == null) {
            prefs.maximum = high
            maximum = high
        }
        manual = fixed
        recovered = false
        val wanted = chooseResolution(choices.map { it.resolution }, fixed ?: activity.videoTarget(high))
        switchTo(choices.first { it.resolution == wanted })
    }

    fun exit() {
        val started = player.mediaItemCount > 0
        val resume = (if (started) player.playWhenReady else resumeVideo) && player.playbackState != Player.STATE_ENDED
        if (started) position = player.currentPosition.coerceAtLeast(0)
        player.pause()
        close(position, resume)
    }

    BackHandler(enabled = !pip.active) { if (fullscreen) fullscreen = false else exit() }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) frame = videoSize
            }
            override fun onPlayerError(failure: PlaybackException) {
                // Retry only a decoder failure, once. Never loop on HTTP or access errors.
                val lower = choices.firstOrNull { it.resolution < (current?.resolution ?: 0) }
                if (!recovered && failure.errorCode in 4000..4999 && lower != null) {
                    recovered = true
                    fallback = lower
                    return
                }
                error = if (failure.errorCode in 4000..4999) "기기에서 이 영상 형식을 재생할 수 없어요." else playbackError(failure)
            }
            override fun onEvents(player: Player, events: Player.Events) {
                keepScreenOn = player.playWhenReady && player.playerError == null &&
                    player.playbackState in setOf(Player.STATE_READY, Player.STATE_BUFFERING)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                if (player.mediaItemCount > 0) position = player.currentPosition.coerceAtLeast(0)
            }
            // A visible PiP activity is paused, but it is still started.
            if (event == Lifecycle.Event.ON_STOP) {
                if (player.mediaItemCount > 0) position = player.currentPosition.coerceAtLeast(0)
                resumeVideo = false
                player.pause()
                player.stop()
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(fallback) {
        val lower = fallback ?: return@LaunchedEffect
        fallback = null
        if (player.playerError != null) {
            Toast.makeText(activity, "영상 디코딩에 실패해 ${lower.resolution}p로 전환해요.", Toast.LENGTH_SHORT).show()
            switchTo(lower)
        }
    }
    val wide = frame.width * frame.pixelWidthHeightRatio > frame.height
    if (fullscreen && !pip.active && wide && prefs.rotate) DisposableEffect(activity) {
        val previous = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose { activity.requestedOrientation = previous }
    }
    if (fullscreen && !pip.active) DisposableEffect(activity) {
        val insets = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        val previous = insets.systemBarsBehavior
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            insets.show(WindowInsetsCompat.Type.systemBars())
            insets.systemBarsBehavior = previous
        }
    }
    LaunchedEffect(attempt) {
        loading = true
        error = null
        try {
            choices = load(id).distinctBy { it.resolution }.sortedByDescending { it.resolution }
            val wanted = chooseResolution(choices.map { it.resolution }, manual ?: activity.videoTarget(maximum))
            recovered = false
            switchTo(choices.first { it.resolution == wanted })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = catalogError(failure)
        } finally {
            loading = false
        }
    }

    val quality: @Composable () -> Unit = {
        if (choices.isNotEmpty() && !loading) {
            val actual = if (error == null) minOf(frame.width, frame.height) else 0
            QualityMenu(choices, actual, maximum, manual, menuOpen, { menuOpen = it }, ::selectQuality)
        }
    }
    val windowInsets = if (pip.active) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    Column(Modifier.fillMaxSize().background(Color.Black).then(windowInsets)) {
        if (!fullscreen && !pip.active) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::exit) { Text("오디오로") }
                Text(title, Modifier.weight(1f).padding(end = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                quality()
                if (pip.available) PiPButton(pip::open)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = {
                    (LayoutInflater.from(it).inflate(R.layout.original_video, null, false) as PlayerView).apply {
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { controlsVisible = it == View.VISIBLE })
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.player = null; it.keepScreenOn = false },
                update = { view ->
                    if (view.player !== player) view.player = player
                    view.setShowPreviousButton(false)
                    view.setShowNextButton(false)
                    view.setFullscreenButtonClickListener { fullscreen = it }
                    view.setFullscreenButtonState(fullscreen)
                    view.resizeMode = if (fullscreen && zoom && !pip.active) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        else AspectRatioFrameLayout.RESIZE_MODE_FIT
                    view.keepScreenOn = keepScreenOn
                    view.useController = !pip.active && !loading && error == null
                },
            )
            if (fullscreen && !pip.active && (controlsVisible || menuOpen || error != null)) {
                Row(Modifier.align(Alignment.TopEnd).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { zoom = !zoom }) { Text(if (zoom) "화면 맞춤" else "화면 채우기") }
                    Spacer(Modifier.width(6.dp))
                    quality()
                    if (pip.available) PiPButton(pip::open)
                }
            }
            if (loading && !pip.active) CircularProgressIndicator(Modifier.size(38.dp))
            error?.takeUnless { pip.active }?.let { problem ->
                Column(Modifier.fillMaxWidth().padding(24.dp).background(MaterialTheme.colorScheme.surface).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(problem)
                    Row {
                        TextButton(onClick = ::exit) { Text("오디오로 돌아가기") }
                        TextButton(onClick = {
                            if (player.mediaItemCount > 0) position = player.currentPosition.coerceAtLeast(0)
                            resumeVideo = true
                            attempt++
                        }) { Text("다시 시도") }
                    }
                }
            }
        }
    }
}

@Composable
private fun PiPButton(open: () -> Unit) {
    FilledTonalIconButton(onClick = open) {
        Icon(painterResource(R.drawable.ic_picture_in_picture), "작은 창으로 재생")
    }
}

@Composable
private fun QualityMenu(
    choices: List<VideoChoice>, actual: Int, maximum: Boolean, manual: Int?,
    expanded: Boolean, expand: (Boolean) -> Unit, choose: (Boolean, Int?) -> Unit,
) {
    Box {
        FilledTonalButton(onClick = { expand(true) }, contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.semantics { contentDescription = "영상 화질" }) {
            Text(if (actual > 0) "${actual}p ▾" else "화질 ▾", maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expand(false) }) {
            Text("기본 화질", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
            for (high in listOf(false, true)) {
                DropdownMenuItem(text = { Text(if (high) "항상 최고 화질" else "자동") },
                    trailingIcon = { RadioButton(manual == null && maximum == high, null) },
                    onClick = { expand(false); choose(high, null) })
            }
            HorizontalDivider()
            Text("이 영상만", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
            choices.forEach { choice ->
                DropdownMenuItem(text = { Text("${choice.resolution}p") },
                    trailingIcon = { RadioButton(manual == choice.resolution, null) },
                    onClick = { expand(false); choose(maximum, choice.resolution) })
            }
        }
    }
}
