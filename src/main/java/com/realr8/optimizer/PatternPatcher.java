package com.realr8.optimizer;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.realr8.analysis.ScopeAnalyzer;
import com.realr8.frontend.JavaProjectLoader.SourceUnit;
import com.realr8.model.OptimizationMetrics;
import com.realr8.model.PatchDiff;

import java.util.*;

/**
 * Step 4: Pattern-Based AST Rewriting & Peephole Optimizations.
 * <p>
 * Implements Android-tailored AST pattern optimizations:
 * 1. Loop String Concatenation -> StringBuilder Transformation (O(N^2) to O(N) heap reduction).
 * 2. Android Debug/Verbose Logging Stripping (Log.d / Log.v).
 * 3. Lexical Dead Local Variable Elimination.
 * 4. Unused Import Declaration Pruning.
 */
public class PatternPatcher {

    private final ScopeAnalyzer scopeAnalyzer = new ScopeAnalyzer();

    /**
     * Executes AST pattern patching passes across all compilation units.
     */
    public void patch(List<SourceUnit> units, OptimizationMetrics metrics) {
        // Pass 1: Loop String Concatenation -> StringBuilder
        applyStringBuilderRewriting(units, metrics);

        // Pass 2: Android Log.d / Log.v stripping
        applyLogStripping(units, metrics);

        // Pass 3: Unused local variable elimination via ScopeAnalyzer
        applyUnusedVariableElimination(units, metrics);

        // Pass 4: Unused import pruning
        applyUnusedImportPruning(units, metrics);
    }

