package com.realr8.frontend;

import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.ir.IrClass;
import com.realr8.ir.IrMethod;
import com.realr8.ir.SourceLanguage;
import org.jetbrains.kotlin.cli.common.CLIConfigurationKeys;
import org.jetbrains.kotlin.cli.common.messages.MessageCollector;
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles;
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment;
import org.jetbrains.kotlin.com.intellij.openapi.Disposable;
import org.jetbrains.kotlin.com.intellij.openapi.project.Project;
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer;
import org.jetbrains.kotlin.com.intellij.psi.PsiElement;
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement;
import org.jetbrains.kotlin.com.intellij.psi.PsiFile;
import org.jetbrains.kotlin.com.intellij.psi.PsiFileFactory;
import org.jetbrains.kotlin.com.intellij.psi.PsiManager;
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.kotlin.com.intellij.testFramework.LightVirtualFile;
import org.jetbrains.kotlin.config.CompilerConfiguration;
import org.jetbrains.kotlin.idea.KotlinFileType;
import org.jetbrains.kotlin.lexer.KtTokens;
import org.jetbrains.kotlin.name.FqName;
import org.jetbrains.kotlin.psi.*;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Step 1c: Kotlin PSI Front-End Loader.
 * <p>
 * Scans both {@code app/src/main/java} and {@code app/src/main/kotlin} (as well as any
 * sub-directories under the project root) for {@code .kt} files, parses them into JetBrains
 * {@link KtFile} PSI trees via {@link KotlinCoreEnvironment} + {@link PsiManager}, and
 * extracts language-neutral {@link IrClass}/{@link IrMethod} nodes into the Unified IR.
 * <p>
 * Implements {@link AutoCloseable} to guarantee deterministic disposal of the underlying
 * IntelliJ {@link Disposable} so JVM processes and JUnit tests exit cleanly without thread leaks.
 */
public class KotlinProjectLoader implements AutoCloseable {

    // Common Android lifecycle & callback method names invoked reflectively by the OS framework
    private static final Set<String> ANDROID_LIFECYCLE_METHODS = Set.of(
            "onCreate", "onStart", "onResume", "onPause", "onStop", "onDestroy", "onRestart",
            "onSaveInstanceState", "onRestoreInstanceState", "onActivityResult", "onRequestPermissionsResult",
            "onStartCommand", "onBind", "onUnbind", "onRebind",
            "onReceive",
            "query", "insert", "update", "delete", "getType", "call",
            "onAttachedToWindow", "onDetachedFromWindow", "onDraw", "onMeasure", "onLayout",
            "onNotificationPosted", "onNotificationRemoved", "onBindViewHolder", "onCreateViewHolder",
            "onSensorChanged", "onAccuracyChanged", "onTouchEvent", "onScroll", "getView"
    );

    private static final Set<String> ROOM_METHOD_ANNOTATIONS = Set.of("Query", "Insert", "Update", "Delete");

    /**
     * In-memory representation of a loaded Kotlin source file and its PSI tree.
     * Normalizes line endings to {@code \n} in {@code currentContent} so character offsets
     * returned by Kotlin PSI {@code TextRange}s always align 1:1 with string indices.
     */
    public static class KotlinSourceUnit {
        private final File file;
        private final Path relativePath;
        private final String originalContent;
        private final long originalByteSize;
        private final int originalLoc;
        private final List<String> declaredClassFqns = new ArrayList<>();

        private String currentContent;
        private KtFile ktFile;

        public KotlinSourceUnit(File file, Path relativePath, KtFile ktFile, String rawOriginalContent, String normalizedContent) {
            this.file = file;
            this.relativePath = relativePath;
            this.ktFile = ktFile;
            this.originalContent = rawOriginalContent;
            this.currentContent = normalizedContent;
            this.originalByteSize = rawOriginalContent.getBytes(StandardCharsets.UTF_8).length;
            this.originalLoc = calculateLoc(rawOriginalContent);
        }

