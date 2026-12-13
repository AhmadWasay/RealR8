package com.realr8.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Aggregates analytical compiler metrics and optimization transformation records.
 * Provides quantitative telemetry on AST node reductions, code size (bytes/LOC),
 * and individual patch diffs.
 */
public class OptimizationMetrics {

    private int totalClassesAnalyzed = 0;
    private int deadClassesRemoved = 0;

    private int totalMethodsAnalyzed = 0;
    private int deadMethodsRemoved = 0;

    private int constantsFolded = 0;
    private int deadBranchesEliminated = 0;
    private int callbacksHoisted = 0;
    private int loopStringBuildersCreated = 0;
    private int logsStripped = 0;
    private int unusedVariablesRemoved = 0;
    private int unusedImportsRemoved = 0;

    private long originalByteSize = 0;
    private long optimizedByteSize = 0;

    private int originalLoc = 0;
    private int optimizedLoc = 0;

    private int javaFilesAnalyzed = 0;
    private int kotlinFilesAnalyzed = 0;
    private int javaFilesEmitted = 0;
    private int kotlinFilesEmitted = 0;

    private final List<PatchDiff> diffs = new ArrayList<>();

    public void recordClassAnalyzed() {
        totalClassesAnalyzed++;
    }

    public void recordClassRemoved() {
        deadClassesRemoved++;
    }

    public void recordMethodAnalyzed() {
        totalMethodsAnalyzed++;
    }

    public void recordMethodRemoved() {
        deadMethodsRemoved++;
    }

    public void recordConstantFolded() {
        constantsFolded++;
    }

    public void recordDeadBranchEliminated() {
        deadBranchesEliminated++;
    }

    public void recordCallbackHoisted() {
        callbacksHoisted++;
    }

    public void recordLoopStringBuilder() {
        loopStringBuildersCreated++;
    }

    public void recordLogStripped() {
        logsStripped++;
    }

    public void recordUnusedVariableRemoved() {
        unusedVariablesRemoved++;
    }

    public void recordUnusedImportRemoved() {
        unusedImportsRemoved++;
    }

    public void addDiff(PatchDiff diff) {
        diffs.add(diff);
    }

    public void addOriginalBytes(long bytes) {
        originalByteSize += bytes;
    }

    public void addOptimizedBytes(long bytes) {
        optimizedByteSize += bytes;
    }

    public void addOriginalLoc(int loc) {
        originalLoc += loc;
    }

    public void addOptimizedLoc(int loc) {
        optimizedLoc += loc;
    }

    public void setJavaFilesAnalyzed(int count) {
        this.javaFilesAnalyzed = count;
    }

    public void setKotlinFilesAnalyzed(int count) {
        this.kotlinFilesAnalyzed = count;
    }

    public void recordJavaFileEmitted() {
        this.javaFilesEmitted++;
    }

    public void recordKotlinFileEmitted() {
        this.kotlinFilesEmitted++;
    }

    public int getJavaFilesAnalyzed() {
        return javaFilesAnalyzed;
    }

    public int getKotlinFilesAnalyzed() {
        return kotlinFilesAnalyzed;
    }

    public int getJavaFilesEmitted() {
        return javaFilesEmitted;
    }

    public int getKotlinFilesEmitted() {
        return kotlinFilesEmitted;
    }

    public int getTotalClassesAnalyzed() {
        return totalClassesAnalyzed;
    }

    public int getDeadClassesRemoved() {
        return deadClassesRemoved;
    }

    public int getTotalMethodsAnalyzed() {
        return totalMethodsAnalyzed;
    }

    public int getDeadMethodsRemoved() {
        return deadMethodsRemoved;
    }

    public int getConstantsFolded() {
        return constantsFolded;
    }

    public int getDeadBranchesEliminated() {
        return deadBranchesEliminated;
    }

    public int getCallbacksHoisted() {
        return callbacksHoisted;
    }

    public int getLoopStringBuildersCreated() {
        return loopStringBuildersCreated;
    }

    public int getLogsStripped() {
        return logsStripped;
    }

    public int getUnusedVariablesRemoved() {
        return unusedVariablesRemoved;
    }

    public int getUnusedImportsRemoved() {
        return unusedImportsRemoved;
    }

    public long getOriginalByteSize() {
        return originalByteSize;
    }

    public long getOptimizedByteSize() {
        return optimizedByteSize;
    }

    public int getOriginalLoc() {
        return originalLoc;
    }

    public int getOptimizedLoc() {
        return optimizedLoc;
    }

    public List<PatchDiff> getDiffs() {
        return Collections.unmodifiableList(diffs);
    }

    public int getTotalTransformations() {
        return deadClassesRemoved + deadMethodsRemoved + constantsFolded
                + deadBranchesEliminated + callbacksHoisted + loopStringBuildersCreated
                + logsStripped + unusedVariablesRemoved + unusedImportsRemoved;
    }

    public double getBytesReductionPercent() {
        if (originalByteSize <= 0) return 0.0;
        double reduction = (double) (originalByteSize - optimizedByteSize) / originalByteSize * 100.0;
        return Math.max(0.0, reduction);
    }

    public double getLocReductionPercent() {
        if (originalLoc <= 0) return 0.0;
        double reduction = (double) (originalLoc - optimizedLoc) / originalLoc * 100.0;
        return Math.max(0.0, reduction);
    }
}
