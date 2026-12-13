package com.realr8.analysis;

import com.realr8.frontend.JavaProjectLoader;
import com.realr8.frontend.JavaProjectLoader.SourceUnit;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.ir.IrClass;
import com.realr8.ir.IrMethod;
import com.realr8.ir.IrProject;
import com.realr8.ir.SourceLanguage;

import java.util.*;

/**
 * Step 2a: Interprocedural Cross-Language Call Graph & Reachability Analysis.
 * <p>
 * Operates over the language-neutral Unified IR ({@link IrProject}), seamlessly supporting
 * pure Java, pure Kotlin, and mixed Java &harr; Kotlin Android applications:
 * <ul>
 *   <li>Constructs a directed Cross-Layer Call Graph G = (V, E) across XML entry points,
 *       Java classes/methods, and Kotlin classes/objects/companion objects/top-level facades.</li>
 *   <li>Identifies the safe Root Set R from AndroidManifest components (Activity, Service,
 *       Receiver, Provider), Layout XML {@code android:onClick} and custom View tags, Room
 *       persistence annotations ({@code @Entity}, {@code @Dao}, {@code @Database}, {@code @Query},
 *       {@code @Insert}, {@code @Update}, {@code @Delete}), Kotlin {@code data class}, singleton
 *       {@code object}, {@code @Composable}, and {@code suspend} entry points.</li>
 *   <li>Executes fixpoint Breadth-First Search (BFS) reachability to determine the Live Set
 *       L = Reachable(R, G) and shortest provenance paths from roots.</li>
 * </ul>
 */
public class DependencyAnalyzer {

    // Room architecture component annotations that denote persistence roots
    private static final Set<String> ROOM_CLASS_ANNOTATIONS = Set.of("Entity", "Dao", "Database");
    private static final Set<String> ROOM_METHOD_ANNOTATIONS = Set.of("Query", "Insert", "Update", "Delete");

    public static class MethodNode {
        private final String declaringClass;
        private final String methodName;
        private final String signature;
        private final boolean isLifecycle;
        private final boolean isXmlCallback;
        private final boolean isRoomMethod;
        private final boolean isOverridden;
        private final boolean isSuspend;
        private final boolean isComposable;
        private final boolean isCompanionMember;
        private final SourceLanguage language;

        public MethodNode(String declaringClass, String methodName, String signature,
                          boolean isLifecycle, boolean isXmlCallback,
                          boolean isRoomMethod, boolean isOverridden,
                          boolean isSuspend, boolean isComposable,
                          boolean isCompanionMember, SourceLanguage language) {
            this.declaringClass = declaringClass;
            this.methodName = methodName;
            this.signature = signature;
            this.isLifecycle = isLifecycle;
            this.isXmlCallback = isXmlCallback;
            this.isRoomMethod = isRoomMethod;
            this.isOverridden = isOverridden;
            this.isSuspend = isSuspend;
            this.isComposable = isComposable;
            this.isCompanionMember = isCompanionMember;
            this.language = language != null ? language : SourceLanguage.JAVA;
        }

        public MethodNode(String declaringClass, String methodName, String signature,
                          boolean isLifecycle, boolean isXmlCallback,
                          boolean isRoomMethod, boolean isOverridden) {
            this(declaringClass, methodName, signature, isLifecycle, isXmlCallback,
                    isRoomMethod, isOverridden, false, false, false, SourceLanguage.JAVA);
        }

        public MethodNode(String declaringClass, String methodName, String signature,
                          boolean isLifecycle, boolean isXmlCallback) {
            this(declaringClass, methodName, signature, isLifecycle, isXmlCallback,
                    false, false, false, false, false, SourceLanguage.JAVA);
        }

        public String getDeclaringClass() {
            return declaringClass;
        }

        public String getMethodName() {
            return methodName;
        }

        public String getSignature() {
            return signature;
        }

        public boolean isLifecycle() {
            return isLifecycle;
        }

        public boolean isXmlCallback() {
            return isXmlCallback;
        }

        public boolean isRoomMethod() {
            return isRoomMethod;
        }

        public boolean isOverridden() {
            return isOverridden;
        }

        public boolean isSuspend() {
            return isSuspend;
        }

        public boolean isComposable() {
            return isComposable;
        }

        public boolean isCompanionMember() {
            return isCompanionMember;
        }

        public SourceLanguage getLanguage() {
            return language;
        }

