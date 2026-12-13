package com.demo.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class NetworkReceiver extends BroadcastReceiver {

    private static final String TAG = "NetworkReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        Log.d(TAG, "Network state change received");

        int retryInterval = 10 * 60;
        Log.i(TAG, "Configured retry interval: " + retryInterval);
    }
}