        public File getFile() {
            return file;
        }

        public Path getRelativePath() {
            return relativePath;
        }

        public String getOriginalContent() {
            return originalContent;
        }

        public long getOriginalByteSize() {
            return originalByteSize;
        }

        public int getOriginalLoc() {
            return originalLoc;
        }

        public String getCurrentContent() {
            return currentContent;
        }

        public KtFile getKtFile() {
            return ktFile;
        }

        public void updateContent(String newNormalizedContent, KtFile newKtFile) {
            this.currentContent = newNormalizedContent;
            this.ktFile = newKtFile;
        }

        public List<String> getDeclaredClassFqns() {
            return Collections.unmodifiableList(declaredClassFqns);
        }

        public void addDeclaredClassFqn(String fqn) {
            if (!declaredClassFqns.contains(fqn)) {
                declaredClassFqns.add(fqn);
            }
        }

        public String getPrimaryFullyQualifiedName() {
            if (!declaredClassFqns.isEmpty()) {
                return declaredClassFqns.get(0);
            }
            String pkg = ktFile != null ? normalizePackage(ktFile.getPackageFqName()) : "";
            String facade = computeFacadeSimpleName(file.getName(), ktFile);
            return pkg.isEmpty() ? facade : pkg + "." + facade;
        }

        /**
         * Computes the 1-based line number for a character offset in {@code currentContent}.
         */
        public int getLineNumber(int offset) {
            if (currentContent == null || offset <= 0) return 1;
            int bound = Math.min(offset, currentContent.length());
            int line = 1;
            for (int i = 0; i < bound; i++) {
                if (currentContent.charAt(i) == '\n') {
                    line++;
                }
            }
            return line;
        }

        public static int calculateLoc(String content) {
            if (content == null || content.trim().isEmpty()) return 0;
            String[] lines = content.split("\r\n|\r|\n");
            int count = 0;
            for (String line : lines) {
                if (!line.trim().isEmpty()) {
                    count++;
                }
            }
            return count;
        }
    }

    private Disposable disposable;
    private KotlinCoreEnvironment environment;
    private boolean disposed = false;

    public KotlinProjectLoader() {
        // Environment is initialized lazily when parsing Kotlin sources so pure-Java runs stay fast
    }

    private synchronized void ensureInitialized() {
        if (disposed) {
            throw new IllegalStateException("KotlinProjectLoader has already been disposed.");
        }
        if (environment != null) {
            return;
        }
        // Prevent IntelliJ platform from spawning Windows native FS watchers or AWT toolkits
        System.setProperty("idea.use.native.fs.for.win", "false");
        System.setProperty("java.awt.headless", "true");

        this.disposable = Disposer.newDisposable("RealR8KotlinPsiEnv");
        CompilerConfiguration config = new CompilerConfiguration();
        config.put(CLIConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.Companion.getNONE());
        this.environment = KotlinCoreEnvironment.createForProduction(
                disposable,
                config,
                EnvironmentConfigFiles.JVM_CONFIG_FILES
        );
    }

    /**
     * Parses a Kotlin source string into a {@link KtFile} PSI tree using {@link PsiManager}
     * backed by an in-memory {@link LightVirtualFile}.
     */
    public KtFile parseText(String fileName, String content) {
        ensureInitialized();
        String normalized = normalizeLineEndings(content);
        Project project = environment.getProject();
        LightVirtualFile virtualFile = new LightVirtualFile(fileName, KotlinFileType.INSTANCE, normalized);
        PsiFile psiFile = PsiManager.getInstance(project).findFile(virtualFile);
        if (psiFile instanceof KtFile) {
            return (KtFile) psiFile;
        }
        // Fallback via PsiFileFactory
        PsiFile fallback = PsiFileFactory.getInstance(project)
                .createFileFromText(fileName, KotlinFileType.INSTANCE, normalized);
        if (fallback instanceof KtFile) {
            return (KtFile) fallback;
        }
        throw new IllegalStateException("Failed to parse Kotlin PSI for file: " + fileName);
    }

