package com.realr8.optimizer;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.analysis.DependencyAnalyzer.MethodNode;
import com.realr8.frontend.JavaProjectLoader.SourceUnit;
import com.realr8.model.OptimizationMetrics;
import com.realr8.model.PatchDiff;

import java.util.*;

/**
 * Step 3: Core Compiler Optimizations.
 * <p>
 * Implements fundamental Compiler Construction optimization passes:
 * 1. Tree Shaking & Dead Code Elimination (DCE): Pruning dead methods and unreachable classes.
 * 2. Constant Folding & Inlining: Bottom-up evaluation of compile-time constants (arithmetic, boolean, string).
 * 3. Dead Branch Elimination: Control-flow simplification by eliminating static conditional guards and
 *    pruning unreachable statements appearing immediately after unconditional return or throw.
 * 4. Loop-Invariant Code Motion (LICM): Hoisting invariant object allocations outside explicit for-loops.
 * 5. Lifecycle-Aware Callback Scope Promotion: Promoting invariant allocations in hot Android callbacks
 *    (onDraw, onBindViewHolder, onSensorChanged, onNotificationPosted, etc.) to class-level static final constants.
 */
public class CoreOptimizer {

    // Hot Android callbacks that execute repeatedly during rendering, layout, or event processing
    private static final Set<String> HOT_ANDROID_CALLBACKS = Set.of(
            "onDraw", "onBindViewHolder", "onSensorChanged", "onNotificationPosted",
            "onTouchEvent", "onScroll", "getView"
    );

    /**
     * Executes the core optimization passes over the project's source units.
     */
    public void optimize(List<SourceUnit> units, CallGraph callGraph, OptimizationMetrics metrics) {
        // Record total classes and methods analyzed
        for (SourceUnit unit : units) {
            metrics.recordClassAnalyzed();
            CompilationUnit cu = unit.getCompilationUnit();
            for (TypeDeclaration<?> type : cu.getTypes()) {
                if (type instanceof ClassOrInterfaceDeclaration) {
                    ClassOrInterfaceDeclaration cid = (ClassOrInterfaceDeclaration) type;
                    for (MethodDeclaration md : cid.getMethods()) {
                        metrics.recordMethodAnalyzed();
                    }
                }
            }
        }

        // Pass 1: Tree Shaking - Remove dead methods from reachable classes
        applyMethodTreeShaking(units, callGraph, metrics);

        // Pass 2: Constant Inlining & Constant Folding
        applyConstantFoldingAndInlining(units, metrics);

        // Pass 3: Dead Branch Elimination (If / While simplification & Dead code after return/throw)
        applyDeadBranchElimination(units, metrics);

        // Pass 4: Loop-Invariant Callback Hoisting (explicit for-loop LICM)
        applyCallbackHoisting(units, metrics);

        // Pass 5: Lifecycle-Aware Callback Scope Promotion (hot Android callbacks & 1-hop helpers)
        applyCallbackScopePromotion(units, metrics);
    }

