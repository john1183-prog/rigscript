package com.example

import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver

/**
 * L0.2: when this process drew its first frame, for the Self-test's performance group ("cold start to first frame").
 * Android starts the clock at process creation ([Process.getStartElapsedRealtime]), so the number is a cold start by
 * definition; it is recorded once per process. The mark is made on the main thread right after the first draw
 * finished its CPU side, which is a proxy for "on screen", not the display's own timestamp.
 *
 * NOT DEVICE-TESTED (Android glue).
 */
object StartupClock {

    /** Milliseconds from process start to the first drawn frame; -1 until that frame has been drawn. */
    @Volatile
    var firstFrameMs: Long = -1L
        private set

    /** Call once, after `setContent`. A later call (the activity was recreated) does nothing. */
    fun watchFirstFrame(decor: View) {
        if (firstFrameMs >= 0L) return
        decor.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                decor.post {
                    if (firstFrameMs < 0L) firstFrameMs = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
                    decor.viewTreeObserver.removeOnDrawListener(this)
                }
            }
        })
    }
}