    /**
     * Returns all {@link PsiErrorElement} syntax errors present in the parsed {@link KtFile}.
     */
    public List<PsiErrorElement> findSyntaxErrors(KtFile ktFile) {
        if (ktFile == null) return Collections.emptyList();
        return new ArrayList<>(PsiTreeUtil.findChildrenOfType(ktFile, PsiErrorElement.class));
    }

    /**
     * Returns true if the given {@link KtFile} has zero PSI syntax errors.
     */
    public boolean isSyntacticallyValid(KtFile ktFile) {
        return findSyntaxErrors(ktFile).isEmpty();
    }

    /**
     * Scans the project directory (explicitly checking {@code app/src/main/java} and
     * {@code app/src/main/kotlin} as well as general source subtrees) and loads all {@code .kt} files.
     */
    public List<KotlinSourceUnit> loadProject(File projectRoot) throws IOException {
        List<KotlinSourceUnit> units = new ArrayList<>();
        if (projectRoot == null || !projectRoot.exists() || !projectRoot.isDirectory()) {
            return units;
        }

        Path rootPath = projectRoot.toPath().toAbsolutePath().normalize();
        Set<Path> seenCanonicalPaths = new LinkedHashSet<>();
        List<File> ktFiles = new ArrayList<>();

        // Priority scan of standard Android Kotlin/Java source roots
        File appJavaDir = new File(projectRoot, "app/src/main/java");
        File appKotlinDir = new File(projectRoot, "app/src/main/kotlin");
        if (appJavaDir.isDirectory()) {
            findKotlinFilesRecursive(appJavaDir, ktFiles, seenCanonicalPaths);
        }
        if (appKotlinDir.isDirectory()) {
            findKotlinFilesRecursive(appKotlinDir, ktFiles, seenCanonicalPaths);
        }

        // General recursive fallback for non-standard layouts (deduplicated)
        findKotlinFilesRecursive(projectRoot, ktFiles, seenCanonicalPaths);

        for (File ktFileOnDisk : ktFiles) {
            Path filePath = ktFileOnDisk.toPath().toAbsolutePath().normalize();
            Path relativePath;
            try {
                relativePath = rootPath.relativize(filePath);
            } catch (IllegalArgumentException e) {
                relativePath = filePath.getFileName();
            }

            String rawContent = Files.readString(filePath, StandardCharsets.UTF_8);
            String normalizedContent = normalizeLineEndings(rawContent);
            KtFile ktPsi = parseText(ktFileOnDisk.getName(), normalizedContent);

            List<PsiErrorElement> errors = findSyntaxErrors(ktPsi);
            if (!errors.isEmpty()) {
                System.err.println("[KotlinProjectLoader] Syntax warning in " + relativePath + ": "
                        + errors.get(0).getErrorDescription());
            }

            units.add(new KotlinSourceUnit(ktFileOnDisk, relativePath, ktPsi, rawContent, normalizedContent));
        }

        return units;
    }

