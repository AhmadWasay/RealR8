package com.realr8.optimizer;

import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.analysis.DependencyAnalyzer.MethodNode;
import com.realr8.frontend.KotlinProjectLoader;
import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import com.realr8.model.OptimizationMetrics;
import com.realr8.model.PatchDiff;
import com.realr8.optimizer.SourcePatcher.TextEdit;
import org.jetbrains.kotlin.com.intellij.psi.PsiElement;
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.kotlin.lexer.KtTokens;
import org.jetbrains.kotlin.name.FqName;
import org.jetbrains.kotlin.psi.*;

import java.util.*;

/**
 * Step 3 (Kotlin): Core Compiler Optimizations over JetBrains Kotlin PSI.
 * <p>
 * Mirrors {@link CoreOptimizer} with safe, offset-based source rewriting ({@link SourcePatcher})
 * and PSI re-parsing + Syntax Safety Gate between passes:
 * <ol>
 *   <li><b>Pass K1 — Tree Shaking:</b> Prunes unreachable helper functions inside live classes
 *       (strictly preserving {@code override}, constructors, Room, {@code onClick}, {@code suspend},
 *       {@code @Composable}, and referenced {@code companion object} members).</li>
 *   <li><b>Pass K2 — Constant Folding &amp; {@code const val} Inlining:</b> Inlines
 *       {@code private const val} literals and folds constant arithmetic, boolean comparisons,
 *       and non-interpolated string concatenations.</li>
 *   <li><b>Pass K3 — Dead Branch &amp; Unreachable Code Removal:</b> Simplifies {@code if (false)},
 *       {@code if (true)}, {@code while (false)}, and strips statements after unconditional
 *       {@code return} or {@code throw}.</li>
 *   <li><b>Pass K4 — Explicit Loop LICM:</b> Hoists loop-invariant {@code object : ...} listener
 *       allocations immediately before enclosing {@code for}/{@code while} loops.</li>
 *   <li><b>Pass K5 — Lifecycle-Aware Callback Scope Promotion:</b> Promotes invariant allocations
 *       ({@code arrayOf}, {@code listOf}, {@code intArrayOf}, {@code Regex}, {@code Pattern.compile},
 *       {@code Paint}, {@code SimpleDateFormat}) inside hot Android callbacks and 1-hop helpers
 *       to {@code companion object} (or file-level) {@code private val HOISTED_*} fields.</li>
 * </ol>
 */
public class KotlinCoreOptimizer {

    private static final Set<String> HOT_ANDROID_CALLBACKS = Set.of(
            "onDraw", "onBindViewHolder", "onSensorChanged", "onNotificationPosted",
            "onTouchEvent", "onScroll", "getView"
    );

    private static final Set<String> PROTECTED_METHOD_ANNOTATIONS = Set.of(
            "Query", "Insert", "Update", "Delete", "Composable"
    );

    private static final Set<String> CONSTANT_COLLECTION_FACTORIES = Set.of(
            "arrayOf", "listOf", "intArrayOf", "longArrayOf", "floatArrayOf", "doubleArrayOf", "setOf"
    );

    /**
     * Executes Passes K1–K5 across all live Kotlin source units.
     */
    public void optimize(List<KotlinSourceUnit> units, CallGraph callGraph,
                         KotlinProjectLoader loader, OptimizationMetrics metrics) {
        if (units == null || units.isEmpty()) return;

        // Record Kotlin classes and functions analyzed
        for (KotlinSourceUnit unit : units) {
            for (String ignored : unit.getDeclaredClassFqns()) {
                metrics.recordClassAnalyzed();
            }
            KtFile ktFile = unit.getKtFile();
            if (ktFile != null) {
                for (KtNamedFunction fn : PsiTreeUtil.findChildrenOfType(ktFile, KtNamedFunction.class)) {
                    if (!isLocalOrObjectLiteralFunction(fn)) {
                        metrics.recordMethodAnalyzed();
                    }
                }
            }
        }

        // Filter to live Kotlin files (completely dead files are omitted in ReportEmitter)
        List<KotlinSourceUnit> liveUnits = new ArrayList<>();
        Set<String> deadClasses = callGraph.getDeadClasses();
        for (KotlinSourceUnit unit : units) {
            if (!isEntireFileDead(unit, deadClasses)) {
                liveUnits.add(unit);
            }
        }

        // Pass K1: Tree Shaking (Dead Method Removal)
        applyKotlinMethodTreeShaking(liveUnits, callGraph, loader, metrics);

        // Pass K2: Constant Inlining (private const val) & Constant Folding
        applyKotlinConstantInliningAndFolding(liveUnits, loader, metrics);

        // Pass K3: Dead Branch & Unreachable Post-Return/Throw Elimination
        applyKotlinDeadBranchElimination(liveUnits, loader, metrics);

        // Pass K4: Explicit Loop LICM (object : Listener hoisting)
        applyKotlinLoopLicm(liveUnits, loader, metrics);

        // Pass K5: Lifecycle-Aware Callback Scope Promotion
        applyKotlinCallbackScopePromotion(liveUnits, loader, metrics);
    }

    public static boolean isEntireFileDead(KotlinSourceUnit unit, Set<String> deadClasses) {
        List<String> declared = unit.getDeclaredClassFqns();
        if (declared.isEmpty()) return false;
        for (String fqn : declared) {
            if (!deadClasses.contains(fqn)) {
                return false;
            }
        }
        return true;
    }

