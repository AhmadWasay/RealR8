package com.realr8;

import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

public class RealR8PipelineIntegrationTest {

    @Test
    public void testCliExecution() throws Exception {
        File sampleApp = new File("sample-android-app");
        File outputDir = new File("target/test-cli-output");

        // Clean if exists from prior test
        if (outputDir.exists()) {
            deleteRecursively(outputDir);
        }

        // Run Main Pipeline directly
        Main.runPipeline(sampleApp, outputDir);

        // Verify output directory exists and is populated
        assertTrue(outputDir.exists(), "Output directory should be created");

        File keepFile = new File(outputDir, "keep-rules.pro");
        assertTrue(keepFile.exists(), "keep-rules.pro should be generated");

        File graphFile = new File(outputDir, "dependency-tree.html");
        assertTrue(graphFile.exists(), "dependency-tree.html should be generated");

        File htmlReport = new File(outputDir, "optimization-report.html");
        assertTrue(htmlReport.exists(), "optimization-report.html should be generated");

        File mdReport = new File(outputDir, "optimization-report.md");
        assertTrue(mdReport.exists(), "optimization-report.md should be generated");

        // Verify package directory structure preservation
        File mainActivity = new File(outputDir, "app/src/main/java/com/demo/app/MainActivity.java");
        assertTrue(mainActivity.exists(), "MainActivity.java should exist in matching directory structure");

        // Verify Tree Shaking of DeadUtility
        File deadUtility = new File(outputDir, "app/src/main/java/com/demo/app/DeadUtility.java");
        assertFalse(deadUtility.exists(), "DeadUtility.java should NOT be present in output (pruned by tree shaking)");
    }

    private static void deleteRecursively(File f) {
        if (f.isDirectory()) {
            File[] files = f.listFiles();
            if (files != null) {
                for (File child : files) deleteRecursively(child);
            }
        }
        f.delete();
    }
}

