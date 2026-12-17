package com.mek.carmusic

import android.content.Context
import android.graphics.Canvas

/**
 * Reused per-frame state handed to every spectrum renderer. The host owns the analyzer and
 * animation clock; renderers only read this object and draw.
 */
internal class SpectrumFrame {
    var detail = 2
    var width = 0f
    var height = 0f
    var scale = 1f
    var density = 1f
    lateinit var palette: LedPalette

    var bands: FloatArray = EMPTY_FLOATS
    var displayBands: FloatArray = EMPTY_FLOATS
    var peaks: FloatArray = EMPTY_FLOATS
    var displayPeaks: FloatArray = EMPTY_FLOATS
    var bandCenters: FloatArray = EMPTY_FLOATS

    var level = 0f
    var leftLevel = 0f
    var rightLevel = 0f
    var bass = 0f
    /** Transient strength from the audio spectrum, independent of lyric timing. */
    var audioPulse = 0f
    var beatEnv = 0f
    /** Envelope and travel time of a lyric change. */
    var pulseEnv = 0f
    var pulseT = 1f
    var waveX = 0f
    var playing = false
    var hasSignal = false

    var samples: FloatArray = EMPTY_FLOATS
    var sampleCount = 0
    var sampleRate = 44_100

    var timeMs = 0L
    var animMs = 0L
    var deltaSec = 0f

    var spectrumOnly = false
    var lyricsBottom = 0f
    var anchorVisible = false
    var anchorCenterY = 0f
    var anchorTop = 0f
    var anchorBottom = 0f

    fun dp(value: Float): Float = value * scale * density
}

private val EMPTY_FLOATS = FloatArray(0)

internal fun withAlpha(color: Int, alpha: Int): Int =
    (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

internal interface SpectrumRenderer {
    /** Called on size changes and right after the renderer is attached to a laid-out host. */
    fun onSizeChanged(frame: SpectrumFrame) {}

    /** Draw the style background and body. The host draws readability chrome afterwards. */
    fun draw(canvas: Canvas, frame: SpectrumFrame)

    /** Seed static content for a dialog preview. Not used by the live host. */
    fun warmUp(frame: SpectrumFrame) {}
}

internal object SpectrumRenderers {
    fun create(style: SpectrumStyle, context: Context? = null, preview: Boolean = false): SpectrumRenderer = when (style) {
        SpectrumStyle.BLADE_RIDGE -> BladeRidgeRenderer(context?.let { BladeArt.sky(it, preview) })
        SpectrumStyle.BLADE_GEAR -> BladeGearRenderer(context?.let { BladeArt.sky(it, preview) })
        SpectrumStyle.BLADE_PROJECTION -> BladeProjectionRenderer(context?.let { BladeArt.sky(it, preview) })
        SpectrumStyle.BLADE_FIELD -> BladeFieldRenderer(context?.let { BladeArt.sky(it, preview) })
        SpectrumStyle.TREASURY_GATES -> TreasuryGatesRenderer(context?.let { TreasuryArt.city(it, preview) })
        SpectrumStyle.TREASURY_CHAIN -> TreasuryChainRenderer(context?.let { TreasuryArt.city(it, preview) })
        SpectrumStyle.TREASURY_RIFT -> TreasuryRiftRenderer(context?.let { TreasuryArt.city(it, preview) })
        SpectrumStyle.SABER_LIGHT -> SaberLightRenderer(context?.let { SaberArt.lake(it, preview) })
        SpectrumStyle.SABER_WIND -> SaberWindRenderer(context?.let { SaberArt.lake(it, preview) })
        SpectrumStyle.SABER_AVALON -> SaberAvalonRenderer(context?.let { SaberArt.avalon(it, preview) })
        SpectrumStyle.SPRING -> SpringRenderer()
        SpectrumStyle.SUMMER -> SummerRenderer()
        SpectrumStyle.AUTUMN -> AutumnRenderer()
        SpectrumStyle.WINTER -> WinterRenderer()
        SpectrumStyle.LED_EQUALIZER -> LedEqualizerRenderer()
        SpectrumStyle.RADIAL_CORONA -> RadialCoronaRenderer()
        SpectrumStyle.SIDE_COLUMNS -> SideColumnsRenderer()
        SpectrumStyle.STARDUST -> StardustRenderer()
        SpectrumStyle.TIME_TUNNEL -> TimeTunnelRenderer()
        SpectrumStyle.BEAT_GRID -> BeatGridRenderer()
        SpectrumStyle.LYRA_DYNAMIC -> LyraDynamicRenderer()
        SpectrumStyle.LYRA_POP -> LyraPopRenderer()
        SpectrumStyle.LYRA_ROCK -> LyraRockRenderer()
        SpectrumStyle.LYRA_GUFENG -> LyraGufengRenderer()
        SpectrumStyle.LYRA_EMO -> LyraEmoRenderer()
        SpectrumStyle.LYRA_DREAM -> LyraDreamRenderer()
        SpectrumStyle.LYRA_OCEAN -> LyraOceanRenderer()
        SpectrumStyle.LYRA_CYBER -> LyraCyberRenderer()
    }
}
