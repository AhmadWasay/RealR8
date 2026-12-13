package com.realr8.ir;

import java.util.*;

/**
 * Language-neutral method/function representation in the RealR8 Unified IR.
 * <p>
 * Captures both Java methods/constructors and Kotlin functions/constructors,
 * along with Android lifecycle, Room, Compose, coroutine, and reflection metadata
 * required by cross-language Call Graph reachability analysis.
 */
public class IrMethod {

    /**
     * Represents a single outgoing invocation, instantiation, or class literal reference.
     */
    public static class CallReference {
        public enum Kind {
            METHOD_CALL,
            CONSTRUCTOR_CALL,
            CLASS_REFERENCE
        }

        private final String targetClassHint; // Simple or FQN class name; null/empty for unqualified calls
        private final String targetMethodName; // Method name or "<init>"; null for CLASS_REFERENCE
        private final Kind kind;

        public CallReference(String targetClassHint, String targetMethodName, Kind kind) {
            this.targetClassHint = targetClassHint == null ? "" : targetClassHint;
            this.targetMethodName = targetMethodName == null ? "" : targetMethodName;
            this.kind = kind;
        }

        public String getTargetClassHint() {
            return targetClassHint;
        }

        public String getTargetMethodName() {
            return targetMethodName;
        }

        public Kind getKind() {
            return kind;
        }

        public String asCompactString() {
            if (kind == Kind.CLASS_REFERENCE) {
                return targetClassHint;
            }
            if (targetClassHint.isEmpty()) {
                return "#" + targetMethodName;
            }
            return targetClassHint + "#" + targetMethodName;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof CallReference)) return false;
            CallReference that = (CallReference) o;
            return Objects.equals(targetClassHint, that.targetClassHint)
                    && Objects.equals(targetMethodName, that.targetMethodName)
                    && kind == that.kind;
        }

        @Override
        public int hashCode() {
            return Objects.hash(targetClassHint, targetMethodName, kind);
        }

        @Override
        public String toString() {
            return asCompactString() + " (" + kind + ")";
        }
    }

    private final String name;
    private final String owningClassFqn;
    private final String signature;
    private final SourceLanguage language;
    private final int lineNumber;
    private final Set<String> annotations = new LinkedHashSet<>();
    private final Set<CallReference> outgoingReferences = new LinkedHashSet<>();

    private boolean isOverride;
    private boolean isLifecycle;
    private boolean isRoomMethod;
    private boolean isXmlCallback;
    private boolean isSuspend;
    private boolean isComposable;
    private boolean isConstructor;
    private boolean isCompanionMember;

    public IrMethod(String name, String owningClassFqn, String signature, SourceLanguage language, int lineNumber) {
        this.name = name;
        this.owningClassFqn = owningClassFqn;
        this.signature = signature;
        this.language = language;
        this.lineNumber = lineNumber;
        this.isConstructor = "<init>".equals(name);
    }

    public String getName() {
        return name;
    }

    public String getOwningClassFqn() {
        return owningClassFqn;
    }

    public String getSignature() {
        return signature;
    }

    public SourceLanguage getLanguage() {
        return language;
    }

    public int getLineNumber() {
        return lineNumber;
    }

    public String getFullId() {
        return owningClassFqn + "#" + name;
    }

    public Set<String> getAnnotations() {
        return Collections.unmodifiableSet(annotations);
    }

    public void addAnnotation(String annotationSimpleName) {
        if (annotationSimpleName != null && !annotationSimpleName.isEmpty()) {
            int lastDot = annotationSimpleName.lastIndexOf('.');
            String simple = lastDot != -1 ? annotationSimpleName.substring(lastDot + 1) : annotationSimpleName;
            annotations.add(simple);
        }
    }

    public boolean hasAnnotation(String simpleName) {
        return annotations.contains(simpleName);
    }

    public Set<CallReference> getOutgoingReferences() {
        return Collections.unmodifiableSet(outgoingReferences);
    }

    public void addMethodCall(String targetClassHint, String targetMethodName) {
        outgoingReferences.add(new CallReference(targetClassHint, targetMethodName, CallReference.Kind.METHOD_CALL));
    }

    public void addConstructorCall(String targetClassHint) {
        outgoingReferences.add(new CallReference(targetClassHint, "<init>", CallReference.Kind.CONSTRUCTOR_CALL));
    }

    public void addClassReference(String targetClassHint) {
        if (targetClassHint != null && !targetClassHint.isEmpty()) {
            outgoingReferences.add(new CallReference(targetClassHint, null, CallReference.Kind.CLASS_REFERENCE));
        }
    }

    public boolean isOverride() {
        return isOverride;
    }

    public void setOverride(boolean override) {
        isOverride = override;
    }

    public boolean isLifecycle() {
        return isLifecycle;
    }

    public void setLifecycle(boolean lifecycle) {
        isLifecycle = lifecycle;
    }

    public boolean isRoomMethod() {
        return isRoomMethod;
    }

    public void setRoomMethod(boolean roomMethod) {
        isRoomMethod = roomMethod;
    }

    public boolean isXmlCallback() {
        return isXmlCallback;
    }

    public void setXmlCallback(boolean xmlCallback) {
        isXmlCallback = xmlCallback;
    }

    public boolean isSuspend() {
        return isSuspend;
    }

    public void setSuspend(boolean suspend) {
        isSuspend = suspend;
    }

    public boolean isComposable() {
        return isComposable;
    }

    public void setComposable(boolean composable) {
        isComposable = composable;
    }

    public boolean isConstructor() {
        return isConstructor;
    }

    public void setConstructor(boolean constructor) {
        isConstructor = constructor;
    }

    public boolean isCompanionMember() {
        return isCompanionMember;
    }

    public void setCompanionMember(boolean companionMember) {
        isCompanionMember = companionMember;
    }

    /**
     * Returns true if this method is a protected framework, persistence, Compose,
     * coroutine, or XML entry point that must not be pruned when its class is live.
     */
    public boolean isProtectedEntryPoint() {
        return isLifecycle || isXmlCallback || isRoomMethod || isOverride
                || isSuspend || isComposable || isConstructor;
    }

    @Override
    public String toString() {
        return getFullId() + " [" + language + "]";
    }
}
