package com.realr8.optimizer;

import com.realr8.frontend.KotlinProjectLoader;
import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement;
import org.jetbrains.kotlin.psi.KtFile;

import java.util.*;

/**
 * Reusable Offset-Based Source Patcher with Syntax Safety Gate.
 * <p>
 * Applies discrete {@link TextEdit} operations in descending {@code startOffset} order after
 * validating non-overlapping bounds, preserving all untouched source formatting and comments.
 * When used with {@link KotlinProjectLoader}, re-parses the updated {@link KtFile} PSI after
 * every edit/pass and rolls back any transformation that introduces a {@link PsiErrorElement}.
 */
public final class SourcePatcher {

    private SourcePatcher() {
    }

    /**
     * Represents a half-open character span {@code [startOffset, endOffset)} replaced by {@code replacement}.
     */
    public static final class TextEdit {
        private final int startOffset;
        private final int endOffset;
        private final String replacement;

        public TextEdit(int startOffset, int endOffset, String replacement) {
            if (startOffset < 0 || endOffset < startOffset) {
                throw new IllegalArgumentException(
                        "Invalid TextEdit range: [" + startOffset + ", " + endOffset + ")");
            }
            this.startOffset = startOffset;
            this.endOffset = endOffset;
            this.replacement = replacement != null ? replacement : "";
        }

        public int getStartOffset() {
            return startOffset;
        }

        public int getEndOffset() {
            return endOffset;
        }

        public String getReplacement() {
            return replacement;
        }

        @Override
        public String toString() {
            return "TextEdit[" + startOffset + ".." + endOffset + " -> '" + replacement + "']";
        }
    }

    /**
     * Validates that all edits fall within {@code source} and do not overlap, then applies
     * them in descending {@code startOffset} order.
     */
    public static String applyEdits(String source, List<TextEdit> edits) {
        if (edits == null || edits.isEmpty()) {
            return source;
        }

        int len = source.length();
        List<TextEdit> sortedAsc = new ArrayList<>(edits);
        sortedAsc.sort(Comparator.comparingInt(TextEdit::getStartOffset)
                .thenComparingInt(TextEdit::getEndOffset));

        for (int i = 0; i < sortedAsc.size(); i++) {
            TextEdit curr = sortedAsc.get(i);
            if (curr.getEndOffset() > len) {
                throw new IllegalArgumentException(
                        "TextEdit endOffset " + curr.getEndOffset() + " exceeds source length " + len);
            }
            if (i > 0) {
                TextEdit prev = sortedAsc.get(i - 1);
                if (prev.getEndOffset() > curr.getStartOffset()) {
                    throw new IllegalArgumentException(
                            "Overlapping TextEdits detected: " + prev + " and " + curr);
                }
            }
        }

        // Apply in descending startOffset order (and descending endOffset for same-point insertions)
        StringBuilder sb = new StringBuilder(source);
        for (int i = sortedAsc.size() - 1; i >= 0; i--) {
            TextEdit edit = sortedAsc.get(i);
            sb.replace(edit.getStartOffset(), edit.getEndOffset(), edit.getReplacement());
        }
        return sb.toString();
    }

    /**
     * Applies one or more edits to a {@link KotlinSourceUnit}, re-parses the resulting text
     * with the Kotlin PSI parser, and commits the update ONLY if zero {@link PsiErrorElement}
     * syntax errors exist. Rolls back automatically on any syntax error.
     */
    public static boolean applyWithSafetyGate(KotlinSourceUnit unit, KotlinProjectLoader loader,
                                              List<TextEdit> edits, String passLabel) {
        if (edits == null || edits.isEmpty()) {
            return false;
        }
        String previousContent = unit.getCurrentContent();
        String candidate;
        try {
            candidate = applyEdits(previousContent, edits);
        } catch (IllegalArgumentException ex) {
            System.err.println("[SourcePatcher] Rollback (" + passLabel + ") in "
                    + unit.getRelativePath() + ": " + ex.getMessage());
            return false;
        }

        if (candidate.equals(previousContent)) {
            return false;
        }

        KtFile reparsed = loader.parseText(unit.getFile().getName(), candidate);
        List<PsiErrorElement> errors = loader.findSyntaxErrors(reparsed);
        if (!errors.isEmpty()) {
            System.err.println("[SourcePatcher] Syntax Safety Gate rolled back '" + passLabel + "' in "
                    + unit.getRelativePath() + " (PsiErrorElement: " + errors.get(0).getErrorDescription() + ")");
            return false;
        }

        unit.updateContent(candidate, reparsed);
        return true;
    }

    /**
     * Convenience overload for applying a single {@link TextEdit} under the Syntax Safety Gate.
     */
    public static boolean applyWithSafetyGate(KotlinSourceUnit unit, KotlinProjectLoader loader,
                                              TextEdit edit, String passLabel) {
        return applyWithSafetyGate(unit, loader, Collections.singletonList(edit), passLabel);
    }

    /**
     * Creates a deletion {@link TextEdit} that cleanly strips surrounding line indentation
     * and the trailing newline when the target span occupies an entire line on its own.
     */
    public static TextEdit createCleanDeletionEdit(String source, int startOffset, int endOffset) {
        int lineStart = startOffset;
        while (lineStart > 0 && source.charAt(lineStart - 1) != '\n') {
            char c = source.charAt(lineStart - 1);
            if (c != ' ' && c != '\t') {
                // Non-whitespace earlier on the same line: delete only the element span
                return new TextEdit(startOffset, endOffset, "");
            }
            lineStart--;
        }

        int lineEnd = endOffset;
        while (lineEnd < source.length() && source.charAt(lineEnd) != '\n') {
            char c = source.charAt(lineEnd);
            if (c != ' ' && c != '\t' && c != ';') {
                // Non-whitespace later on the same line: delete only the element span
                return new TextEdit(startOffset, endOffset, "");
            }
            lineEnd++;
        }
        if (lineEnd < source.length() && source.charAt(lineEnd) == '\n') {
            lineEnd++;
        }

        return new TextEdit(lineStart, lineEnd, "");
    }

    /**
     * Returns the leading whitespace indentation of the line containing {@code offset}.
     */
    public static String getLineIndentation(String source, int offset) {
        int lineStart = findLineStart(source, offset);
        int p = lineStart;
        while (p < source.length() && (source.charAt(p) == ' ' || source.charAt(p) == '\t')) {
            p++;
        }
        return source.substring(lineStart, p);
    }

    /**
     * Returns the index of the first character on the line containing {@code offset}.
     */
    public static int findLineStart(String source, int offset) {
        int idx = Math.min(Math.max(offset, 0), source.length());
        while (idx > 0 && source.charAt(idx - 1) != '\n') {
            idx--;
        }
        return idx;
    }

    /**
     * Returns the index immediately after the newline terminating the line containing {@code offset},
     * or {@code source.length()} if on the last line.
     */
    public static int findLineEndAfterNewline(String source, int offset) {
        int idx = Math.min(Math.max(offset, 0), source.length());
        while (idx < source.length() && source.charAt(idx) != '\n') {
            idx++;
        }
        if (idx < source.length() && source.charAt(idx) == '\n') {
            idx++;
        }
        return idx;
    }
}