        public String getFullId() {
            return declaringClass + "#" + methodName;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            MethodNode that = (MethodNode) o;
            return Objects.equals(declaringClass, that.declaringClass) &&
                    Objects.equals(methodName, that.methodName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(declaringClass, methodName);
        }

        @Override
        public String toString() {
            return getFullId();
        }
    }

    public static class CallGraph {
        // Class -> set of classes it directly depends on
        private final Map<String, Set<String>> classEdges = new LinkedHashMap<>();
        // Method fullId -> set of methods / classes it calls
        private final Map<String, Set<String>> methodCallEdges = new LinkedHashMap<>();
        // All known project classes
        private final Set<String> declaredClasses = new LinkedHashSet<>();
        // Class -> source language
        private final Map<String, SourceLanguage> classLanguages = new LinkedHashMap<>();
        // Class -> IrClass metadata
        private final Map<String, IrClass> irClasses = new LinkedHashMap<>();
        // Class -> map of method name to MethodNode
        private final Map<String, Map<String, MethodNode>> declaredMethods = new LinkedHashMap<>();
        // Roots
        private final Set<String> rootClasses = new LinkedHashSet<>();
        private final Set<String> rootMethods = new LinkedHashSet<>();

        // Reachability Results
        private final Set<String> reachableClasses = new LinkedHashSet<>();
        private final Set<String> reachableMethods = new LinkedHashSet<>();
        // Shortest path explanation: targetId -> path from root
        private final Map<String, List<String>> reachabilityPaths = new LinkedHashMap<>();

        public void addClass(String className) {
            addClass(className, SourceLanguage.JAVA);
        }

        public void addClass(String className, SourceLanguage language) {
            declaredClasses.add(className);
            classLanguages.putIfAbsent(className, language != null ? language : SourceLanguage.JAVA);
            classEdges.computeIfAbsent(className, k -> new LinkedHashSet<>());
            declaredMethods.computeIfAbsent(className, k -> new LinkedHashMap<>());
        }

        public void registerIrClass(IrClass irClass) {
            addClass(irClass.getFullyQualifiedName(), irClass.getLanguage());
            irClasses.put(irClass.getFullyQualifiedName(), irClass);
        }

        public void addClassEdge(String fromClass, String toClass) {
            addClass(fromClass, classLanguages.getOrDefault(fromClass, SourceLanguage.JAVA));
            classEdges.get(fromClass).add(toClass);
        }

        public void addMethod(MethodNode method) {
            addClass(method.getDeclaringClass(), method.getLanguage());
            declaredMethods.get(method.getDeclaringClass()).put(method.getMethodName(), method);
            methodCallEdges.computeIfAbsent(method.getFullId(), k -> new LinkedHashSet<>());
        }

        public void addMethodCall(String callerMethodId, String calleeId) {
            methodCallEdges.computeIfAbsent(callerMethodId, k -> new LinkedHashSet<>()).add(calleeId);
        }

        public Set<String> getDeclaredClasses() {
            return declaredClasses;
        }

        public Map<String, SourceLanguage> getClassLanguages() {
            return Collections.unmodifiableMap(classLanguages);
        }

        public SourceLanguage getClassLanguage(String className) {
            return classLanguages.getOrDefault(className, SourceLanguage.JAVA);
        }

        public IrClass getIrClass(String className) {
            return irClasses.get(className);
        }

        public Map<String, Map<String, MethodNode>> getDeclaredMethods() {
            return declaredMethods;
        }

        public Set<String> getRootClasses() {
            return Collections.unmodifiableSet(rootClasses);
        }

        public Set<String> getRootMethods() {
            return Collections.unmodifiableSet(rootMethods);
        }

        public Set<String> getReachableClasses() {
            return reachableClasses;
        }

        public Set<String> getReachableMethods() {
            return reachableMethods;
        }

        public Map<String, List<String>> getReachabilityPaths() {
            return reachabilityPaths;
        }

        public Set<String> getDeadClasses() {
            Set<String> dead = new LinkedHashSet<>(declaredClasses);
            dead.removeAll(reachableClasses);
            return dead;
        }

