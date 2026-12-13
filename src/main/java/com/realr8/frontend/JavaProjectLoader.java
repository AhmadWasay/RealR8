package com.realr8.frontend;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.ir.IrClass;
import com.realr8.ir.IrMethod;
import com.realr8.ir.SourceLanguage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Step 1b: Java Project Loader.
 * <p>
 * Ingests Android Java source files from the file system into memory.
 * Constructs Abstract Syntax Trees (ASTs) using JavaParser for formal semantic analysis.
 * Preserves relative filesystem paths to guarantee non-destructive output generation.
 */
public class JavaProjectLoader {

    public static class SourceUnit {
        private final File file;
        private final Path relativePath;
        private final CompilationUnit compilationUnit;
        private final String originalContent;
        private final long originalByteSize;
        private final int originalLoc;

        public SourceUnit(File file, Path relativePath, CompilationUnit compilationUnit, String originalContent) {
            this.file = file;
            this.relativePath = relativePath;
            this.compilationUnit = compilationUnit;
            this.originalContent = originalContent;
            this.originalByteSize = originalContent.getBytes(StandardCharsets.UTF_8).length;
            this.originalLoc = calculateLoc(originalContent);
        }

        public File getFile() {
            return file;
        }

        public Path getRelativePath() {
            return relativePath;
        }

