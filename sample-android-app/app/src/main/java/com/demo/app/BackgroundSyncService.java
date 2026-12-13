package com.demo.app;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

// Unused imports
import java.util.Vector;

public class BackgroundSyncService extends Service {

    private static final String TAG = "BackgroundSyncService";

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.d(TAG, "SyncService starting command...");

        int timeoutSeconds = 60 * 5;

        if (false) {
            Log.d(TAG, "Unreachable service branch");
        }

        performSync(timeoutSeconds);
        return START_NOT_STICKY;
    }

    private void performSync(int timeout) {
        Log.i(TAG, "Sync executing with timeout: " + timeout);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
