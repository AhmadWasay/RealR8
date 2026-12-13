package com.demo.ktapp

import android.util.Log

// Completely unreachable Kotlin class: omitted entirely from output build by Tree Shaking
class DeadKotlinUtils {

    fun computeObsoleteChecksum(): Int {
        Log.d("DeadKotlinUtils", "Unreachable checksum computation")
        return 123 * 456
    }

    fun formatObsoleteLabel(raw: String): String {
        return "DEAD_" + raw
    }
}
