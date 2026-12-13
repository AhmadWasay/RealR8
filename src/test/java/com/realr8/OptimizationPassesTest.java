package com.realr8;

import com.realr8.analysis.DependencyAnalyzer;
import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.frontend.JavaProjectLoader;
import com.realr8.frontend.JavaProjectLoader.SourceUnit;
import com.realr8.frontend.XmlAnalyzer;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.model.OptimizationMetrics;
import com.realr8.optimizer.CoreOptimizer;
import com.realr8.optimizer.PatternPatcher;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class OptimizationPassesTest {

    @Test
    public void testFullAnalysisAndOptimization() throws Exception {
        File sampleApp = new File("sample-android-app");
        XmlAnalyzer xmlAnalyzer = new XmlAnalyzer();
        XmlMetadata xmlMetadata = xmlAnalyzer.analyzeProject(sampleApp);

        JavaProjectLoader loader = new JavaProjectLoader();
        List<SourceUnit> units = loader.loadProject(sampleApp);
        assertFalse(units.isEmpty(), "Should have loaded Java source units");

        DependencyAnalyzer depAnalyzer = new DependencyAnalyzer();
        CallGraph callGraph = depAnalyzer.buildCallGraph(units, xmlMetadata);

        // Verification of Graph Reachability (Tree Shaking)
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.MainActivity"));
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.DetailActivity"));
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.AnalyticsHelper"));
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.BackgroundSyncService"));
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.NetworkReceiver"));
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.CustomBadgeView"));
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.AppDataProvider"),
                "ContentProvider declared in AndroidManifest should be a live root");

        // Verification of Room Architecture Protection
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.NotificationFilter"),
                "Room @Entity class should be protected as a safe live root");
        assertTrue(callGraph.getReachableClasses().contains("com.demo.app.FilterDao"),
                "Room @Dao interface should be protected as a safe live root");
        assertTrue(callGraph.getReachableMethods().contains("com.demo.app.FilterDao#getAllFilters"),
                "Room @Query method should be protected from Tree Shaking");

        // DeadUtility must be identified as dead!
        assertTrue(callGraph.getDeadClasses().contains("com.demo.app.DeadUtility"),
                "DeadUtility should be identified as completely unreachable dead code");

        // Execute Optimizations
        OptimizationMetrics metrics = new OptimizationMetrics();
        CoreOptimizer coreOptimizer = new CoreOptimizer();
        coreOptimizer.optimize(units, callGraph, metrics);

        PatternPatcher patcher = new PatternPatcher();
        patcher.patch(units, metrics);

        // Assert transformations were made
        assertTrue(metrics.getConstantsFolded() > 0, "Should have folded constants");
        assertTrue(metrics.getDeadBranchesEliminated() > 0, "Should have eliminated dead branches");
        assertTrue(metrics.getCallbacksHoisted() >= 2, "Should have hoisted both loop callback and hot Android callback allocations");
        assertTrue(metrics.getLoopStringBuildersCreated() > 0, "Should have converted loop to StringBuilder");
        assertTrue(metrics.getLogsStripped() > 0, "Should have stripped debug log calls");
        assertTrue(metrics.getUnusedVariablesRemoved() > 0, "Should have removed unused variables");
        assertTrue(metrics.getUnusedImportsRemoved() > 0, "Should have pruned unused imports");
        assertTrue(metrics.getDeadMethodsRemoved() > 0, "Should have pruned dead methods");

        // Verify specific diff rules
        boolean hasLifecycleHoisting = metrics.getDiffs().stream()
                .anyMatch(d -> d.getRuleName().equals("Lifecycle-Aware Callback Hoisting"));
        assertTrue(hasLifecycleHoisting, "Should have recorded 'Lifecycle-Aware Callback Hoisting' patch");

        boolean hasLoopLicm = metrics.getDiffs().stream()
                .anyMatch(d -> d.getRuleName().equals("Loop-Invariant Callback Hoisting (LICM)"));
        assertTrue(hasLoopLicm, "Should have recorded 'Loop-Invariant Callback Hoisting (LICM)' patch");

        boolean hasUnreachableAfterReturn = metrics.getDiffs().stream()
                .anyMatch(d -> d.getRuleName().equals("Dead Code Elimination (Unreachable After Return/Throw)"));
        assertTrue(hasUnreachableAfterReturn, "Should have stripped dead statement after return");
    }
}
