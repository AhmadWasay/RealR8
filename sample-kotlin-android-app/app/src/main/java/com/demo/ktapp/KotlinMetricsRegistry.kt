package com.demo.ktapp

import android.util.Log

// Kotlin object singleton placed under app/src/main/java/ to prove dual-directory .kt scanning
object KotlinMetricsRegistry {

    private var eventCount: Int = 0

    fun incrementEventCount() {
        eventCount += 1
        Log.d("KotlinMetricsRegistry", "Incremented event count")
        Log.i("KotlinMetricsRegistry", "Total events=$eventCount")
    }
}
