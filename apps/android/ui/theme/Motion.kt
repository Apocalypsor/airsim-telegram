package moe.dov.telesim.phonecontrol

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith

/**
 * The few timings everything shares. Compose scales them by the system's animator setting, so with
 * animations turned off every change lands at once.
 */
internal object Motion {
    /** Things that arrive come to rest without a bounce. */
    val Arrive = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    private val Leave = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    /** Something moves to a new place and can be interrupted on the way. */
    fun <T> move(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.84f, stiffness = 380f)

    /** Follows a finger. */
    fun <T> follow(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1_000f)

    fun <T> arrive(millis: Int = 260): FiniteAnimationSpec<T> = tween(millis, easing = Arrive)

    fun <T> leave(millis: Int = 120): FiniteAnimationSpec<T> = tween(millis, easing = Leave)

    /** Neighbours on one level, such as tabs: a short push towards the side they are on. */
    fun sideways(forward: Boolean): ContentTransform {
        val side = if (forward) 1 else -1
        return (fadeIn(tween(200, delayMillis = 60)) +
            slideInHorizontally(arrive(320)) { side * it / 14 }) togetherWith fadeOut(leave(90))
    }

    /** One level deeper. The old page stays a little visible, so it is clear where back leads. */
    fun deeper(): ContentTransform =
        (slideInHorizontally(move()) { it / 3 } + fadeIn(tween(180))) togetherWith
            (slideOutHorizontally(move()) { -it / 8 } + fadeOut(tween(160)))

    fun back(): ContentTransform =
        (slideInHorizontally(move()) { -it / 8 } + fadeIn(tween(160))) togetherWith
            (slideOutHorizontally(move()) { it / 3 } + fadeOut(leave(140)))

    /**
     * Driven by the finger during a back gesture: the page lifts off and uncovers the one below.
     */
    fun peek(): ContentTransform =
        fadeIn(tween(200)) togetherWith
            (scaleOut(tween(320, easing = Arrive), targetScale = 0.88f) +
                slideOutHorizontally(tween(320, easing = Arrive)) { it / 5 } +
                fadeOut(tween(160, delayMillis = 160)))
}
