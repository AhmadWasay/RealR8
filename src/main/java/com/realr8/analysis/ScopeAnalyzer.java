package com.realr8.analysis;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import com.realr8.model.SymbolTable;
import com.realr8.model.SymbolTable.ScopeType;
import com.realr8.model.SymbolTable.Symbol;
import com.realr8.model.SymbolTable.SymbolKind;

import java.util.*;

/**
 * Step 2b: Lexical Scoping & Symbol Table Construction.
 * <p>
 * Demonstrates formal compiler lexical scope analysis:
 * - Traverses Java ASTs and builds a hierarchical cactus stack of symbol scopes:
 *   ClassScope -> MethodScope -> BlockScope / LoopScope.
 * - Records symbol declarations with type, kind, and source position.
 * - Tracks variable read/write occurrences using lexical upward resolution.
 * - Identifies dead/unused local variables and unreferenced private fields.
 * - Detects lexical loop nesting depth to support Loop-Invariant Code Motion (LICM).
 */
public class ScopeAnalyzer {

    public static class AnalysisResult {
        private final SymbolTable symbolTable;
        private final List<VariableDeclarator> unusedLocalVariables = new ArrayList<>();
        private final List<FieldDeclaration> unusedPrivateFields = new ArrayList<>();
        private final Map<Node, Integer> loopNestingDepth = new HashMap<>();

        public AnalysisResult(SymbolTable symbolTable) {
            this.symbolTable = symbolTable;
        }

        public SymbolTable getSymbolTable() {
            return symbolTable;
        }

        public List<VariableDeclarator> getUnusedLocalVariables() {
            return unusedLocalVariables;
        }

        public List<FieldDeclaration> getUnusedPrivateFields() {
            return unusedPrivateFields;
        }

        public int getLoopDepth(Node node) {
            return loopNestingDepth.getOrDefault(node, 0);
        }
    }