    /**
     * Tree Shaking: Prunes unreferenced methods from reachable classes.
     */
    private void applyMethodTreeShaking(List<SourceUnit> units, CallGraph callGraph, OptimizationMetrics metrics) {
        List<MethodNode> deadMethods = callGraph.getDeadMethods();
        Set<String> deadMethodIds = new HashSet<>();
        for (MethodNode dm : deadMethods) {
            deadMethodIds.add(dm.getFullId());
        }

        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();
            String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");

            for (TypeDeclaration<?> type : cu.getTypes()) {
                if (type instanceof ClassOrInterfaceDeclaration) {
                    ClassOrInterfaceDeclaration cid = (ClassOrInterfaceDeclaration) type;
                    String className = pkg.isEmpty() ? cid.getNameAsString() : pkg + "." + cid.getNameAsString();

                    List<MethodDeclaration> methodsToRemove = new ArrayList<>();
                    for (MethodDeclaration md : cid.getMethods()) {
                        String fullId = className + "#" + md.getNameAsString();
                        if (deadMethodIds.contains(fullId)) {
                            methodsToRemove.add(md);
                        }
                    }

                    for (MethodDeclaration md : methodsToRemove) {
                        int line = md.getBegin().map(pos -> pos.line).orElse(0);
                        String beforeSnippet = md.toString();
                        md.remove();
                        metrics.recordMethodRemoved();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Tree Shaking (Dead Method Elimination)",
                                "Removed unreachable method '" + md.getNameAsString() + "' unreferenced in Call Graph.",
                                beforeSnippet,
                                "/* [RealR8] Pruned dead method: " + md.getNameAsString() + " */"
                        ));
                    }
                }
            }
        }
    }

    /**
     * Constant Inlining & Constant Folding:
     * Discovers class-level static final constants and folds constant binary/unary expressions.
     */
    private void applyConstantFoldingAndInlining(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();

            // Collect class-level private static final primitive/String constants
            Map<String, Expression> constantsMap = new HashMap<>();
            for (TypeDeclaration<?> type : cu.getTypes()) {
                if (type instanceof ClassOrInterfaceDeclaration) {
                    ClassOrInterfaceDeclaration cid = (ClassOrInterfaceDeclaration) type;
                    for (FieldDeclaration fd : cid.getFields()) {
                        if (fd.isStatic() && fd.isFinal()) {
                            for (VariableDeclarator vd : fd.getVariables()) {
                                vd.getInitializer().ifPresent(init -> {
                                    if (init.isLiteralExpr()) {
                                        constantsMap.put(vd.getNameAsString(), init.clone());
                                    }
                                });
                            }
                        }
                    }
                }
            }

            // Inlining constant references in conditions
            cu.findAll(NameExpr.class).forEach(nameExpr -> {
                String name = nameExpr.getNameAsString();
                if (constantsMap.containsKey(name)) {
                    Node parent = nameExpr.getParentNode().orElse(null);
                    if (parent instanceof IfStmt || parent instanceof WhileStmt || parent instanceof BinaryExpr) {
                        Expression foldedConst = constantsMap.get(name).clone();
                        nameExpr.replace(foldedConst);
                    }
                }
            });

            // Bottom-up Constant Folding over Binary Expressions
            boolean changed = true;
            while (changed) {
                changed = false;
                List<BinaryExpr> binaryExprs = cu.findAll(BinaryExpr.class);
                for (BinaryExpr bin : binaryExprs) {
                    Optional<Expression> folded = evaluateBinaryExpression(bin);
                    if (folded.isPresent()) {
                        int line = bin.getBegin().map(p -> p.line).orElse(0);
                        String before = bin.toString();
                        Expression foldedExpr = folded.get();
                        bin.replace(foldedExpr);
                        changed = true;
                        metrics.recordConstantFolded();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Constant Folding",
                                "Folded constant expression '" + before + "' to '" + foldedExpr + "'.",
                                before,
                                foldedExpr.toString()
                        ));
                    }
                }
            }
        }
    }

    private Optional<Expression> evaluateBinaryExpression(BinaryExpr bin) {
        Expression left = bin.getLeft();
        Expression right = bin.getRight();
        BinaryExpr.Operator op = bin.getOperator();

        // 1. Integer arithmetic
        if (left.isIntegerLiteralExpr() && right.isIntegerLiteralExpr()) {
            try {
                int lVal = Integer.parseInt(left.asIntegerLiteralExpr().getValue());
                int rVal = Integer.parseInt(right.asIntegerLiteralExpr().getValue());
                int res;
                switch (op) {
                    case PLUS: res = lVal + rVal; break;
                    case MINUS: res = lVal - rVal; break;
                    case MULTIPLY: res = lVal * rVal; break;
                    case DIVIDE:
                        if (rVal == 0) return Optional.empty();
                        res = lVal / rVal;
                        break;
                    case REMAINDER:
                        if (rVal == 0) return Optional.empty();
                        res = lVal % rVal;
                        break;
                    case GREATER: return Optional.of(new BooleanLiteralExpr(lVal > rVal));
                    case GREATER_EQUALS: return Optional.of(new BooleanLiteralExpr(lVal >= rVal));
                    case LESS: return Optional.of(new BooleanLiteralExpr(lVal < rVal));
                    case LESS_EQUALS: return Optional.of(new BooleanLiteralExpr(lVal <= rVal));
                    case EQUALS: return Optional.of(new BooleanLiteralExpr(lVal == rVal));
                    case NOT_EQUALS: return Optional.of(new BooleanLiteralExpr(lVal != rVal));
                    default: return Optional.empty();
                }
                return Optional.of(new IntegerLiteralExpr(String.valueOf(res)));
            } catch (NumberFormatException ignored) {}
        }

        // 2. String Concatenation
        if (op == BinaryExpr.Operator.PLUS) {
            if (left.isStringLiteralExpr() && right.isStringLiteralExpr()) {
                String lStr = left.asStringLiteralExpr().getValue();
                String rStr = right.asStringLiteralExpr().getValue();
                return Optional.of(new StringLiteralExpr(lStr + rStr));
            }
        }

        // 3. Boolean Logic
        if (left.isBooleanLiteralExpr() && right.isBooleanLiteralExpr()) {
            boolean lBool = left.asBooleanLiteralExpr().getValue();
            boolean rBool = right.asBooleanLiteralExpr().getValue();
            switch (op) {
                case AND: return Optional.of(new BooleanLiteralExpr(lBool && rBool));
                case OR: return Optional.of(new BooleanLiteralExpr(lBool || rBool));
                case EQUALS: return Optional.of(new BooleanLiteralExpr(lBool == rBool));
                case NOT_EQUALS: return Optional.of(new BooleanLiteralExpr(lBool != rBool));
                default: break;
            }
        }

        return Optional.empty();
    }

    /**
     * Dead Branch Elimination:
     * 1. Replaces or removes if/while statements with constant conditions.
     * 2. Strips unreachable statements appearing immediately after an unconditional return or throw in a block.
     */
    private void applyDeadBranchElimination(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();

            // 1. Process While statements: while(false)
            List<WhileStmt> whileStmts = cu.findAll(WhileStmt.class);
            for (WhileStmt ws : whileStmts) {
                if (ws.getCondition().isBooleanLiteralExpr() && !ws.getCondition().asBooleanLiteralExpr().getValue()) {
                    int line = ws.getBegin().map(p -> p.line).orElse(0);
                    String before = ws.toString();
                    ws.remove();
                    metrics.recordDeadBranchEliminated();
                    metrics.addDiff(new PatchDiff(
                            unit.getRelativePath().toString(),
                            line,
                            "Dead Loop Elimination",
                            "Eliminated unreachable 'while (false)' loop.",
                            before,
                            "/* [RealR8] Eliminated dead while(false) loop */"
                    ));
                }
            }

            // 2. Process If statements with constant boolean guards
            List<IfStmt> ifStmts = cu.findAll(IfStmt.class);
            for (IfStmt ifStmt : ifStmts) {
                if (ifStmt.getCondition().isBooleanLiteralExpr()) {
                    boolean condValue = ifStmt.getCondition().asBooleanLiteralExpr().getValue();
                    int line = ifStmt.getBegin().map(p -> p.line).orElse(0);
                    String before = ifStmt.toString();

                    if (!condValue) {
                        // Condition is FALSE: replace with else branch if present, or delete
                        if (ifStmt.hasElseBranch()) {
                            Statement elseBranch = ifStmt.getElseStmt().get();
                            replaceStatementWithBranch(ifStmt, elseBranch);
                            metrics.recordDeadBranchEliminated();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Dead Branch Elimination",
                                    "Eliminated dead then-branch for 'if (false)', preserved else-branch.",
                                    before,
                                    elseBranch.toString()
                            ));
                        } else {
                            ifStmt.remove();
                            metrics.recordDeadBranchEliminated();
                            metrics.addDiff(new PatchDiff(
                                    unit.getRelativePath().toString(),
                                    line,
                                    "Dead Branch Elimination",
                                    "Eliminated dead 'if (false)' branch with no else block.",
                                    before,
                                    "/* [RealR8] Eliminated dead if(false) branch */"
                            ));
                        }
                    } else {
                        // Condition is TRUE: replace if with then branch
                        Statement thenBranch = ifStmt.getThenStmt();
                        replaceStatementWithBranch(ifStmt, thenBranch);
                        metrics.recordDeadBranchEliminated();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Dead Branch Elimination",
                                "Folded constant true guard; eliminated redundant condition and else-branch.",
                                before,
                                thenBranch.toString()
                        ));
                    }
                }
            }

            // 3. Process unreachable statements after unconditional return or throw in BlockStmt
            List<BlockStmt> blockStmts = cu.findAll(BlockStmt.class);
            for (BlockStmt block : blockStmts) {
                NodeList<Statement> stmts = block.getStatements();
                int cutoffIndex = -1;
                for (int i = 0; i < stmts.size(); i++) {
                    Statement s = stmts.get(i);
                    if (s instanceof ReturnStmt || s instanceof ThrowStmt) {
                        cutoffIndex = i;
                        break;
                    }
                }
                if (cutoffIndex != -1 && cutoffIndex < stmts.size() - 1) {
                    List<Statement> unreachable = new ArrayList<>();
                    for (int i = stmts.size() - 1; i > cutoffIndex; i--) {
                        unreachable.add(stmts.get(i));
                    }
                    for (Statement unreach : unreachable) {
                        int line = unreach.getBegin().map(p -> p.line).orElse(0);
                        String before = unreach.toString();
                        unreach.remove();
                        metrics.recordDeadBranchEliminated();
                        metrics.addDiff(new PatchDiff(
                                unit.getRelativePath().toString(),
                                line,
                                "Dead Code Elimination (Unreachable After Return/Throw)",
                                "Stripped unreachable statement appearing after unconditional " + (stmts.get(cutoffIndex) instanceof ReturnStmt ? "return" : "throw") + ".",
                                before,
                                "/* [RealR8] Stripped unreachable statement after return/throw */"
                        ));
                    }
                }
            }
        }
    }

    private void replaceStatementWithBranch(Statement targetStmt, Statement branchStmt) {
        Node parent = targetStmt.getParentNode().orElse(null);
        if (parent instanceof BlockStmt) {
            BlockStmt parentBlock = (BlockStmt) parent;
            int idx = parentBlock.getStatements().indexOf(targetStmt);
            if (idx != -1) {
                if (branchStmt instanceof BlockStmt) {
                    BlockStmt branchBlock = (BlockStmt) branchStmt;
                    NodeList<Statement> innerStmts = branchBlock.getStatements();
                    parentBlock.getStatements().remove(idx);
                    for (int i = 0; i < innerStmts.size(); i++) {
                        parentBlock.getStatements().add(idx + i, innerStmts.get(i).clone());
                    }
                } else {
                    targetStmt.replace(branchStmt.clone());
                }
            }
        } else {
            targetStmt.replace(branchStmt.clone());
        }
    }

    /**
     * Loop-Invariant Callback Hoisting (LICM):
     * Detects anonymous class instantiations inside loops that do not capture loop variables,
     * and hoists their allocation before the loop.
     */
    private void applyCallbackHoisting(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();

            List<ForStmt> forLoops = cu.findAll(ForStmt.class);
            for (ForStmt forLoop : forLoops) {
                // Find loop induction variable names
                Set<String> loopVarNames = new HashSet<>();
                for (Expression init : forLoop.getInitialization()) {
                    if (init.isVariableDeclarationExpr()) {
                        for (VariableDeclarator vd : init.asVariableDeclarationExpr().getVariables()) {
                            loopVarNames.add(vd.getNameAsString());
                        }
                    }
                }

                if (forLoop.getBody().isBlockStmt()) {
                    BlockStmt body = forLoop.getBody().asBlockStmt();
                    List<Statement> stmts = new ArrayList<>(body.getStatements());

                    for (Statement stmt : stmts) {
                        if (stmt.isExpressionStmt() && stmt.asExpressionStmt().getExpression().isVariableDeclarationExpr()) {
                            VariableDeclarationExpr vde = stmt.asExpressionStmt().getExpression().asVariableDeclarationExpr();
                            for (VariableDeclarator vd : vde.getVariables()) {
                                if (vd.getInitializer().isPresent()) {
                                    Expression init = vd.getInitializer().get();
                                    if (init.isObjectCreationExpr() && init.asObjectCreationExpr().getAnonymousClassBody().isPresent()) {
                                        // Check if anonymous class references any loop variables
                                        ObjectCreationExpr oce = init.asObjectCreationExpr();
                                        boolean referencesLoopVar = false;
                                        List<NameExpr> namesInClass = oce.findAll(NameExpr.class);
                                        for (NameExpr ne : namesInClass) {
                                            if (loopVarNames.contains(ne.getNameAsString())) {
                                                referencesLoopVar = true;
                                                break;
                                            }
                                        }

                                        if (!referencesLoopVar) {
                                            // Hoist candidate found!
                                            Node parentNode = forLoop.getParentNode().orElse(null);
                                            if (parentNode instanceof BlockStmt) {
                                                BlockStmt enclosingBlock = (BlockStmt) parentNode;
                                                int loopIdx = enclosingBlock.getStatements().indexOf(forLoop);
                                                if (loopIdx != -1) {
                                                    int line = stmt.getBegin().map(p -> p.line).orElse(0);
                                                    String before = stmt.toString();

                                                    // Generate hoisted variable
                                                    String hoistedVarName = "hoisted_" + vd.getNameAsString();
                                                    VariableDeclarationExpr hoistedDecl = new VariableDeclarationExpr(
                                                            new VariableDeclarator(vd.getType().clone(), hoistedVarName, oce.clone())
                                                    );
                                                    Statement hoistedStmt = new ExpressionStmt(hoistedDecl);

                                                    // Insert before the loop
                                                    enclosingBlock.getStatements().add(loopIdx, hoistedStmt);

                                                    // Update references inside loop to use hoistedVarName
                                                    String originalVarName = vd.getNameAsString();
                                                    body.findAll(NameExpr.class).forEach(ne -> {
                                                        if (ne.getNameAsString().equals(originalVarName)) {
                                                            ne.setName(hoistedVarName);
                                                        }
                                                    });

                                                    // Remove the declaration statement from inside loop
                                                    stmt.remove();

                                                    metrics.recordCallbackHoisted();
                                                    metrics.addDiff(new PatchDiff(
                                                            unit.getRelativePath().toString(),
                                                            line,
                                                            "Loop-Invariant Callback Hoisting (LICM)",
                                                            "Hoisted invariant listener allocation '" + vd.getNameAsString() + "' outside loop to avoid per-iteration GC overhead.",
                                                            before,
                                                            "// Hoisted outside loop as: " + hoistedVarName
                                                    ));
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Lifecycle-Aware Callback Scope Promotion:
     * Targets hot Android callbacks (e.g. onDraw, onBindViewHolder, onSensorChanged, onNotificationPosted)
     * and 1-hop helper methods called directly by them.
     * Detects invariant local allocations (constant array initializers, Pattern.compile, new Paint(), SimpleDateFormat)
     * that are never reassigned, and hoists them to private static final fields at the top of the enclosing class.
     */
    private void applyCallbackScopePromotion(List<SourceUnit> units, OptimizationMetrics metrics) {
        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();

            for (TypeDeclaration<?> type : cu.getTypes()) {
                if (type instanceof ClassOrInterfaceDeclaration) {
                    ClassOrInterfaceDeclaration cid = (ClassOrInterfaceDeclaration) type;

                    // 1. Identify hot callback methods and 1-hop helpers within the same class
                    Set<MethodDeclaration> targetMethods = new LinkedHashSet<>();
                    for (MethodDeclaration md : cid.getMethods()) {
                        String methodName = md.getNameAsString();
                        if (HOT_ANDROID_CALLBACKS.contains(methodName)) {
                            targetMethods.add(md);
                            // Discover 1-hop helpers invoked directly by this hot callback
                            md.findAll(MethodCallExpr.class).forEach(call -> {
                                if (call.getScope().isEmpty() || "this".equals(call.getScope().get().toString())) {
                                    String helperName = call.getNameAsString();
                                    for (MethodDeclaration other : cid.getMethods()) {
                                        if (other.getNameAsString().equals(helperName)) {
                                            targetMethods.add(other);
                                        }
                                    }
                                }
                            });
                        }
                    }

                    // 2. Scan each target method for invariant local allocations
                    for (MethodDeclaration md : targetMethods) {
                        List<VariableDeclarationExpr> vdes = md.findAll(VariableDeclarationExpr.class);
                        for (VariableDeclarationExpr vde : vdes) {
                            List<VariableDeclarator> vars = new ArrayList<>(vde.getVariables());
                            for (VariableDeclarator vd : vars) {
                                if (vd.getInitializer().isEmpty()) continue;
                                String varName = vd.getNameAsString();

                                // Check if variable is ever reassigned in this method
                                boolean isReassigned = md.findAll(AssignExpr.class).stream()
                                        .anyMatch(a -> a.getTarget().isNameExpr() && a.getTarget().asNameExpr().getNameAsString().equals(varName));
                                boolean isIncDec = md.findAll(UnaryExpr.class).stream()
                                        .anyMatch(u -> {
                                            UnaryExpr.Operator op = u.getOperator();
                                            boolean incDec = op == UnaryExpr.Operator.POSTFIX_INCREMENT || op == UnaryExpr.Operator.PREFIX_INCREMENT
                                                    || op == UnaryExpr.Operator.POSTFIX_DECREMENT || op == UnaryExpr.Operator.PREFIX_DECREMENT;
                                            return incDec && u.getExpression().isNameExpr() && u.getExpression().asNameExpr().getNameAsString().equals(varName);
                                        });

                                if (isReassigned || isIncDec) continue;

                                Expression init = vd.getInitializer().get();
                                boolean isHoistable = isHoistableCallbackAllocation(init);

                                if (isHoistable) {
                                    int line = vd.getBegin().map(p -> p.line).orElse(0);
                                    String before = vde.toString();

                                    // Generate hoisted static final field name: HOISTED_VAR_NAME
                                    String baseUpper = varName.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase();
                                    if (!baseUpper.startsWith("HOISTED_")) {
                                        baseUpper = "HOISTED_" + baseUpper;
                                    }
                                    String hoistedFieldName = baseUpper;
                                    int counter = 1;
                                    while (classHasField(cid, hoistedFieldName)) {
                                        hoistedFieldName = baseUpper + "_" + (counter++);
                                    }

                                    // Create private static final field
                                    FieldDeclaration fieldDecl = cid.addFieldWithInitializer(
                                            vd.getType().clone(),
                                            hoistedFieldName,
                                            init.clone(),
                                            Modifier.Keyword.PRIVATE,
                                            Modifier.Keyword.STATIC,
                                            Modifier.Keyword.FINAL
                                    );
                                    // Move to top of class
                                    cid.getMembers().remove(fieldDecl);
                                    cid.getMembers().add(0, fieldDecl);

                                    // Replace references inside method
                                    final String finalHoistedName = hoistedFieldName;
                                    md.findAll(NameExpr.class).forEach(ne -> {
                                        if (ne.getNameAsString().equals(varName)) {
                                            ne.setName(finalHoistedName);
                                        }
                                    });

                                    // Remove local declaration
                                    if (vde.getVariables().size() == 1) {
                                        Node parent = vde.getParentNode().orElse(null);
                                        if (parent instanceof Statement) {
                                            ((Statement) parent).remove();
                                        }
                                    } else {
                                        vde.getVariables().remove(vd);
                                    }

                                    metrics.recordCallbackHoisted();
                                    metrics.addDiff(new PatchDiff(
                                            unit.getRelativePath().toString(),
                                            line,
                                            "Lifecycle-Aware Callback Hoisting",
                                            "Promoted callback-invariant allocation '" + varName + "' from hot callback '" + md.getNameAsString() + "' to static final field '" + hoistedFieldName + "'.",
                                            before,
                                            "// Promoted to static final field: " + hoistedFieldName
                                    ));
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private boolean isHoistableCallbackAllocation(Expression init) {
        // 1. Constant Array Initializer (e.g. String[] spamWords = {"promo", "discount", "sale"}; or new int[]{1, 2, 3})
        if (init.isArrayInitializerExpr()) {
            ArrayInitializerExpr aie = init.asArrayInitializerExpr();
            return !aie.getValues().isEmpty() && aie.getValues().stream().allMatch(this::isConstantExpr);
        }
        if (init.isArrayCreationExpr()) {
            ArrayCreationExpr ace = init.asArrayCreationExpr();
            return ace.getInitializer().isPresent()
                    && !ace.getInitializer().get().getValues().isEmpty()
                    && ace.getInitializer().get().getValues().stream().allMatch(this::isConstantExpr);
        }

        // 2. Constant Pattern.compile("literal")
        if (init.isMethodCallExpr()) {
            MethodCallExpr mce = init.asMethodCallExpr();
            if ("compile".equals(mce.getNameAsString())) {
                boolean isPatternScope = mce.getScope().map(s -> {
                    String str = s.toString();
                    return "Pattern".equals(str) || "java.util.regex.Pattern".equals(str);
                }).orElse(false);
                if (isPatternScope && !mce.getArguments().isEmpty() && mce.getArguments().stream().allMatch(this::isConstantExpr)) {
                    return true;
                }
            }
        }

        // 3. Invariant new Paint() / new SimpleDateFormat("literal") allocations
        if (init.isObjectCreationExpr()) {
            ObjectCreationExpr oce = init.asObjectCreationExpr();
            String typeName = oce.getTypeAsString();
            if ("Paint".equals(typeName) || typeName.endsWith(".Paint")) {
                return oce.getArguments().stream().allMatch(this::isConstantExpr);
            }
            if ("SimpleDateFormat".equals(typeName) || typeName.endsWith(".SimpleDateFormat")) {
                return oce.getArguments().stream().allMatch(this::isConstantExpr);
            }
        }

        return false;
    }

    private boolean isConstantExpr(Expression expr) {
        if (expr.isLiteralExpr()) return true;
        if (expr.isBinaryExpr()) {
            BinaryExpr b = expr.asBinaryExpr();
            return isConstantExpr(b.getLeft()) && isConstantExpr(b.getRight());
        }
        if (expr.isUnaryExpr()) {
            return isConstantExpr(expr.asUnaryExpr().getExpression());
        }
        return false;
    }

    private boolean classHasField(ClassOrInterfaceDeclaration cid, String fieldName) {
        for (FieldDeclaration fd : cid.getFields()) {
            for (VariableDeclarator vd : fd.getVariables()) {
                if (vd.getNameAsString().equals(fieldName)) return true;
            }
        }
        return false;
    }
}
