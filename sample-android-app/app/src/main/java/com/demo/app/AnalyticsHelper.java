package com.demo.app;

import android.util.Log;

public class AnalyticsHelper {

    private static final String TAG = "AnalyticsHelper";

    // Unused private field
    private String unusedSecretKey = "analytics_internal_key";

    public static void trackEvent(String eventName) {
        int eventCode = 1000 + 24;
        Log.d(TAG, "Tracking event: " + eventName + " code: " + eventCode);
        sendHttpPayload(eventName, eventCode);
    }

    private static void sendHttpPayload(String name, int code) {
        Log.i(TAG, "Payload dispatched: " + name + " -> " + code);
    }

    // Dead method: never called anywhere, dead code candidate
    public void sendDeprecatedTelemetry() {
        Log.d(TAG, "Deprecated telemetry sending...");
    }
}