    private void findKotlinFilesRecursive(File dir, List<File> results, Set<Path> seen) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File f : files) {
            if (f.isDirectory()) {
                String name = f.getName();
                if (!name.equals(".git") && !name.equals("build") && !name.equals("target") && !name.equals(".gradle")) {
                    findKotlinFilesRecursive(f, results, seen);
                }
            } else if (f.isFile() && f.getName().toLowerCase().endsWith(".kt")) {
                Path normalized = f.toPath().toAbsolutePath().normalize();
                if (seen.add(normalized)) {
                    results.add(f);
                }
            }
        }
    }

    /**
     * Extracts language-neutral {@link IrClass} and {@link IrMethod} nodes from all loaded Kotlin PSI files.
     */
    public List<IrClass> extractIrClasses(List<KotlinSourceUnit> units, XmlMetadata xmlMetadata) {
        List<IrClass> irClasses = new ArrayList<>();
        Set<String> onClickCallbacks = xmlMetadata != null ? xmlMetadata.getOnClickCallbacks() : Collections.emptySet();

        for (KotlinSourceUnit unit : units) {
            KtFile ktFile = unit.getKtFile();
            if (ktFile == null) continue;

            String pkg = normalizePackage(ktFile.getPackageFqName());
            List<String> fileImports = new ArrayList<>();
            for (KtImportDirective imp : ktFile.getImportDirectives()) {
                FqName fqName = imp.getImportedFqName();
                if (fqName != null && !imp.isAllUnder()) {
                    fileImports.add(fqName.asString());
                }
            }

            List<KtNamedFunction> topLevelFunctions = new ArrayList<>();
            List<KtProperty> topLevelProperties = new ArrayList<>();

            for (KtDeclaration decl : ktFile.getDeclarations()) {
                if (decl instanceof KtClass) {
                    extractClassOrObject((KtClass) decl, pkg, null, unit, fileImports, onClickCallbacks, irClasses);
                } else if (decl instanceof KtObjectDeclaration) {
                    extractClassOrObject((KtObjectDeclaration) decl, pkg, null, unit, fileImports, onClickCallbacks, irClasses);
                } else if (decl instanceof KtNamedFunction) {
                    topLevelFunctions.add((KtNamedFunction) decl);
                } else if (decl instanceof KtProperty) {
                    topLevelProperties.add((KtProperty) decl);
                }
            }

            // Group top-level functions / properties into Kotlin's synthetic <FileName>Kt facade class
            if (!topLevelFunctions.isEmpty() || (!topLevelProperties.isEmpty() && unit.getDeclaredClassFqns().isEmpty())) {
                String facadeSimple = computeFacadeSimpleName(unit.getFile().getName(), ktFile);
                String facadeFqn = pkg.isEmpty() ? facadeSimple : pkg + "." + facadeSimple;
                IrClass facadeClass = new IrClass(facadeFqn, facadeSimple, SourceLanguage.KOTLIN, unit.getRelativePath());
                facadeClass.setTopLevelFacade(true);
                for (String imp : fileImports) {
                    facadeClass.addImport(imp);
                }

                Map<String, String> topPropTypes = new HashMap<>();
                for (KtProperty prop : topLevelProperties) {
                    recordPropertyType(prop, topPropTypes);
                    if (prop.getInitializer() != null) {
                        IrMethod dummy = new IrMethod("<clinit>", facadeFqn, "", SourceLanguage.KOTLIN, 0);
                        scanKotlinInvocations(prop.getInitializer(), topPropTypes, dummy);
                        for (IrMethod.CallReference ref : dummy.getOutgoingReferences()) {
                            facadeClass.addClassLevelReference(ref);
                        }
                    }
                }

                for (KtNamedFunction fn : topLevelFunctions) {
                    IrMethod irMethod = buildIrMethod(fn, facadeFqn, false, unit, topPropTypes, onClickCallbacks);
                    facadeClass.addMethod(irMethod);
                }

                unit.addDeclaredClassFqn(facadeFqn);
                irClasses.add(facadeClass);
            }
        }

        return irClasses;
    }

    private void extractClassOrObject(KtClassOrObject decl, String pkg, String enclosingClassFqn,
                                      KotlinSourceUnit unit, List<String> fileImports,
                                      Set<String> onClickCallbacks, List<IrClass> irClasses) {
        boolean isCompanion = (decl instanceof KtObjectDeclaration) && ((KtObjectDeclaration) decl).isCompanion();
        String simpleName = decl.getName();
        if (simpleName == null || simpleName.isEmpty()) {
            simpleName = isCompanion ? "Companion" : "AnonymousObject";
        }

        String fqn;
        if (enclosingClassFqn != null && !enclosingClassFqn.isEmpty()) {
            fqn = enclosingClassFqn + "." + simpleName;
        } else {
            fqn = pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
        }

        IrClass irClass = new IrClass(fqn, simpleName, SourceLanguage.KOTLIN, unit.getRelativePath());
        irClass.setEnclosingClassFqn(enclosingClassFqn);
        for (String imp : fileImports) {
            irClass.addImport(imp);
        }

        if (decl instanceof KtClass) {
            KtClass ktClass = (KtClass) decl;
            irClass.setDataClass(ktClass.isData());
            irClass.setInterface(ktClass.isInterface());
        } else if (decl instanceof KtObjectDeclaration) {
            irClass.setObject(true);
            irClass.setCompanionObject(isCompanion);
        }

        // Annotations
        for (KtAnnotationEntry entry : decl.getAnnotationEntries()) {
            String annName = extractAnnotationSimpleName(entry);
            if (annName != null) {
                irClass.addAnnotation(annName);
            }
        }

        // Supertypes
        for (KtSuperTypeListEntry superEntry : decl.getSuperTypeListEntries()) {
            String superType = extractSupertypeName(superEntry);
            if (superType != null && !superType.isEmpty()) {
                irClass.addSupertype(superType);
            }
        }

        // Collect property & primary constructor parameter types for receiver inference
        Map<String, String> memberTypes = new HashMap<>();
        for (KtParameter param : decl.getPrimaryConstructorParameters()) {
            if (param.getName() != null && param.getTypeReference() != null) {
                memberTypes.put(param.getName(), cleanTypeName(param.getTypeReference().getText()));
            }
        }

        // Primary constructor + init blocks -> synthetic <init> method
        int initLine = unit.getLineNumber(decl.getTextRange().getStartOffset());
        IrMethod initMethod = new IrMethod("<init>", fqn, "constructor()", SourceLanguage.KOTLIN, initLine);
        initMethod.setConstructor(true);
        if (decl.getPrimaryConstructor() != null) {
            scanKotlinInvocations(decl.getPrimaryConstructor(), memberTypes, initMethod);
        }

        // Supertype constructor delegate expressions (e.g., class MyView(ctx: Context) : BaseView(ctx))
        for (KtSuperTypeListEntry superEntry : decl.getSuperTypeListEntries()) {
            if (superEntry instanceof KtSuperTypeCallEntry) {
                scanKotlinInvocations(superEntry, memberTypes, initMethod);
            }
        }

        KtClassBody body = decl.getBody();
        if (body != null) {
            // First pass: collect property types
            for (KtDeclaration member : body.getDeclarations()) {
                if (member instanceof KtProperty) {
                    recordPropertyType((KtProperty) member, memberTypes);
                }
            }

            // Scan anonymous initializers (`init { ... }`)
            for (KtAnonymousInitializer initializer : body.getAnonymousInitializers()) {
                scanKotlinInvocations(initializer, memberTypes, initMethod);
            }

            // Scan property initializers
            for (KtDeclaration member : body.getDeclarations()) {
                if (member instanceof KtProperty) {
                    KtProperty prop = (KtProperty) member;
                    if (prop.getInitializer() != null) {
                        scanKotlinInvocations(prop.getInitializer(), memberTypes, initMethod);
                        IrMethod dummy = new IrMethod("<clinit>", fqn, "", SourceLanguage.KOTLIN, 0);
                        scanKotlinInvocations(prop.getInitializer(), memberTypes, dummy);
                        for (IrMethod.CallReference ref : dummy.getOutgoingReferences()) {
                            irClass.addClassLevelReference(ref);
                        }
                    }
                }
            }

            // Secondary constructors
            for (KtSecondaryConstructor sc : decl.getSecondaryConstructors()) {
                Map<String, String> ctorTypes = new HashMap<>(memberTypes);
                for (KtParameter p : sc.getValueParameters()) {
                    if (p.getName() != null && p.getTypeReference() != null) {
                        ctorTypes.put(p.getName(), cleanTypeName(p.getTypeReference().getText()));
                    }
                }
                scanKotlinInvocations(sc, ctorTypes, initMethod);
            }

            // Functions and nested classes/objects
            for (KtDeclaration member : body.getDeclarations()) {
                if (member instanceof KtNamedFunction) {
                    KtNamedFunction fn = (KtNamedFunction) member;
                    IrMethod irMethod = buildIrMethod(fn, fqn, isCompanion, unit, memberTypes, onClickCallbacks);
                    irClass.addMethod(irMethod);
                } else if (member instanceof KtClass) {
                    extractClassOrObject((KtClass) member, pkg, fqn, unit, fileImports, onClickCallbacks, irClasses);
                } else if (member instanceof KtObjectDeclaration) {
                    extractClassOrObject((KtObjectDeclaration) member, pkg, fqn, unit, fileImports, onClickCallbacks, irClasses);
                }
            }
        }

        irClass.addMethod(initMethod);

        // Only top-level / named classes count toward file-level liveness (companion objects track their enclosing class)
        if (!isCompanion) {
            unit.addDeclaredClassFqn(fqn);
        }
        irClasses.add(irClass);
    }

    private IrMethod buildIrMethod(KtNamedFunction fn, String owningClassFqn, boolean isCompanionMember,
                                   KotlinSourceUnit unit, Map<String, String> baseTypes,
                                   Set<String> onClickCallbacks) {
        String name = fn.getName() != null ? fn.getName() : "<anonymous>";
        int line = unit.getLineNumber(fn.getTextRange().getStartOffset());
        String sig = "fun " + name + "(" + buildParamSignature(fn) + ")";

        IrMethod irMethod = new IrMethod(name, owningClassFqn, sig, SourceLanguage.KOTLIN, line);
        irMethod.setCompanionMember(isCompanionMember);
        irMethod.setOverride(fn.hasModifier(KtTokens.OVERRIDE_KEYWORD));
        irMethod.setSuspend(fn.hasModifier(KtTokens.SUSPEND_KEYWORD));
        irMethod.setLifecycle(ANDROID_LIFECYCLE_METHODS.contains(name));
        irMethod.setXmlCallback(onClickCallbacks.contains(name));

        for (KtAnnotationEntry entry : fn.getAnnotationEntries()) {
            String ann = extractAnnotationSimpleName(entry);
            if (ann != null) {
                irMethod.addAnnotation(ann);
                if (ROOM_METHOD_ANNOTATIONS.contains(ann)) {
                    irMethod.setRoomMethod(true);
                }
                if ("Composable".equals(ann)) {
                    irMethod.setComposable(true);
                }
            }
        }

        Map<String, String> scopeTypes = new HashMap<>(baseTypes);
        for (KtParameter param : fn.getValueParameters()) {
            if (param.getName() != null && param.getTypeReference() != null) {
                scopeTypes.put(param.getName(), cleanTypeName(param.getTypeReference().getText()));
            }
        }

        if (fn.getBodyExpression() != null) {
            scanKotlinInvocations(fn.getBodyExpression(), scopeTypes, irMethod);
        }
        return irMethod;
    }

    private void scanKotlinInvocations(PsiElement container, Map<String, String> baseTypes, IrMethod targetMethod) {
        Map<String, String> varTypes = new HashMap<>(baseTypes);

        // Pre-pass: infer local property types (explicit type annotations + constructor call initializers)
        for (KtProperty prop : PsiTreeUtil.findChildrenOfType(container, KtProperty.class)) {
            recordPropertyType(prop, varTypes);
        }

        // 1. Class literals: e.g. DetailActivity::class or DetailActivity::class.java
        for (KtClassLiteralExpression classLit : PsiTreeUtil.findChildrenOfType(container, KtClassLiteralExpression.class)) {
            KtExpression recv = classLit.getReceiverExpression();
            if (recv != null) {
                targetMethod.addClassReference(cleanTypeName(recv.getText()));
            }
        }

        // 2. Dot-qualified expressions: e.g. JavaHelper.compute(), KotlinSingleton.log(), repo.save()
        Set<KtCallExpression> handledQualifiedCalls = Collections.newSetFromMap(new IdentityHashMap<>());
        for (KtDotQualifiedExpression dotExpr : PsiTreeUtil.findChildrenOfType(container, KtDotQualifiedExpression.class)) {
            KtExpression receiver = dotExpr.getReceiverExpression();
            KtExpression selector = dotExpr.getSelectorExpression();
            if (receiver == null || selector == null) continue;

            String receiverText = receiver.getText().trim();
            if (receiverText.endsWith(".Companion")) {
                receiverText = receiverText.substring(0, receiverText.length() - ".Companion".length());
            } else if (receiverText.endsWith(".INSTANCE")) {
                receiverText = receiverText.substring(0, receiverText.length() - ".INSTANCE".length());
            }

            if (selector instanceof KtCallExpression) {
                KtCallExpression call = (KtCallExpression) selector;
                handledQualifiedCalls.add(call);
                KtExpression callee = call.getCalleeExpression();
                if (callee != null) {
                    String methodName = callee.getText().trim();
                    if ("this".equals(receiverText) || "super".equals(receiverText)) {
                        targetMethod.addMethodCall("", methodName);
                    } else {
                        String resolvedReceiver = varTypes.getOrDefault(receiverText, receiverText);
                        targetMethod.addMethodCall(resolvedReceiver, methodName);
                        if (!resolvedReceiver.isEmpty() && Character.isUpperCase(resolvedReceiver.charAt(0))) {
                            targetMethod.addClassReference(resolvedReceiver);
                        }
                    }
                }
            } else if (selector instanceof KtNameReferenceExpression) {
                // Property / constant access on a class or object (e.g. AppConfig.TIMEOUT)
                if (!receiverText.isEmpty() && Character.isUpperCase(receiverText.charAt(0)) && !(receiver instanceof KtClassLiteralExpression)) {
                    targetMethod.addClassReference(receiverText);
                }
            }
        }

        // 3. Safe-qualified expressions: e.g. helper?.process()
        for (KtSafeQualifiedExpression safeExpr : PsiTreeUtil.findChildrenOfType(container, KtSafeQualifiedExpression.class)) {
            KtExpression receiver = safeExpr.getReceiverExpression();
            KtExpression selector = safeExpr.getSelectorExpression();
            if (receiver != null && selector instanceof KtCallExpression) {
                KtCallExpression call = (KtCallExpression) selector;
                handledQualifiedCalls.add(call);
                KtExpression callee = call.getCalleeExpression();
                if (callee != null) {
                    String receiverText = receiver.getText().trim();
                    String resolvedReceiver = varTypes.getOrDefault(receiverText, receiverText);
                    targetMethod.addMethodCall(resolvedReceiver, callee.getText().trim());
                }
            }
        }

        // 4. Unqualified call expressions (same-class methods, top-level functions, or Kotlin constructor calls)
        for (KtCallExpression call : PsiTreeUtil.findChildrenOfType(container, KtCallExpression.class)) {
            if (handledQualifiedCalls.contains(call)) continue;
            KtExpression callee = call.getCalleeExpression();
            if (callee == null) continue;
            String calleeName = callee.getText().trim();
            if (calleeName.isEmpty()) continue;

            targetMethod.addMethodCall("", calleeName);
            // In Kotlin, constructor invocations omit `new`, e.g. `NotificationFilter("promo")` or `JavaBridge()`
            if (Character.isUpperCase(calleeName.charAt(0))) {
                targetMethod.addConstructorCall(calleeName);
            }
        }

        // 5. Explicit user type references (e.g. `val x: SomeClass`, `is SomeClass`, `as SomeClass`, generics `List<NotificationFilter>`)
        for (KtUserType userType : PsiTreeUtil.findChildrenOfType(container, KtUserType.class)) {
            String refName = userType.getReferencedName();
            if (refName != null && !refName.isEmpty() && Character.isUpperCase(refName.charAt(0))) {
                targetMethod.addClassReference(refName);
            }
        }
    }

    private void recordPropertyType(KtProperty prop, Map<String, String> typeMap) {
        String name = prop.getName();
        if (name == null || name.isEmpty()) return;
        if (prop.getTypeReference() != null) {
            typeMap.put(name, cleanTypeName(prop.getTypeReference().getText()));
            return;
        }
        KtExpression init = prop.getInitializer();
        if (init instanceof KtCallExpression) {
            KtExpression callee = ((KtCallExpression) init).getCalleeExpression();
            if (callee != null) {
                String calleeText = callee.getText().trim();
                if (!calleeText.isEmpty() && Character.isUpperCase(calleeText.charAt(0))) {
                    typeMap.put(name, calleeText);
                }
            }
        }
    }

    private static String extractAnnotationSimpleName(KtAnnotationEntry entry) {
        if (entry.getShortName() != null) {
            return entry.getShortName().asString();
        }
        if (entry.getTypeReference() != null) {
            String txt = entry.getTypeReference().getText().trim();
            int dot = txt.lastIndexOf('.');
            return dot != -1 ? txt.substring(dot + 1) : txt;
        }
        return null;
    }

    private static String extractSupertypeName(KtSuperTypeListEntry entry) {
        KtTypeReference typeRef = entry.getTypeReference();
        if (typeRef != null) {
            return cleanTypeName(typeRef.getText());
        }
        KtUserType userType = entry.getTypeAsUserType();
        if (userType != null && userType.getReferencedName() != null) {
            return userType.getReferencedName();
        }
        return null;
    }

    private static String buildParamSignature(KtNamedFunction fn) {
        List<String> parts = new ArrayList<>();
        for (KtParameter p : fn.getValueParameters()) {
            String t = p.getTypeReference() != null ? p.getTypeReference().getText() : "Any";
            parts.add(t);
        }
        return String.join(", ", parts);
    }

    public static String computeFacadeSimpleName(String fileName, KtFile ktFile) {
        if (ktFile != null) {
            for (KtAnnotationEntry fileAnn : ktFile.getAnnotationEntries()) {
                String annName = extractAnnotationSimpleName(fileAnn);
                if ("JvmName".equals(annName) && !fileAnn.getValueArguments().isEmpty()) {
                    KtExpression argExpr = fileAnn.getValueArguments().get(0).getArgumentExpression();
                    if (argExpr != null) {
                        String raw = argExpr.getText().trim();
                        if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2) {
                            return raw.substring(1, raw.length() - 1);
                        }
                    }
                }
            }
        }
        String base = fileName.endsWith(".kt") ? fileName.substring(0, fileName.length() - 3) : fileName;
        if (base.isEmpty()) return "FileKt";
        String capitalized = Character.toUpperCase(base.charAt(0)) + base.substring(1);
        return capitalized + "Kt";
    }

    private static String normalizePackage(FqName fqName) {
        if (fqName == null || fqName.isRoot()) return "";
        String str = fqName.asString();
        return "<root>".equals(str) ? "" : str;
    }

    private static String cleanTypeName(String raw) {
        if (raw == null) return "";
        String clean = raw.trim();
        int lt = clean.indexOf('<');
        if (lt != -1) clean = clean.substring(0, lt).trim();
        if (clean.endsWith("?")) clean = clean.substring(0, clean.length() - 1).trim();
        return clean;
    }

    public static String normalizeLineEndings(String text) {
        if (text == null) return "";
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }

    @Override
    public synchronized void close() {
        if (!disposed) {
            disposed = true;
            if (disposable != null) {
                Disposer.dispose(disposable);
                disposable = null;
            }
            environment = null;
        }
    }
}
