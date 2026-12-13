package com.realr8.analysis;

import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import com.realr8.model.SymbolTable;
import com.realr8.model.SymbolTable.ScopeType;
import com.realr8.model.SymbolTable.Symbol;
import com.realr8.model.SymbolTable.SymbolKind;
import org.jetbrains.kotlin.com.intellij.psi.PsiElement;
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.kotlin.lexer.KtTokens;
import org.jetbrains.kotlin.psi.*;

import java.util.*;

/**
 * Step 2b (Kotlin): Lexical Scoping & Symbol Table Construction over JetBrains Kotlin PSI.
 * <p>
 * Traverses {@link KtFile} PSI trees and populates RealR8's hierarchical cactus
 * {@link SymbolTable} ({@code GLOBAL -> CLASS -> METHOD -> BLOCK/LOOP}), tracking:
 * <ul>
 *   <li>Class &amp; object properties ({@code FIELD}), function parameters ({@code PARAMETER}),
 *       and local {@code val}/{@code var} declarations ({@code LOCAL_VARIABLE}).</li>
 *   <li>Lexical read/write reference counts via parent-pointer scope climbing.</li>
 *   <li>Dead/unused local {@link KtProperty} candidates and loop nesting depths.</li>
 * </ul>
 */
public class KotlinScopeAnalyzer {

    public static class KotlinScopeResult {
        private final SymbolTable symbolTable;
        private final List<KtProperty> unusedLocalProperties = new ArrayList<>();
        private final List<KtProperty> unusedPrivateFields = new ArrayList<>();
        private final Map<PsiElement, Integer> loopNestingDepth = new IdentityHashMap<>();

        public KotlinScopeResult(SymbolTable symbolTable) {
            this.symbolTable = symbolTable;
        }

        public SymbolTable getSymbolTable() {
            return symbolTable;
        }

        public List<KtProperty> getUnusedLocalProperties() {
            return Collections.unmodifiableList(unusedLocalProperties);
        }

        public List<KtProperty> getUnusedPrivateFields() {
            return Collections.unmodifiableList(unusedPrivateFields);
        }

        public int getLoopDepth(PsiElement element) {
            return loopNestingDepth.getOrDefault(element, 0);
        }
    }

    /**
     * Analyzes lexical scopes and identifier references for a loaded {@link KotlinSourceUnit}.
     */
    public KotlinScopeResult analyze(KotlinSourceUnit unit) {
        return analyze(unit.getKtFile(), unit);
    }

