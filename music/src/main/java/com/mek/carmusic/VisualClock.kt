package com.mek.carmusic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.view.Choreographer
import android.view.View

/** One main-thread clock for all continuously animated player views, including dialog previews. */
internal object VisualClock : Choreographer.FrameCallback {
    val policy = VisualPolicy()
    private val tickers = ArrayList<VisualTicker>(4)
    private val dispatch = ArrayList<VisualTicker>(4)
    private var scheduled = false
    private var interactive = true
    private var foreground = false
    private var started = 0
    private var dispatching = false
    private val thermal = PowerManager.OnThermalStatusChangedListener { policy.thermalStatus = it }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            interactive = intent.action == Intent.ACTION_SCREEN_ON
            reschedule()
        }
    }

    fun resume(context: Context) {
        if (++started > 1) return
        foreground = true
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        interactive = power.isInteractive
        policy.thermalStatus = power.currentThermalStatus
        power.addThermalStatusListener(app.mainExecutor, thermal)
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(screen, filter)
        reschedule()
    }

    fun pause(context: Context) {
        if (--started > 0) return
        foreground = false
        reschedule()
        val app = context.applicationContext
        app.unregisterReceiver(screen)
        app.getSystemService(PowerManager::class.java).removeThermalStatusListener(thermal)
    }

    fun add(ticker: VisualTicker) {
        if (ticker in tickers) return
        tickers.add(ticker)
        if (!dispatching) reschedule()
    }

    fun remove(ticker: VisualTicker) {
        if (tickers.remove(ticker) && tickers.isEmpty() && !dispatching) reschedule()
    }

    private fun reschedule() {
        if (scheduled) Choreographer.getInstance().removeFrameCallback(this)
        scheduled = foreground && interactive && tickers.isNotEmpty()
        if (scheduled) Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        scheduled = false
        if (!foreground || !interactive) return
        dispatching = true
        // Callbacks may remove themselves or request their next frame.
        for (i in tickers.indices) dispatch.add(tickers[i])
        for (i in dispatch.indices) dispatch[i].tick(frameTimeNanos)
        dispatch.clear()
        dispatching = false
        if (tickers.isEmpty()) return

        var earliest = Long.MAX_VALUE
        for (i in tickers.indices) earliest = minOf(earliest, tickers[i].gate.due)
        // Wake in time for the VSync containing the next deadline, sleeping through skipped frames.
        val refresh = tickers[0].view.display?.refreshRate?.takeIf { it >= 15f } ?: 60f
        val delayMs = (earliest - System.nanoTime() - (1_000_000_000L / refresh).toLong()) / 1_000_000L
        scheduled = true
        Choreographer.getInstance().postFrameCallbackDelayed(this, delayMs.coerceAtLeast(0))
    }
}

/** Registration follows attachment. One-shot requests retain their deadline between draws. */
internal class VisualTicker(
    val view: View,
    private val kind: VisualKind,
    private val onTick: (Long) -> Unit,
) : View.OnAttachStateChangeListener {
    val gate = FrameGate()
    private var continuous = false
    private var requested = false

    init { view.addOnAttachStateChangeListener(this) }

    fun start() {
        continuous = true
        if (view.isAttachedToWindow) VisualClock.add(this)
    }

    fun request() {
        requested = true
        if (view.isAttachedToWindow) VisualClock.add(this)
    }

    fun stop() {
        continuous = false
        requested = false
        VisualClock.remove(this)
        gate.reset()
    }

    fun tick(now: Long) {
        if (!view.isAttachedToWindow || (!continuous && !requested)) return
        val rate = VisualClock.policy.fps(kind, now / 1_000_000, view.hasWindowFocus())
        if (!gate.accept(now, rate)) return
        requested = false
        if (view.windowVisibility == View.VISIBLE && view.isShown) onTick(now)
        if (!continuous && !requested) VisualClock.remove(this)
    }

    override fun onViewAttachedToWindow(v: View) {
        if (continuous || requested) VisualClock.add(this)
    }

    override fun onViewDetachedFromWindow(v: View) {
        VisualClock.remove(this)
        gate.reset()
    }
}