        public CompilationUnit getCompilationUnit() {
            return compilationUnit;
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

        public String getPrimaryClassName() {
            if (compilationUnit != null) {
                for (TypeDeclaration<?> type : compilationUnit.getTypes()) {
                    if (type instanceof ClassOrInterfaceDeclaration) {
                        return type.getNameAsString();
                    }
                }
            }
            return file.getName().replace(".java", "");
        }

        public String getPrimaryFullyQualifiedName() {
            String pkg = compilationUnit.getPackageDeclaration()
                    .map(pd -> pd.getNameAsString())
                    .orElse("");
            String className = getPrimaryClassName();
            return pkg.isEmpty() ? className : pkg + "." + className;
        }

        private static int calculateLoc(String content) {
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

    private final JavaParser javaParser;

    public JavaProjectLoader() {
        ParserConfiguration configuration = new ParserConfiguration();
        configuration.setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_11);
        configuration.setAttributeComments(true);
        this.javaParser = new JavaParser(configuration);
    }

    /**
     * Recursively traverses project directory and loads all .java files into AST CompilationUnits.
     */
    public List<SourceUnit> loadProject(File projectRoot) throws IOException {
        List<SourceUnit> units = new ArrayList<>();
        Path rootPath = projectRoot.toPath().toAbsolutePath().normalize();

        List<File> javaFiles = new ArrayList<>();
        findJavaFilesRecursive(projectRoot, javaFiles);

        for (File javaFile : javaFiles) {
            Path filePath = javaFile.toPath().toAbsolutePath().normalize();
            Path relativePath;
            try {
                relativePath = rootPath.relativize(filePath);
            } catch (IllegalArgumentException e) {
                relativePath = filePath.getFileName();
            }

            String content = Files.readString(filePath, StandardCharsets.UTF_8);
            ParseResult<CompilationUnit> parseResult = javaParser.parse(content);

            if (parseResult.isSuccessful() && parseResult.getResult().isPresent()) {
                CompilationUnit cu = parseResult.getResult().get();
                cu.setStorage(filePath);
                units.add(new SourceUnit(javaFile, relativePath, cu, content));
            } else {
                System.err.println("[JavaProjectLoader] Parse error in " + relativePath + ":");
                parseResult.getProblems().forEach(p -> System.err.println("  " + p.getMessage()));
            }
        }

        return units;
    }

    private void findJavaFilesRecursive(File dir, List<File> results) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                String name = f.getName();
                if (!name.equals(".git") && !name.equals("build") && !name.equals("target") && !name.equals(".gradle")) {
                    findJavaFilesRecursive(f, results);
                }
            } else if (f.isFile() && f.getName().toLowerCase().endsWith(".java")) {
                results.add(f);
            }
        }
    }

    // Common Android lifecycle and ContentProvider method names invoked reflectively by the OS framework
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
     * Adapter: Converts JavaParser CompilationUnits into language-neutral Unified IR nodes
     * ({@link IrClass} and {@link IrMethod}) for cross-language Call Graph analysis.
     */
    public List<IrClass> extractIrClasses(List<SourceUnit> units, XmlMetadata xmlMetadata) {
        List<IrClass> irClasses = new ArrayList<>();
        Set<String> onClickCallbacks = xmlMetadata != null ? xmlMetadata.getOnClickCallbacks() : Collections.emptySet();

        for (SourceUnit unit : units) {
            CompilationUnit cu = unit.getCompilationUnit();
            if (cu == null) continue;
            String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");

            List<String> fileImports = new ArrayList<>();
            for (ImportDeclaration imp : cu.getImports()) {
                if (!imp.isAsterisk()) {
                    fileImports.add(imp.getNameAsString());
                }
            }

            for (TypeDeclaration<?> type : cu.getTypes()) {
                if (type instanceof ClassOrInterfaceDeclaration) {
                    ClassOrInterfaceDeclaration cid = (ClassOrInterfaceDeclaration) type;
                    String simpleName = cid.getNameAsString();
                    String fqn = pkg.isEmpty() ? simpleName : pkg + "." + simpleName;

                    IrClass irClass = new IrClass(fqn, simpleName, SourceLanguage.JAVA, unit.getRelativePath());
                    irClass.setInterface(cid.isInterface());
                    for (String imp : fileImports) {
                        irClass.addImport(imp);
                    }
                    cid.getAnnotations().forEach(a -> irClass.addAnnotation(a.getNameAsString()));
                    cid.getExtendedTypes().forEach(ext -> irClass.addSupertype(ext.getNameAsString()));
                    cid.getImplementedTypes().forEach(impl -> irClass.addSupertype(impl.getNameAsString()));

                    // Collect field types for receiver type inference
                    Map<String, String> fieldTypes = new HashMap<>();
                    for (FieldDeclaration fd : cid.getFields()) {
                        for (VariableDeclarator vd : fd.getVariables()) {
                            fieldTypes.put(vd.getNameAsString(), stripGenerics(vd.getTypeAsString()));
                            vd.getInitializer().ifPresent(init -> {
                                IrMethod dummy = new IrMethod("<clinit>", fqn, "", SourceLanguage.JAVA, 0);
                                scanJavaInvocations(init, fieldTypes, dummy);
                                for (IrMethod.CallReference ref : dummy.getOutgoingReferences()) {
                                    irClass.addClassLevelReference(ref);
                                }
                            });
                        }
                    }

                    // Constructors
                    for (ConstructorDeclaration cd : cid.getConstructors()) {
                        int line = cd.getBegin().map(p -> p.line).orElse(0);
                        IrMethod irMethod = new IrMethod("<init>", fqn, cd.getDeclarationAsString(), SourceLanguage.JAVA, line);
                        irMethod.setConstructor(true);
                        Map<String, String> scopeTypes = new HashMap<>(fieldTypes);
                        cd.getParameters().forEach(p -> scopeTypes.put(p.getNameAsString(), stripGenerics(p.getTypeAsString())));
                        scanJavaInvocations(cd, scopeTypes, irMethod);
                        irClass.addMethod(irMethod);
                    }

                    // Methods
                    for (MethodDeclaration md : cid.getMethods()) {
                        int line = md.getBegin().map(p -> p.line).orElse(0);
                        String methodName = md.getNameAsString();
                        IrMethod irMethod = new IrMethod(methodName, fqn, md.getDeclarationAsString(), SourceLanguage.JAVA, line);

                        md.getAnnotations().forEach(a -> {
                            String aName = a.getNameAsString();
                            irMethod.addAnnotation(aName);
                            int dot = aName.lastIndexOf('.');
                            String simple = dot != -1 ? aName.substring(dot + 1) : aName;
                            if ("Override".equals(simple)) {
                                irMethod.setOverride(true);
                            }
                            if (ROOM_METHOD_ANNOTATIONS.contains(simple)) {
                                irMethod.setRoomMethod(true);
                            }
                            if ("Composable".equals(simple)) {
                                irMethod.setComposable(true);
                            }
                        });

                        irMethod.setLifecycle(ANDROID_LIFECYCLE_METHODS.contains(methodName));
                        irMethod.setXmlCallback(onClickCallbacks.contains(methodName));

                        Map<String, String> scopeTypes = new HashMap<>(fieldTypes);
                        md.getParameters().forEach(p -> scopeTypes.put(p.getNameAsString(), stripGenerics(p.getTypeAsString())));
                        scanJavaInvocations(md, scopeTypes, irMethod);
                        irClass.addMethod(irMethod);
                    }

                    irClasses.add(irClass);
                }
            }
        }
        return irClasses;
    }

    private void scanJavaInvocations(Node container, Map<String, String> baseTypes, IrMethod targetMethod) {
        Map<String, String> varTypes = new HashMap<>(baseTypes);
        container.findAll(VariableDeclarator.class).forEach(vd ->
                varTypes.put(vd.getNameAsString(), stripGenerics(vd.getTypeAsString()))
        );

        container.accept(new VoidVisitorAdapter<Void>() {
            @Override
            public void visit(MethodCallExpr n, Void arg) {
                super.visit(n, arg);
                String calledName = n.getNameAsString();
                if (n.getScope().isPresent()) {
                    String scopeStr = n.getScope().get().toString().trim();
                    if ("this".equals(scopeStr) || "super".equals(scopeStr)) {
                        targetMethod.addMethodCall("", calledName);
                    } else {
                        // Handle Kotlin interop calls like KotlinSingleton.INSTANCE.foo() or MyClass.Companion.create()
                        String cleanScope = scopeStr;
                        if (cleanScope.endsWith(".INSTANCE")) {
                            cleanScope = cleanScope.substring(0, cleanScope.length() - ".INSTANCE".length());
                        } else if (cleanScope.endsWith(".Companion")) {
                            cleanScope = cleanScope.substring(0, cleanScope.length() - ".Companion".length());
                        }
                        // Resolve local variable receiver type if known
                        String resolvedType = varTypes.getOrDefault(cleanScope, cleanScope);
                        targetMethod.addMethodCall(resolvedType, calledName);
                    }
                } else {
                    targetMethod.addMethodCall("", calledName);
                }
            }

            @Override
            public void visit(ObjectCreationExpr n, Void arg) {
                super.visit(n, arg);
                targetMethod.addConstructorCall(stripGenerics(n.getTypeAsString()));
            }

            @Override
            public void visit(ClassExpr n, Void arg) {
                super.visit(n, arg);
                targetMethod.addClassReference(stripGenerics(n.getType().asString()));
            }

            @Override
            public void visit(FieldAccessExpr n, Void arg) {
                super.visit(n, arg);
                // Catch Kotlin singleton access like KotlinSingleton.INSTANCE
                if ("INSTANCE".equals(n.getNameAsString()) || "Companion".equals(n.getNameAsString())) {
                    targetMethod.addClassReference(n.getScope().toString().trim());
                }
            }
        }, null);
    }

    private static String stripGenerics(String typeName) {
        if (typeName == null) return "";
        int lt = typeName.indexOf('<');
        return (lt != -1 ? typeName.substring(0, lt) : typeName).trim();
    }
}
