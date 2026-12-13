package com.demo.ktapp

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.View

// Unused imports that should be pruned by KotlinPatternPatcher
import java.util.Date
import java.util.HashMap
import java.util.LinkedList

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Constant folding & private const val inlining
        val timeoutMs = BASE_TIMEOUT_SEC * 1000
        val secondsInDay = 24 * 60 * 60
        val banner = "Welcome to " + "RealR8" + " Kotlin!"
        val templateMsg = "Active timeout=$timeoutMs day=$secondsInDay"

        // Debug & verbose logs (stripped) vs warning/error logs (preserved)
        Log.d(TAG, "Starting MainActivity: $banner")
        Log.v(TAG, "Verbose startup trace")
        Log.w(TAG, "Lifecycle checkpoint: $banner ($templateMsg)")

        // Dead branch via private const val DEBUG_MODE = false
        if (DEBUG_MODE) {
            Log.d(TAG, "Debug-only diagnostic block")
        }

        // Dead branch via arithmetic comparison 10 > 20 -> false
        if (10 > 20) {
            Log.e(TAG, "Impossible branch")
        } else {
            Log.i(TAG, "Live Kotlin else branch executed")
        }

        // Dead while(false) loop
        while (false) {
            Log.d(TAG, "Unreachable while loop")
        }

        // Unused side-effect-free local variables (should be removed)
        val unusedCounter = 42
        val unusedTag = "temp_unused_label"

        // Unused variable WITH side-effecting call (must be preserved; links Kotlin -> Java)
        val launchCode = JavaAnalyticsBridge.recordLaunch("MainActivity")

        // Loop string concatenation -> StringBuilder optimization
        var reportSummary = ""
        for (i in 0 until 20) {
            reportSummary += "Alert #$i; "
        }
        Log.i(TAG, reportSummary)

        // Explicit Loop LICM: invariant listener allocation inside loop
        for (i in 0 until 5) {
            val clickListener = object : View.OnClickListener {
                override fun onClick(v: View) {
                    handleUserClick()
                }
            }
            registerClickListener(clickListener)
        }

        val priority = computePriority()
        Log.i(TAG, "Computed priority=$priority")
    }

    // Referenced by res/layout/activity_main.xml android:onClick="onRunFilterClicked"
    fun onRunFilterClicked(view: View) {
        val formatted = formatBadgeSummary("FILTER_RUN")
        Log.i(TAG, formatted)
    }

    private fun handleUserClick() {
        Log.i(TAG, "Click handled")
    }

    private fun registerClickListener(listener: View.OnClickListener) {
        // Mock listener registration
    }

    // Contains unreachable statement immediately after unconditional return
    private fun computePriority(): Int {
        val base = 5 * 10 + 4
        return base
        val deadAfterReturn = 999
    }

    // Unreachable helper function: should be pruned by Pass K1 Tree Shaking
    fun deadHelperInMain() {
        Log.d(TAG, "This Kotlin helper is never called")
    }

    companion object {
        private const val TAG = "MainActivityKt"
        private const val DEBUG_MODE = false
        private const val BASE_TIMEOUT_SEC = 60

        // Referenced from JavaAnalyticsBridge.java (Java -> Kotlin companion call)
        fun createTag(): String {
            return "REALR8_KT_BRIDGE"
        }
    }
}
