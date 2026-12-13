package com.realr8.output;

import com.github.javaparser.ast.CompilationUnit;
import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.analysis.KotlinScopeAnalyzer;
import com.realr8.analysis.ScopeAnalyzer;
import com.realr8.frontend.JavaProjectLoader.SourceUnit;
import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import com.realr8.model.OptimizationMetrics;
import com.realr8.model.PatchDiff;
import com.realr8.model.SymbolTable;
import com.realr8.optimizer.KotlinCoreOptimizer;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;

/**
 * Step 5c: Non-Destructive Code Generator &amp; Transparency Report Emitter (Java + Kotlin).
 * <p>
 * Emits optimized {@code .java} and {@code .kt} source files into the destination directory,
 * faithfully preserving original {@code app/src/main/java} and {@code app/src/main/kotlin}
 * directory trees without modifying input files.
 * Generates comprehensive audit reports:
 * - 'optimization-report.html': Interactive web dashboard with Java vs. Kotlin file breakdown,
 *   collapsible Java + Kotlin Lexical Symbol Table inspector, and before/after diffs.
 * - 'optimization-report.md': GitHub Flavored Markdown report with language-aware code fences.
 */
public class ReportEmitter {

    /**
     * Backward-compatible overload for Java-only callers.
     */
    public void emit(File outputDir, List<SourceUnit> units, CallGraph callGraph, OptimizationMetrics metrics) throws IOException {
        emit(outputDir, units, Collections.emptyList(), callGraph, metrics);
    }

    /**
     * Emits optimized Java and Kotlin source files and audit reports into the designated output directory.
     */
    public void emit(File outputDir, List<SourceUnit> javaUnits, List<KotlinSourceUnit> kotlinUnits,
                     CallGraph callGraph, OptimizationMetrics metrics) throws IOException {
        if (!outputDir.exists()) {
            outputDir.mkdirs();
        }

        List<SourceUnit> safeJavaUnits = javaUnits != null ? javaUnits : Collections.emptyList();
        List<KotlinSourceUnit> safeKotlinUnits = kotlinUnits != null ? kotlinUnits : Collections.emptyList();

        metrics.setJavaFilesAnalyzed(safeJavaUnits.size());
        metrics.setKotlinFilesAnalyzed(safeKotlinUnits.size());

        Set<String> deadClasses = callGraph.getDeadClasses();

        // 1a. Non-destructively write optimized Java files
        for (SourceUnit unit : safeJavaUnits) {
            String fqcn = unit.getPrimaryFullyQualifiedName();
            metrics.addOriginalBytes(unit.getOriginalByteSize());
            metrics.addOriginalLoc(unit.getOriginalLoc());

            if (deadClasses.contains(fqcn)) {
                metrics.recordClassRemoved();
                metrics.addDiff(new PatchDiff(
                        unit.getRelativePath().toString(),
                        1,
                        "Tree Shaking (Dead Class Elimination)",
                        "Pruned entire Java class '" + fqcn + "' unreferenced by AndroidManifest, Layouts, or Call Graph.",
                        "class " + unit.getPrimaryClassName() + " { ... }",
                        "/* [RealR8] Class omitted entirely from output build */"
                ));
                continue;
            }

            File targetFile = new File(outputDir, unit.getRelativePath().toString());
            File parentDir = targetFile.getParentFile();
            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs();
            }

            CompilationUnit cu = unit.getCompilationUnit();
            String optimizedCode = cu.toString();
            byte[] bytes = optimizedCode.getBytes(StandardCharsets.UTF_8);
            Files.write(targetFile.toPath(), bytes);

            metrics.recordJavaFileEmitted();
            metrics.addOptimizedBytes(bytes.length);
            metrics.addOptimizedLoc(calculateLoc(optimizedCode));
        }

