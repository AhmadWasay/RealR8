package com.demo.ktapp;

import android.util.Log;
import java.util.Vector;

/**
 * Java helper class in a mixed Kotlin + Java Android app.
 * Invoked from Kotlin (MainActivity.kt & NotificationFilterService.kt) and calls back into
 * Kotlin (MainActivity.Companion.createTag, FormattingUtilsKt, KotlinMetricsRegistry.INSTANCE).
 */
public class JavaAnalyticsBridge {

    private static final String TAG = "JavaAnalyticsBridge";

    public static int recordLaunch(String screenName) {
        int windowSeconds = 10 * 60;
        String bridgeTag = MainActivity.Companion.createTag();
        String badge = FormattingUtilsKt.formatBadgeSummary(screenName);
        KotlinMetricsRegistry.INSTANCE.incrementEventCount();
        Log.d(TAG, "Debug launch bridge: " + bridgeTag + " -> " + badge);
        Log.i(TAG, "Launch tracked for " + screenName + " window=" + windowSeconds);
        return windowSeconds;
    }

    public static void trackFilteredNotification(String pkgName) {
        KotlinMetricsRegistry.INSTANCE.incrementEventCount();
        Log.i(TAG, "Filtered notification recorded for package: " + pkgName);
    }

    // Unreachable Java method in a live mixed-project class: pruned by Java CoreOptimizer
    public static void unusedJavaBridgeHelper() {
        Log.d(TAG, "Never invoked Java bridge helper");
    }
}
