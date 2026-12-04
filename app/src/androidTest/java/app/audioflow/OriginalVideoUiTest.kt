@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.audioflow

import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class OriginalVideoUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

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
            fun playerView(): PlayerView? = activity.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)?.parent as? PlayerView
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
}
