package app.audioflow

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.media3.common.Player

private const val PIP_PLAYBACK = "app.audioflow.PIP_PLAYBACK"

@Composable
internal fun rememberVideoPictureInPicture(activity: ComponentActivity, player: Player): VideoPictureInPicture {
    val pip = remember(activity, player) { VideoPictureInPicture(activity, player) }
    DisposableEffect(pip) {
        pip.attach()
        onDispose { pip.detach() }
    }
    return pip
}

internal class VideoPictureInPicture(private val activity: ComponentActivity, private val player: Player) {
    private val supported = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    var active by mutableStateOf(activity.isInPictureInPictureMode)
        private set
    var available by mutableStateOf(false)
        private set
    private val playing get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED

    private val modeChanged = Consumer<PictureInPictureModeChangedInfo> { active = it.isInPictureInPictureMode }
    private val goHome = Runnable { if (playing) enter() }
    private val playbackChanged = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_VIDEO_SIZE_CHANGED, Player.EVENT_PLAYER_ERROR)) update()
        }
    }
    private val playbackAction = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != PIP_PLAYBACK || !activity.isInPictureInPictureMode || !available) return
            if (playing) player.pause()
            else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
            }
        }
    }

    fun attach() {
        if (!supported) return
        ContextCompat.registerReceiver(activity, playbackAction, IntentFilter(PIP_PLAYBACK), ContextCompat.RECEIVER_NOT_EXPORTED)
        activity.addOnPictureInPictureModeChangedListener(modeChanged)
        if (Build.VERSION.SDK_INT < 31) activity.addOnUserLeaveHintListener(goHome)
        player.addListener(playbackChanged)
        update()
    }

    fun detach() {
        if (!supported) return
        player.removeListener(playbackChanged)
        activity.removeOnPictureInPictureModeChangedListener(modeChanged)
        if (Build.VERSION.SDK_INT < 31) activity.removeOnUserLeaveHintListener(goHome)
        activity.unregisterReceiver(playbackAction)
        if (!activity.isDestroyed) activity.setPictureInPictureParams(PictureInPictureParams.Builder()
            .setActions(emptyList())
            .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(false) }
            .build())
    }

    fun open() {
        if (!enter()) Toast.makeText(activity, "Android 설정에서 AudioFlow의 PIP를 허용해 주세요.", Toast.LENGTH_SHORT).show()
    }

    private fun enter(): Boolean = available && !activity.isInPictureInPictureMode && runCatching {
        activity.enterPictureInPictureMode(parameters())
    }.getOrDefault(false)

    private fun update() {
        available = player.playerError == null && player.videoSize.width > 0 &&
            player.playbackState in Player.STATE_BUFFERING..Player.STATE_ENDED
        if (!activity.isDestroyed) activity.setPictureInPictureParams(parameters())
    }

    private fun parameters(): PictureInPictureParams {
        val size = player.videoSize
        val ratio = if (size.height > 0) size.width * size.pixelWidthHeightRatio / size.height else 16f / 9f
        val action = if (available) {
            val icon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            val title = if (playing) "일시정지" else "재생"
            val pending = PendingIntent.getBroadcast(activity, 0, Intent(PIP_PLAYBACK).setPackage(activity.packageName),
                PendingIntent.FLAG_IMMUTABLE)
            listOf(RemoteAction(Icon.createWithResource(activity, icon), title, title, pending))
        } else emptyList()
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio.coerceIn(0.42f, 2.38f) * 1000).toInt(), 1000))
            .setActions(action)
            .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(available && playing) }
            .build()
    }
}
