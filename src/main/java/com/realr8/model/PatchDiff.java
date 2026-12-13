package com.realr8.model;

/**
 * Represents a discrete compiler transformation patch applied to an AST node.
 * Records the source file, source line, formal compiler optimization rule,
 * human-readable explanation, and before/after code snippets for auditability and reporting.
 */
public class PatchDiff {

    private final String fileName;
    private final int lineNumber;
    private final String ruleName;
    private final String description;
    private final String beforeSnippet;
    private final String afterSnippet;

    public PatchDiff(String fileName, int lineNumber, String ruleName,
                     String description, String beforeSnippet, String afterSnippet) {
        this.fileName = fileName;
        this.lineNumber = lineNumber;
        this.ruleName = ruleName;
        this.description = description;
        this.beforeSnippet = beforeSnippet;
        this.afterSnippet = afterSnippet;
    }

    public String getFileName() {
        return fileName;
    }

    public int getLineNumber() {
        return lineNumber;
    }

    public String getRuleName() {
        return ruleName;
    }

    public String getDescription() {
        return description;
    }

    public String getBeforeSnippet() {
        return beforeSnippet;
    }

    public String getAfterSnippet() {
        return afterSnippet;
    }

    @Override
    public String toString() {
        return String.format("[%s] %s:%d - %s", ruleName, fileName, lineNumber, description);
    }
}