        public List<MethodNode> getDeadMethods() {
            List<MethodNode> dead = new ArrayList<>();
            for (String className : reachableClasses) {
                IrClass irClass = irClasses.get(className);
                // Data classes protect compiler-generated members and declared properties/methods safely
                if (irClass != null && irClass.isDataClass()) {
                    continue;
                }
                Map<String, MethodNode> methods = declaredMethods.get(className);
                if (methods != null) {
                    for (MethodNode method : methods.values()) {
                        if (!reachableMethods.contains(method.getFullId())
                                && !method.isLifecycle()
                                && !method.isXmlCallback()
                                && !method.isRoomMethod()
                                && !method.isOverridden()
                                && !method.isSuspend()
                                && !method.isComposable()
                                && !"<init>".equals(method.getMethodName())) {
                            dead.add(method);
                        }
                    }
                }
            }
            return dead;
        }
    }

    /**
     * Backward-compatible entry point for Java-only callers and existing JUnit tests.
     * Adapts JavaParser {@link SourceUnit}s into an {@link IrProject} and delegates to
     * {@link #buildCallGraph(IrProject)}.
     */
    public CallGraph buildCallGraph(List<SourceUnit> units, XmlMetadata xmlMetadata) {
        JavaProjectLoader adapter = new JavaProjectLoader();
        IrProject irProject = new IrProject(xmlMetadata);
        irProject.addAllClasses(adapter.extractIrClasses(units, xmlMetadata));
        return buildCallGraph(irProject);
    }

    /**
     * Primary Unified IR Call Graph builder: constructs G = (V, E) across all Java and Kotlin
     * classes in {@link IrProject}, identifies safe roots, and runs fixpoint BFS reachability.
     */
    public CallGraph buildCallGraph(IrProject irProject) {
        CallGraph graph = new CallGraph();
        XmlMetadata xmlMetadata = irProject.getXmlContext();

        // Map enclosing class -> companion / nested objects for fast liveness propagation
        Map<String, List<IrClass>> companionObjectsByOwner = new HashMap<>();
        Map<String, List<IrClass>> nestedObjectsByOwner = new HashMap<>();
        List<IrClass> topLevelFacades = new ArrayList<>();

        // 1. Register all IR classes and methods
        for (IrClass irClass : irProject.getClasses()) {
            String fqn = irClass.getFullyQualifiedName();
            graph.registerIrClass(irClass);

            if (irClass.isTopLevelFacade()) {
                topLevelFacades.add(irClass);
            }
            if (irClass.isCompanionObject() && irClass.getEnclosingClassFqn() != null) {
                companionObjectsByOwner
                        .computeIfAbsent(irClass.getEnclosingClassFqn(), k -> new ArrayList<>())
                        .add(irClass);
            } else if (irClass.isObject() && irClass.getEnclosingClassFqn() != null) {
                nestedObjectsByOwner
                        .computeIfAbsent(irClass.getEnclosingClassFqn(), k -> new ArrayList<>())
                        .add(irClass);
            }

            // Inheritance / supertype edges
            for (String superType : irClass.getSupertypes()) {
                graph.addClassEdge(fqn, superType);
                String resolvedSuper = irProject.resolveClassFqn(superType, irClass);
                if (resolvedSuper != null) {
                    graph.addClassEdge(fqn, resolvedSuper);
                }
            }

            // Room class annotations (@Entity, @Dao, @Database)
            boolean isRoomClass = irClass.getAnnotations().stream().anyMatch(ROOM_CLASS_ANNOTATIONS::contains);
            if (isRoomClass) {
                graph.rootClasses.add(fqn);
            }

            // Kotlin data class protection (protects copy, equals, hashCode, componentN, serialization)
            if (irClass.isDataClass()) {
                graph.rootClasses.add(fqn);
            }

            // Top-level Kotlin object singleton protection
            if (irClass.isObject() && !irClass.isCompanionObject() && irClass.getEnclosingClassFqn() == null) {
                graph.rootClasses.add(fqn);
            }

            // Register methods
            for (IrMethod irMethod : irClass.getMethods()) {
                boolean isRoomMethod = irMethod.isRoomMethod()
                        || irMethod.getAnnotations().stream().anyMatch(ROOM_METHOD_ANNOTATIONS::contains);
                MethodNode mn = new MethodNode(
                        fqn,
                        irMethod.getName(),
                        irMethod.getSignature(),
                        irMethod.isLifecycle(),
                        irMethod.isXmlCallback(),
                        isRoomMethod,
                        irMethod.isOverride(),
                        irMethod.isSuspend(),
                        irMethod.isComposable(),
                        irMethod.isCompanionMember(),
                        irMethod.getLanguage()
                );
                graph.addMethod(mn);

                if (isRoomClass || isRoomMethod || irClass.isDataClass()) {
                    graph.rootMethods.add(mn.getFullId());
                    graph.rootClasses.add(fqn);
                }

                // Conservatively protect @Composable and suspend functions as safe roots
                if (irMethod.isComposable() || irMethod.isSuspend()) {
                    graph.rootMethods.add(mn.getFullId());
                    graph.rootClasses.add(fqn);
                }
            }
        }

        // 2. Wire inter-method, inter-class, and cross-language call edges
        for (IrClass irClass : irProject.getClasses()) {
            String fqn = irClass.getFullyQualifiedName();

            // Class-level property initializers -> class edges
            for (IrMethod.CallReference ref : irClass.getClassLevelReferences()) {
                String resolved = irProject.resolveClassFqn(ref.getTargetClassHint(), irClass);
                if (resolved != null) {
                    graph.addClassEdge(fqn, resolved);
                }
            }

            for (IrMethod irMethod : irClass.getMethods()) {
                String callerId = irMethod.getFullId();
                for (IrMethod.CallReference ref : irMethod.getOutgoingReferences()) {
                    wireCallReference(irProject, graph, irClass, callerId, ref, companionObjectsByOwner, topLevelFacades);
                }
            }
        }

        // 3. Mark Entry Point Roots from AndroidManifest and XML Layouts
        for (String rootClass : xmlMetadata.getEntryRootClasses()) {
            if (graph.declaredClasses.contains(rootClass)) {
                graph.rootClasses.add(rootClass);
                Map<String, MethodNode> methods = graph.declaredMethods.get(rootClass);
                if (methods != null) {
                    for (MethodNode mn : methods.values()) {
                        if (mn.isLifecycle() || mn.isXmlCallback() || mn.isOverridden()
                                || "<init>".equals(mn.getMethodName())) {
                            graph.rootMethods.add(mn.getFullId());
                        }
                    }
                }
            }
        }

        // Any method matching an XML android:onClick callback is a root
        for (Map<String, MethodNode> classMethodMap : graph.declaredMethods.values()) {
            for (MethodNode mn : classMethodMap.values()) {
                if (mn.isXmlCallback()) {
                    graph.rootMethods.add(mn.getFullId());
                    graph.rootClasses.add(mn.getDeclaringClass());
                }
            }
        }

        // 4. Execute fixpoint BFS reachability from Roots
        executeBfsReachability(graph, companionObjectsByOwner, nestedObjectsByOwner);

        return graph;
    }

