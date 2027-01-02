package moe.dov.telesim.phonecontrol

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * The few timings everything shares. Compose scales them by the system's animator setting, so with
 * animations turned off every change lands at once.
 */
internal object Motion {
    /** Things that arrive come to rest without a bounce. */
    private val Arrive = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    private val Leave = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    /** Something moves to a new place and can be interrupted on the way. */
    fun <T> move(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.84f, stiffness = 380f)

    /** A whole page covers another. Going too far would show a gap at its edge. */
    fun cover(): FiniteAnimationSpec<Float> = spring(1f, 400f, visibilityThreshold = 0.001f)

    /** Follows a finger. */
    fun <T> follow(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1_000f)

    fun <T> arrive(millis: Int = 260): FiniteAnimationSpec<T> = tween(millis, easing = Arrive)

    fun <T> leave(millis: Int = 120): FiniteAnimationSpec<T> = tween(millis, easing = Leave)
}
