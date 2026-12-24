/* Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.avium.systemui.lockscreen.util

import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.qs.QSExpansionPathInterpolator
import kotlin.math.roundToInt

/** A progress-driven spring morph between the lockscreen notification tile and drawer panel. */
internal class NotificationTileTransition(
    @Suppress("UNUSED_PARAMETER") path: QSExpansionPathInterpolator
) {
    private var spring: SpringAnimation? = null
    private var springCancelled = false
    private var source: View? = null
    private var target: ViewGroup? = null
    private var targetOutline: ViewOutlineProvider? = null
    private var offsetX = 0f
    private var offsetY = 0f
    private var sourceTranslationX = 0f
    private var sourceTranslationY = 0f
    private var sourceTranslationZ = 0f
    private var sourceWidth = 0
    private var sourceHeight = 0
    private val bounds = Rect()
    private var radius = 0f
    private var startRadius = 0f
    private var endRadius = 0f
    var isRunning = false
        private set

    val isPrepared: Boolean
        get() = source != null && target != null

    fun prepare(source: View, target: ViewGroup, startRadius: Float, endRadius: Float) {
        this.startRadius = startRadius
        this.endRadius = endRadius
        this.source = source
        this.target = target
        targetOutline = target.outlineProvider
        sourceTranslationX = source.translationX
        sourceTranslationY = source.translationY
        sourceTranslationZ = source.translationZ
        source.translationZ = target.z + source.resources.displayMetrics.density - source.elevation
        val from = IntArray(2)
        val to = IntArray(2)
        source.getLocationOnScreen(from)
        target.getLocationOnScreen(to)
        offsetX = (from[0] - to[0]).toFloat()
        offsetY = (from[1] - to[1]).toFloat()
        sourceWidth = source.width
        sourceHeight = source.height
        bounds.set(0, 0, target.width, target.height)
        radius = endRadius
        target.outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(bounds, radius)
                }
            }
    }

    fun beginInteraction() {
        cancel()
        isRunning = true
    }

    fun setPosition(progress: Float) {
        val source = source ?: return
        val target = target ?: return
        val t = progress.coerceIn(0f, 1f)
        // Track linearly in progress so interactive drags stay 1:1 with the finger while
        // SpringAnimation supplies natural physical acceleration and deceleration on release/tap.
        bounds.set(
            0,
            0,
            (sourceWidth + (target.width - sourceWidth) * t).roundToInt(),
            (sourceHeight + (target.height - sourceHeight) * t).roundToInt(),
        )
        radius = startRadius + (endRadius - startRadius) * t
        setCornerRadius(target.background, radius)
        target.clipBounds = bounds
        target.invalidateOutline()
        target.translationX = offsetX * (1f - t)
        target.translationY = offsetY * (1f - t)
        target.alpha = 1f
        val contentAlpha = ((t - 0.18f) / 0.54f).coerceIn(0f, 1f)
        for (index in 0 until target.childCount) {
            target.getChildAt(index).alpha = contentAlpha
        }
        source.translationX = sourceTranslationX - offsetX * t
        source.translationY = sourceTranslationY - offsetY * t
        source.alpha = (1f - t / 0.32f).coerceIn(0f, 1f)
        // Keep the touch target visible even at full progress until the pointer is released.
        // Making it INVISIBLE here would cancel a drag that reaches the endpoint.
        source.visibility = View.VISIBLE
    }

    fun animateTo(
        from: Float,
        to: Float,
        velocityPerSec: Float = 0f,
        onProgress: (Float) -> Unit,
        onFinished: () -> Unit,
    ) {
        cancel()
        val clampedFrom = from.coerceIn(0f, 1f)
        val clampedTo = to.coerceIn(0f, 1f)
        if (clampedFrom == clampedTo) {
            onProgress(clampedTo)
            onFinished()
            return
        }
        isRunning = true
        springCancelled = false
        val opening = clampedTo > clampedFrom
        val holder = FloatValueHolder(clampedFrom * SPRING_SCALE)
        val settling =
            SpringAnimation(holder).apply {
                this.spring =
                    SpringForce(clampedTo * SPRING_SCALE).apply {
                        stiffness = if (opening) OPEN_STIFFNESS else CLOSE_STIFFNESS
                        dampingRatio = if (opening) OPEN_DAMPING else CLOSE_DAMPING
                    }
                setStartVelocity(
                    velocityPerSec.coerceIn(-MAX_VELOCITY, MAX_VELOCITY) * SPRING_SCALE
                )
                minimumVisibleChange = 1f
                addUpdateListener { _, value, _ ->
                    onProgress((value / SPRING_SCALE).coerceIn(0f, 1f))
                }
                addEndListener { _: DynamicAnimation<*>, canceled: Boolean, _: Float, _: Float ->
                    if (canceled || springCancelled) return@addEndListener
                    this@NotificationTileTransition.spring = null
                    this@NotificationTileTransition.isRunning = false
                    onFinished()
                }
            }
        spring = settling
        settling.start()
    }

    fun cancel() {
        springCancelled = true
        spring?.cancel()
        spring = null
        isRunning = false
    }

    /** Release clip/outline overrides once the drawer settles open so inner cards resize freely. */
    fun finishOpen() {
        cancel()
        source?.apply {
            translationX = sourceTranslationX
            translationY = sourceTranslationY
            translationZ = sourceTranslationZ
            alpha = 1f
        }
        target?.apply {
            translationX = 0f
            translationY = 0f
            clipBounds = null
            outlineProvider = targetOutline
            setCornerRadius(background, endRadius)
            alpha = 1f
            for (index in 0 until childCount) getChildAt(index).alpha = 1f
        }
        source = null
        target = null
        targetOutline = null
    }

    private fun setCornerRadius(drawable: Drawable?, radius: Float) {
        when (drawable) {
            is GradientDrawable -> drawable.cornerRadius = radius
            is BackgroundBlurDrawable -> drawable.setCornerRadius(radius)
            is LayerDrawable ->
                for (index in 0 until drawable.numberOfLayers) {
                    setCornerRadius(drawable.getDrawable(index), radius)
                }
        }
    }

    fun reset() {
        cancel()
        source?.apply {
            translationX = sourceTranslationX
            translationY = sourceTranslationY
            translationZ = sourceTranslationZ
            alpha = 1f
            visibility = View.VISIBLE
        }
        target?.apply {
            translationX = 0f
            translationY = 0f
            clipBounds = null
            outlineProvider = targetOutline
            setCornerRadius(background, endRadius)
            for (index in 0 until childCount) getChildAt(index).alpha = 1f
        }
        source = null
        target = null
        targetOutline = null
    }

    private companion object {
        const val SPRING_SCALE = 1000f
        const val OPEN_STIFFNESS = 420f
        const val OPEN_DAMPING = 0.90f
        const val CLOSE_STIFFNESS = 480f
        const val CLOSE_DAMPING = 0.96f
        const val MAX_VELOCITY = 8f
    }
}