    private void wireCallReference(IrProject irProject, CallGraph graph, IrClass callerClass,
                                   String callerId, IrMethod.CallReference ref,
                                   Map<String, List<IrClass>> companionObjectsByOwner,
                                   List<IrClass> topLevelFacades) {
        String callerFqn = callerClass.getFullyQualifiedName();

        switch (ref.getKind()) {
            case CLASS_REFERENCE: {
                String targetFqn = irProject.resolveClassFqn(ref.getTargetClassHint(), callerClass);
                if (targetFqn != null) {
                    graph.addClassEdge(callerFqn, targetFqn);
                    graph.addMethodCall(callerId, targetFqn);
                }
                break;
            }
            case CONSTRUCTOR_CALL: {
                String targetFqn = irProject.resolveClassFqn(ref.getTargetClassHint(), callerClass);
                if (targetFqn != null) {
                    graph.addClassEdge(callerFqn, targetFqn);
                    graph.addMethodCall(callerId, targetFqn + "#<init>");
                    graph.addMethodCall(callerId, targetFqn);
                }
                break;
            }
            case METHOD_CALL: {
                String hint = ref.getTargetClassHint();
                String methodName = ref.getTargetMethodName();
                if (hint == null || hint.isEmpty()) {
                    // 1. Same class method call
                    graph.addMethodCall(callerId, callerFqn + "#" + methodName);

                    // 2. Companion object method called unqualified from enclosing class
                    for (IrClass comp : companionObjectsByOwner.getOrDefault(callerFqn, Collections.emptyList())) {
                        Map<String, MethodNode> compMethods = graph.declaredMethods.get(comp.getFullyQualifiedName());
                        if (compMethods != null && compMethods.containsKey(methodName)) {
                            graph.addMethodCall(callerId, comp.getFullyQualifiedName() + "#" + methodName);
                        }
                    }

                    // 3. Enclosing class method called from inside companion object
                    if (callerClass.getEnclosingClassFqn() != null) {
                        graph.addMethodCall(callerId, callerClass.getEnclosingClassFqn() + "#" + methodName);
                    }

                    // 4. Top-level Kotlin functions in the same package or explicitly imported
                    for (IrClass facade : topLevelFacades) {
                        boolean samePkg = Objects.equals(facade.getPackageName(), callerClass.getPackageName());
                        String importedFnFqn = facade.getPackageName().isEmpty()
                                ? methodName
                                : facade.getPackageName() + "." + methodName;
                        boolean explicitlyImported = callerClass.getImports().contains(importedFnFqn);
                        if (samePkg || explicitlyImported) {
                            Map<String, MethodNode> facadeMethods = graph.declaredMethods.get(facade.getFullyQualifiedName());
                            if (facadeMethods != null && facadeMethods.containsKey(methodName)) {
                                graph.addClassEdge(callerFqn, facade.getFullyQualifiedName());
                                graph.addMethodCall(callerId, facade.getFullyQualifiedName() + "#" + methodName);
                            }
                        }
                    }
                } else {
                    String targetFqn = irProject.resolveClassFqn(hint, callerClass);
                    if (targetFqn != null) {
                        graph.addClassEdge(callerFqn, targetFqn);
                        graph.addMethodCall(callerId, targetFqn + "#" + methodName);
                        graph.addMethodCall(callerId, targetFqn);

                        // Also resolve Kotlin companion method invocations like `MyClass.create()`
                        for (IrClass comp : companionObjectsByOwner.getOrDefault(targetFqn, Collections.emptyList())) {
                            Map<String, MethodNode> compMethods = graph.declaredMethods.get(comp.getFullyQualifiedName());
                            if (compMethods != null && compMethods.containsKey(methodName)) {
                                graph.addClassEdge(callerFqn, comp.getFullyQualifiedName());
                                graph.addMethodCall(callerId, comp.getFullyQualifiedName() + "#" + methodName);
                            }
                        }
                    }
                }
                break;
            }
        }
    }

