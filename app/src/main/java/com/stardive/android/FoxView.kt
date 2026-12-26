package com.stardive.android

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import kotlin.math.*

/** A side-view fox on a 100 x 64 grid. It gallops while a task is running. */
class FoxView(context: Context) : View(context) {
    var running = false
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orange = Color.rgb(255, 122, 26)
    private val cream = Color.rgb(255, 243, 230)
    private val dark = Color.rgb(74, 36, 48)

    private fun Canvas.shape(color: Int, vararg p: Float) {
        val path = Path().apply { moveTo(p[0], p[1]); for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1]); close() }
        paint.color = color; drawPath(path, paint)
    }

    override fun onDraw(c: Canvas) {
        val moving = running && ValueAnimator.areAnimatorsEnabled()
        val t = if (moving) SystemClock.uptimeMillis() / 90f else 0f
        c.scale(width / 100f, height / 64f)
        paint.color = dark; paint.strokeWidth = 5f; paint.strokeCap = Paint.Cap.ROUND
        floatArrayOf(34f, 40f, 58f, 64f).forEachIndexed { i, x ->
            val a = t + i * PI.toFloat() / 2
            val step = if (moving) sin(a) * 10 else 0f
            val lift = if (moving) max(0f, cos(a)) * 7 else 0f
            c.drawLine(x, 42f, x + step, 58f - lift, paint)
        }
        if (moving) c.translate(0f, sin(t * 2) * 1.5f)
        c.save(); c.rotate(if (moving) sin(t) * 9 else 0f, 30f, 36f)
        c.shape(orange, 32f, 34f, 18f, 22f, 2f, 20f, 6f, 36f, 18f, 44f, 32f, 42f)
        c.shape(cream, 12f, 21f, 2f, 20f, 6f, 36f, 13f, 30f)
        c.restore()
        paint.color = orange; c.drawOval(24f, 27f, 70f, 47f, paint)
        c.shape(orange, 60f, 34f, 67f, 9f, 75f, 22f, 84f, 10f, 86f, 27f, 99f, 37f, 82f, 45f, 66f, 43f)
        c.shape(cream, 72f, 37f, 99f, 37f, 82f, 45f, 70f, 43f)
        paint.color = dark; c.drawCircle(82f, 30f, 2.3f, paint); c.drawCircle(98f, 37f, 2.5f, paint)
        if (moving) postInvalidateOnAnimation()
    }
}
