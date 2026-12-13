package com.demo.ktapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import android.view.View

class KotlinBadgeView(context: Context) : View(context) {

    // Hot Android rendering callback: Paint() and intArrayOf(...) should hoist to companion object
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val badgePaint = Paint()
        val badgeLevels = intArrayOf(1, 5, 10)
        canvas.drawRect(0f, 0f, badgeLevels[0].toFloat(), 10f, badgePaint)
    }

    // Unreachable helper method: pruned by Pass K1 Tree Shaking
    fun unusedBadgeReset() {
        Log.d("KotlinBadgeView", "Never called reset")
    }
}
