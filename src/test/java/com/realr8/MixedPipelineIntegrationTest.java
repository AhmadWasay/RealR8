package com.realr8;

import com.realr8.frontend.KotlinProjectLoader;
import com.realr8.model.OptimizationMetrics;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

public class MixedPipelineIntegrationTest {

    @Test
    public void testMixedJavaKotlinEndToEndPipeline() throws Exception {
        File sampleApp = new File("sample-kotlin-android-app");
        File outputDir = new File("target/test-kotlin-cli-output");
        if (outputDir.exists()) {
            deleteRecursively(outputDir);
        }

        OptimizationMetrics metrics = Main.runPipeline(sampleApp, outputDir);

        // Verify output reports and keep rules
        File keepFile = new File(outputDir, "keep-rules.pro");
        File graphFile = new File(outputDir, "dependency-tree.html");
        File htmlReport = new File(outputDir, "optimization-report.html");
        File mdReport = new File(outputDir, "optimization-report.md");

        assertTrue(keepFile.exists(), "keep-rules.pro should exist");
        assertTrue(graphFile.exists(), "dependency-tree.html should exist");
        assertTrue(htmlReport.exists(), "optimization-report.html should exist");
        assertTrue(mdReport.exists(), "optimization-report.md should exist");

        // Verify directory preservation for BOTH app/src/main/kotlin and app/src/main/java
        File outMainKt = new File(outputDir, "app/src/main/kotlin/com/demo/ktapp/MainActivity.kt");
        File outServiceKt = new File(outputDir, "app/src/main/kotlin/com/demo/ktapp/NotificationFilterService.kt");
        File outBadgeKt = new File(outputDir, "app/src/main/kotlin/com/demo/ktapp/KotlinBadgeView.kt");
        File outEntitiesKt = new File(outputDir, "app/src/main/kotlin/com/demo/ktapp/FilterEntities.kt");
        File outBridgeJava = new File(outputDir, "app/src/main/java/com/demo/ktapp/JavaAnalyticsBridge.java");
        File outRegistryKt = new File(outputDir, "app/src/main/java/com/demo/ktapp/KotlinMetricsRegistry.kt");
        File outDeadKt = new File(outputDir, "app/src/main/kotlin/com/demo/ktapp/DeadKotlinUtils.kt");

        assertTrue(outMainKt.exists(), "MainActivity.kt should be emitted under app/src/main/kotlin");
        assertTrue(outServiceKt.exists(), "NotificationFilterService.kt should be emitted");
        assertTrue(outBadgeKt.exists(), "KotlinBadgeView.kt should be emitted");
        assertTrue(outEntitiesKt.exists(), "Room FilterEntities.kt should be emitted");
        assertTrue(outBridgeJava.exists(), "JavaAnalyticsBridge.java should be emitted under app/src/main/java");
        assertTrue(outRegistryKt.exists(), "KotlinMetricsRegistry.kt should be emitted preserving its app/src/main/java path");
        assertFalse(outDeadKt.exists(), "DeadKotlinUtils.kt must be pruned and omitted from output");

        // Verify non-destructive guarantee: DeadKotlinUtils.kt still exists untouched in input
        assertTrue(new File(sampleApp, "app/src/main/kotlin/com/demo/ktapp/DeadKotlinUtils.kt").exists(),
                "Input project files must never be modified or deleted");

        // Verify every emitted .kt file parses cleanly with zero PsiErrorElements
        try (KotlinProjectLoader verifier = new KotlinProjectLoader()) {
            var emittedKtUnits = verifier.loadProject(outputDir);
            assertEquals(8, emittedKtUnits.size(), "Should emit 8 live .kt files (9 analyzed - 1 dead)");
            for (var u : emittedKtUnits) {
                assertTrue(verifier.isSyntacticallyValid(u.getKtFile()),
                        "Emitted .kt file must have zero PsiErrorElement errors: " + u.getRelativePath());
            }
        }

        // Verify language labeling in dependency-tree.html
        String graphHtml = Files.readString(graphFile.toPath(), StandardCharsets.UTF_8);
        assertTrue(graphHtml.contains("[Java]"), "dependency-tree.html must tag Java nodes");
        assertTrue(graphHtml.contains("[Kotlin]"), "dependency-tree.html must tag Kotlin nodes");

        // Verify Java vs Kotlin breakdown & Symbol Tables in optimization-report.html
        String reportHtml = Files.readString(htmlReport.toPath(), StandardCharsets.UTF_8);
        assertTrue(reportHtml.contains("Source Language Breakdown"), "HTML report should include Java vs Kotlin breakdown");
        assertTrue(reportHtml.contains("KotlinScopeAnalyzer"), "HTML report should include Kotlin symbol tables");

        // Verify Markdown report breakdown
        String reportMd = Files.readString(mdReport.toPath(), StandardCharsets.UTF_8);
        assertTrue(reportMd.contains("Source Files Breakdown (Java vs. Kotlin)"));
        assertTrue(reportMd.contains("Lifecycle-Aware Callback Hoisting"));

        // Verify Keep Rules for Kotlin Manifest components, custom View, onClick, Room, and data class
        String keepRules = Files.readString(keepFile.toPath(), StandardCharsets.UTF_8);
        assertTrue(keepRules.contains("-keep class com.demo.ktapp.MainActivity"));
        assertTrue(keepRules.contains("-keep class com.demo.ktapp.NotificationFilterService"));
        assertTrue(keepRules.contains("-keep class com.demo.ktapp.FilterContentProvider"));
        assertTrue(keepRules.contains("-keep class com.demo.ktapp.KotlinBadgeView"));
        assertTrue(keepRules.contains("public void onRunFilterClicked(android.view.View);"));
        assertTrue(keepRules.contains("-keep class com.demo.ktapp.NotificationRule"));
        assertTrue(keepRules.contains("-keep class kotlin.Metadata"));

        assertEquals(1, metrics.getJavaFilesAnalyzed());
        assertEquals(9, metrics.getKotlinFilesAnalyzed());
        assertEquals(1, metrics.getJavaFilesEmitted());
        assertEquals(8, metrics.getKotlinFilesEmitted());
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
