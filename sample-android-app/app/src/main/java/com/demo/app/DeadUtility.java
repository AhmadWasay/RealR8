package com.demo.app;

import android.util.Log;

// This class is completely unreferenced by AndroidManifest.xml, res/layout/*.xml,
// or any Java call site. It serves as an explicit demonstration of Compiler Tree Shaking /
// Dead Code Elimination (DCE).
public class DeadUtility {

    private static final String TAG = "DeadUtility";

    public static void computeDeadHashes() {
        Log.d(TAG, "Executing dead hash computation...");
        int dummy = 100 * 200;
    }

    public static String formatDeadText(String input) {
        return "DEAD_" + input;
    }
}
