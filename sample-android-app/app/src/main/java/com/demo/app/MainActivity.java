package com.demo.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;

// Unused imports that should be pruned by PatternPatcher
import java.util.LinkedList;
import java.util.Date;
import java.util.HashMap;

public class MainActivity extends Activity {

    private static final String TAG = "MainActivity";
    private static final boolean DEBUG_FLAG = false;
    private static final int DAYS_IN_YEAR = 365;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Constant folding opportunities
        int secondsInDay = 24 * 60 * 60;
        int bufferCapacity = 1024 * 8;
        String greeting = "Welcome to " + "RealR8" + " Optimizer!";

        // Debug logging statements that should be stripped in release builds
        Log.d(TAG, "onCreate initialized: " + greeting + " buffer: " + bufferCapacity);
        Log.v(TAG, "Verbose trace: secondsInDay=" + secondsInDay);

        // Dead branch: condition evaluates to constant false
        if (DEBUG_FLAG) {
            Log.d(TAG, "DEBUG_FLAG is active - this code is unreachable in production");
            int debugOnlyValue = 999;
        }

        // Dead branch: arithmetic comparison evaluating to constant false
        if (10 > 20) {
            Log.d(TAG, "Unreachable branch: 10 > 20");
        } else {
            Log.i(TAG, "Reachable else branch: proceeding normally");
        }

        // Unused local variables that should be eliminated by ScopeAnalyzer & PatternPatcher
        int unusedLoopCounter = 0;
        String unusedSecretToken = "abc123xyz";

        // Loop with string concatenation: should be patched to StringBuilder
        String formattedReport = "";
        for (int i = 0; i < 50; i++) {
            formattedReport += "Item #" + i + "; ";
        }

        // Loop-Invariant Code Motion / Callback Hoisting opportunity:
        // Anonymous listener instantiated repeatedly inside loop without capturing loop-variant variables
        for (int i = 0; i < 5; i++) {
            View.OnClickListener clickListener = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    handleButtonClick();
                }
            };
            registerListener(clickListener);
        }

        // Reachability: invocation of helper class
        AnalyticsHelper.trackEvent("app_launch");
    }

    // Declared in res/layout/activity_main.xml android:onClick="onCalculateClicked"
    public void onCalculateClicked(View view) {
        int foldedConstant = 5 * 100 + 40 / 2;
        Log.d(TAG, "Calculated value: " + foldedConstant);
    }

    // Declared in res/layout/activity_main.xml android:onClick="onOpenDetailClicked"
    public void onOpenDetailClicked(View view) {
        // Intent linking to DetailActivity (makes DetailActivity reachable in Call Graph)
        Intent intent = new Intent(this, DetailActivity.class);
        startActivity(intent);
    }

    private void handleButtonClick() {
        Log.i(TAG, "Button interaction processed");
    }

    private void registerListener(View.OnClickListener listener) {
        // Mock method to register listener
    }
}
