package com.realr8;

import com.realr8.analysis.DependencyAnalyzer;
import com.realr8.analysis.DependencyAnalyzer.CallGraph;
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
import com.realr8.output.GraphVisualizer;
import com.realr8.output.KeepRuleSynthesizer;
import com.realr8.output.ReportEmitter;

import java.io.File;
import java.util.List;

/**
 * Main CLI Orchestrator for RealR8 Static Optimizer (Dual Front-End: Java + Kotlin).
 * <p>
 * Command Line Interface:
 * {@code java -jar target/realr8-1.0.0-shaded.jar <path-to-android-project> [output-directory]}
 * <p>
 * Executes the 5-phase Dual Front-End + Unified IR compiler pipeline:
 * <ul>
 *   <li>Phase 1: Frontend Ingestion (XmlAnalyzer, JavaProjectLoader AST &amp; KotlinProjectLoader PSI &rarr; Unified IR)</li>
 *   <li>Phase 2: Cross-Language Semantic Analysis (Unified Call Graph &amp; Lexical Symbol Tables)</li>
 *   <li>Phase 3: Core Optimizations (Tree Shaking, Constant Folding, Dead Branches, LICM &amp; Callback Scope Promotion)</li>
 *   <li>Phase 4: Pattern Patching (StringBuilder Loops, Log Stripping, Unused Variables &amp; Imports + Syntax Safety Gate)</li>
 *   <li>Phase 5: Code Generation &amp; Reporting (keep-rules.pro, dependency-tree.html, optimization-report.html &amp; .md)</li>
 * </ul>
 */
public class Main {

