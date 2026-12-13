package com.realr8.ir;

/**
 * Language tag for nodes in the RealR8 Unified Intermediate Representation (IR).
 * Decouples interprocedural analysis, reachability, keep-rule synthesis, and
 * visualization from language-specific front-end AST/PSI implementations.
 */
public enum SourceLanguage {
    JAVA("Java"),
    KOTLIN("Kotlin");

    private final String displayName;

    SourceLanguage(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    @Override
    public String toString() {
        return displayName;
    }
}
