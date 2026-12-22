package com.github.harissabil.editortabgroups.platform

import java.awt.Dimension
import java.util.IdentityHashMap
import javax.swing.JComponent
import javax.swing.Timer
import kotlin.math.roundToInt

private const val DURATION_MS = 220

/** Animates tab widths. The tab layout sizes labels by their preferred width, so that is what changes. */
internal class WidthAnimator(private val strip: () -> JComponent) {
    private class Animation(val from: Int, val to: Int, val resize: ((Int) -> Unit)?, val onDone: () -> Unit) {
        val start = System.currentTimeMillis()
        var current = from
    }

    private val animations = IdentityHashMap<JComponent, Animation>()
    private val timer = Timer(1000 / 60) { step() }

    fun isRunning(label: JComponent): Boolean = label in animations

    fun isClosing(label: JComponent): Boolean = animations[label]?.to == 0

    /** [resize] is called with the new width before every frame. */
    fun animate(
        label: JComponent,
        to: Int,
        from: Int = currentWidth(label),
        resize: ((Int) -> Unit)? = null,
        onDone: () -> Unit = {},
    ) {
        animations[label] = Animation(from, to, resize, onDone)
        resize?.invoke(from)
        setWidth(label, from)
        if (!timer.isRunning) timer.start()
    }

    fun cancel(label: JComponent) {
        if (animations.remove(label) != null) label.preferredSize = null
    }

    fun cancelResize(label: JComponent) {
        if (animations[label]?.resize != null) cancel(label)
    }

    fun finishAll() {
        timer.stop()
        for ((label, animation) in animations) {
            label.preferredSize = null
            animation.onDone()
        }
        animations.clear()
    }

    fun currentWidth(label: JComponent): Int =
        animations[label]?.current ?: label.width.takeIf { it > 0 } ?: naturalWidth(label)

    fun naturalWidth(label: JComponent): Int {
        val forced = if (label.isPreferredSizeSet) label.preferredSize else null
        label.preferredSize = null
        val width = label.preferredSize.width
        if (forced != null) label.preferredSize = forced
        return width
    }

    private fun setWidth(label: JComponent, width: Int) {
        label.preferredSize = Dimension(width, label.preferredSize.height)
    }

    private fun step() {
        val now = System.currentTimeMillis()
        for ((label, animation) in animations.toList()) {
            val progress = ((now - animation.start).toFloat() / DURATION_MS).coerceIn(0f, 1f)
            if (progress >= 1f) {
                cancel(label)
                animation.onDone()
            } else {
                animation.current = (animation.from + (animation.to - animation.from) * ease(progress)).roundToInt()
                animation.resize?.invoke(animation.current)
                setWidth(label, animation.current)
            }
            label.revalidate()
        }
        // Validating now makes every frame show.
        val component = strip()
        component.revalidate()
        component.validate()
        component.repaint()
        if (animations.isEmpty()) timer.stop()
    }

    private fun ease(t: Float): Float =
        if (t < 0.5f) 4 * t * t * t else 1 - (-2 * t + 2).let { it * it * it } / 2
}