    public static void main(String[] args) {
        printBanner();

        if (args.length < 1) {
            System.err.println("Usage: java -jar realr8-1.0.0-shaded.jar <path-to-android-project> [output-directory]");
            System.err.println("Default output directory: ./realr8-output");
            System.exit(1);
        }

        File inputProjectDir = new File(args[0]).getAbsoluteFile();
        if (!inputProjectDir.exists() || !inputProjectDir.isDirectory()) {
            System.err.println("Error: Specified Android project path does not exist or is not a directory: " + inputProjectDir);
            System.exit(1);
        }

        File outputDir;
        if (args.length >= 2) {
            outputDir = new File(args[1]).getAbsoluteFile();
        } else {
            outputDir = new File(System.getProperty("user.dir"), "realr8-output").getAbsoluteFile();
        }

        try {
            runPipeline(inputProjectDir, outputDir);
        } catch (Exception e) {
            System.err.println("\n[RealR8] Fatal Error during compilation pipeline: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    /**
     * Executes the full 5-phase Dual Front-End + Unified IR RealR8 compiler optimization pipeline.
     * Accessible programmatically for integration testing without triggering System.exit.
     */
    public static OptimizationMetrics runPipeline(File inputProjectDir, File outputDir) throws Exception {
        System.out.println("[RealR8] Input Project:  " + inputProjectDir.getAbsolutePath());
        System.out.println("[RealR8] Output Target:  " + outputDir.getAbsolutePath());
        System.out.println("[RealR8] Non-Destructive Mode: Enabled (Input files will remain untouched)\n");

        long startTime = System.currentTimeMillis();
        OptimizationMetrics metrics = new OptimizationMetrics();

        try (KotlinProjectLoader kotlinLoader = new KotlinProjectLoader()) {
            // -------------------------------------------------------------
            // Step 1: Dual Front-End Ingestion -> Unified IR
            // -------------------------------------------------------------
            System.out.println("===> [Phase 1/5] Ingesting Android Manifest, XML Layouts, Java ASTs & Kotlin PSIs...");
            XmlAnalyzer xmlAnalyzer = new XmlAnalyzer();
            XmlMetadata xmlMetadata = xmlAnalyzer.analyzeProject(inputProjectDir);
            System.out.printf("     Found %d Manifest components, %d onClick callbacks, %d custom Views.%n",
                    xmlMetadata.getComponents().size(),
                    xmlMetadata.getOnClickCallbacks().size(),
                    xmlMetadata.getCustomViewClasses().size());

            JavaProjectLoader javaLoader = new JavaProjectLoader();
            List<SourceUnit> javaUnits = javaLoader.loadProject(inputProjectDir);
            List<KotlinSourceUnit> kotlinUnits = kotlinLoader.loadProject(inputProjectDir);
            System.out.printf("     Parsed %d Java (.java) and %d Kotlin (.kt) compilation units into memory.%n",
                    javaUnits.size(), kotlinUnits.size());

            if (javaUnits.isEmpty() && kotlinUnits.isEmpty()) {
                System.err.println("Warning: No Java or Kotlin files found in input directory.");
            }

            IrProject irProject = new IrProject(xmlMetadata);
            irProject.addAllClasses(javaLoader.extractIrClasses(javaUnits, xmlMetadata));
            irProject.addAllClasses(kotlinLoader.extractIrClasses(kotlinUnits, xmlMetadata));

            // -------------------------------------------------------------
            // Step 2: Cross-Language Semantic Analysis (Unified IR Call Graph)
            // -------------------------------------------------------------
            System.out.println("===> [Phase 2/5] Building Cross-Language Call Graph & Lexical Symbol Tables...");
            DependencyAnalyzer depAnalyzer = new DependencyAnalyzer();
            CallGraph callGraph = depAnalyzer.buildCallGraph(irProject);

            System.out.printf("     Unified Call Graph Vertices: %d classes/objects (%d reachable, %d dead)%n",
                    callGraph.getDeclaredClasses().size(),
                    callGraph.getReachableClasses().size(),
                    callGraph.getDeadClasses().size());

            // -------------------------------------------------------------
            // Step 3: Core Compiler Optimizations (Java + Kotlin)
            // -------------------------------------------------------------
            System.out.println("===> [Phase 3/5] Executing Core Compiler Optimizations (Java AST + Kotlin PSI)...");
            CoreOptimizer javaCoreOptimizer = new CoreOptimizer();
            javaCoreOptimizer.optimize(javaUnits, callGraph, metrics);

            KotlinCoreOptimizer kotlinCoreOptimizer = new KotlinCoreOptimizer();
            kotlinCoreOptimizer.optimize(kotlinUnits, callGraph, kotlinLoader, metrics);

            System.out.printf("     Tree Shaking: %d dead methods pruned%n", metrics.getDeadMethodsRemoved());
            System.out.printf("     Constant Folding: %d expressions simplified%n", metrics.getConstantsFolded());
            System.out.printf("     Dead Branches: %d control-flow branches eliminated%n", metrics.getDeadBranchesEliminated());
            System.out.printf("     Callback/Loop Hoisting: %d allocations promoted/hoisted%n", metrics.getCallbacksHoisted());

            // -------------------------------------------------------------
            // Step 4: Pattern-Based AST/PSI Rewriting
            // -------------------------------------------------------------
            System.out.println("===> [Phase 4/5] Applying Pattern-Based AST/PSI Rewriting & Peephole Patches...");
            PatternPatcher javaPatcher = new PatternPatcher();
            javaPatcher.patch(javaUnits, metrics);

            KotlinPatternPatcher kotlinPatcher = new KotlinPatternPatcher();
            kotlinPatcher.patch(kotlinUnits, callGraph, kotlinLoader, metrics);

            System.out.printf("     Loop String Concatenation: %d transformed to StringBuilder%n", metrics.getLoopStringBuildersCreated());
            System.out.printf("     Android Logging: %d Log.d/Log.v statements stripped%n", metrics.getLogsStripped());
            System.out.printf("     Dead Variables: %d unused local variables removed%n", metrics.getUnusedVariablesRemoved());
            System.out.printf("     Imports: %d unreferenced import declarations cleaned%n", metrics.getUnusedImportsRemoved());

            // -------------------------------------------------------------
            // Step 5: Code Generation & Reporting
            // -------------------------------------------------------------
            System.out.println("===> [Phase 5/5] Synthesizing Keep Rules, Dependency Graphs & Emitting Code...");
            if (!outputDir.exists()) {
                outputDir.mkdirs();
            }
            KeepRuleSynthesizer keepSynthesizer = new KeepRuleSynthesizer();
            File keepFile = keepSynthesizer.generateKeepRules(outputDir, xmlMetadata, callGraph);

            GraphVisualizer visualizer = new GraphVisualizer();
            File graphFile = visualizer.generateHtmlGraph(outputDir, callGraph, xmlMetadata);

            ReportEmitter emitter = new ReportEmitter();
            emitter.emit(outputDir, javaUnits, kotlinUnits, callGraph, metrics);

            long elapsed = System.currentTimeMillis() - startTime;
            printSummary(metrics, outputDir, keepFile, graphFile, elapsed);
        }

        return metrics;
    }

    private static void printBanner() {
        System.out.println("==========================================================================");
        System.out.println("    ____             ______  ____");
        System.out.println("   / __ \\___  ____ _/ / __ \\( __ )");
        System.out.println("  / /_/ / _ \\/ __ `/ / /_/ / __  |");
        System.out.println(" / _, _/  __/ /_/ / / _, _/ /_/ /");
        System.out.println("/_/ |_|\\___/\\__,_/_/_/ |_|\\____/");
        System.out.println(" Transparent, Lifecycle-Aware Static Compiler Optimizer (Java & Kotlin)");
        System.out.println(" University Compiler Construction Project");
        System.out.println("==========================================================================\n");
    }

    private static void printSummary(OptimizationMetrics metrics, File outputDir, File keepFile, File graphFile, long elapsedMs) {
        System.out.println("\n==========================================================================");
        System.out.println("                         OPTIMIZATION SUMMARY");
        System.out.println("==========================================================================");
        System.out.printf("  Execution Time:               %d ms%n", elapsedMs);
        System.out.printf("  Source Files Analyzed:        %d Java (.java), %d Kotlin (.kt)%n",
                metrics.getJavaFilesAnalyzed(), metrics.getKotlinFilesAnalyzed());
        System.out.printf("  Source Files Emitted:         %d Java (.java), %d Kotlin (.kt)%n",
                metrics.getJavaFilesEmitted(), metrics.getKotlinFilesEmitted());
        System.out.printf("  Total AST/PSI Patches:        %d%n", metrics.getTotalTransformations());
        System.out.printf("  Byte Size Reduction:          %d B -> %d B (%.1f%%)%n",
                metrics.getOriginalByteSize(), metrics.getOptimizedByteSize(), metrics.getBytesReductionPercent());
        System.out.printf("  LOC Reduction:                %d -> %d lines (%.1f%%)%n",
                metrics.getOriginalLoc(), metrics.getOptimizedLoc(), metrics.getLocReductionPercent());
        System.out.println("--------------------------------------------------------------------------");
        System.out.printf("  - Dead Classes/Files Removed: %d%n", metrics.getDeadClassesRemoved());
        System.out.printf("  - Dead Methods Pruned:        %d%n", metrics.getDeadMethodsRemoved());
        System.out.printf("  - Constants Folded/Inlined:   %d%n", metrics.getConstantsFolded());
        System.out.printf("  - Dead Branches Eliminated:   %d%n", metrics.getDeadBranchesEliminated());
        System.out.printf("  - Callbacks Hoisted (LICM):   %d%n", metrics.getCallbacksHoisted());
        System.out.printf("  - Loop StringBuilders Built:  %d%n", metrics.getLoopStringBuildersCreated());
        System.out.printf("  - Log Calls Stripped:         %d%n", metrics.getLogsStripped());
        System.out.printf("  - Dead Variables Removed:     %d%n", metrics.getUnusedVariablesRemoved());
        System.out.printf("  - Unused Imports Pruned:      %d%n", metrics.getUnusedImportsRemoved());
        System.out.println("--------------------------------------------------------------------------");
        System.out.println("  Generated Artifacts in Output Directory:");
        System.out.println("    -> Optimized Source Code:   " + outputDir.getAbsolutePath());
        System.out.println("    -> ProGuard Keep Rules:     " + keepFile.getAbsolutePath());
        System.out.println("    -> Call Graph HTML:         " + graphFile.getAbsolutePath());
        System.out.println("    -> Optimization Report:     " + new File(outputDir, "optimization-report.html").getAbsolutePath());
        System.out.println("    -> Markdown Report:         " + new File(outputDir, "optimization-report.md").getAbsolutePath());
        System.out.println("==========================================================================\n");
    }
}