    /**
     * Analyzes lexical scopes and identifier references for a {@link KtFile} PSI tree.
     */
    public KotlinScopeResult analyze(KtFile ktFile, KotlinSourceUnit unitForLines) {
        SymbolTable symbolTable = new SymbolTable();
        KotlinScopeResult result = new KotlinScopeResult(symbolTable);
        if (ktFile == null) {
            return result;
        }

        Map<Symbol, KtProperty> localPropertyMap = new LinkedHashMap<>();
        Map<Symbol, KtProperty> privateFieldMap = new LinkedHashMap<>();

        // Pre-register top-level properties in GLOBAL scope
        for (KtDeclaration decl : ktFile.getDeclarations()) {
            if (decl instanceof KtProperty) {
                KtProperty prop = (KtProperty) decl;
                if (prop.getName() != null) {
                    int line = lineOf(prop, unitForLines, ktFile);
                    Symbol sym = new Symbol(prop.getName(), inferPropertyType(prop), SymbolKind.FIELD, line);
                    if (prop.hasModifier(KtTokens.CONST_KEYWORD) && prop.getInitializer() != null) {
                        sym.setConstant(true, prop.getInitializer().getText());
                    }
                    symbolTable.define(sym);
                    if (prop.hasModifier(KtTokens.PRIVATE_KEYWORD)) {
                        privateFieldMap.put(sym, prop);
                    }
                }
            }
        }

        final int[] loopDepth = {0};

        ktFile.accept(new KtTreeVisitorVoid() {
            @Override
            public void visitClass(KtClass klass) {
                String name = klass.getName() != null ? klass.getName() : "<class>";
                symbolTable.enterScope(ScopeType.CLASS, name);
                registerClassFields(klass, symbolTable, privateFieldMap, unitForLines, ktFile);
                super.visitClass(klass);
                symbolTable.exitScope();
            }

            @Override
            public void visitObjectDeclaration(KtObjectDeclaration declaration) {
                if (declaration.isObjectLiteral()) {
                    symbolTable.enterScope(ScopeType.BLOCK, "object_literal_line_" + lineOf(declaration, unitForLines, ktFile));
                    super.visitObjectDeclaration(declaration);
                    symbolTable.exitScope();
                    return;
                }
                String name = declaration.getName() != null
                        ? declaration.getName()
                        : (declaration.isCompanion() ? "Companion" : "<object>");
                symbolTable.enterScope(ScopeType.CLASS, name);
                registerClassFields(declaration, symbolTable, privateFieldMap, unitForLines, ktFile);
                super.visitObjectDeclaration(declaration);
                symbolTable.exitScope();
            }

            @Override
            public void visitNamedFunction(KtNamedFunction function) {
                String name = function.getName() != null ? function.getName() : "<fun>";
                symbolTable.enterScope(ScopeType.METHOD, name);
                for (KtParameter param : function.getValueParameters()) {
                    if (param.getName() != null) {
                        String typeName = param.getTypeReference() != null ? param.getTypeReference().getText() : "Any";
                        int line = lineOf(param, unitForLines, ktFile);
                        symbolTable.define(new Symbol(param.getName(), typeName, SymbolKind.PARAMETER, line));
                    }
                }
                super.visitNamedFunction(function);
                symbolTable.exitScope();
            }

            @Override
            public void visitSecondaryConstructor(KtSecondaryConstructor constructor) {
                symbolTable.enterScope(ScopeType.METHOD, "<init>");
                for (KtParameter param : constructor.getValueParameters()) {
                    if (param.getName() != null) {
                        String typeName = param.getTypeReference() != null ? param.getTypeReference().getText() : "Any";
                        int line = lineOf(param, unitForLines, ktFile);
                        symbolTable.define(new Symbol(param.getName(), typeName, SymbolKind.PARAMETER, line));
                    }
                }
                super.visitSecondaryConstructor(constructor);
                symbolTable.exitScope();
            }

            @Override
            public void visitForExpression(KtForExpression expression) {
                loopDepth[0]++;
                result.loopNestingDepth.put(expression, loopDepth[0]);
                symbolTable.enterScope(ScopeType.LOOP, "for_line_" + lineOf(expression, unitForLines, ktFile));
                KtParameter loopParam = expression.getLoopParameter();
                if (loopParam != null && loopParam.getName() != null) {
                    String typeName = loopParam.getTypeReference() != null ? loopParam.getTypeReference().getText() : "inferred";
                    symbolTable.define(new Symbol(loopParam.getName(), typeName,
                            SymbolKind.LOCAL_VARIABLE, lineOf(loopParam, unitForLines, ktFile)));
                }
                super.visitForExpression(expression);
                symbolTable.exitScope();
                loopDepth[0]--;
            }

            @Override
            public void visitWhileExpression(KtWhileExpression expression) {
                loopDepth[0]++;
                result.loopNestingDepth.put(expression, loopDepth[0]);
                symbolTable.enterScope(ScopeType.LOOP, "while_line_" + lineOf(expression, unitForLines, ktFile));
                super.visitWhileExpression(expression);
                symbolTable.exitScope();
                loopDepth[0]--;
            }

            @Override
            public void visitDoWhileExpression(KtDoWhileExpression expression) {
                loopDepth[0]++;
                result.loopNestingDepth.put(expression, loopDepth[0]);
                symbolTable.enterScope(ScopeType.LOOP, "do_line_" + lineOf(expression, unitForLines, ktFile));
                super.visitDoWhileExpression(expression);
                symbolTable.exitScope();
                loopDepth[0]--;
            }

            @Override
            public void visitBlockExpression(KtBlockExpression expression) {
                symbolTable.enterScope(ScopeType.BLOCK, "block_line_" + lineOf(expression, unitForLines, ktFile));
                super.visitBlockExpression(expression);
                symbolTable.exitScope();
            }

            @Override
            public void visitProperty(KtProperty property) {
                if (property.isLocal() && property.getName() != null) {
                    int line = lineOf(property, unitForLines, ktFile);
                    Symbol sym = new Symbol(property.getName(), inferPropertyType(property), SymbolKind.LOCAL_VARIABLE, line);
                    symbolTable.define(sym);
                    localPropertyMap.put(sym, property);
                }
                super.visitProperty(property);
            }

            @Override
            public void visitSimpleNameExpression(KtSimpleNameExpression expression) {
                if (expression instanceof KtNameReferenceExpression && shouldCountAsReference(expression)) {
                    String referenced = expression.getReferencedName();
                    if (referenced != null && !referenced.isEmpty()) {
                        symbolTable.recordReference(referenced);
                    }
                }
                super.visitSimpleNameExpression(expression);
            }
        });

        // Collect unused local properties (skip loop variables and underscore discards)
        for (Symbol sym : symbolTable.getUnusedSymbols(SymbolKind.LOCAL_VARIABLE)) {
            KtProperty prop = localPropertyMap.get(sym);
            if (prop != null && !"_".equals(sym.getName())) {
                result.unusedLocalProperties.add(prop);
            }
        }

        // Collect unused private fields
        for (Symbol sym : symbolTable.getUnusedSymbols(SymbolKind.FIELD)) {
            KtProperty prop = privateFieldMap.get(sym);
            if (prop != null) {
                result.unusedPrivateFields.add(prop);
            }
        }

        return result;
    }

