@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.audioflow

import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.view.TextureView
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import android.os.ParcelFileDescriptor
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class OriginalVideoUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun playerView(): PlayerView? = ui.activity.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)?.parent as? PlayerView

    private fun shell(command: String) {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    @Test fun renderedVideoSeeksAndReturnsFromFullscreenWithPosition() {
        val activity = ui.activity
        val clip = File.createTempFile("video-controls-", ".mp4", activity.cacheDir)
        // Generated solid color and sine tone to exercise Android decoding without a network dependency.
        InstrumentationRegistry.getInstrumentation().context.assets.open("video-controls.mp4").use { input ->
            clip.outputStream().use { input.copyTo(it) }
        }
        try {
            var result: Pair<Long, Boolean>? = null
            ui.runOnUiThread {
                assertTrue(activity.applicationInfo.loadIcon(activity.packageManager) is AdaptiveIconDrawable)
                activity.setContent {
                    MaterialTheme {
                        OriginalVideoScreen(activity, "test", "영상 조작 검사", 3000, 1f, false, load = {
                            ProgressiveMediaSource.Factory(DefaultDataSource.Factory(activity))
                                .createMediaSource(MediaItem.fromUri(android.net.Uri.fromFile(clip)))
                        }) { position, resume -> result = position to resume }
                    }
                }
            }
            ui.waitUntil(20_000) {
                ui.runOnUiThread {
                    val view = playerView()
                    val picture = (view?.videoSurfaceView as? TextureView)?.getBitmap(1, 1)
                    val pixel = picture?.getPixel(0, 0) ?: Color.BLACK
                    picture?.recycle()
                    view?.player?.playbackState == Player.STATE_READY && Color.blue(pixel) > 140 && Color.red(pixel) < 90
                }
            }
            ui.runOnIdle {
                val view = checkNotNull(playerView())
                val player = checkNotNull(view.player)
                assertEquals(3000, player.currentPosition)
                assertFalse(player.playWhenReady)
                view.showController()
                assertTrue(view.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd_with_amount).performClick())
                assertEquals(13000, player.currentPosition)
                assertTrue(view.findViewById<View>(androidx.media3.ui.R.id.exo_fullscreen).performClick())
            }
            ui.onNodeWithText("오디오로").assertDoesNotExist()
            ui.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("오디오로").assertExists().performClick()
            ui.runOnIdle { assertEquals(13000L to false, result) }
        } finally {
            clip.delete()
        }
    }

    @Test fun pictureInPictureKeepsPlaybackAndExpandsAtTheSamePosition() {
        val activity = ui.activity
        assumeTrue(activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        val clip = File.createTempFile("video-pip-", ".mp4", activity.cacheDir)
        InstrumentationRegistry.getInstrumentation().context.assets.open("video-controls.mp4").use { input ->
            clip.outputStream().use { input.copyTo(it) }
        }
        try {
            ui.runOnUiThread {
                activity.setContent {
                    MaterialTheme {
                        OriginalVideoScreen(activity, "pip-test", "작은 창 검사", 3000, 0.5f, false, load = {
                            ProgressiveMediaSource.Factory(DefaultDataSource.Factory(activity))
                                .createMediaSource(MediaItem.fromUri(android.net.Uri.fromFile(clip)))
                        }) { _, _ -> }
                    }
                }
            }
            fun watchMode(expected: Boolean) = ui.waitUntil(15_000) {
                ui.runOnUiThread { activity.isInPictureInPictureMode == expected }
            }
            fun reopen() = shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${activity.packageName}/${activity.javaClass.name}")
            val button = ui.onNodeWithContentDescription("작은 창으로 재생")
            ui.waitUntil(15_000) { ui.onAllNodes(hasContentDescription("작은 창으로 재생")).fetchSemanticsNodes().isNotEmpty() }
            button.performClick()
            watchMode(true)
            ui.onNodeWithText("오디오로").assertDoesNotExist()
            val action = checkNotNull(PendingIntent.getBroadcast(activity, 0,
                Intent("app.audioflow.PIP_PLAYBACK").setPackage(activity.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE))
            action.send()
            ui.waitUntil(10_000) { ui.runOnUiThread { (playerView()?.player?.currentPosition ?: 0) > 3500 } }
            action.send()
            ui.waitUntil(5000) { ui.runOnUiThread { playerView()?.player?.playWhenReady == false } }
            val pausedAt = ui.runOnUiThread { checkNotNull(playerView()?.player).currentPosition }
            reopen()
            watchMode(false)
            ui.onNodeWithText("오디오로").assertExists()
            ui.runOnIdle {
                val player = checkNotNull(playerView()?.player)
                assertEquals(pausedAt, player.currentPosition)
                player.play()
            }
            shell("input keyevent KEYCODE_HOME")
            watchMode(true)
            ui.waitUntil(10_000) { ui.runOnUiThread { (playerView()?.player?.currentPosition ?: 0) > pausedAt + 500 } }
            reopen()
            watchMode(false)
            ui.runOnIdle { checkNotNull(playerView()?.player).pause() }
        } finally {
            clip.delete()
        }
    }
}
