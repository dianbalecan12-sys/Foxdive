package com.stardive.android

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button

/** Soft colored lights on a dark base, so the frosted panels have something to show through. */
class Backdrop(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.rgb(18, 15, 38))
        fun orb(x: Float, y: Float, r: Float, color: Int) {
            paint.shader = RadialGradient(width * x, height * y, width * r, color, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawCircle(width * x, height * y, width * r, paint)
        }
        orb(0.1f, 0.12f, 0.8f, Color.rgb(190, 90, 20))
        orb(1f, 0.42f, 0.85f, Color.rgb(100, 55, 160))
        orb(0.15f, 0.9f, 0.9f, Color.rgb(170, 55, 40))
    }
}

fun glassShape(radius: Float, fill: Int) = GradientDrawable().apply {
    cornerRadius = radius; setColor(fill); setStroke(2, Color.argb(110, 255, 255, 255))
}

fun Button.glass(strong: Boolean, floating: Boolean = false) {
    isAllCaps = false; textSize = 16f; setTextColor(Color.WHITE); stateListAnimator = null
    setPadding(40, 28, 40, 28)
    // The floating button sits over other apps, so it needs a darker fill to stay readable.
    background = glassShape(60f, when {
        floating -> Color.argb(205, 30, 28, 70)
        strong -> Color.argb(215, 232, 98, 12)
        else -> Color.argb(38, 255, 255, 255)
    })
}
