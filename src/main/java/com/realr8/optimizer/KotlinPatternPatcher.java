package com.realr8.optimizer;

import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.analysis.KotlinScopeAnalyzer;
import com.realr8.frontend.KotlinProjectLoader;
import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import com.realr8.model.OptimizationMetrics;
import com.realr8.model.PatchDiff;
import com.realr8.optimizer.SourcePatcher.TextEdit;
import org.jetbrains.kotlin.com.intellij.psi.PsiElement;
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement;
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.kotlin.lexer.KtTokens;
import org.jetbrains.kotlin.name.FqName;
import org.jetbrains.kotlin.psi.*;

import java.util.*;

/**
 * Step 4 (Kotlin): Pattern-Based PSI Rewriting &amp; Peephole Optimizations.
 * <p>
 * Mirrors {@link PatternPatcher} for Kotlin source files using {@link SourcePatcher}
 * with PSI re-parsing and Syntax Safety Gate verification:
 * <ol>
 *   <li><b>Loop String Concatenation &rarr; {@code StringBuilder}:</b> Rewrites safe loop
 *       {@code +=} string concatenation into a hoisted {@code StringBuilder}.</li>
 *   <li><b>Debug Log Stripping:</b> Removes {@code Log.d(...)} and {@code Log.v(...)} statements
 *       while preserving {@code Log.e}, {@code Log.w}, and {@code Log.i}.</li>
 *   <li><b>Dead Local Variable Removal:</b> Eliminates unreferenced local {@code val}/{@code var}
 *       declarations ONLY when their initializer is strictly side-effect-free.</li>
 *   <li><b>Unused Import Pruning:</b> Prunes unreferenced non-wildcard, non-aliased class imports
 *       while conservatively keeping operator/extension/aliased imports.</li>
 * </ol>
 */
public class KotlinPatternPatcher {

    private final KotlinScopeAnalyzer scopeAnalyzer = new KotlinScopeAnalyzer();

    private static final Set<String> PURE_COLLECTION_FACTORIES = Set.of(
            "arrayOf", "listOf", "mutableListOf", "setOf", "mutableSetOf", "mapOf", "mutableMapOf",
            "intArrayOf", "longArrayOf", "floatArrayOf", "doubleArrayOf", "booleanArrayOf",
            "emptyList", "emptySet", "emptyMap", "emptyArray"
    );

    /**
     * Executes all 4 Kotlin pattern passes across live Kotlin source units, followed by
     * a final Syntax Safety Gate verification pass.
     */
    public void patch(List<KotlinSourceUnit> units, CallGraph callGraph,
                      KotlinProjectLoader loader, OptimizationMetrics metrics) {
        if (units == null || units.isEmpty()) return;

        Set<String> deadClasses = callGraph != null ? callGraph.getDeadClasses() : Collections.emptySet();
        List<KotlinSourceUnit> liveUnits = new ArrayList<>();
        for (KotlinSourceUnit unit : units) {
            if (!KotlinCoreOptimizer.isEntireFileDead(unit, deadClasses)) {
                liveUnits.add(unit);
            }
        }

        // Pass 1: Loop String Concatenation -> StringBuilder
        applyLoopStringBuilder(liveUnits, loader, metrics);

        // Pass 2: Android Log.d / Log.v Stripping
        applyLogStripping(liveUnits, loader, metrics);

        // Pass 3: Dead Local Variable Removal (side-effect-free only)
        applyUnusedLocalVariableRemoval(liveUnits, loader, metrics);

        // Pass 4: Unused Import Pruning (conservatively preserving operators/extensions/aliases)
        applyUnusedImportPruning(liveUnits, loader, metrics);

        // Final Syntax Safety Gate audit across every live Kotlin unit
        for (KotlinSourceUnit unit : liveUnits) {
            KtFile finalPsi = loader.parseText(unit.getFile().getName(), unit.getCurrentContent());
            List<PsiErrorElement> errors = loader.findSyntaxErrors(finalPsi);
            if (!errors.isEmpty()) {
                System.err.println("[KotlinPatternPatcher] Final Syntax Safety Gate detected error in "
                        + unit.getRelativePath() + ": " + errors.get(0).getErrorDescription());
            } else {
                unit.updateContent(unit.getCurrentContent(), finalPsi);
            }
        }
    }