    // =========================================================================
    // Pass K1: Tree Shaking — Dead Helper Method Removal
    // =========================================================================
    private void applyKotlinMethodTreeShaking(List<KotlinSourceUnit> units, CallGraph callGraph,
                                              KotlinProjectLoader loader, OptimizationMetrics metrics) {
        Set<String> deadMethodIds = new HashSet<>();
        for (MethodNode dm : callGraph.getDeadMethods()) {
            deadMethodIds.add(dm.getFullId());
        }
        if (deadMethodIds.isEmpty()) return;

        for (KotlinSourceUnit unit : units) {
            boolean changed = true;
            while (changed) {
                changed = false;
                KtFile ktFile = unit.getKtFile();
                if (ktFile == null) break;

                Collection<KtNamedFunction> functions = PsiTreeUtil.findChildrenOfType(ktFile, KtNamedFunction.class);
                for (KtNamedFunction fn : functions) {
                    if (isProtectedKotlinFunction(fn)) continue;
                    String fnName = fn.getName();
                    if (fnName == null || fnName.isEmpty()) continue;

                    String ownerFqn = resolveOwningClassFqn(fn, ktFile, unit);
                    String fullId = ownerFqn + "#" + fnName;
                    if (!deadMethodIds.contains(fullId)) continue;

                    String source = unit.getCurrentContent();
                    int start = fn.getTextRange().getStartOffset();
                    int end = fn.getTextRange().getEndOffset();
                    int line = unit.getLineNumber(start);
                    String before = fn.getText();

                    TextEdit deleteEdit = SourcePatcher.createCleanDeletionEdit(source, start, end);
                    if (SourcePatcher.applyWithSafetyGate(unit, loader, deleteEdit, "Pass K1 Tree Shaking")) {
                        metrics.recordMethodRemoved();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Tree Shaking (Dead Method Elimination)",
                                "Removed unreachable Kotlin function '" + fnName + "' unreferenced in Unified Call Graph.",
                                before,
                                "/* [RealR8] Pruned dead Kotlin function: " + fnName + " */"
                        ));
                        changed = true;
                        break; // Re-scan freshly parsed PSI
                    }
                }
            }
        }
    }

    private boolean isProtectedKotlinFunction(KtNamedFunction fn) {
        if (isLocalOrObjectLiteralFunction(fn)) return true;
        if (fn.hasModifier(KtTokens.OVERRIDE_KEYWORD)) return true;
        if (fn.hasModifier(KtTokens.SUSPEND_KEYWORD)) return true;
        if (!fn.hasBody()) return true; // Abstract / interface method
        for (KtAnnotationEntry ann : fn.getAnnotationEntries()) {
            String name = ann.getShortName() != null ? ann.getShortName().asString() : "";
            if (PROTECTED_METHOD_ANNOTATIONS.contains(name)) {
                return true;
            }
        }
        // Protect data class methods
        KtClass parentClass = PsiTreeUtil.getParentOfType(fn, KtClass.class);
        if (parentClass != null && parentClass.isData()) {
            return true;
        }
        return false;
    }

    private boolean isLocalOrObjectLiteralFunction(KtNamedFunction fn) {
        if (PsiTreeUtil.getParentOfType(fn, KtNamedFunction.class, true) != null) return true;
        if (PsiTreeUtil.getParentOfType(fn, KtObjectLiteralExpression.class, true) != null) return true;
        if (PsiTreeUtil.getParentOfType(fn, KtLambdaExpression.class, true) != null) return true;
        return false;
    }

    // =========================================================================
    // Pass K2: Constant Inlining (private const val) & Constant Folding
    // =========================================================================
    private void applyKotlinConstantInliningAndFolding(List<KotlinSourceUnit> units,
                                                       KotlinProjectLoader loader,
                                                       OptimizationMetrics metrics) {
        for (KotlinSourceUnit unit : units) {
            // K2a: Inline private const val declarations
            applyConstValInlining(unit, loader, metrics);

            // K2b: Bottom-up constant expression folding
            applyConstantExpressionFolding(unit, loader, metrics);
        }
    }

    private void applyConstValInlining(KotlinSourceUnit unit, KotlinProjectLoader loader, OptimizationMetrics metrics) {
        boolean changed = true;
        int guard = 0;
        while (changed && guard++ < 100) {
            changed = false;
            KtFile ktFile = unit.getKtFile();
            if (ktFile == null) break;

            // Collect private const val declarations and their lexical scopes
            for (KtProperty prop : PsiTreeUtil.findChildrenOfType(ktFile, KtProperty.class)) {
                if (!prop.hasModifier(KtTokens.PRIVATE_KEYWORD) || !prop.hasModifier(KtTokens.CONST_KEYWORD)) {
                    continue;
                }
                String constName = prop.getName();
                KtExpression init = prop.getInitializer();
                if (constName == null || init == null || !isSimpleLiteral(init)) {
                    continue;
                }
                String literalText = init.getText().trim();

                // Determine lexical scope of the const val
                PsiElement scope = ktFile;
                KtObjectDeclaration parentObj = PsiTreeUtil.getParentOfType(prop, KtObjectDeclaration.class);
                if (parentObj != null) {
                    if (parentObj.isCompanion()) {
                        KtClass owner = PsiTreeUtil.getParentOfType(parentObj, KtClass.class);
                        scope = owner != null ? owner : parentObj;
                    } else {
                        scope = parentObj;
                    }
                }

                for (KtNameReferenceExpression ref : PsiTreeUtil.findChildrenOfType(scope, KtNameReferenceExpression.class)) {
                    if (!constName.equals(ref.getReferencedName())) continue;
                    if (PsiTreeUtil.isAncestor(prop, ref, false)) continue;
                    if (!isInlineEligibleConstUsage(ref)) continue;
                    if (isShadowedInEnclosingFunction(ref, constName)) continue;

                    int start = ref.getTextRange().getStartOffset();
                    int end = ref.getTextRange().getEndOffset();
                    int line = unit.getLineNumber(start);
                    String before = ref.getText();

                    TextEdit edit = new TextEdit(start, end, literalText);
                    if (SourcePatcher.applyWithSafetyGate(unit, loader, edit, "Pass K2 const val Inlining")) {
                        metrics.recordConstantFolded();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Constant Folding (const val Inlining)",
                                "Inlined private const val '" + constName + "' as '" + literalText + "'.",
                                before,
                                literalText
                        ));
                        changed = true;
                        break;
                    }
                }
                if (changed) break;
            }
        }
    }

    private boolean isInlineEligibleConstUsage(KtNameReferenceExpression ref) {
        if (PsiTreeUtil.getParentOfType(ref, KtImportDirective.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(ref, KtPackageDirective.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(ref, KtAnnotationEntry.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(ref, KtValueArgumentName.class, false) != null) return false;

        PsiElement parent = ref.getParent();
        if (parent instanceof KtDotQualifiedExpression && ((KtDotQualifiedExpression) parent).getSelectorExpression() == ref) {
            return false;
        }
        if (parent instanceof KtBinaryExpression) {
            KtBinaryExpression bin = (KtBinaryExpression) parent;
            // Don't replace LHS of an assignment
            if (bin.getLeft() == ref && isAssignmentOp(bin.getOperationToken())) return false;
            return true;
        }
        if (parent instanceof KtPrefixExpression || parent instanceof KtParenthesizedExpression) {
            return true;
        }
        if (parent instanceof KtContainerNode) {
            PsiElement gp = parent.getParent();
            if (gp instanceof KtIfExpression && ((KtIfExpression) gp).getCondition() == ref) return true;
            if (gp instanceof KtWhileExpression && ((KtWhileExpression) gp).getCondition() == ref) return true;
        }
        return false;
    }

    private boolean isShadowedInEnclosingFunction(KtNameReferenceExpression ref, String name) {
        KtNamedFunction fn = PsiTreeUtil.getParentOfType(ref, KtNamedFunction.class);
        if (fn == null) return false;
        for (KtParameter p : fn.getValueParameters()) {
            if (name.equals(p.getName())) return true;
        }
        for (KtProperty localProp : PsiTreeUtil.findChildrenOfType(fn, KtProperty.class)) {
            if (localProp.isLocal() && name.equals(localProp.getName())) {
                return true;
            }
        }
        return false;
    }

    private void applyConstantExpressionFolding(KotlinSourceUnit unit, KotlinProjectLoader loader,
                                                OptimizationMetrics metrics) {
        boolean changed = true;
        int guard = 0;
        while (changed && guard++ < 200) {
            changed = false;
            KtFile ktFile = unit.getKtFile();
            if (ktFile == null) break;

            // 1. Fold unary boolean negation `!true` / `!false`
            for (KtPrefixExpression prefix : PsiTreeUtil.findChildrenOfType(ktFile, KtPrefixExpression.class)) {
                if (prefix.getOperationToken() == KtTokens.EXCL && prefix.getBaseExpression() != null) {
                    Boolean bVal = extractBooleanLiteral(unwrapParens(prefix.getBaseExpression()));
                    if (bVal != null) {
                        String replacement = String.valueOf(!bVal);
                        int start = prefix.getTextRange().getStartOffset();
                        int end = prefix.getTextRange().getEndOffset();
                        int line = unit.getLineNumber(start);
                        String before = prefix.getText();
                        if (SourcePatcher.applyWithSafetyGate(unit, loader, new TextEdit(start, end, replacement), "Pass K2 Unary Folding")) {
                            metrics.recordConstantFolded();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(), line, "Constant Folding",
                                    "Folded constant boolean expression '" + before + "' to '" + replacement + "'.",
                                    before, replacement));
                            changed = true;
                            break;
                        }
                    }
                }
            }
            if (changed) continue;

            // 2. Fold binary expressions (innermost first by span length)
            List<KtBinaryExpression> binaries = new ArrayList<>(PsiTreeUtil.findChildrenOfType(ktFile, KtBinaryExpression.class));
            binaries.sort(Comparator.comparingInt(b -> b.getTextRange().getLength()));

            for (KtBinaryExpression bin : binaries) {
                Optional<String> folded = evaluateKotlinBinary(bin);
                if (folded.isPresent()) {
                    String replacement = folded.get();
                    int start = bin.getTextRange().getStartOffset();
                    int end = bin.getTextRange().getEndOffset();
                    int line = unit.getLineNumber(start);
                    String before = bin.getText();
                    if (SourcePatcher.applyWithSafetyGate(unit, loader, new TextEdit(start, end, replacement), "Pass K2 Constant Folding")) {
                        metrics.recordConstantFolded();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Constant Folding",
                                "Folded constant Kotlin expression '" + before + "' to '" + replacement + "'.",
                                before,
                                replacement
                        ));
                        changed = true;
                        break;
                    }
                }
            }
        }
    }

    private Optional<String> evaluateKotlinBinary(KtBinaryExpression bin) {
        KtExpression left = unwrapParens(bin.getLeft());
        KtExpression right = unwrapParens(bin.getRight());
        if (left == null || right == null) return Optional.empty();
        var op = bin.getOperationToken();

        // 1. Integer / Long arithmetic and relational comparisons
        Long lNum = extractIntegerOrLong(left);
        Long rNum = extractIntegerOrLong(right);
        if (lNum != null && rNum != null) {
            boolean isLong = left.getText().trim().endsWith("L") || right.getText().trim().endsWith("L");
            String suffix = isLong ? "L" : "";
            if (op == KtTokens.PLUS) return Optional.of((lNum + rNum) + suffix);
            if (op == KtTokens.MINUS) return Optional.of((lNum - rNum) + suffix);
            if (op == KtTokens.MUL) return Optional.of((lNum * rNum) + suffix);
            if (op == KtTokens.DIV) {
                if (rNum == 0L) return Optional.empty(); // Guard against division by zero
                return Optional.of((lNum / rNum) + suffix);
            }
            if (op == KtTokens.PERC) {
                if (rNum == 0L) return Optional.empty();
                return Optional.of((lNum % rNum) + suffix);
            }
            if (op == KtTokens.GT) return Optional.of(String.valueOf(lNum > rNum));
            if (op == KtTokens.GTEQ) return Optional.of(String.valueOf(lNum >= rNum));
            if (op == KtTokens.LT) return Optional.of(String.valueOf(lNum < rNum));
            if (op == KtTokens.LTEQ) return Optional.of(String.valueOf(lNum <= rNum));
            if (op == KtTokens.EQEQ) return Optional.of(String.valueOf(lNum.equals(rNum)));
            if (op == KtTokens.EXCLEQ) return Optional.of(String.valueOf(!lNum.equals(rNum)));
            return Optional.empty();
        }

        // 2. Plain string literal concatenation (strictly skip $template interpolated strings)
        if (op == KtTokens.PLUS
                && left instanceof KtStringTemplateExpression
                && right instanceof KtStringTemplateExpression) {
            KtStringTemplateExpression ls = (KtStringTemplateExpression) left;
            KtStringTemplateExpression rs = (KtStringTemplateExpression) right;
            if (!ls.hasInterpolation() && !rs.hasInterpolation()) {
                String lt = ls.getText();
                String rt = rs.getText();
                if (isPlainQuotedString(lt) && isPlainQuotedString(rt)) {
                    String combined = "\"" + lt.substring(1, lt.length() - 1) + rt.substring(1, rt.length() - 1) + "\"";
                    return Optional.of(combined);
                }
            }
        }

        // 3. Boolean algebra
        Boolean lBool = extractBooleanLiteral(left);
        Boolean rBool = extractBooleanLiteral(right);
        if (lBool != null && rBool != null) {
            if (op == KtTokens.ANDAND) return Optional.of(String.valueOf(lBool && rBool));
            if (op == KtTokens.OROR) return Optional.of(String.valueOf(lBool || rBool));
            if (op == KtTokens.EQEQ) return Optional.of(String.valueOf(lBool.equals(rBool)));
            if (op == KtTokens.EXCLEQ) return Optional.of(String.valueOf(!lBool.equals(rBool)));
        }

        return Optional.empty();
    }

    // =========================================================================
    // Pass K3: Dead Branch & Unreachable Code Removal
    // =========================================================================
    private void applyKotlinDeadBranchElimination(List<KotlinSourceUnit> units,
                                                  KotlinProjectLoader loader,
                                                  OptimizationMetrics metrics) {
        for (KotlinSourceUnit unit : units) {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < 150) {
                changed = false;
                KtFile ktFile = unit.getKtFile();
                if (ktFile == null) break;

                // 1. while (false) { ... }
                for (KtWhileExpression ws : PsiTreeUtil.findChildrenOfType(ktFile, KtWhileExpression.class)) {
                    Boolean cond = extractBooleanLiteral(unwrapParens(ws.getCondition()));
                    if (Boolean.FALSE.equals(cond)) {
                        int start = ws.getTextRange().getStartOffset();
                        int end = ws.getTextRange().getEndOffset();
                        int line = unit.getLineNumber(start);
                        String before = ws.getText();
                        TextEdit del = SourcePatcher.createCleanDeletionEdit(unit.getCurrentContent(), start, end);
                        if (SourcePatcher.applyWithSafetyGate(unit, loader, del, "Pass K3 Dead Loop")) {
                            metrics.recordDeadBranchEliminated();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(), line, "Dead Loop Elimination",
                                    "Eliminated unreachable Kotlin 'while (false)' loop.",
                                    before, "/* [RealR8] Eliminated dead while(false) loop */"));
                            changed = true;
                            break;
                        }
                    }
                }
                if (changed) continue;

                // 2. if (false) / if (true)
                for (KtIfExpression ifExpr : PsiTreeUtil.findChildrenOfType(ktFile, KtIfExpression.class)) {
                    Boolean cond = extractBooleanLiteral(unwrapParens(ifExpr.getCondition()));
                    if (cond == null) continue;

                    String source = unit.getCurrentContent();
                    int start = ifExpr.getTextRange().getStartOffset();
                    int end = ifExpr.getTextRange().getEndOffset();
                    int line = unit.getLineNumber(start);
                    String before = ifExpr.getText();
                    boolean isStatement = ifExpr.getParent() instanceof KtBlockExpression;

                    TextEdit edit;
                    String afterDesc;
                    String afterSnippet;

                    if (Boolean.FALSE.equals(cond)) {
                        KtExpression elseBranch = ifExpr.getElse();
                        if (elseBranch == null) {
                            if (!isStatement) continue; // Cannot delete a value-producing expression without else
                            edit = SourcePatcher.createCleanDeletionEdit(source, start, end);
                            afterDesc = "Eliminated dead Kotlin 'if (false)' branch with no else block.";
                            afterSnippet = "/* [RealR8] Eliminated dead if(false) branch */";
                        } else {
                            String extracted = extractBranchReplacement(elseBranch, source, start, isStatement);
                            edit = new TextEdit(start, end, extracted);
                            afterDesc = "Eliminated dead then-branch for 'if (false)', preserved else-branch.";
                            afterSnippet = extracted;
                        }
                    } else {
                        KtExpression thenBranch = ifExpr.getThen();
                        if (thenBranch == null) continue;
                        String extracted = extractBranchReplacement(thenBranch, source, start, isStatement);
                        if (extracted.trim().isEmpty() && isStatement) {
                            edit = SourcePatcher.createCleanDeletionEdit(source, start, end);
                            afterSnippet = "/* [RealR8] Simplified empty if(true) block */";
                        } else {
                            edit = new TextEdit(start, end, extracted);
                            afterSnippet = extracted;
                        }
                        afterDesc = "Folded constant 'if (true)' guard; eliminated redundant condition and else-branch.";
                    }

                    if (SourcePatcher.applyWithSafetyGate(unit, loader, edit, "Pass K3 Dead Branch")) {
                        metrics.recordDeadBranchEliminated();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(), line, "Dead Branch Elimination",
                                afterDesc, before, afterSnippet));
                        changed = true;
                        break;
                    }
                }
                if (changed) continue;

                // 3. Unreachable statements after unconditional return or throw in same KtBlockExpression
                for (KtBlockExpression block : PsiTreeUtil.findChildrenOfType(ktFile, KtBlockExpression.class)) {
                    List<KtExpression> stmts = block.getStatements();
                    int cutoff = -1;
                    for (int i = 0; i < stmts.size(); i++) {
                        KtExpression s = stmts.get(i);
                        if (s instanceof KtReturnExpression || s instanceof KtThrowExpression) {
                            cutoff = i;
                            break;
                        }
                    }
                    if (cutoff != -1 && cutoff < stmts.size() - 1) {
                        KtExpression deadStmt = stmts.get(stmts.size() - 1);
                        int start = deadStmt.getTextRange().getStartOffset();
                        int end = deadStmt.getTextRange().getEndOffset();
                        int line = unit.getLineNumber(start);
                        String before = deadStmt.getText();
                        String terminator = stmts.get(cutoff) instanceof KtReturnExpression ? "return" : "throw";
                        TextEdit del = SourcePatcher.createCleanDeletionEdit(unit.getCurrentContent(), start, end);
                        if (SourcePatcher.applyWithSafetyGate(unit, loader, del, "Pass K3 Post-Return/Throw")) {
                            metrics.recordDeadBranchEliminated();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Dead Code Elimination (Unreachable After Return/Throw)",
                                    "Stripped unreachable Kotlin statement appearing after unconditional " + terminator + ".",
                                    before,
                                    "/* [RealR8] Stripped unreachable statement after " + terminator + " */"
                            ));
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }
    }

    private String extractBranchReplacement(KtExpression branch, String source, int ifStartOffset, boolean isStatement) {
        if (branch instanceof KtBlockExpression && isStatement) {
            KtBlockExpression block = (KtBlockExpression) branch;
            List<KtExpression> stmts = block.getStatements();
            if (stmts.isEmpty()) return "";
            String targetIndent = SourcePatcher.getLineIndentation(source, ifStartOffset);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < stmts.size(); i++) {
                if (i > 0) out.append("\n").append(targetIndent);
                out.append(stmts.get(i).getText().trim());
            }
            return out.toString();
        }
        return branch.getText().trim();
    }

    // =========================================================================
    // Pass K4: Explicit Loop LICM (object : Listener hoisting)
    // =========================================================================
    private void applyKotlinLoopLicm(List<KotlinSourceUnit> units, KotlinProjectLoader loader, OptimizationMetrics metrics) {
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
                    KtExpression bodyExpr = loop.getBody();
                    if (!(bodyExpr instanceof KtBlockExpression)) continue;
                    KtBlockExpression body = (KtBlockExpression) bodyExpr;

                    Set<String> loopVariantNames = collectLoopVariantNames(loop, body);

                    for (KtExpression stmt : body.getStatements()) {
                        if (!(stmt instanceof KtProperty)) continue;
                        KtProperty prop = (KtProperty) stmt;
                        if (prop.isVar() || prop.getName() == null) continue;
                        KtExpression init = prop.getInitializer();
                        if (!(init instanceof KtObjectLiteralExpression)) continue;

                        String varName = prop.getName();
                        if (referencesAnyIdentifier(init, loopVariantNames)) continue;

                        String source = unit.getCurrentContent();
                        int loopLineStart = SourcePatcher.findLineStart(source, loop.getTextRange().getStartOffset());
                        String loopIndent = SourcePatcher.getLineIndentation(source, loop.getTextRange().getStartOffset());
                        String hoistedVarName = "hoisted_" + varName;

                        String typePart = prop.getTypeReference() != null ? ": " + prop.getTypeReference().getText() : "";
                        String hoistedLine = loopIndent + "val " + hoistedVarName + typePart + " = "
                                + reindentMultiline(init.getText(), SourcePatcher.getLineIndentation(source, prop.getTextRange().getStartOffset()), loopIndent)
                                + "\n";

                        List<TextEdit> edits = new ArrayList<>();
                        edits.add(new TextEdit(loopLineStart, loopLineStart, hoistedLine));
                        edits.add(SourcePatcher.createCleanDeletionEdit(
                                source, prop.getTextRange().getStartOffset(), prop.getTextRange().getEndOffset()));

                        // Replace references to varName inside the loop body
                        for (KtNameReferenceExpression ref : PsiTreeUtil.findChildrenOfType(body, KtNameReferenceExpression.class)) {
                            if (varName.equals(ref.getReferencedName())
                                    && !PsiTreeUtil.isAncestor(prop, ref, false)
                                    && isReplaceableLocalVarReference(ref)) {
                                edits.add(new TextEdit(
                                        ref.getTextRange().getStartOffset(),
                                        ref.getTextRange().getEndOffset(),
                                        hoistedVarName));
                            }
                        }

                        int line = unit.getLineNumber(prop.getTextRange().getStartOffset());
                        String before = prop.getText();
                        if (SourcePatcher.applyWithSafetyGate(unit, loader, edits, "Pass K4 Explicit Loop LICM")) {
                            metrics.recordCallbackHoisted();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Loop-Invariant Callback Hoisting (LICM)",
                                    "Hoisted invariant Kotlin object allocation '" + varName + "' outside loop as '" + hoistedVarName + "'.",
                                    before,
                                    "// Hoisted outside loop as: val " + hoistedVarName + " = ..."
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

    private Set<String> collectLoopVariantNames(KtLoopExpression loop, KtBlockExpression body) {
        Set<String> variants = new HashSet<>();
        if (loop instanceof KtForExpression) {
            KtForExpression forLoop = (KtForExpression) loop;
            if (forLoop.getLoopParameter() != null && forLoop.getLoopParameter().getName() != null) {
                variants.add(forLoop.getLoopParameter().getName());
            }
            if (forLoop.getDestructuringDeclaration() != null) {
                for (KtDestructuringDeclarationEntry entry : forLoop.getDestructuringDeclaration().getEntries()) {
                    if (entry.getName() != null) variants.add(entry.getName());
                }
            }
        }
        // Any variable assigned or incremented/decremented inside the loop body is loop-variant
        for (KtBinaryExpression bin : PsiTreeUtil.findChildrenOfType(body, KtBinaryExpression.class)) {
            if (isAssignmentOp(bin.getOperationToken()) && bin.getLeft() instanceof KtNameReferenceExpression) {
                variants.add(((KtNameReferenceExpression) bin.getLeft()).getReferencedName());
            }
        }
        for (KtUnaryExpression unary : PsiTreeUtil.findChildrenOfType(body, KtUnaryExpression.class)) {
            var tok = unary.getOperationToken();
            if ((tok == KtTokens.PLUSPLUS || tok == KtTokens.MINUSMINUS)
                    && unary.getBaseExpression() instanceof KtNameReferenceExpression) {
                variants.add(((KtNameReferenceExpression) unary.getBaseExpression()).getReferencedName());
            }
        }
        return variants;
    }

    // =========================================================================
    // Pass K5: Lifecycle-Aware Callback Scope Promotion (Novelty Pillar A)
    // =========================================================================
    private void applyKotlinCallbackScopePromotion(List<KotlinSourceUnit> units,
                                                   KotlinProjectLoader loader,
                                                   OptimizationMetrics metrics) {
        for (KotlinSourceUnit unit : units) {
            boolean changed = true;
            int guard = 0;
            while (changed && guard++ < 100) {
                changed = false;
                KtFile ktFile = unit.getKtFile();
                if (ktFile == null) break;

                // Identify hot callbacks and 1-hop helper functions within each class/object or file
                Set<KtNamedFunction> targetFunctions = collectHotCallbackAndHelperFunctions(ktFile);

                for (KtNamedFunction fn : targetFunctions) {
                    KtBlockExpression body = fn.getBodyBlockExpression();
                    if (body == null) continue;

                    for (KtProperty prop : PsiTreeUtil.findChildrenOfType(body, KtProperty.class)) {
                        if (!prop.isLocal() || prop.isVar() || prop.getName() == null) continue;
                        KtExpression init = prop.getInitializer();
                        if (init == null || !isHoistableKotlinCallbackAllocation(init)) continue;

                        String varName = prop.getName();
                        // Ensure variable is never reassigned
                        if (isVariableReassignedIn(body, varName)) continue;

                        String source = unit.getCurrentContent();
                        int propStart = prop.getTextRange().getStartOffset();
                        int propEnd = prop.getTextRange().getEndOffset();
                        int line = unit.getLineNumber(propStart);
                        String before = prop.getText();

                        KtClassOrObject enclosingClassOrObj = PsiTreeUtil.getParentOfType(fn, KtClassOrObject.class);
                        // If inside companion object, treat enclosing class as owner
                        if (enclosingClassOrObj instanceof KtObjectDeclaration
                                && ((KtObjectDeclaration) enclosingClassOrObj).isCompanion()) {
                            enclosingClassOrObj = PsiTreeUtil.getParentOfType(enclosingClassOrObj, KtClassOrObject.class);
                        }

                        String hoistedFieldName = buildUniqueHoistedName(varName, enclosingClassOrObj, ktFile);
                        String typePart = prop.getTypeReference() != null ? ": " + prop.getTypeReference().getText() : "";
                        String fieldDeclarationText = "private val " + hoistedFieldName + typePart + " = " + init.getText().trim();

                        TextEdit insertionEdit = buildHoistedFieldInsertionEdit(
                                source, enclosingClassOrObj, fn, fieldDeclarationText);
                        if (insertionEdit == null) continue;

                        List<TextEdit> edits = new ArrayList<>();
                        edits.add(insertionEdit);
                        edits.add(SourcePatcher.createCleanDeletionEdit(source, propStart, propEnd));

                        // Replace all local usages inside the function body
                        for (KtNameReferenceExpression ref : PsiTreeUtil.findChildrenOfType(body, KtNameReferenceExpression.class)) {
                            if (varName.equals(ref.getReferencedName())
                                    && !PsiTreeUtil.isAncestor(prop, ref, false)
                                    && isReplaceableLocalVarReference(ref)) {
                                edits.add(new TextEdit(
                                        ref.getTextRange().getStartOffset(),
                                        ref.getTextRange().getEndOffset(),
                                        hoistedFieldName));
                            }
                        }

                        if (SourcePatcher.applyWithSafetyGate(unit, loader, edits, "Pass K5 Callback Scope Promotion")) {
                            metrics.recordCallbackHoisted();
                            String targetScopeLabel = (enclosingClassOrObj instanceof KtClass)
                                    ? "companion object"
                                    : (enclosingClassOrObj instanceof KtObjectDeclaration ? "object" : "file-level");
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Lifecycle-Aware Callback Hoisting",
                                    "Promoted callback-invariant Kotlin allocation '" + varName
                                            + "' from hot callback '" + fn.getName() + "' to " + targetScopeLabel
                                            + " field '" + hoistedFieldName + "'.",
                                    before,
                                    fieldDeclarationText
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

    private Set<KtNamedFunction> collectHotCallbackAndHelperFunctions(KtFile ktFile) {
        Set<KtNamedFunction> targets = new LinkedHashSet<>();

        // Check classes and objects
        for (KtClassOrObject cls : PsiTreeUtil.findChildrenOfType(ktFile, KtClassOrObject.class)) {
            if (cls instanceof KtObjectDeclaration && ((KtObjectDeclaration) cls).isObjectLiteral()) continue;
            KtClassBody body = cls.getBody();
            if (body == null) continue;

            List<KtNamedFunction> memberFns = new ArrayList<>();
            for (KtDeclaration d : body.getDeclarations()) {
                if (d instanceof KtNamedFunction) {
                    memberFns.add((KtNamedFunction) d);
                }
            }

            for (KtNamedFunction fn : memberFns) {
                if (fn.getName() != null && HOT_ANDROID_CALLBACKS.contains(fn.getName())) {
                    targets.add(fn);
                    // Discover 1-hop helper functions called directly in the same class
                    for (KtCallExpression call : PsiTreeUtil.findChildrenOfType(fn, KtCallExpression.class)) {
                        if (isDirectSelfCall(call) && call.getCalleeExpression() != null) {
                            String helperName = call.getCalleeExpression().getText().trim();
                            for (KtNamedFunction other : memberFns) {
                                if (helperName.equals(other.getName())) {
                                    targets.add(other);
                                }
                            }
                        }
                    }
                }
            }
        }

        // Check top-level functions too
        List<KtNamedFunction> topFns = new ArrayList<>();
        for (KtDeclaration d : ktFile.getDeclarations()) {
            if (d instanceof KtNamedFunction) topFns.add((KtNamedFunction) d);
        }
        for (KtNamedFunction fn : topFns) {
            if (fn.getName() != null && HOT_ANDROID_CALLBACKS.contains(fn.getName())) {
                targets.add(fn);
                for (KtCallExpression call : PsiTreeUtil.findChildrenOfType(fn, KtCallExpression.class)) {
                    if (isDirectSelfCall(call) && call.getCalleeExpression() != null) {
                        String helperName = call.getCalleeExpression().getText().trim();
                        for (KtNamedFunction other : topFns) {
                            if (helperName.equals(other.getName())) {
                                targets.add(other);
                            }
                        }
                    }
                }
            }
        }

        return targets;
    }

    private boolean isDirectSelfCall(KtCallExpression call) {
        PsiElement parent = call.getParent();
        if (parent instanceof KtDotQualifiedExpression) {
            KtDotQualifiedExpression dot = (KtDotQualifiedExpression) parent;
            if (dot.getSelectorExpression() == call) {
                KtExpression recv = dot.getReceiverExpression();
                return recv != null && "this".equals(recv.getText().trim());
            }
        }
        return true;
    }

    private boolean isHoistableKotlinCallbackAllocation(KtExpression init) {
        KtExpression expr = unwrapParens(init);
        if (expr == null) return false;

        // 1. Direct call expressions: arrayOf(...), listOf(...), intArrayOf(...), Regex("..."), Paint(), SimpleDateFormat("...")
        if (expr instanceof KtCallExpression) {
            KtCallExpression call = (KtCallExpression) expr;
            if (call.getCalleeExpression() == null) return false;
            String callee = call.getCalleeExpression().getText().trim();
            List<KtValueArgument> args = call.getValueArguments();

            if (CONSTANT_COLLECTION_FACTORIES.contains(callee)) {
                return !args.isEmpty() && allArgumentsConstant(args);
            }
            if ("Regex".equals(callee)) {
                return !args.isEmpty() && allArgumentsConstantOrEnumConst(args);
            }
            if ("Paint".equals(callee)) {
                return allArgumentsConstantOrEnumConst(args);
            }
            if ("SimpleDateFormat".equals(callee)) {
                return !args.isEmpty() && allArgumentsConstantOrEnumConst(args);
            }
        }

        // 2. Qualified call: Pattern.compile("literal") or java.util.regex.Pattern.compile("literal")
        if (expr instanceof KtDotQualifiedExpression) {
            KtDotQualifiedExpression dot = (KtDotQualifiedExpression) expr;
            KtExpression recv = dot.getReceiverExpression();
            KtExpression sel = dot.getSelectorExpression();
            if (recv != null && sel instanceof KtCallExpression) {
                String recvText = recv.getText().trim();
                KtCallExpression call = (KtCallExpression) sel;
                String callee = call.getCalleeExpression() != null ? call.getCalleeExpression().getText().trim() : "";
                if ("compile".equals(callee)
                        && ("Pattern".equals(recvText) || "java.util.regex.Pattern".equals(recvText))) {
                    List<KtValueArgument> args = call.getValueArguments();
                    return !args.isEmpty() && allArgumentsConstantOrEnumConst(args);
                }
            }
        }

        return false;
    }

    private TextEdit buildHoistedFieldInsertionEdit(String source, KtClassOrObject owner,
                                                    KtNamedFunction fn, String fieldDeclLine) {
        if (owner instanceof KtClass) {
            KtClass ktClass = (KtClass) owner;
            KtClassBody classBody = ktClass.getBody();
            if (classBody == null || classBody.getRBrace() == null) return null;

            List<KtObjectDeclaration> companions = ktClass.getCompanionObjects();
            if (!companions.isEmpty()) {
                KtObjectDeclaration comp = companions.get(0);
                KtClassBody compBody = comp.getBody();
                if (compBody != null && compBody.getRBrace() != null) {
                    int rBraceOffset = compBody.getRBrace().getTextRange().getStartOffset();
                    String compIndent = SourcePatcher.getLineIndentation(source, comp.getTextRange().getStartOffset());
                    String memberIndent = compIndent + "    ";
                    int insertPos = SourcePatcher.findLineStart(source, rBraceOffset);
                    if (insertPos <= compBody.getLBrace().getTextRange().getStartOffset()) {
                        // Single-line companion object like `companion object {}`
                        String insertion = "\n" + memberIndent + fieldDeclLine + "\n" + compIndent;
                        return new TextEdit(rBraceOffset, rBraceOffset, insertion);
                    }
                    String prefix = (insertPos > 0 && source.charAt(insertPos - 1) != '\n') ? "\n" : "";
                    return new TextEdit(insertPos, insertPos, prefix + memberIndent + fieldDeclLine + "\n");
                }
            }

            // Create a new companion object cleanly at the bottom of the class
            int classRBraceOffset = classBody.getRBrace().getTextRange().getStartOffset();
            int insertPos = SourcePatcher.findLineStart(source, classRBraceOffset);
            String classIndent = SourcePatcher.getLineIndentation(source, ktClass.getTextRange().getStartOffset());
            String compIndent = classIndent + "    ";
            String memberIndent = compIndent + "    ";
            String companionBlock = "\n"
                    + compIndent + "companion object {\n"
                    + memberIndent + fieldDeclLine + "\n"
                    + compIndent + "}\n";
            if (insertPos <= classBody.getLBrace().getTextRange().getStartOffset()) {
                return new TextEdit(classRBraceOffset, classRBraceOffset, companionBlock + classIndent);
            }
            return new TextEdit(insertPos, insertPos, companionBlock);
        }

        if (owner instanceof KtObjectDeclaration) {
            KtClassBody objBody = owner.getBody();
            if (objBody == null || objBody.getLBrace() == null) return null;
            int afterLBrace = SourcePatcher.findLineEndAfterNewline(source, objBody.getLBrace().getTextRange().getEndOffset());
            String objIndent = SourcePatcher.getLineIndentation(source, owner.getTextRange().getStartOffset());
            return new TextEdit(afterLBrace, afterLBrace, objIndent + "    " + fieldDeclLine + "\n");
        }

        // Top-level function -> insert file-level `private val` right before the function
        int fnLineStart = SourcePatcher.findLineStart(source, fn.getTextRange().getStartOffset());
        return new TextEdit(fnLineStart, fnLineStart, fieldDeclLine + "\n\n");
    }

    private String buildUniqueHoistedName(String varName, KtClassOrObject owner, KtFile ktFile) {
        String baseUpper = varName.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
        if (!baseUpper.startsWith("HOISTED_")) {
            baseUpper = "HOISTED_" + baseUpper;
        }
        Set<String> existingNames = new HashSet<>();
        PsiElement searchScope = owner != null ? owner : ktFile;
        for (KtProperty p : PsiTreeUtil.findChildrenOfType(searchScope, KtProperty.class)) {
            if (p.getName() != null) existingNames.add(p.getName());
        }
        String candidate = baseUpper;
        int counter = 1;
        while (existingNames.contains(candidate)) {
            candidate = baseUpper + "_" + (counter++);
        }
        return candidate;
    }

    // =========================================================================
    // Helper Predicates
    // =========================================================================
    private boolean allArgumentsConstant(List<KtValueArgument> args) {
        for (KtValueArgument arg : args) {
            KtExpression expr = arg.getArgumentExpression();
            if (expr == null || !isConstantKotlinExpr(expr)) return false;
        }
        return true;
    }

    private boolean allArgumentsConstantOrEnumConst(List<KtValueArgument> args) {
        for (KtValueArgument arg : args) {
            KtExpression expr = arg.getArgumentExpression();
            if (expr == null) return false;
            if (isConstantKotlinExpr(expr)) continue;
            // Allow constant enum/static constants like Locale.US, RegexOption.IGNORE_CASE, Paint.ANTI_ALIAS_FLAG
            if (expr instanceof KtDotQualifiedExpression) {
                String txt = expr.getText().trim();
                if (txt.matches("[A-Z][A-Za-z0-9_]*\\.[A-Z0-9_]+")) continue;
            }
            return false;
        }
        return true;
    }

    private boolean isConstantKotlinExpr(KtExpression expr) {
        KtExpression e = unwrapParens(expr);
        if (e == null) return false;
        if (e instanceof KtConstantExpression) return true;
        if (e instanceof KtStringTemplateExpression) {
            KtStringTemplateExpression ste = (KtStringTemplateExpression) e;
            return !ste.hasInterpolation() && isPlainQuotedString(ste.getText());
        }
        if (e instanceof KtPrefixExpression) {
            KtExpression base = ((KtPrefixExpression) e).getBaseExpression();
            return base != null && isConstantKotlinExpr(base);
        }
        if (e instanceof KtBinaryExpression) {
            KtBinaryExpression bin = (KtBinaryExpression) e;
            return !isAssignmentOp(bin.getOperationToken())
                    && bin.getLeft() != null && bin.getRight() != null
                    && isConstantKotlinExpr(bin.getLeft()) && isConstantKotlinExpr(bin.getRight());
        }
        return false;
    }

    private boolean isSimpleLiteral(KtExpression expr) {
        KtExpression e = unwrapParens(expr);
        if (e instanceof KtConstantExpression) return true;
        if (e instanceof KtStringTemplateExpression) {
            KtStringTemplateExpression ste = (KtStringTemplateExpression) e;
            return !ste.hasInterpolation() && isPlainQuotedString(ste.getText());
        }
        if (e instanceof KtPrefixExpression) {
            var tok = ((KtPrefixExpression) e).getOperationToken();
            return (tok == KtTokens.MINUS || tok == KtTokens.PLUS)
                    && ((KtPrefixExpression) e).getBaseExpression() instanceof KtConstantExpression;
        }
        return false;
    }

    private boolean isVariableReassignedIn(PsiElement scope, String varName) {
        for (KtBinaryExpression bin : PsiTreeUtil.findChildrenOfType(scope, KtBinaryExpression.class)) {
            if (isAssignmentOp(bin.getOperationToken())
                    && bin.getLeft() instanceof KtNameReferenceExpression
                    && varName.equals(((KtNameReferenceExpression) bin.getLeft()).getReferencedName())) {
                return true;
            }
        }
        return false;
    }

    private boolean referencesAnyIdentifier(PsiElement root, Set<String> names) {
        if (names.isEmpty()) return false;
        for (KtNameReferenceExpression ref : PsiTreeUtil.findChildrenOfType(root, KtNameReferenceExpression.class)) {
            if (names.contains(ref.getReferencedName()) && isReplaceableLocalVarReference(ref)) {
                return true;
            }
        }
        return false;
    }

    private boolean isReplaceableLocalVarReference(KtNameReferenceExpression ref) {
        if (PsiTreeUtil.getParentOfType(ref, KtValueArgumentName.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(ref, KtUserType.class, false) != null) return false;
        PsiElement parent = ref.getParent();
        if (parent instanceof KtDotQualifiedExpression && ((KtDotQualifiedExpression) parent).getSelectorExpression() == ref) {
            return false;
        }
        if (parent instanceof KtSafeQualifiedExpression && ((KtSafeQualifiedExpression) parent).getSelectorExpression() == ref) {
            return false;
        }
        return true;
    }

    private String resolveOwningClassFqn(KtNamedFunction fn, KtFile ktFile, KotlinSourceUnit unit) {
        FqName pkgFq = ktFile.getPackageFqName();
        String pkg = (pkgFq == null || pkgFq.isRoot() || "<root>".equals(pkgFq.asString())) ? "" : pkgFq.asString();

        Deque<String> chain = new ArrayDeque<>();
        KtClassOrObject cur = PsiTreeUtil.getParentOfType(fn, KtClassOrObject.class);
        while (cur != null) {
            String n = cur.getName();
            if (n == null || n.isEmpty()) {
                n = (cur instanceof KtObjectDeclaration && ((KtObjectDeclaration) cur).isCompanion()) ? "Companion" : "Anonymous";
            }
            chain.addFirst(n);
            cur = PsiTreeUtil.getParentOfType(cur, KtClassOrObject.class);
        }

        if (chain.isEmpty()) {
            String facade = KotlinProjectLoader.computeFacadeSimpleName(unit.getFile().getName(), ktFile);
            return pkg.isEmpty() ? facade : pkg + "." + facade;
        }
        String joined = String.join(".", chain);
        return pkg.isEmpty() ? joined : pkg + "." + joined;
    }

    private static KtExpression unwrapParens(KtExpression expr) {
        KtExpression cur = expr;
        while (cur instanceof KtParenthesizedExpression) {
            cur = ((KtParenthesizedExpression) cur).getExpression();
        }
        return cur;
    }

    private static Long extractIntegerOrLong(KtExpression expr) {
        if (expr == null) return null;
        if (expr instanceof KtConstantExpression) {
            return parseIntOrLong(expr.getText().trim());
        }
        if (expr instanceof KtPrefixExpression) {
            KtPrefixExpression pref = (KtPrefixExpression) expr;
            if (pref.getOperationToken() == KtTokens.MINUS && pref.getBaseExpression() instanceof KtConstantExpression) {
                Long v = parseIntOrLong(pref.getBaseExpression().getText().trim());
                return v != null ? -v : null;
            }
        }
        return null;
    }

    private static Long parseIntOrLong(String raw) {
        String clean = raw.replace("_", "");
        if (clean.endsWith("L") || clean.endsWith("l")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (!clean.matches("\\d+")) return null;
        try {
            return Long.parseLong(clean);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean extractBooleanLiteral(KtExpression expr) {
        if (expr instanceof KtConstantExpression) {
            String t = expr.getText().trim();
            if ("true".equals(t)) return Boolean.TRUE;
            if ("false".equals(t)) return Boolean.FALSE;
        }
        return null;
    }

    private static boolean isPlainQuotedString(String text) {
        return text != null && text.length() >= 2
                && text.startsWith("\"") && text.endsWith("\"")
                && !text.startsWith("\"\"\"");
    }

    private static boolean isAssignmentOp(Object token) {
        return token == KtTokens.EQ
                || token == KtTokens.PLUSEQ
                || token == KtTokens.MINUSEQ
                || token == KtTokens.MULTEQ
                || token == KtTokens.DIVEQ
                || token == KtTokens.PERCEQ;
    }

    private static String reindentMultiline(String text, String oldIndent, String newIndent) {
        if (!text.contains("\n") || oldIndent.equals(newIndent)) return text;
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++) {
            sb.append("\n");
            String line = lines[i];
            if (line.startsWith(oldIndent)) {
                sb.append(newIndent).append(line.substring(oldIndent.length()));
            } else {
                sb.append(line);
            }
        }
        return sb.toString();
    }
}
