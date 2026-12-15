package com.mek.carmusic

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@UnstableApi
class FutureAudioDeviceTest {
    @Test fun independentStereoMetersKeepInputIntactAndMirrorMono() {
        val stereo = ByteBuffer.allocate(400).order(ByteOrder.LITTLE_ENDIAN)
        repeat(100) { stereo.putShort(16384).putShort(-8192) }
        stereo.rewind()
        try {
            SpectrumAudioTap.flush(44100, 2, C.ENCODING_PCM_16BIT)
            SpectrumAudioTap.handleBuffer(stereo)
            assertEquals(0, stereo.position())
            assertEquals(.5f, SpectrumAudioTap.leftLevel, .0001f)
            assertEquals(.25f, SpectrumAudioTap.rightLevel, .0001f)
            val mono = FloatArray(100)
            SpectrumAudioTap.copyLatest(mono, 100)
            assertEquals(.125f, mono.last(), .0001f)
            SpectrumAudioTap.flush(48000, 1, C.ENCODING_PCM_FLOAT)
            val floats = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
            repeat(16) { floats.putFloat(-.7f) }
            floats.rewind()
            SpectrumAudioTap.handleBuffer(floats)
            assertEquals(.7f, SpectrumAudioTap.leftLevel, .0001f)
            assertEquals(SpectrumAudioTap.leftLevel, SpectrumAudioTap.rightLevel, .0001f)
            assertEquals(0, floats.position())
        } finally { SpectrumAudioTap.reset() }
    }
}