    // =========================================================================
    // Pass 1: Loop String Concatenation -> StringBuilder
    // =========================================================================
    private void applyLoopStringBuilder(List<KotlinSourceUnit> units, KotlinProjectLoader loader,
                                        OptimizationMetrics metrics) {
        for (KotlinSourceUnit unit : units) {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < 50) {
                changed = false;
                KtFile ktFile = unit.getKtFile();
                if (ktFile == null) break;

                List<KtLoopExpression> loops = new ArrayList<>();
                loops.addAll(PsiTreeUtil.findChildrenOfType(ktFile, KtForExpression.class));
                loops.addAll(PsiTreeUtil.findChildrenOfType(ktFile, KtWhileExpression.class));

                for (KtLoopExpression loop : loops) {
                    if (!(loop.getParent() instanceof KtBlockExpression)) continue;
                    KtBlockExpression parentBlock = (KtBlockExpression) loop.getParent();
                    if (!(loop.getBody() instanceof KtBlockExpression)) continue;
                    KtBlockExpression loopBody = (KtBlockExpression) loop.getBody();

                    for (KtExpression stmt : loopBody.getStatements()) {
                        if (!(stmt instanceof KtBinaryExpression)) continue;
                        KtBinaryExpression bin = (KtBinaryExpression) stmt;
                        if (!(bin.getLeft() instanceof KtNameReferenceExpression)) continue;

                        String targetVar = ((KtNameReferenceExpression) bin.getLeft()).getReferencedName();
                        KtExpression appendedExpr = null;

                        if (bin.getOperationToken() == KtTokens.PLUSEQ && bin.getRight() != null) {
                            appendedExpr = bin.getRight();
                        } else if (bin.getOperationToken() == KtTokens.EQ && bin.getRight() instanceof KtBinaryExpression) {
                            KtBinaryExpression rhs = (KtBinaryExpression) bin.getRight();
                            if (rhs.getOperationToken() == KtTokens.PLUS
                                    && rhs.getLeft() instanceof KtNameReferenceExpression
                                    && targetVar.equals(((KtNameReferenceExpression) rhs.getLeft()).getReferencedName())
                                    && rhs.getRight() != null) {
                                appendedExpr = rhs.getRight();
                            }
                        }

                        if (appendedExpr == null) continue;

                        // Confirm targetVar is a String `var` declared earlier in the enclosing block
                        if (!isDeclaredStringVarBefore(parentBlock, loop, targetVar)) continue;

                        // Safety check: targetVar must not be read elsewhere inside the loop body
                        if (hasOtherUsageInsideLoop(loopBody, bin, targetVar)) {
                            System.out.println("[KotlinPatternPatcher] Suggestion: Complex loop String concatenation on '"
                                    + targetVar + "' in " + unit.getRelativePath() + " — skipped automatic rewrite.");
                            continue;
                        }

                        String source = unit.getCurrentContent();
                        int loopStart = loop.getTextRange().getStartOffset();
                        int loopEnd = loop.getTextRange().getEndOffset();
                        int loopLineStart = SourcePatcher.findLineStart(source, loopStart);
                        int afterLoopLine = SourcePatcher.findLineEndAfterNewline(source, loopEnd);
                        String loopIndent = SourcePatcher.getLineIndentation(source, loopStart);
                        String sbVar = targetVar + "_builder";

                        String beforeLoopInsert = loopIndent + "val " + sbVar + " = StringBuilder(" + targetVar + ")\n";
                        String appendReplacement = sbVar + ".append(" + appendedExpr.getText().trim() + ")";
                        String afterLoopPrefix = (afterLoopLine == source.length() && !source.endsWith("\n")) ? "\n" : "";
                        String afterLoopInsert = afterLoopPrefix + loopIndent + targetVar + " = " + sbVar + ".toString()\n";

                        List<TextEdit> edits = new ArrayList<>();
                        edits.add(new TextEdit(loopLineStart, loopLineStart, beforeLoopInsert));
                        edits.add(new TextEdit(bin.getTextRange().getStartOffset(), bin.getTextRange().getEndOffset(), appendReplacement));
                        edits.add(new TextEdit(afterLoopLine, afterLoopLine, afterLoopInsert));

                        int line = unit.getLineNumber(bin.getTextRange().getStartOffset());
                        String beforeSnippet = bin.getText();
                        if (SourcePatcher.applyWithSafetyGate(unit, loader, edits, "Pass K-P1 StringBuilder")) {
                            metrics.recordLoopStringBuilder();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Loop StringBuilder Optimization",
                                    "Transformed quadratic Kotlin loop String concatenation on '" + targetVar + "' into StringBuilder buffer.",
                                    beforeSnippet,
                                    appendReplacement
                            ));
                            changed = true;
                            break;
                        }
                    }
                    if (changed) break;
                }
            }
        }
    }

    private boolean isDeclaredStringVarBefore(KtBlockExpression block, KtLoopExpression loop, String varName) {
        int loopOffset = loop.getTextRange().getStartOffset();
        for (KtExpression stmt : block.getStatements()) {
            if (stmt.getTextRange().getStartOffset() >= loopOffset) break;
            if (stmt instanceof KtProperty) {
                KtProperty prop = (KtProperty) stmt;
                if (prop.isVar() && varName.equals(prop.getName())) {
                    if (prop.getTypeReference() != null && "String".equals(prop.getTypeReference().getText().trim())) {
                        return true;
                    }
                    if (prop.getInitializer() instanceof KtStringTemplateExpression) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean hasOtherUsageInsideLoop(KtBlockExpression loopBody, KtBinaryExpression concatStmt, String varName) {
        for (KtNameReferenceExpression ref : PsiTreeUtil.findChildrenOfType(loopBody, KtNameReferenceExpression.class)) {
            if (!varName.equals(ref.getReferencedName())) continue;
            // Allow the LHS of `targetVar += ...` (and LHS of `targetVar + ...` in `targetVar = targetVar + ...`)
            if (ref == concatStmt.getLeft()) continue;
            if (concatStmt.getOperationToken() == KtTokens.EQ
                    && concatStmt.getRight() instanceof KtBinaryExpression
                    && ref == ((KtBinaryExpression) concatStmt.getRight()).getLeft()) {
                continue;
            }
            return true;
        }
        return false;
    }

    // =========================================================================
    // Pass 2: Android Log.d / Log.v Stripping
    // =========================================================================
    private void applyLogStripping(List<KotlinSourceUnit> units, KotlinProjectLoader loader,
                                   OptimizationMetrics metrics) {
        for (KotlinSourceUnit unit : units) {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < 200) {
                changed = false;
                KtFile ktFile = unit.getKtFile();
                if (ktFile == null) break;

                for (KtDotQualifiedExpression dot : PsiTreeUtil.findChildrenOfType(ktFile, KtDotQualifiedExpression.class)) {
                    // Only remove standalone log statements directly inside a block
                    if (!(dot.getParent() instanceof KtBlockExpression)) continue;
                    KtExpression recv = dot.getReceiverExpression();
                    KtExpression sel = dot.getSelectorExpression();
                    if (recv == null || !(sel instanceof KtCallExpression)) continue;

                    String recvText = recv.getText().trim();
                    if (!"Log".equals(recvText) && !"android.util.Log".equals(recvText)) continue;

                    KtCallExpression call = (KtCallExpression) sel;
                    String methodName = call.getCalleeExpression() != null ? call.getCalleeExpression().getText().trim() : "";
                    if (!"d".equals(methodName) && !"v".equals(methodName)) continue;

                    int start = dot.getTextRange().getStartOffset();
                    int end = dot.getTextRange().getEndOffset();
                    int line = unit.getLineNumber(start);
                    String before = dot.getText();

                    TextEdit del = SourcePatcher.createCleanDeletionEdit(unit.getCurrentContent(), start, end);
                    if (SourcePatcher.applyWithSafetyGate(unit, loader, del, "Pass K-P2 Log Stripping")) {
                        metrics.recordLogStripped();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Log Stripping",
                                "Stripped Kotlin debug logging call 'Log." + methodName + "(...)' for production optimization.",
                                before,
                                "/* [RealR8] Stripped Log." + methodName + " */"
                        ));
                        changed = true;
                        break;
                    }
                }
            }
        }
    }

    // =========================================================================
    // Pass 3: Dead Local Variable Removal (Side-Effect-Free Initializers Only)
    // =========================================================================
    private void applyUnusedLocalVariableRemoval(List<KotlinSourceUnit> units, KotlinProjectLoader loader,
                                                 OptimizationMetrics metrics) {
        for (KotlinSourceUnit unit : units) {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < 150) {
                changed = false;
                KotlinScopeAnalyzer.KotlinScopeResult scopeResult = scopeAnalyzer.analyze(unit);

                for (KtProperty prop : scopeResult.getUnusedLocalProperties()) {
                    if (!(prop.getParent() instanceof KtBlockExpression)) continue;
                    if (prop.getDelegate() != null) continue; // Keep delegated properties (`by lazy`)

                    KtExpression init = prop.getInitializer();
                    if (init != null && !isSideEffectFreeInitializer(init)) {
                        continue; // Preserve variables whose initializer may have side effects
                    }

                    String varName = prop.getName() != null ? prop.getName() : "<unnamed>";
                    int start = prop.getTextRange().getStartOffset();
                    int end = prop.getTextRange().getEndOffset();
                    int line = unit.getLineNumber(start);
                    String before = prop.getText();

                    TextEdit del = SourcePatcher.createCleanDeletionEdit(unit.getCurrentContent(), start, end);
                    if (SourcePatcher.applyWithSafetyGate(unit, loader, del, "Pass K-P3 Dead Variable")) {
                        metrics.recordUnusedVariableRemoved();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Dead Variable Elimination",
                                "Removed unused side-effect-free Kotlin local variable '" + varName + "' (0 references).",
                                before,
                                "/* [RealR8] Removed unused variable: " + varName + " */"
                        ));
                        changed = true;
                        break;
                    }
                }
            }
        }
    }

    private boolean isSideEffectFreeInitializer(KtExpression expr) {
        if (expr == null) return true;
        while (expr instanceof KtParenthesizedExpression) {
            expr = ((KtParenthesizedExpression) expr).getExpression();
        }
        if (expr == null) return true;

        if (expr instanceof KtConstantExpression) return true;
        if (expr instanceof KtNameReferenceExpression) return true;
        if (expr instanceof KtStringTemplateExpression) {
            // Pure only if no call expressions exist inside string template interpolations
            return PsiTreeUtil.findChildrenOfType(expr, KtCallExpression.class).isEmpty();
        }
        if (expr instanceof KtPrefixExpression) {
            var tok = ((KtPrefixExpression) expr).getOperationToken();
            if (tok == KtTokens.PLUSPLUS || tok == KtTokens.MINUSMINUS) return false;
            return isSideEffectFreeInitializer(((KtPrefixExpression) expr).getBaseExpression());
        }
        if (expr instanceof KtBinaryExpression) {
            KtBinaryExpression bin = (KtBinaryExpression) expr;
            var tok = bin.getOperationToken();
            if (tok == KtTokens.EQ || tok == KtTokens.PLUSEQ || tok == KtTokens.MINUSEQ
                    || tok == KtTokens.MULTEQ || tok == KtTokens.DIVEQ || tok == KtTokens.PERCEQ) {
                return false;
            }
            return isSideEffectFreeInitializer(bin.getLeft()) && isSideEffectFreeInitializer(bin.getRight());
        }
        if (expr instanceof KtCallExpression) {
            KtCallExpression call = (KtCallExpression) expr;
            if (call.getCalleeExpression() == null) return false;
            String callee = call.getCalleeExpression().getText().trim();
            if (!PURE_COLLECTION_FACTORIES.contains(callee)) return false;
            for (KtValueArgument arg : call.getValueArguments()) {
                if (!isSideEffectFreeInitializer(arg.getArgumentExpression())) return false;
            }
            return true;
        }
        return false;
    }

    // =========================================================================
    // Pass 4: Unused Import Pruning
    // =========================================================================
    private void applyUnusedImportPruning(List<KotlinSourceUnit> units, KotlinProjectLoader loader,
                                          OptimizationMetrics metrics) {
        for (KotlinSourceUnit unit : units) {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < 150) {
                changed = false;
                KtFile ktFile = unit.getKtFile();
                if (ktFile == null) break;

                // Collect all simple names referenced outside import/package directives
                Set<String> usedIdentifiers = collectUsedIdentifiersInFile(ktFile);

                for (KtImportDirective imp : ktFile.getImportDirectives()) {
                    // Conservatively skip wildcard (`*`) and aliased (`as`) imports
                    if (imp.isAllUnder() || imp.getAliasName() != null) continue;

                    FqName fqName = imp.getImportedFqName();
                    if (fqName == null || fqName.isRoot()) continue;
                    String simpleName = fqName.shortName().asString();
                    if (simpleName.isEmpty()) continue;

                    // Conservatively keep lowercase imports (may be Kotlin extensions, operators, delegates)
                    if (!Character.isUpperCase(simpleName.charAt(0))) continue;

                    if (!usedIdentifiers.contains(simpleName)) {
                        int start = imp.getTextRange().getStartOffset();
                        int end = imp.getTextRange().getEndOffset();
                        int line = unit.getLineNumber(start);
                        String before = imp.getText();

                        TextEdit del = SourcePatcher.createCleanDeletionEdit(unit.getCurrentContent(), start, end);
                        if (SourcePatcher.applyWithSafetyGate(unit, loader, del, "Pass K-P4 Unused Import")) {
                            metrics.recordUnusedImportRemoved();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Unused Import Pruning",
                                    "Pruned unreferenced Kotlin import '" + fqName.asString() + "'.",
                                    before,
                                    ""
                            ));
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }
    }

    private Set<String> collectUsedIdentifiersInFile(KtFile ktFile) {
        Set<String> used = new HashSet<>();

        for (KtUserType userType : PsiTreeUtil.findChildrenOfType(ktFile, KtUserType.class)) {
            if (PsiTreeUtil.getParentOfType(userType, KtImportDirective.class, false) != null) continue;
            if (userType.getReferencedName() != null) {
                used.add(userType.getReferencedName());
            }
        }

        for (KtNameReferenceExpression ref : PsiTreeUtil.findChildrenOfType(ktFile, KtNameReferenceExpression.class)) {
            if (PsiTreeUtil.getParentOfType(ref, KtImportDirective.class, false) != null) continue;
            if (PsiTreeUtil.getParentOfType(ref, KtPackageDirective.class, false) != null) continue;
            used.add(ref.getReferencedName());
        }

        for (KtAnnotationEntry ann : PsiTreeUtil.findChildrenOfType(ktFile, KtAnnotationEntry.class)) {
            if (ann.getShortName() != null) {
                used.add(ann.getShortName().asString());
            }
        }

        return used;
    }
}
