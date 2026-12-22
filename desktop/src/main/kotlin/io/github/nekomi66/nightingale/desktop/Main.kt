package io.github.nekomi66.nightingale.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.music.nightingale.ui.player.PlayerBack
import java.awt.Dimension
import javax.imageio.ImageIO

fun main() {
    DesktopDiagnosticReporting.init()
    DesktopStore.init()
    val backend = DesktopMusicBackend()
    val engine = DesktopAudioEngine(backend)
    var toastBridge: ((String) -> Unit)? = null
    DesktopPlatformHosts.install(engine) { msg -> toastBridge?.invoke(msg) }

    val windowIcon = runCatching {
        Thread.currentThread().contextClassLoader
            ?.getResourceAsStream("icon.png")
            ?.use { ImageIO.read(it) }
            ?.toPainter()
    }.getOrNull()

    application {
        val windowState = rememberWindowState(
            width = 1280.dp,
            height = 820.dp,
            position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center),
        )
        var searchFocusSignal by remember { mutableIntStateOf(0) }
        var playerExpanded by remember { mutableStateOf(false) }

        Window(
            onCloseRequest = {
                engine.shutdown()
                exitApplication()
            },
            title = "Nightingale Music · 夜莺音乐",
            icon = windowIcon,
            state = windowState,
            onPreviewKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown) return@Window false
                when {
                    event.key == Key.Escape -> {
                        if (PlayerBack.dispatch()) true
                        else if (playerExpanded) {
                            playerExpanded = false
                            true
                        } else {
                            false
                        }
                    }
                    event.isCtrlPressed && event.key == Key.F -> {
                        playerExpanded = false
                        searchFocusSignal++
                        true
                    }
                    event.isCtrlPressed && event.key == Key.DirectionRight -> {
                        engine.next()
                        true
                    }
                    event.isCtrlPressed && event.key == Key.DirectionLeft -> {
                        engine.previous()
                        true
                    }
                    event.isCtrlPressed && event.key == Key.DirectionUp -> {
                        engine.setVolume(engine.volume.value + 0.05f)
                        true
                    }
                    event.isCtrlPressed && event.key == Key.DirectionDown -> {
                        engine.setVolume(engine.volume.value - 0.05f)
                        true
                    }
                    else -> false
                }
            },
        ) {
            window.minimumSize = Dimension(960, 640)
            NightingaleDesktopApp(
                backend = backend,
                engine = engine,
                searchFocusSignal = searchFocusSignal,
                playerExpanded = playerExpanded,
                onPlayerExpandedChange = { playerExpanded = it },
                onNotice = { toastBridge?.invoke(it) },
            )
        }
    }
}
