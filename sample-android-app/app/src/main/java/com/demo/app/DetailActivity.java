package com.demo.app;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

// Unused imports
import java.util.ArrayList;
import java.io.File;

public class DetailActivity extends Activity {

    private static final String TAG = "DetailActivity";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_detail);

        // Constant folding
        int baseScore = 100;
        int multiplier = 2 * 3 * 4;
        int finalScore = baseScore + multiplier;

        Log.d(TAG, "DetailActivity loaded with finalScore=" + finalScore);

        // Dead branch: while(false)
        while (false) {
            Log.d(TAG, "Unreachable loop body");
        }

        // Unused local variable
        int redundantMetric = 12345;

        displayScore(finalScore);
        computeSafetyTimeout();
    }

    private void displayScore(int score) {
        Log.i(TAG, "Score displayed: " + score);
    }

    // Contains unreachable code after unconditional return
    private int computeSafetyTimeout() {
        int timeout = 5000;
        return timeout;
        int unreachableDeadVar = 9999; // Statically unreachable after unconditional return!
    }

    // Dead method: never called anywhere! Should be identified and pruned by Tree Shaking
    public void unusedHelperInDetail() {
        Log.d(TAG, "This method is never invoked");
    }
}
