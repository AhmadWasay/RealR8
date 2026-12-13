package com.realr8.output;

import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.frontend.XmlAnalyzer.AndroidComponent;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.ir.IrClass;
import com.realr8.ir.SourceLanguage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Date;

/**
 * Step 5a: ProGuard / R8 Keep Rule Synthesizer (Java + Kotlin).
 * <p>
 * Automatically synthesizes a production-ready, formal ProGuard/R8 configuration ('keep-rules.pro')
 * across both Java and Kotlin components:
 * <ul>
 *   <li>AndroidManifest.xml components (Activities, Services, Receivers, Providers)</li>
 *   <li>Room architecture entities, DAOs, and databases</li>
 *   <li>XML layout reflection callbacks ({@code android:onClick})</li>
 *   <li>XML inflated custom View widgets (Java &amp; Kotlin)</li>
 *   <li>Kotlin {@code data class}, {@code object} singletons, and {@code kotlin.Metadata}</li>
 * </ul>
 */
public class KeepRuleSynthesizer {

    /**
     * Synthesizes keep rules and writes them to keep-rules.pro in the output directory.
     */
    public File generateKeepRules(File outputDir, XmlMetadata xmlMetadata, CallGraph callGraph) throws IOException {
        if (!outputDir.exists()) {
            outputDir.mkdirs();
        }

        boolean hasKotlin = callGraph.getClassLanguages().values().contains(SourceLanguage.KOTLIN);
        StringBuilder sb = new StringBuilder();

        sb.append("# =====================================================================\n");
        sb.append("# RealR8 Transparent Static Optimizer - Auto-Generated Keep Rules\n");
        sb.append("# Generated: ").append(new Date()).append("\n");
        sb.append("# =====================================================================\n\n");

        sb.append("# Preserve essential compiler and runtime attributes\n");
        sb.append("-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations\n");
        sb.append("-dontwarn android.util.Log\n");
        if (hasKotlin) {
            sb.append("-keep class kotlin.Metadata { *; }\n");
        }
        sb.append("\n");

        sb.append("# ---------------------------------------------------------------------\n");
        sb.append("# Room Architecture Persistence Roots (Java & Kotlin)\n");
        sb.append("# ---------------------------------------------------------------------\n");
        sb.append("-keep @androidx.room.Entity class * { *; }\n");
        sb.append("-keep @androidx.room.Dao interface * { *; }\n");
        sb.append("-keep @androidx.room.Dao class * { *; }\n");
        sb.append("-keep @androidx.room.Database class * { *; }\n\n");

        sb.append("# ---------------------------------------------------------------------\n");
        sb.append("# AndroidManifest.xml Declared Components (Entry Point Roots)\n");
        sb.append("# ---------------------------------------------------------------------\n");
        for (AndroidComponent comp : xmlMetadata.getComponents().values()) {
            SourceLanguage lang = callGraph.getClassLanguage(comp.getFullyQualifiedName());
            sb.append("# ").append(comp.getType())
                    .append(" [").append(lang).append("]")
                    .append(comp.isLauncher() ? " [LAUNCHER ROOT]" : "").append("\n");
            sb.append("-keep class ").append(comp.getFullyQualifiedName()).append(" {\n");
            sb.append("    <init>(...);\n");
            sb.append("}\n\n");
        }

        if (!xmlMetadata.getOnClickCallbacks().isEmpty()) {
            sb.append("# ---------------------------------------------------------------------\n");
            sb.append("# Layout XML 'android:onClick' Reflection Handlers\n");
            sb.append("# ---------------------------------------------------------------------\n");
            sb.append("-keepclassmembers class * {\n");
            for (String callback : xmlMetadata.getOnClickCallbacks()) {
                sb.append("    public void ").append(callback).append("(android.view.View);\n");
            }
            sb.append("}\n\n");
        }

        if (!xmlMetadata.getCustomViewClasses().isEmpty()) {
            sb.append("# ---------------------------------------------------------------------\n");
            sb.append("# XML Inflated Custom View Classes (Java & Kotlin)\n");
            sb.append("# ---------------------------------------------------------------------\n");
            for (String customView : xmlMetadata.getCustomViewClasses()) {
                SourceLanguage lang = callGraph.getClassLanguage(customView);
                sb.append("# Custom View [").append(lang).append("]\n");
                sb.append("-keep class ").append(customView).append(" {\n");
                sb.append("    public <init>(android.content.Context);\n");
                sb.append("    public <init>(android.content.Context, android.util.AttributeSet);\n");
                sb.append("    public <init>(android.content.Context, android.util.AttributeSet, int);\n");
                sb.append("}\n\n");
            }
        }

        if (hasKotlin) {
            sb.append("# ---------------------------------------------------------------------\n");
            sb.append("# Kotlin Data Classes & Singleton Objects\n");
            sb.append("# ---------------------------------------------------------------------\n");
            for (String liveClass : callGraph.getReachableClasses()) {
                IrClass ir = callGraph.getIrClass(liveClass);
                if (ir != null && ir.getLanguage() == SourceLanguage.KOTLIN) {
                    if (ir.isDataClass()) {
                        sb.append("-keep class ").append(liveClass).append(" {\n");
                        sb.append("    <init>(...);\n");
                        sb.append("    public ** component*(...);\n");
                        sb.append("    public ** copy*(...);\n");
                        sb.append("}\n");
                    } else if (ir.isObject() && !ir.isCompanionObject()) {
                        sb.append("-keep class ").append(liveClass).append(" {\n");
                        sb.append("    public static final ").append(liveClass).append(" INSTANCE;\n");
                        sb.append("    public *;\n");
                        sb.append("}\n");
                    }
                }
            }
            sb.append("\n");
        }

        sb.append("# ---------------------------------------------------------------------\n");
        sb.append("# Live Reachable Classes Synthesized by RealR8 Unified Call Graph\n");
        sb.append("# ---------------------------------------------------------------------\n");
        for (String liveClass : callGraph.getReachableClasses()) {
            IrClass ir = callGraph.getIrClass(liveClass);
            if (ir != null && ir.isCompanionObject()) {
                continue;
            }
            if (!xmlMetadata.getComponents().containsKey(liveClass)
                    && !xmlMetadata.getCustomViewClasses().contains(liveClass)) {
                SourceLanguage lang = callGraph.getClassLanguage(liveClass);
                sb.append("# [").append(lang).append("]\n");
                sb.append("-keepclassmembers class ").append(liveClass).append(" {\n");
                sb.append("    public *;\n");
                sb.append("}\n");
            }
        }

        File keepFile = new File(outputDir, "keep-rules.pro");
        Files.writeString(keepFile.toPath(), sb.toString(), StandardCharsets.UTF_8);
        return keepFile;
    }
}