        // 1b. Non-destructively write optimized Kotlin files (preserving java/ and kotlin/ paths)
        for (KotlinSourceUnit unit : safeKotlinUnits) {
            metrics.addOriginalBytes(unit.getOriginalByteSize());
            metrics.addOriginalLoc(unit.getOriginalLoc());

            if (KotlinCoreOptimizer.isEntireFileDead(unit, deadClasses)) {
                String fqcn = unit.getPrimaryFullyQualifiedName();
                metrics.recordClassRemoved();
                metrics.addDiff(new PatchDiff(
                        unit.getRelativePath().toString(),
                        1,
                        "Tree Shaking (Dead Class Elimination)",
                        "Pruned entire Kotlin file '" + fqcn + "' whose declarations are unreachable in Unified Call Graph.",
                        unit.getOriginalContent().trim(),
                        "/* [RealR8] Kotlin file omitted entirely from output build */"
                ));
                continue;
            }

            File targetFile = new File(outputDir, unit.getRelativePath().toString());
            File parentDir = targetFile.getParentFile();
            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs();
            }

            String optimizedCode = unit.getCurrentContent();
            byte[] bytes = optimizedCode.getBytes(StandardCharsets.UTF_8);
            Files.write(targetFile.toPath(), bytes);

            metrics.recordKotlinFileEmitted();
            metrics.addOptimizedBytes(bytes.length);
            metrics.addOptimizedLoc(calculateLoc(optimizedCode));
        }

        // 2. Generate HTML report (including Java + Kotlin symbol tables and file breakdown)
        generateHtmlReport(outputDir, safeJavaUnits, safeKotlinUnits, deadClasses, metrics);

        // 3. Generate Markdown report
        generateMarkdownReport(outputDir, metrics);
    }

    private void generateHtmlReport(File outputDir, List<SourceUnit> javaUnits,
                                    List<KotlinSourceUnit> kotlinUnits, Set<String> deadClasses,
                                    OptimizationMetrics metrics) throws IOException {
        StringBuilder sb = new StringBuilder();

        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n");
        sb.append("  <meta charset=\"UTF-8\">\n");
        sb.append("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n");
        sb.append("  <title>RealR8 Optimization Report</title>\n");
        sb.append("  <style>\n");
        sb.append("    :root { --bg: #f8fafc; --card: #ffffff; --text: #0f172a; --border: #e2e8f0; --accent: #2563eb; --del: #fee2e2; --add: #dcfce7; }\n");
        sb.append("    body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; background: var(--bg); color: var(--text); margin: 0; padding: 24px; }\n");
        sb.append("    .container { max-width: 1200px; margin: 0 auto; }\n");
        sb.append("    .hero { background: linear-gradient(135deg, #1e3a8a, #0f172a); color: white; padding: 32px; border-radius: 14px; margin-bottom: 24px; box-shadow: 0 4px 6px -1px rgba(0,0,0,0.1); }\n");
        sb.append("    .hero h1 { margin: 0 0 8px 0; font-size: 28px; font-weight: 700; }\n");
        sb.append("    .hero p { margin: 0; color: #cbd5e1; font-size: 15px; }\n");
        sb.append("    .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(210px, 1fr)); gap: 16px; margin-bottom: 24px; }\n");
        sb.append("    .stat-card { background: var(--card); border: 1px solid var(--border); border-radius: 10px; padding: 18px; box-shadow: 0 1px 3px rgba(0,0,0,0.05); }\n");
        sb.append("    .stat-title { font-size: 12px; text-transform: uppercase; color: #64748b; font-weight: 600; margin-bottom: 6px; }\n");
        sb.append("    .stat-value { font-size: 26px; font-weight: 700; color: var(--accent); }\n");
        sb.append("    .stat-sub { font-size: 12px; color: #475569; margin-top: 4px; }\n");
        sb.append("    .card { background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 24px; margin-bottom: 24px; box-shadow: 0 1px 3px rgba(0,0,0,0.05); }\n");
        sb.append("    .card h2 { margin-top: 0; font-size: 20px; border-bottom: 2px solid #f1f5f9; padding-bottom: 12px; }\n");
        sb.append("    .diff-item { border: 1px solid var(--border); border-radius: 8px; margin-bottom: 16px; overflow: hidden; }\n");
        sb.append("    .diff-header { background: #f1f5f9; padding: 10px 16px; font-size: 13px; font-weight: 600; display: flex; justify-content: space-between; align-items: center; }\n");
        sb.append("    .diff-rule { background: #dbeafe; color: #1e40af; padding: 2px 8px; border-radius: 4px; font-size: 11px; text-transform: uppercase; }\n");
        sb.append("    .lang-java { background: #ffedd5; color: #9a3412; padding: 2px 6px; border-radius: 4px; font-size: 11px; font-weight: 600; margin-left: 6px; }\n");
        sb.append("    .lang-kotlin { background: #ede9fe; color: #5b21b6; padding: 2px 6px; border-radius: 4px; font-size: 11px; font-weight: 600; margin-left: 6px; }\n");
        sb.append("    .diff-body { padding: 14px; font-size: 13px; }\n");
        sb.append("    .diff-desc { margin-bottom: 10px; color: #334155; font-weight: 500; }\n");
        sb.append("    .code-box { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; font-family: 'Consolas', monospace; font-size: 12px; }\n");
        sb.append("    .code-before { background: var(--del); padding: 10px; border-radius: 6px; white-space: pre-wrap; overflow-x: auto; border-left: 4px solid #ef4444; }\n");
        sb.append("    .code-after { background: var(--add); padding: 10px; border-radius: 6px; white-space: pre-wrap; overflow-x: auto; border-left: 4px solid #22c55e; }\n");
        sb.append("    .search-box { width: 100%; max-width: 400px; padding: 8px 14px; border: 1px solid var(--border); border-radius: 6px; font-size: 14px; margin-bottom: 16px; }\n");
        sb.append("  </style>\n");
        sb.append("</head>\n<body>\n");

        sb.append("<div class=\"container\">\n");
        sb.append("  <div class=\"hero\">\n");
        sb.append("    <h1>RealR8 Static Optimization Report</h1>\n");
        sb.append("    <p>Dual Front-End (Java + Kotlin) Lifecycle-Aware Static Optimizer for Android Apps &mdash; Run at ").append(new Date()).append("</p>\n");
        sb.append("  </div>\n");

        // Stat Grid
        sb.append("  <div class=\"grid\">\n");
        sb.append("    <div class=\"stat-card\">\n");
        sb.append("      <div class=\"stat-title\">Total Patches Applied</div>\n");
        sb.append("      <div class=\"stat-value\">").append(metrics.getTotalTransformations()).append("</div>\n");
        sb.append("      <div class=\"stat-sub\">AST / PSI transformations</div>\n");
        sb.append("    </div>\n");

        sb.append("    <div class=\"stat-card\">\n");
        sb.append("      <div class=\"stat-title\">Size Reduction</div>\n");
        sb.append("      <div class=\"stat-value\">").append(String.format("%.1f%%", metrics.getBytesReductionPercent())).append("</div>\n");
        sb.append("      <div class=\"stat-sub\">").append(metrics.getOriginalByteSize()).append("B &rarr; ").append(metrics.getOptimizedByteSize()).append("B</div>\n");
        sb.append("    </div>\n");

        sb.append("    <div class=\"stat-card\">\n");
        sb.append("      <div class=\"stat-title\">LOC Reduction</div>\n");
        sb.append("      <div class=\"stat-value\">").append(String.format("%.1f%%", metrics.getLocReductionPercent())).append("</div>\n");
        sb.append("      <div class=\"stat-sub\">").append(metrics.getOriginalLoc()).append(" &rarr; ").append(metrics.getOptimizedLoc()).append(" lines</div>\n");
        sb.append("    </div>\n");

        sb.append("    <div class=\"stat-card\">\n");
        sb.append("      <div class=\"stat-title\">Source Files (Java / Kotlin)</div>\n");
        sb.append("      <div class=\"stat-value\">").append(metrics.getJavaFilesAnalyzed()).append(" / ").append(metrics.getKotlinFilesAnalyzed()).append("</div>\n");
        sb.append("      <div class=\"stat-sub\">Emitted: ").append(metrics.getJavaFilesEmitted()).append(" Java, ").append(metrics.getKotlinFilesEmitted()).append(" Kotlin</div>\n");
        sb.append("    </div>\n");

        sb.append("    <div class=\"stat-card\">\n");
        sb.append("      <div class=\"stat-title\">Dead Code Pruned</div>\n");
        sb.append("      <div class=\"stat-value\">").append(metrics.getDeadClassesRemoved() + metrics.getDeadMethodsRemoved()).append("</div>\n");
        sb.append("      <div class=\"stat-sub\">").append(metrics.getDeadClassesRemoved()).append(" files/classes, ").append(metrics.getDeadMethodsRemoved()).append(" methods</div>\n");
        sb.append("    </div>\n");
        sb.append("  </div>\n");

        // Language Breakdown Card
        sb.append("  <div class=\"card\">\n");
        sb.append("    <h2>Source Language Breakdown (Dual Front-End)</h2>\n");
        sb.append("    <table style=\"width:100%; border-collapse: collapse; font-size: 14px;\">\n");
        sb.append("      <tr style=\"background:#f8fafc; text-align:left;\"><th style=\"padding:8px;\">Front-End</th><th style=\"padding:8px;\">Files Analyzed</th><th style=\"padding:8px;\">Files Emitted</th><th style=\"padding:8px;\">Dead Files Pruned</th></tr>\n");
        appendLangRow(sb, "Java (.java) &mdash; JavaParser AST", metrics.getJavaFilesAnalyzed(), metrics.getJavaFilesEmitted());
        appendLangRow(sb, "Kotlin (.kt) &mdash; JetBrains Kotlin PSI", metrics.getKotlinFilesAnalyzed(), metrics.getKotlinFilesEmitted());
        sb.append("    </table>\n");
        sb.append("  </div>\n");

        // Breakdown Card
        sb.append("  <div class=\"card\">\n");
        sb.append("    <h2>Compiler Passes Breakdown</h2>\n");
        sb.append("    <table style=\"width:100%; border-collapse: collapse; font-size: 14px;\">\n");
        sb.append("      <tr style=\"background:#f8fafc; text-align:left;\"><th style=\"padding:8px;\">Optimization Rule</th><th style=\"padding:8px;\">Formal Compiler Phase</th><th style=\"padding:8px;\">Count</th></tr>\n");
        appendRow(sb, "Tree Shaking (Dead Classes / Files)", "Unified IR Call Graph DCE", metrics.getDeadClassesRemoved());
        appendRow(sb, "Tree Shaking (Dead Methods / Functions)", "Unified IR Call Graph DCE", metrics.getDeadMethodsRemoved());
        appendRow(sb, "Constant Folding &amp; Inlining", "Semantic AST/PSI Evaluation", metrics.getConstantsFolded());
        appendRow(sb, "Dead Branch &amp; Unreachable Elimination", "Control Flow Simplification", metrics.getDeadBranchesEliminated());
        appendRow(sb, "Callback Hoisting (LICM + Scope Promotion)", "Loop &amp; Lifecycle Optimization", metrics.getCallbacksHoisted());
        appendRow(sb, "Loop StringBuilder Conversion", "Peephole Rewriting", metrics.getLoopStringBuildersCreated());
        appendRow(sb, "Debug Log Stripping", "Peephole AST/PSI Pruning", metrics.getLogsStripped());
        appendRow(sb, "Unused Variables Removed", "Lexical Scope Analysis", metrics.getUnusedVariablesRemoved());
        appendRow(sb, "Unused Imports Pruned", "Syntactic Pruning", metrics.getUnusedImportsRemoved());
        sb.append("    </table>\n");
        sb.append("  </div>\n");

        // Lexical Symbol Table Card (Collapsible) - Java + Kotlin
        sb.append("  <div class=\"card\">\n");
        sb.append("    <h2>Lexical Symbol Tables &amp; Scope Hierarchies (Java &amp; Kotlin)</h2>\n");
        sb.append("    <details>\n");
        sb.append("      <summary style=\"cursor:pointer; font-weight:600; padding:8px 0; color:#2563eb; font-size:15px;\">\n");
        sb.append("        &#9654; View Lexical Scope Cactus Trees &amp; Identifier Usages (Java ScopeAnalyzer &amp; KotlinScopeAnalyzer)\n");
        sb.append("      </summary>\n");
        sb.append("      <div style=\"margin-top:16px;\">\n");

        ScopeAnalyzer scopeAnalyzer = new ScopeAnalyzer();
        for (SourceUnit unit : javaUnits) {
            if (deadClasses.contains(unit.getPrimaryFullyQualifiedName())) continue;
            ScopeAnalyzer.AnalysisResult analysis = scopeAnalyzer.analyze(unit.getCompilationUnit());
            renderSymbolTableHtml(sb, unit.getPrimaryFullyQualifiedName(), "Java", "lang-java", analysis.getSymbolTable());
        }

        KotlinScopeAnalyzer ktScopeAnalyzer = new KotlinScopeAnalyzer();
        for (KotlinSourceUnit unit : kotlinUnits) {
            if (KotlinCoreOptimizer.isEntireFileDead(unit, deadClasses)) continue;
            KotlinScopeAnalyzer.KotlinScopeResult analysis = ktScopeAnalyzer.analyze(unit);
            renderSymbolTableHtml(sb, unit.getPrimaryFullyQualifiedName(), "Kotlin", "lang-kotlin", analysis.getSymbolTable());
        }

        sb.append("      </div>\n");
        sb.append("    </details>\n");
        sb.append("  </div>\n");

        // Diffs Card
        sb.append("  <div class=\"card\">\n");
        sb.append("    <h2>Audit Log: Before vs After Transformation Diffs</h2>\n");
        sb.append("    <input type=\"text\" class=\"search-box\" id=\"diffFilter\" placeholder=\"Filter diffs by file or rule...\" onkeyup=\"filterDiffs()\">\n");
        sb.append("    <div id=\"diffContainer\">\n");

        for (PatchDiff diff : metrics.getDiffs()) {
            sb.append("      <div class=\"diff-item\">\n");
            sb.append("        <div class=\"diff-header\">\n");
            sb.append("          <span><strong>").append(escapeHtml(diff.getFileName())).append("</strong>:").append(diff.getLineNumber()).append("</span>\n");
            sb.append("          <span class=\"diff-rule\">").append(escapeHtml(diff.getRuleName())).append("</span>\n");
            sb.append("        </div>\n");
            sb.append("        <div class=\"diff-body\">\n");
            sb.append("          <div class=\"diff-desc\">").append(escapeHtml(diff.getDescription())).append("</div>\n");
            sb.append("          <div class=\"code-box\">\n");
            sb.append("            <div class=\"code-before\"><strong>BEFORE:</strong>\n").append(escapeHtml(diff.getBeforeSnippet())).append("</div>\n");
            sb.append("            <div class=\"code-after\"><strong>AFTER:</strong>\n").append(escapeHtml(diff.getAfterSnippet())).append("</div>\n");
            sb.append("          </div>\n");
            sb.append("        </div>\n");
            sb.append("      </div>\n");
        }

        sb.append("    </div>\n");
        sb.append("  </div>\n");

        sb.append("</div>\n");

        sb.append("<script>\n");
        sb.append("function filterDiffs() {\n");
        sb.append("  let filter = document.getElementById('diffFilter').value.toLowerCase();\n");
        sb.append("  let items = document.querySelectorAll('.diff-item');\n");
        sb.append("  items.forEach(item => {\n");
        sb.append("    item.style.display = item.textContent.toLowerCase().includes(filter) ? '' : 'none';\n");
        sb.append("  });\n");
        sb.append("}\n");
        sb.append("</script>\n");

        sb.append("</body>\n</html>\n");

        File htmlFile = new File(outputDir, "optimization-report.html");
        Files.writeString(htmlFile.toPath(), sb.toString(), StandardCharsets.UTF_8);
    }

    private void renderSymbolTableHtml(StringBuilder sb, String title, String langLabel, String langCss, SymbolTable st) {
        sb.append("        <div style=\"margin-bottom:18px; border:1px solid #e2e8f0; border-radius:8px; padding:14px; background:#f8fafc;\">\n");
        sb.append("          <h3 style=\"margin:0 0 10px 0; font-size:15px; color:#1e293b;\">")
                .append(escapeHtml(title))
                .append("<span class=\"").append(langCss).append("\">[").append(langLabel).append("]</span>")
                .append("</h3>\n");
        for (SymbolTable.Scope sc : st.getAllScopes()) {
            if (sc.getSymbols().isEmpty()) continue;
            sb.append("          <div style=\"margin-bottom:10px; padding:8px 12px; background:#ffffff; border-radius:6px; border:1px solid #e2e8f0;\">\n");
            sb.append("            <div style=\"font-weight:600; font-size:12px; color:#475569; margin-bottom:6px;\">Scope: <span style=\"color:#2563eb;\">").append(sc.getType()).append("</span> &mdash; ").append(escapeHtml(sc.getName())).append("</div>\n");
            sb.append("            <table style=\"width:100%; border-collapse:collapse; font-size:12px;\">\n");
            sb.append("              <tr style=\"background:#f1f5f9; text-align:left;\"><th style=\"padding:5px;\">Symbol</th><th style=\"padding:5px;\">Type</th><th style=\"padding:5px;\">Kind</th><th style=\"padding:5px;\">Line</th><th style=\"padding:5px;\">Refs</th><th style=\"padding:5px;\">Status</th></tr>\n");
            for (SymbolTable.Symbol sym : sc.getSymbols().values()) {
                String badge = sym.getReferenceCount() > 0
                        ? "<span style=\"background:#dcfce7; color:#166534; padding:2px 6px; border-radius:4px; font-weight:600;\">Active (" + sym.getReferenceCount() + " refs)</span>"
                        : "<span style=\"background:#fee2e2; color:#991b1b; padding:2px 6px; border-radius:4px; font-weight:600;\">Unused (0 refs)</span>";
                sb.append("              <tr style=\"border-bottom:1px solid #f1f5f9;\">\n");
                sb.append("                <td style=\"padding:5px;\"><strong>").append(escapeHtml(sym.getName())).append("</strong></td>\n");
                sb.append("                <td style=\"padding:5px; font-family:monospace;\">").append(escapeHtml(sym.getTypeName())).append("</td>\n");
                sb.append("                <td style=\"padding:5px;\">").append(sym.getKind()).append("</td>\n");
                sb.append("                <td style=\"padding:5px;\">").append(sym.getDeclarationLine()).append("</td>\n");
                sb.append("                <td style=\"padding:5px;\">").append(sym.getReferenceCount()).append("</td>\n");
                sb.append("                <td style=\"padding:5px;\">").append(badge).append("</td>\n");
                sb.append("              </tr>\n");
            }
            sb.append("            </table>\n");
            sb.append("          </div>\n");
        }
        sb.append("        </div>\n");
    }

    private void appendLangRow(StringBuilder sb, String label, int analyzed, int emitted) {
        int pruned = Math.max(0, analyzed - emitted);
        sb.append("      <tr style=\"border-bottom:1px solid #e2e8f0;\">\n");
        sb.append("        <td style=\"padding:8px;\">").append(label).append("</td>\n");
        sb.append("        <td style=\"padding:8px; font-weight:600;\">").append(analyzed).append("</td>\n");
        sb.append("        <td style=\"padding:8px; color:#166534; font-weight:600;\">").append(emitted).append("</td>\n");
        sb.append("        <td style=\"padding:8px; color:#991b1b; font-weight:600;\">").append(pruned).append("</td>\n");
        sb.append("      </tr>\n");
    }

    private void appendRow(StringBuilder sb, String rule, String phase, int count) {
        sb.append("      <tr style=\"border-bottom:1px solid #e2e8f0;\">\n");
        sb.append("        <td style=\"padding:8px;\">").append(rule).append("</td>\n");
        sb.append("        <td style=\"padding:8px; color:#64748b;\">").append(phase).append("</td>\n");
        sb.append("        <td style=\"padding:8px; font-weight:600;\">").append(count).append("</td>\n");
        sb.append("      </tr>\n");
    }

    private void generateMarkdownReport(File outputDir, OptimizationMetrics metrics) throws IOException {
        StringBuilder md = new StringBuilder();

        md.append("# RealR8 Optimization Report\n\n");
        md.append("**Generated:** ").append(new Date()).append("\n\n");

        md.append("## Executive Summary\n\n");
        md.append("| Metric | Before | After | Reduction |\n");
        md.append("|---|---|---|---|\n");
        md.append(String.format("| **Byte Size** | %d B | %d B | **%.1f%%** |\n",
                metrics.getOriginalByteSize(), metrics.getOptimizedByteSize(), metrics.getBytesReductionPercent()));
        md.append(String.format("| **Lines of Code (LOC)** | %d | %d | **%.1f%%** |\n",
                metrics.getOriginalLoc(), metrics.getOptimizedLoc(), metrics.getLocReductionPercent()));
        md.append(String.format("| **Total Patches Applied** | - | **%d** | - |\n\n", metrics.getTotalTransformations()));

        md.append("## Source Files Breakdown (Java vs. Kotlin)\n\n");
        md.append("| Language | Files Analyzed | Files Emitted | Dead Files Pruned |\n");
        md.append("|---|---|---|---|\n");
        md.append(String.format("| **Java (`.java`)** | %d | %d | %d |\n",
                metrics.getJavaFilesAnalyzed(), metrics.getJavaFilesEmitted(),
                Math.max(0, metrics.getJavaFilesAnalyzed() - metrics.getJavaFilesEmitted())));
        md.append(String.format("| **Kotlin (`.kt`)** | %d | %d | %d |\n\n",
                metrics.getKotlinFilesAnalyzed(), metrics.getKotlinFilesEmitted(),
                Math.max(0, metrics.getKotlinFilesAnalyzed() - metrics.getKotlinFilesEmitted())));

        md.append("## Compiler Phase Reductions\n\n");
        md.append("- **Dead Classes / Files Pruned (Tree Shaking):** ").append(metrics.getDeadClassesRemoved()).append("\n");
        md.append("- **Dead Methods / Functions Pruned:** ").append(metrics.getDeadMethodsRemoved()).append("\n");
        md.append("- **Constants Folded & Inlined:** ").append(metrics.getConstantsFolded()).append("\n");
        md.append("- **Dead Branches & Unreachable Statements Eliminated:** ").append(metrics.getDeadBranchesEliminated()).append("\n");
        md.append("- **Callbacks Hoisted (LICM + Lifecycle Scope Promotion):** ").append(metrics.getCallbacksHoisted()).append("\n");
        md.append("- **Loop StringBuilder Conversions:** ").append(metrics.getLoopStringBuildersCreated()).append("\n");
        md.append("- **Debug Logs Stripped:** ").append(metrics.getLogsStripped()).append("\n");
        md.append("- **Dead Local Variables Eliminated:** ").append(metrics.getUnusedVariablesRemoved()).append("\n");
        md.append("- **Unused Imports Pruned:** ").append(metrics.getUnusedImportsRemoved()).append("\n\n");

        md.append("## Patch Audit Log (Diffs)\n\n");
        for (PatchDiff diff : metrics.getDiffs()) {
            String fence = diff.getFileName().toLowerCase().endsWith(".kt") ? "kotlin" : "java";
            md.append("### [").append(diff.getRuleName()).append("] `").append(diff.getFileName())
                    .append(":").append(diff.getLineNumber()).append("`\n\n");
            md.append("**Description:** ").append(diff.getDescription()).append("\n\n");
            md.append("```").append(fence).append("\n// BEFORE:\n").append(diff.getBeforeSnippet().trim()).append("\n```\n\n");
            md.append("```").append(fence).append("\n// AFTER:\n").append(diff.getAfterSnippet().trim()).append("\n```\n\n");
            md.append("---\n\n");
        }

        File mdFile = new File(outputDir, "optimization-report.md");
        Files.writeString(mdFile.toPath(), md.toString(), StandardCharsets.UTF_8);
    }

    private static int calculateLoc(String content) {
        if (content == null || content.trim().isEmpty()) return 0;
        String[] lines = content.split("\r\n|\r|\n");
        int count = 0;
        for (String line : lines) {
            if (!line.trim().isEmpty()) count++;
        }
        return count;
    }

    private String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
