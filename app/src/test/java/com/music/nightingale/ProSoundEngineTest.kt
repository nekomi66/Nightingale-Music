package com.music.nightingale

import com.music.nightingale.playback.audio.AudioBlock
import com.music.nightingale.playback.fusion.ProSoundBus
import com.music.nightingale.playback.fusion.ProSoundFloatStage
import com.music.nightingale.playback.fusion.ProSoundMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ProSoundEngineTest {

    @Test
    fun offModeIsBitExactBypass() {
        ProSoundBus.selectMode(ProSoundMode.OFF)
        val stage = ProSoundFloatStage(isAudible = { false })
        stage.configure(48_000, 2)
        val frames = 256
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        block.setFrameCount(frames)
        for (i in 0 until frames * 2) {
            block.samples[i] = sin(2.0 * PI * 440.0 * (i / 2) / 48_000.0).toFloat() * 0.5f
        }
        val original = block.samples.copyOf()
        stage.process(block)
        for (i in original.indices) {
            assertEquals("OFF mode must preserve samples bit-identically", original[i], block.samples[i], 0f)
        }
    }

    @Test
    fun flagshipModesProcessCleanlyWithoutNanOrClipping() {
        val stage = ProSoundFloatStage(isAudible = { true })
        stage.configure(48_000, 2)
        val frames = 1024
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (mode in listOf(
            ProSoundMode.PANORAMIC_ATMOS,
            ProSoundMode.MASTER_ENHANCE,
            ProSoundMode.SURROUND_5_1,
            ProSoundMode.TUBE_HIFI,
            ProSoundMode.LIVE_CONCERT,
        )) {
            ProSoundBus.selectMode(mode)
            block.setFrameCount(frames)
            for (i in 0 until frames * 2) {
                val f = i / 2
                val ch = i % 2
                val freq = if (ch == 0) 220.0 else 660.0
                block.samples[i] = (sin(2.0 * PI * freq * f / 48_000.0) * 0.45).toFloat()
            }
            stage.process(block)
            for (i in 0 until frames * 2) {
                val s = block.samples[i]
                assertFalse("NaN output in $mode", s.isNaN())
                assertFalse("Infinite output in $mode", s.isInfinite())
                assertTrue("Sample clipped past +-1.0 in $mode: $s", s in -1.0f..1.0f)
            }
        }
        ProSoundBus.selectMode(ProSoundMode.OFF)
    }
}