    /**
     * Replaces loop-internal string concatenation (+= or s = s + x) with an hoisted
     * java.lang.StringBuilder buffer, eliminating quadratic heap allocation churn.
     */
    private void applyStringBuilderRewriting(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();

            List<ForStmt> forLoops = cu.findAll(ForStmt.class);
            for (ForStmt loop : forLoops) {
                if (!loop.getBody().isBlockStmt()) continue;
                BlockStmt loopBody = loop.getBody().asBlockStmt();

                Node parent = loop.getParentNode().orElse(null);
                if (!(parent instanceof BlockStmt)) continue;
                BlockStmt parentBlock = (BlockStmt) parent;
                int loopIndex = parentBlock.getStatements().indexOf(loop);
                if (loopIndex == -1) continue;

                List<Statement> stmts = new ArrayList<>(loopBody.getStatements());
                for (Statement stmt : stmts) {
                    if (stmt.isExpressionStmt()) {
                        Expression expr = stmt.asExpressionStmt().getExpression();
                        if (expr.isAssignExpr()) {
                            AssignExpr assign = expr.asAssignExpr();
                            boolean isPlusAssign = assign.getOperator() == AssignExpr.Operator.PLUS;
                            boolean isPlusSelf = false;
                            Expression appendedExpr = null;

                            if (isPlusAssign) {
                                appendedExpr = assign.getValue();
                            } else if (assign.getOperator() == AssignExpr.Operator.ASSIGN && assign.getValue().isBinaryExpr()) {
                                BinaryExpr bin = assign.getValue().asBinaryExpr();
                                if (bin.getOperator() == BinaryExpr.Operator.PLUS && bin.getLeft().toString().equals(assign.getTarget().toString())) {
                                    isPlusSelf = true;
                                    appendedExpr = bin.getRight();
                                }
                            }

                            if ((isPlusAssign || isPlusSelf) && assign.getTarget().isNameExpr()) {
                                String targetVarName = assign.getTarget().asNameExpr().getNameAsString();
                                String sbVarName = targetVarName + "_builder";
                                int line = stmt.getBegin().map(p -> p.line).orElse(0);
                                String before = stmt.toString();

                                // 1. Insert StringBuilder declaration before the loop
                                ObjectCreationExpr newSbExpr = new ObjectCreationExpr(
                                        null,
                                        com.github.javaparser.StaticJavaParser.parseClassOrInterfaceType("StringBuilder"),
                                        com.github.javaparser.ast.NodeList.nodeList(new NameExpr(targetVarName))
                                );
                                VariableDeclarationExpr sbDecl = new VariableDeclarationExpr(
                                        new VariableDeclarator(
                                                com.github.javaparser.StaticJavaParser.parseClassOrInterfaceType("StringBuilder"),
                                                sbVarName,
                                                newSbExpr
                                        )
                                );
                                parentBlock.getStatements().add(loopIndex, new ExpressionStmt(sbDecl));

                                // 2. Replace the in-loop += with sb.append(...)
                                MethodCallExpr appendCall = new MethodCallExpr(
                                        new NameExpr(sbVarName),
                                        "append",
                                        com.github.javaparser.ast.NodeList.nodeList(appendedExpr.clone())
                                );
                                stmt.replace(new ExpressionStmt(appendCall));

                                // 3. Insert targetVar = sb.toString() after the loop
                                MethodCallExpr toStringCall = new MethodCallExpr(new NameExpr(sbVarName), "toString");
                                AssignExpr assignBack = new AssignExpr(
                                        new NameExpr(targetVarName),
                                        toStringCall,
                                        AssignExpr.Operator.ASSIGN
                                );
                                int updatedLoopIndex = parentBlock.getStatements().indexOf(loop);
                                parentBlock.getStatements().add(updatedLoopIndex + 1, new ExpressionStmt(assignBack));

                                metrics.recordLoopStringBuilder();
                                metrics.addDiff(new PatchDiff(
                                        unit.getRelativePath().toString(),
                                        line,
                                        "Loop StringBuilder Optimization",
                                        "Transformed quadratic loop String concatenation on '" + targetVarName + "' into StringBuilder buffer.",
                                        before,
                                        sbVarName + ".append(...);"
                                ));
                                break; // Rewrote loop statement
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Strips Log.d() and Log.v() calls to eliminate logging overhead and String generation in release builds.
     */
    private void applyLogStripping(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();

            List<MethodCallExpr> calls = cu.findAll(MethodCallExpr.class);
            for (MethodCallExpr call : calls) {
                String methodName = call.getNameAsString();
                if ("d".equals(methodName) || "v".equals(methodName)) {
                    boolean isLogScope = call.getScope().map(s -> {
                        String str = s.toString();
                        return "Log".equals(str) || "android.util.Log".equals(str);
                    }).orElse(false);

                    if (isLogScope) {
                        Node parent = call.getParentNode().orElse(null);
                        if (parent instanceof ExpressionStmt) {
                            ExpressionStmt exprStmt = (ExpressionStmt) parent;
                            int line = exprStmt.getBegin().map(p -> p.line).orElse(0);
                            String before = exprStmt.toString();

                            exprStmt.remove();
                            metrics.recordLogStripped();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Log Stripping",
                                    "Stripped debug logging call 'Log." + methodName + "(...)' for production optimization.",
                                    before,
                                    "/* [RealR8] Stripped Log." + methodName + " */"
                            ));
                        }
                    }
                }
            }
        }
    }

    /**
     * Eliminates unused local variable declarations identified by formal lexical scope analysis.
     */
    private void applyUnusedVariableElimination(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();
            ScopeAnalyzer.AnalysisResult analysis = scopeAnalyzer.analyze(cu);

            for (VariableDeclarator vd : analysis.getUnusedLocalVariables()) {
                Node parentNode = vd.getParentNode().orElse(null);
                if (parentNode instanceof VariableDeclarationExpr) {
                    VariableDeclarationExpr vde = (VariableDeclarationExpr) parentNode;
                    int line = vd.getBegin().map(p -> p.line).orElse(0);
                    String varName = vd.getNameAsString();
                    String before = vde.toString();

                    if (vde.getVariables().size() == 1) {
                        Node grandParent = vde.getParentNode().orElse(null);
                        if (grandParent instanceof ExpressionStmt) {
                            ((ExpressionStmt) grandParent).remove();
                            metrics.recordUnusedVariableRemoved();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Dead Variable Elimination",
                                    "Removed unused local variable '" + varName + "' declared with 0 read/write references.",
                                    before,
                                    "/* [RealR8] Removed unused variable: " + varName + " */"
                            ));
                        }
                    } else {
                        vd.remove();
                        metrics.recordUnusedVariableRemoved();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Dead Variable Elimination",
                                "Removed unused variable declarator '" + varName + "'.",
                                before,
                                vde.toString()
                        ));
                    }
                }
            }
        }
    }

    /**
     * Prunes unused import declarations that are no longer referenced in the AST.
     */
    private void applyUnusedImportPruning(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();
            List<ImportDeclaration> imports = new ArrayList<>(cu.getImports());

            for (ImportDeclaration imp : imports) {
                if (imp.isAsterisk() || imp.isStatic()) {
                    continue; // Preserve wildcard and static imports
                }

                String importName = imp.getNameAsString();
                String simpleName = importName.substring(importName.lastIndexOf('.') + 1);

                // Check if simpleName appears in any Type, ClassOrInterfaceType, or SimpleName
                boolean isUsed = false;
                List<com.github.javaparser.ast.type.ClassOrInterfaceType> types = cu.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType.class);
                for (com.github.javaparser.ast.type.ClassOrInterfaceType t : types) {
                    if (t.getNameAsString().equals(simpleName)) {
                        isUsed = true;
                        break;
                    }
                }

                if (!isUsed) {
                    List<SimpleName> names = cu.findAll(SimpleName.class);
                    for (SimpleName sn : names) {
                        // Skip the import statement itself
                        if (sn.getParentNode().filter(p -> p == imp).isPresent()) continue;
                        if (sn.asString().equals(simpleName)) {
                            isUsed = true;
                            break;
                        }
                    }
                }

                if (!isUsed) {
                    int line = imp.getBegin().map(p -> p.line).orElse(0);
                    String before = imp.toString();
                    imp.remove();
                    metrics.recordUnusedImportRemoved();
                    metrics.addDiff(new PatchDiff(
                            unit.getRelativePath().toString(),
                            line,
                            "Unused Import Pruning",
                            "Pruned unreferenced import declaration '" + importName + "'.",
                            before,
                            ""
                    ));
                }
            }
        }
    }
}
