package com.realr8;

import com.realr8.analysis.DependencyAnalyzer;
import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.analysis.KotlinScopeAnalyzer;
import com.realr8.frontend.JavaProjectLoader;
import com.realr8.frontend.JavaProjectLoader.SourceUnit;
import com.realr8.frontend.KotlinProjectLoader;
import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import com.realr8.frontend.XmlAnalyzer;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.ir.IrProject;
import com.realr8.model.OptimizationMetrics;
import com.realr8.optimizer.CoreOptimizer;
import com.realr8.optimizer.KotlinCoreOptimizer;
import com.realr8.optimizer.KotlinPatternPatcher;
import com.realr8.optimizer.PatternPatcher;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

public class KotlinOptimizationPassesTest {

    @Test
    public void testCrossLanguageReachabilityAndKotlinOptimizations() throws Exception {
        File sampleApp = new File("sample-kotlin-android-app");
        XmlMetadata xmlMetadata = new XmlAnalyzer().analyzeProject(sampleApp);

        JavaProjectLoader javaLoader = new JavaProjectLoader();
        List<SourceUnit> javaUnits = javaLoader.loadProject(sampleApp);
        assertEquals(1, javaUnits.size(), "Should load 1 Java bridge file in mixed app");

        try (KotlinProjectLoader ktLoader = new KotlinProjectLoader()) {
            List<KotlinSourceUnit> ktUnits = ktLoader.loadProject(sampleApp);
            assertFalse(ktUnits.isEmpty());

            IrProject irProject = new IrProject(xmlMetadata);
            irProject.addAllClasses(javaLoader.extractIrClasses(javaUnits, xmlMetadata));
            irProject.addAllClasses(ktLoader.extractIrClasses(ktUnits, xmlMetadata));

            DependencyAnalyzer depAnalyzer = new DependencyAnalyzer();
            CallGraph callGraph = depAnalyzer.buildCallGraph(irProject);

            // 1. Cross-language reachability: Kotlin -> Java -> Kotlin
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.MainActivity"));
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.JavaAnalyticsBridge"),
                    "Java helper invoked from Kotlin must be LIVE");
            assertTrue(callGraph.getReachableMethods().contains("com.demo.ktapp.JavaAnalyticsBridge#recordLaunch"));
            assertTrue(callGraph.getReachableMethods().contains("com.demo.ktapp.MainActivity.Companion#createTag"),
                    "Kotlin companion method called from Java must be LIVE");
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.FormattingUtilsKt"),
                    "Top-level Kotlin facade called across Kotlin & Java must be LIVE");
            assertTrue(callGraph.getReachableMethods().contains("com.demo.ktapp.FormattingUtilsKt#formatBadgeSummary"));
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.KotlinMetricsRegistry"),
                    "Kotlin object singleton must be LIVE");

            // 2. Room, data class, @Composable, suspend, Manifest Provider & Custom View protection
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.NotificationRule"),
                    "Room @Entity data class must be protected");
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.NotificationRuleDao"),
                    "Room @Dao interface must be protected");
            assertTrue(callGraph.getReachableMethods().contains("com.demo.ktapp.NotificationRuleDao#getAllRules"));
            assertTrue(callGraph.getReachableMethods().contains("com.demo.ktapp.FilterEntitiesKt#FilterStatusChip"),
                    "@Composable function must be protected");
            assertTrue(callGraph.getReachableMethods().contains("com.demo.ktapp.NotificationFilterService#syncFilterRulesAsync"),
                    "suspend function must be protected");
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.FilterContentProvider"));
            assertTrue(callGraph.getReachableClasses().contains("com.demo.ktapp.KotlinBadgeView"));

            // 3. Dead Kotlin class detection
            assertTrue(callGraph.getDeadClasses().contains("com.demo.ktapp.DeadKotlinUtils"),
                    "Unreferenced DeadKotlinUtils must be marked DEAD for Tree Shaking");

            // 4. Execute Java & Kotlin core + pattern optimizations
            OptimizationMetrics metrics = new OptimizationMetrics();
            new CoreOptimizer().optimize(javaUnits, callGraph, metrics);
            new KotlinCoreOptimizer().optimize(ktUnits, callGraph, ktLoader, metrics);
            new PatternPatcher().patch(javaUnits, metrics);
            new KotlinPatternPatcher().patch(ktUnits, callGraph, ktLoader, metrics);

            Map<String, KotlinSourceUnit> byFileName = ktUnits.stream()
                    .collect(Collectors.toMap(u -> u.getFile().getName(), Function.identity()));

            // Verify zero PsiErrorElement on EVERY live Kotlin unit
            for (KotlinSourceUnit unit : ktUnits) {
                if (!KotlinCoreOptimizer.isEntireFileDead(unit, callGraph.getDeadClasses())) {
                    assertTrue(ktLoader.isSyntacticallyValid(unit.getKtFile()),
                            "Optimized Kotlin file must have zero syntax errors: " + unit.getRelativePath()
                                    + "\n" + unit.getCurrentContent());
                }
            }

            // Verify MainActivity.kt transformations
            String mainKt = byFileName.get("MainActivity.kt").getCurrentContent();
            assertFalse(mainKt.contains("deadHelperInMain"), "Dead Kotlin helper should be pruned");
            assertTrue(mainKt.contains("60000"), "BASE_TIMEOUT_SEC * 1000 should fold to 60000");
            assertTrue(mainKt.contains("86400"), "24 * 60 * 60 should fold to 86400");
            assertTrue(mainKt.contains("\"Welcome to RealR8 Kotlin!\""), "Plain string concatenation should fold");
            assertTrue(mainKt.contains("$timeoutMs"), "Kotlin $template string interpolation must be preserved");
            assertFalse(mainKt.contains("Debug-only diagnostic block"), "if (DEBUG_MODE) dead branch should be removed");
            assertFalse(mainKt.contains("Impossible branch"), "if (10 > 20) dead branch should be removed");
            assertTrue(mainKt.contains("Live Kotlin else branch executed"), "Live else branch must be preserved");
            assertFalse(mainKt.contains("while (false)"), "while(false) dead loop should be removed");
            assertFalse(mainKt.contains("deadAfterReturn"), "Statement after unconditional return should be removed");
            assertTrue(mainKt.contains("hoisted_clickListener"), "Explicit loop LICM should hoist object listener");
            assertTrue(mainKt.contains("reportSummary_builder = StringBuilder(reportSummary)"),
                    "Loop string concatenation should convert to StringBuilder");
            assertFalse(mainKt.contains("Log.d("), "Log.d calls should be stripped");
            assertFalse(mainKt.contains("Log.v("), "Log.v calls should be stripped");
            assertTrue(mainKt.contains("Log.w("), "Log.w calls must be preserved");
            assertFalse(mainKt.contains("unusedCounter"), "Unused side-effect-free val should be removed");
            assertFalse(mainKt.contains("unusedTag"), "Unused side-effect-free string val should be removed");
            assertTrue(mainKt.contains("JavaAnalyticsBridge.recordLaunch(\"MainActivity\")"),
                    "Side-effecting val initializer must be preserved");
            assertFalse(mainKt.contains("import java.util.LinkedList"), "Unused import LinkedList should be pruned");
            assertFalse(mainKt.contains("import java.util.Date"), "Unused import Date should be pruned");
            assertTrue(mainKt.contains("fun onRunFilterClicked"), "XML onClick handler must be preserved");
            assertTrue(mainKt.contains("fun createTag"), "Referenced companion factory must be preserved");

            // Verify Callback Scope Promotion into companion object (NotificationFilterService.kt)
            String serviceKt = byFileName.get("NotificationFilterService.kt").getCurrentContent();
            assertTrue(serviceKt.contains("companion object"), "Hoisted fields must create companion object");
            assertTrue(serviceKt.contains("private val HOISTED_SPAM_WORDS = arrayOf(\"promo\", \"discount\", \"sale\")"),
                    "Constant arrayOf in onNotificationPosted should hoist to companion object");
            assertTrue(serviceKt.contains("private val HOISTED_FILTER_REGEX = Regex(\"promo|discount|sale\")"),
                    "Constant Regex in onNotificationPosted should hoist to companion object");
            assertTrue(serviceKt.contains("private val HOISTED_PROMO_URL_PATTERN = Pattern.compile(\"https?://promo\\\\..*\")"),
                    "1-hop helper Pattern.compile should hoist to companion object");
            assertTrue(serviceKt.contains("suspend fun syncFilterRulesAsync"), "suspend fun must remain protected");

            // Verify Callback Scope Promotion into companion object (KotlinBadgeView.kt)
            String badgeKt = byFileName.get("KotlinBadgeView.kt").getCurrentContent();
            assertTrue(badgeKt.contains("companion object"));
            assertTrue(badgeKt.contains("private val HOISTED_BADGE_PAINT = Paint()"));
            assertTrue(badgeKt.contains("private val HOISTED_BADGE_LEVELS = intArrayOf(1, 5, 10)"));
            assertFalse(badgeKt.contains("unusedBadgeReset"), "Dead helper in KotlinBadgeView should be pruned");

            // Verify FormattingUtils.kt top-level pruning
            String fmtKt = byFileName.get("FormattingUtils.kt").getCurrentContent();
            assertTrue(fmtKt.contains("fun formatBadgeSummary"), "Live top-level function must be preserved");
            assertFalse(fmtKt.contains("unusedTopLevelFormat"), "Dead top-level function should be pruned");

            // Verify KotlinScopeAnalyzer captures hierarchical scopes
            KotlinScopeAnalyzer scopeAnalyzer = new KotlinScopeAnalyzer();
            var scopeRes = scopeAnalyzer.analyze(byFileName.get("MainActivity.kt"));
            assertTrue(scopeRes.getSymbolTable().getAllScopes().size() >= 4,
                    "KotlinScopeAnalyzer should populate GLOBAL, CLASS, METHOD, and BLOCK/LOOP scopes");

            // Verify metrics counters
            assertTrue(metrics.getDeadMethodsRemoved() >= 4);
            assertTrue(metrics.getConstantsFolded() >= 5);
            assertTrue(metrics.getDeadBranchesEliminated() >= 4);
            assertTrue(metrics.getCallbacksHoisted() >= 6);
            assertTrue(metrics.getLoopStringBuildersCreated() >= 1);
            assertTrue(metrics.getLogsStripped() >= 4);
            assertTrue(metrics.getUnusedVariablesRemoved() >= 2);
            assertTrue(metrics.getUnusedImportsRemoved() >= 3);
        }
    }
}
