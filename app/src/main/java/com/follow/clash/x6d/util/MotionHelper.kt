package com.follow.clash.x6d.util

import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * M3E (Material 3 Expressive) lightweight motion helper tuned for MT6752 + Mali-T760 MP2.
 * Uses only GPU-composited alpha/scale/translation properties and honors the user's motion toggle.
 */
object MotionHelper {
    private val expressiveInterpolator = OvershootInterpolator(1.1f)

    fun pulseClick(view: View, enabled: Boolean) {
        if (!enabled) return
        view.animate().cancel()
        view.scaleX = 0.96f
        view.scaleY = 0.96f
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(expressiveInterpolator)
            .start()
    }

    fun fadeEnter(view: View, enabled: Boolean) {
        view.animate().cancel()
        if (!enabled) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        view.alpha = 0f
        view.translationY = 14f
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180L)
            .start()
    }
}