    private void executeBfsReachability(CallGraph graph,
                                        Map<String, List<IrClass>> companionObjectsByOwner,
                                        Map<String, List<IrClass>> nestedObjectsByOwner) {
        Queue<String> queue = new ArrayDeque<>();

        // Seed root classes and root methods
        for (String rootClass : graph.rootClasses) {
            markClassReachable(graph, rootClass, List.of("Root:Entry/Annotation -> " + rootClass),
                    queue, companionObjectsByOwner, nestedObjectsByOwner);
        }

        for (String rootMethod : graph.rootMethods) {
            if (graph.reachableMethods.add(rootMethod)) {
                graph.reachabilityPaths.putIfAbsent(rootMethod, List.of("Root:Lifecycle/Callback -> " + rootMethod));
                queue.add(rootMethod);
            }
        }

        // Fixpoint BFS over both method call edges and class dependency edges
        boolean progress = true;
        while (progress) {
            progress = false;

            while (!queue.isEmpty()) {
                String current = queue.poll();
                List<String> currentPath = graph.reachabilityPaths.getOrDefault(current, List.of(current));

                Set<String> calleeTargets = graph.methodCallEdges.get(current);
                if (calleeTargets == null) continue;

                for (String target : calleeTargets) {
                    if (target.contains("#")) {
                        int hash = target.indexOf('#');
                        String targetClass = target.substring(0, hash);
                        String targetMethod = target.substring(hash + 1);

                        if (graph.declaredClasses.contains(targetClass)) {
                            List<String> classPath = new ArrayList<>(currentPath);
                            classPath.add("Class:" + targetClass);
                            if (markClassReachable(graph, targetClass, classPath, queue,
                                    companionObjectsByOwner, nestedObjectsByOwner)) {
                                progress = true;
                            }
                        }

                        if (!graph.reachableMethods.contains(target)) {
                            Map<String, MethodNode> classMethods = graph.declaredMethods.get(targetClass);
                            if (classMethods != null && classMethods.containsKey(targetMethod)) {
                                graph.reachableMethods.add(target);
                                List<String> p = new ArrayList<>(currentPath);
                                p.add(target);
                                graph.reachabilityPaths.put(target, p);
                                queue.add(target);
                                progress = true;
                            }
                        }
                    } else if (graph.declaredClasses.contains(target)) {
                        List<String> classPath = new ArrayList<>(currentPath);
                        classPath.add("Class:" + target);
                        if (markClassReachable(graph, target, classPath, queue,
                                companionObjectsByOwner, nestedObjectsByOwner)) {
                            progress = true;
                        }
                    }
                }
            }

            // Propagate class-level direct edges (inheritance / property initializers)
            for (String reachedClass : new ArrayList<>(graph.reachableClasses)) {
                Set<String> dependencies = graph.classEdges.get(reachedClass);
                if (dependencies == null) continue;
                for (String dep : dependencies) {
                    for (String declared : graph.declaredClasses) {
                        if (declared.equals(dep) || declared.endsWith("." + dep)) {
                            if (!graph.reachableClasses.contains(declared)) {
                                List<String> path = new ArrayList<>(
                                        graph.reachabilityPaths.getOrDefault(reachedClass, List.of(reachedClass)));
                                path.add("Dep:" + declared);
                                if (markClassReachable(graph, declared, path, queue,
                                        companionObjectsByOwner, nestedObjectsByOwner)) {
                                    progress = true;
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Marks a class reachable and activates all its protected framework/lifecycle/override/init
     * methods as well as any nested {@code companion object} or {@code object} declarations.
     */
    private boolean markClassReachable(CallGraph graph, String classFqn, List<String> path,
                                       Queue<String> queue,
                                       Map<String, List<IrClass>> companionObjectsByOwner,
                                       Map<String, List<IrClass>> nestedObjectsByOwner) {
        if (!graph.declaredClasses.contains(classFqn)) {
            return false;
        }
        boolean newlyAdded = graph.reachableClasses.add(classFqn);
        if (newlyAdded) {
            graph.reachabilityPaths.putIfAbsent(classFqn, path);
        }

        // If this is a companion object or nested object, its enclosing class is also live
        IrClass irClass = graph.irClasses.get(classFqn);
        if (newlyAdded && irClass != null && irClass.getEnclosingClassFqn() != null) {
            List<String> ownerPath = new ArrayList<>(path);
            ownerPath.add("Owner:" + irClass.getEnclosingClassFqn());
            markClassReachable(graph, irClass.getEnclosingClassFqn(), ownerPath, queue,
                    companionObjectsByOwner, nestedObjectsByOwner);
        }

        // Activate protected methods of this live class (lifecycle, @Override, Room, @Composable, suspend, <init>)
        Map<String, MethodNode> methods = graph.declaredMethods.get(classFqn);
        if (methods != null) {
            for (MethodNode mn : methods.values()) {
                boolean shouldActivate = mn.isLifecycle()
                        || mn.isOverridden()
                        || mn.isRoomMethod()
                        || mn.isXmlCallback()
                        || mn.isComposable()
                        || mn.isSuspend()
                        || "<init>".equals(mn.getMethodName())
                        || (irClass != null && irClass.isDataClass());
                if (shouldActivate && graph.reachableMethods.add(mn.getFullId())) {
                    List<String> mp = new ArrayList<>(path);
                    mp.add(mn.getFullId());
                    graph.reachabilityPaths.putIfAbsent(mn.getFullId(), mp);
                    queue.add(mn.getFullId());
                }
            }
        }

        // Activate companion objects and nested object singletons declared inside this live class
        if (newlyAdded) {
            for (IrClass comp : companionObjectsByOwner.getOrDefault(classFqn, Collections.emptyList())) {
                List<String> compPath = new ArrayList<>(path);
                compPath.add("Companion:" + comp.getFullyQualifiedName());
                markClassReachable(graph, comp.getFullyQualifiedName(), compPath, queue,
                        companionObjectsByOwner, nestedObjectsByOwner);
            }
            for (IrClass nestedObj : nestedObjectsByOwner.getOrDefault(classFqn, Collections.emptyList())) {
                List<String> objPath = new ArrayList<>(path);
                objPath.add("Object:" + nestedObj.getFullyQualifiedName());
                markClassReachable(graph, nestedObj.getFullyQualifiedName(), objPath, queue,
                        companionObjectsByOwner, nestedObjectsByOwner);
            }
        }

        return newlyAdded;
    }
}