    private void registerClassFields(KtClassOrObject klass, SymbolTable symbolTable,
                                     Map<Symbol, KtProperty> privateFieldMap,
                                     KotlinSourceUnit unitForLines, KtFile ktFile) {
        for (KtParameter param : klass.getPrimaryConstructorParameters()) {
            if (param.hasValOrVar() && param.getName() != null) {
                String typeName = param.getTypeReference() != null ? param.getTypeReference().getText() : "Any";
                symbolTable.define(new Symbol(param.getName(), typeName,
                        SymbolKind.FIELD, lineOf(param, unitForLines, ktFile)));
            }
        }

        KtClassBody body = klass.getBody();
        if (body != null) {
            for (KtDeclaration decl : body.getDeclarations()) {
                if (decl instanceof KtProperty) {
                    KtProperty prop = (KtProperty) decl;
                    if (prop.getName() != null) {
                        int line = lineOf(prop, unitForLines, ktFile);
                        Symbol sym = new Symbol(prop.getName(), inferPropertyType(prop), SymbolKind.FIELD, line);
                        if (prop.hasModifier(KtTokens.CONST_KEYWORD) && prop.getInitializer() != null) {
                            sym.setConstant(true, prop.getInitializer().getText());
                        }
                        symbolTable.define(sym);
                        if (prop.hasModifier(KtTokens.PRIVATE_KEYWORD)) {
                            privateFieldMap.put(sym, prop);
                        }
                    }
                }
            }
        }
    }

    private boolean shouldCountAsReference(KtSimpleNameExpression expr) {
        PsiElement parent = expr.getParent();
        // Exclude imports, package directives, type references, named argument labels, annotations
        if (PsiTreeUtil.getParentOfType(expr, KtImportDirective.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(expr, KtPackageDirective.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(expr, KtUserType.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(expr, KtValueArgumentName.class, false) != null) return false;
        if (PsiTreeUtil.getParentOfType(expr, KtAnnotationEntry.class, false) != null) return false;

        // Exclude selector side of qualified access `other.prop` unless receiver is `this`
        if (parent instanceof KtDotQualifiedExpression) {
            KtDotQualifiedExpression dot = (KtDotQualifiedExpression) parent;
            if (dot.getSelectorExpression() == expr) {
                KtExpression recv = dot.getReceiverExpression();
                return recv != null && "this".equals(recv.getText().trim());
            }
        }
        if (parent instanceof KtSafeQualifiedExpression) {
            KtSafeQualifiedExpression safe = (KtSafeQualifiedExpression) parent;
            if (safe.getSelectorExpression() == expr) {
                return false;
            }
        }
        // Exclude selector call callee `other.method()`
        if (parent instanceof KtCallExpression) {
            KtCallExpression call = (KtCallExpression) parent;
            if (call.getCalleeExpression() == expr) {
                PsiElement grand = call.getParent();
                if (grand instanceof KtDotQualifiedExpression
                        && ((KtDotQualifiedExpression) grand).getSelectorExpression() == call) {
                    return false;
                }
                if (grand instanceof KtSafeQualifiedExpression
                        && ((KtSafeQualifiedExpression) grand).getSelectorExpression() == call) {
                    return false;
                }
            }
        }
        return true;
    }

    private static String inferPropertyType(KtProperty prop) {
        if (prop.getTypeReference() != null) {
            return prop.getTypeReference().getText();
        }
        KtExpression init = prop.getInitializer();
        if (init == null) return "inferred";
        if (init instanceof KtStringTemplateExpression) return "String";
        if (init instanceof KtConstantExpression) {
            String txt = init.getText();
            if ("true".equals(txt) || "false".equals(txt)) return "Boolean";
            if (txt.contains(".")) return "Double";
            if (txt.endsWith("L")) return "Long";
            return "Int";
        }
        if (init instanceof KtCallExpression) {
            KtExpression callee = ((KtCallExpression) init).getCalleeExpression();
            if (callee != null) {
                String c = callee.getText();
                if ("arrayOf".equals(c)) return "Array";
                if ("intArrayOf".equals(c)) return "IntArray";
                if ("listOf".equals(c)) return "List";
                if (!c.isEmpty() && Character.isUpperCase(c.charAt(0))) return c;
            }
        }
        return "inferred";
    }

    private static int lineOf(PsiElement element, KotlinSourceUnit unit, KtFile ktFile) {
        int offset = element.getTextRange().getStartOffset();
        if (unit != null) {
            return unit.getLineNumber(offset);
        }
        String text = ktFile.getText();
        int line = 1;
        int bound = Math.min(offset, text.length());
        for (int i = 0; i < bound; i++) {
            if (text.charAt(i) == '\n') line++;
        }
        return line;
    }
}
