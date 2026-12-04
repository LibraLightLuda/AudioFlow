@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.audioflow

import android.content.Context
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

private suspend fun originalVideoSource(id: String): MediaSource = withContext(Dispatchers.IO) {
    val streams = YoutubeCatalog.resolveOriginalVideo(id)
    val factory = ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(PrivateNetwork.stream).setUserAgent(BROWSER_AGENT))
    val video = factory.createMediaSource(MediaItem.fromUri(streams.video))
    streams.audio?.let { MergingMediaSource(true, true, video, factory.createMediaSource(MediaItem.fromUri(it))) } ?: video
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
    load: suspend (String) -> MediaSource = ::originalVideoSource,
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
            override fun onPlayerError(failure: PlaybackException) {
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
            val source = load(id)
            player.setMediaSource(source, position)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) player.prepare()
            if (resumeVideo && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) player.play()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = catalogError(failure)
        } finally {
            loading = false
        }
    }

    val windowInsets = if (pip.active) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    Column(Modifier.fillMaxSize().background(Color.Black).then(windowInsets)) {
        if (!fullscreen && !pip.active) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::exit) { Text("오디오로") }
                Text(title, Modifier.weight(1f).padding(end = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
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
                    view.keepScreenOn = keepScreenOn
                    view.useController = !pip.active && !loading && error == null
                },
            )
            if (fullscreen && !pip.active && pip.available && controlsVisible) {
                Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) { PiPButton(pip::open) }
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
