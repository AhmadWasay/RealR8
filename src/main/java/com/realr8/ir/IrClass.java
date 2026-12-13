package com.realr8.ir;

import java.nio.file.Path;
import java.util.*;

/**
 * Language-neutral class/object/facade representation in the RealR8 Unified IR.
 * <p>
 * Uniformly models Java classes/interfaces and Kotlin classes, data classes,
 * singleton objects, companion objects, and synthetic top-level FileNameKt facades.
 */
public class IrClass {

    private final String fullyQualifiedName;
    private final String simpleName;
    private final String packageName;
    private final SourceLanguage language;
    private final Path relativePath;

    private final Set<String> annotations = new LinkedHashSet<>();
    private final Set<String> supertypes = new LinkedHashSet<>();
    private final Set<String> imports = new LinkedHashSet<>();
    private final List<IrMethod> methods = new ArrayList<>();
    private final Set<IrMethod.CallReference> classLevelReferences = new LinkedHashSet<>();

    private boolean isDataClass;
    private boolean isObject;
    private boolean isCompanionObject;
    private boolean isTopLevelFacade;
    private boolean isInterface;
    private String enclosingClassFqn;

    public IrClass(String fullyQualifiedName, String simpleName, SourceLanguage language, Path relativePath) {
        this.fullyQualifiedName = fullyQualifiedName;
        this.simpleName = simpleName;
        int lastDot = fullyQualifiedName.lastIndexOf('.');
        this.packageName = lastDot != -1 ? fullyQualifiedName.substring(0, lastDot) : "";
        this.language = language;
        this.relativePath = relativePath;
    }

    public String getFullyQualifiedName() {
        return fullyQualifiedName;
    }

    public String getSimpleName() {
        return simpleName;
    }

    public String getPackageName() {
        return packageName;
    }

    public SourceLanguage getLanguage() {
        return language;
    }

    public Path getRelativePath() {
        return relativePath;
    }

    public Set<String> getAnnotations() {
        return Collections.unmodifiableSet(annotations);
    }

    public void addAnnotation(String annotationName) {
        if (annotationName != null && !annotationName.isEmpty()) {
            int lastDot = annotationName.lastIndexOf('.');
            String simple = lastDot != -1 ? annotationName.substring(lastDot + 1) : annotationName;
            annotations.add(simple);
        }
    }

    public boolean hasAnnotation(String simpleName) {
        return annotations.contains(simpleName);
    }

    public Set<String> getSupertypes() {
        return Collections.unmodifiableSet(supertypes);
    }

    public void addSupertype(String supertypeName) {
        if (supertypeName != null && !supertypeName.trim().isEmpty()) {
            supertypes.add(supertypeName.trim());
        }
    }

    public Set<String> getImports() {
        return Collections.unmodifiableSet(imports);
    }

    public void addImport(String importedFqn) {
        if (importedFqn != null && !importedFqn.trim().isEmpty()) {
            imports.add(importedFqn.trim());
        }
    }

    public List<IrMethod> getMethods() {
        return Collections.unmodifiableList(methods);
    }

    public void addMethod(IrMethod method) {
        methods.add(method);
    }

    public Set<IrMethod.CallReference> getClassLevelReferences() {
        return Collections.unmodifiableSet(classLevelReferences);
    }

    public void addClassLevelReference(IrMethod.CallReference ref) {
        classLevelReferences.add(ref);
    }

    public boolean isDataClass() {
        return isDataClass;
    }

    public void setDataClass(boolean dataClass) {
        isDataClass = dataClass;
    }

    public boolean isObject() {
        return isObject;
    }

    public void setObject(boolean object) {
        isObject = object;
    }

    public boolean isCompanionObject() {
        return isCompanionObject;
    }

    public void setCompanionObject(boolean companionObject) {
        isCompanionObject = companionObject;
    }

    public boolean isTopLevelFacade() {
        return isTopLevelFacade;
    }

    public void setTopLevelFacade(boolean topLevelFacade) {
        isTopLevelFacade = topLevelFacade;
    }

    public boolean isInterface() {
        return isInterface;
    }

    public void setInterface(boolean anInterface) {
        isInterface = anInterface;
    }

    public String getEnclosingClassFqn() {
        return enclosingClassFqn;
    }

    public void setEnclosingClassFqn(String enclosingClassFqn) {
        this.enclosingClassFqn = enclosingClassFqn;
    }

    @Override
    public String toString() {
        return fullyQualifiedName + " [" + language + "]";
    }
}