    /**
     * Analyzes lexical scopes and identifier references for a given CompilationUnit.
     */
    public AnalysisResult analyze(CompilationUnit cu) {
        SymbolTable symbolTable = new SymbolTable();
        AnalysisResult result = new AnalysisResult(symbolTable);

        // Map to keep track of VariableDeclarator nodes by their Symbol
        Map<Symbol, VariableDeclarator> localDeclaratorMap = new HashMap<>();
        Map<Symbol, FieldDeclaration> fieldDeclarationMap = new HashMap<>();

        cu.accept(new VoidVisitorAdapter<Integer>() {
            @Override
            public void visit(ClassOrInterfaceDeclaration n, Integer depth) {
                symbolTable.enterScope(ScopeType.CLASS, n.getNameAsString());

                // Register fields first
                for (FieldDeclaration fd : n.getFields()) {
                    for (VariableDeclarator vd : fd.getVariables()) {
                        int line = vd.getBegin().map(pos -> pos.line).orElse(-1);
                        Symbol sym = new Symbol(vd.getNameAsString(), vd.getTypeAsString(),
                                SymbolKind.FIELD, line, vd);
                        if (fd.isFinal() && vd.getInitializer().isPresent()) {
                            Expression init = vd.getInitializer().get();
                            if (init.isLiteralExpr()) {
                                sym.setConstant(true, init.toString());
                            }
                        }
                        symbolTable.define(sym);
                        if (fd.isPrivate()) {
                            fieldDeclarationMap.put(sym, fd);
                        }
                    }
                }

                super.visit(n, depth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(MethodDeclaration n, Integer depth) {
                symbolTable.enterScope(ScopeType.METHOD, n.getNameAsString());

                // Register parameters
                for (Parameter p : n.getParameters()) {
                    int line = p.getBegin().map(pos -> pos.line).orElse(-1);
                    Symbol sym = new Symbol(p.getNameAsString(), p.getTypeAsString(),
                            SymbolKind.PARAMETER, line, p);
                    symbolTable.define(sym);
                }

                super.visit(n, depth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(ConstructorDeclaration n, Integer depth) {
                symbolTable.enterScope(ScopeType.METHOD, "<init>");

                for (Parameter p : n.getParameters()) {
                    int line = p.getBegin().map(pos -> pos.line).orElse(-1);
                    Symbol sym = new Symbol(p.getNameAsString(), p.getTypeAsString(),
                            SymbolKind.PARAMETER, line, p);
                    symbolTable.define(sym);
                }

                super.visit(n, depth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(BlockStmt n, Integer depth) {
                symbolTable.enterScope(ScopeType.BLOCK, "block_line_" + n.getBegin().map(pos -> pos.line).orElse(0));
                super.visit(n, depth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(ForStmt n, Integer depth) {
                int nextDepth = (depth == null ? 0 : depth) + 1;
                result.loopNestingDepth.put(n, nextDepth);
                symbolTable.enterScope(ScopeType.LOOP, "for_line_" + n.getBegin().map(pos -> pos.line).orElse(0));
                super.visit(n, nextDepth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(ForEachStmt n, Integer depth) {
                int nextDepth = (depth == null ? 0 : depth) + 1;
                result.loopNestingDepth.put(n, nextDepth);
                symbolTable.enterScope(ScopeType.LOOP, "foreach_line_" + n.getBegin().map(pos -> pos.line).orElse(0));
                super.visit(n, nextDepth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(WhileStmt n, Integer depth) {
                int nextDepth = (depth == null ? 0 : depth) + 1;
                result.loopNestingDepth.put(n, nextDepth);
                symbolTable.enterScope(ScopeType.LOOP, "while_line_" + n.getBegin().map(pos -> pos.line).orElse(0));
                super.visit(n, nextDepth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(DoStmt n, Integer depth) {
                int nextDepth = (depth == null ? 0 : depth) + 1;
                result.loopNestingDepth.put(n, nextDepth);
                symbolTable.enterScope(ScopeType.LOOP, "do_line_" + n.getBegin().map(pos -> pos.line).orElse(0));
                super.visit(n, nextDepth);
                symbolTable.exitScope();
            }

            @Override
            public void visit(VariableDeclarationExpr n, Integer depth) {
                for (VariableDeclarator vd : n.getVariables()) {
                    int line = vd.getBegin().map(pos -> pos.line).orElse(-1);
                    Symbol sym = new Symbol(vd.getNameAsString(), vd.getTypeAsString(),
                            SymbolKind.LOCAL_VARIABLE, line, vd);
                    symbolTable.define(sym);
                    localDeclaratorMap.put(sym, vd);
                }
                super.visit(n, depth);
            }

            @Override
            public void visit(NameExpr n, Integer depth) {
                // Check if this NameExpr is part of a declaration to avoid self-referencing
                if (!isDeclarationTarget(n)) {
                    symbolTable.recordReference(n.getNameAsString());
                }
                super.visit(n, depth);
            }

            private boolean isDeclarationTarget(NameExpr n) {
                return n.getParentNode()
                        .filter(p -> p instanceof VariableDeclarator && ((VariableDeclarator) p).getName().equals(n.getName()))
                        .isPresent();
            }
        }, 0);

        // Identify unused local variables
        List<Symbol> unusedLocalSymbols = symbolTable.getUnusedSymbols(SymbolKind.LOCAL_VARIABLE);
        for (Symbol sym : unusedLocalSymbols) {
            VariableDeclarator vd = localDeclaratorMap.get(sym);
            if (vd != null) {
                result.unusedLocalVariables.add(vd);
            }
        }

        // Identify unused private fields
        List<Symbol> unusedFieldSymbols = symbolTable.getUnusedSymbols(SymbolKind.FIELD);
        for (Symbol sym : unusedFieldSymbols) {
            FieldDeclaration fd = fieldDeclarationMap.get(sym);
            if (fd != null && !result.unusedPrivateFields.contains(fd)) {
                result.unusedPrivateFields.add(fd);
            }
        }

        return result;
    }

    /**
     * Delegates Kotlin PSI lexical scope analysis to {@link KotlinScopeAnalyzer}, returning
     * the unified hierarchical {@link SymbolTable} and unused local property diagnostics.
     */
    public KotlinScopeAnalyzer.KotlinScopeResult analyzeKotlin(KotlinSourceUnit unit) {
        return new KotlinScopeAnalyzer().analyze(unit);
    }
}
