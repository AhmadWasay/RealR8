package com.realr8.output;

import com.realr8.analysis.DependencyAnalyzer.CallGraph;
import com.realr8.analysis.DependencyAnalyzer.MethodNode;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.ir.SourceLanguage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * Step 5b: Interactive Cross-Language Call Graph Visualizer.
 * <p>
 * Generates 'dependency-tree.html' containing an interactive Mermaid.js directed call graph
 * and reachability provenance table labeled with each node's source language ({@code [Java]} / {@code [Kotlin]}).
 * Visual styling:
 * - Green: Root Nodes (Manifest Components, XML Callbacks, Room/DataClass/Object/Composable Roots)
 * - Blue: Reachable Nodes (Active Classes &amp; Invoked Methods)
 * - Red / Dashed: Pruned / Tree-Shaken Dead Nodes
 */
public class GraphVisualizer {

    public File generateHtmlGraph(File outputDir, CallGraph callGraph, XmlMetadata xmlMetadata) throws IOException {
        if (!outputDir.exists()) {
            outputDir.mkdirs();
        }
        StringBuilder html = new StringBuilder();

        html.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n");
        html.append("  <meta charset=\"UTF-8\">\n");
        html.append("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n");
        html.append("  <title>RealR8 - Cross-Language Call Graph &amp; Reachability Dependency Tree</title>\n");
        html.append("  <script src=\"https://cdn.jsdelivr.net/npm/mermaid@10/dist/mermaid.min.js\"></script>\n");
        html.append("  <script>mermaid.initialize({ startOnLoad: true, theme: 'neutral', securityLevel: 'loose' });</script>\n");
        html.append("  <style>\n");
        html.append("    :root { --bg: #f8fafc; --card: #ffffff; --text: #0f172a; --border: #e2e8f0; --primary: #3b82f6; }\n");
        html.append("    body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; background: var(--bg); color: var(--text); margin: 0; padding: 24px; }\n");
        html.append("    .container { max-width: 1300px; margin: 0 auto; }\n");
        html.append("    .header { background: linear-gradient(135deg, #1e293b, #0f172a); color: white; padding: 28px; border-radius: 12px; margin-bottom: 24px; box-shadow: 0 4px 6px -1px rgba(0,0,0,0.1); }\n");
        html.append("    .header h1 { margin: 0 0 8px 0; font-size: 26px; font-weight: 700; }\n");
        html.append("    .header p { margin: 0; color: #94a3b8; font-size: 14px; }\n");
        html.append("    .legend { display: flex; gap: 16px; margin-top: 16px; flex-wrap: wrap; }\n");
        html.append("    .legend-item { display: flex; align-items: center; gap: 8px; font-size: 13px; }\n");
        html.append("    .dot { width: 14px; height: 14px; border-radius: 4px; }\n");
        html.append("    .dot-root { background: #22c55e; }\n");
        html.append("    .dot-reachable { background: #3b82f6; }\n");
        html.append("    .dot-dead { background: #ef4444; }\n");
        html.append("    .card { background: var(--card); border: 1px solid var(--border); border-radius: 12px; padding: 24px; margin-bottom: 24px; box-shadow: 0 1px 3px rgba(0,0,0,0.05); }\n");
        html.append("    .card h2 { margin-top: 0; font-size: 18px; border-bottom: 2px solid #f1f5f9; padding-bottom: 12px; }\n");
        html.append("    .mermaid-box { overflow-x: auto; padding: 20px 0; background: #ffffff; border-radius: 8px; }\n");
        html.append("    table { width: 100%; border-collapse: collapse; font-size: 13px; margin-top: 12px; }\n");
        html.append("    th, td { text-align: left; padding: 10px 14px; border-bottom: 1px solid var(--border); }\n");
        html.append("    th { background: #f8fafc; font-weight: 600; color: #475569; }\n");
        html.append("    tr:hover { background: #f1f5f9; }\n");
        html.append("    .badge { display: inline-block; padding: 3px 8px; border-radius: 9999px; font-size: 11px; font-weight: 600; text-transform: uppercase; }\n");
        html.append("    .badge-root { background: #dcfce7; color: #166534; }\n");
        html.append("    .badge-reachable { background: #dbeafe; color: #1e40af; }\n");
        html.append("    .badge-dead { background: #fee2e2; color: #991b1b; }\n");
        html.append("    .lang-java { background: #ffedd5; color: #9a3412; padding: 2px 7px; border-radius: 4px; font-size: 11px; font-weight: 600; }\n");
        html.append("    .lang-kotlin { background: #ede9fe; color: #5b21b6; padding: 2px 7px; border-radius: 4px; font-size: 11px; font-weight: 600; }\n");
        html.append("    .path-text { font-family: 'Consolas', monospace; font-size: 12px; color: #475569; }\n");
        html.append("    .search-input { width: 100%; max-width: 400px; padding: 8px 14px; border: 1px solid var(--border); border-radius: 6px; font-size: 14px; margin-bottom: 16px; }\n");
        html.append("  </style>\n");
        html.append("</head>\n<body>\n");

        html.append("<div class=\"container\">\n");
        html.append("  <div class=\"header\">\n");
        html.append("    <h1>RealR8 Interprocedural Call Graph &amp; Reachability</h1>\n");
        html.append("    <p>Unified IR BFS Reachability Graph over Android Cross-Layer Manifest, Layout, Java, and Kotlin Entry Points</p>\n");
        html.append("    <div class=\"legend\">\n");
        html.append("      <div class=\"legend-item\"><span class=\"dot dot-root\"></span><strong>Entry Point Roots:</strong> Manifest, XML Callbacks, Room &amp; Kotlin Safe Roots</div>\n");
        html.append("      <div class=\"legend-item\"><span class=\"dot dot-reachable\"></span><strong>Reachable Live Nodes:</strong> Live Call Graph Vertices</div>\n");
        html.append("      <div class=\"legend-item\"><span class=\"dot dot-dead\"></span><strong>Dead Code / Pruned:</strong> Tree-Shaken Unreachable Vertices</div>\n");
        html.append("    </div>\n");
        html.append("  </div>\n");

        // 1. Mermaid Diagram Section
        html.append("  <div class=\"card\">\n");
        html.append("    <h2>Visual Cross-Language Call Graph (Mermaid.js)</h2>\n");
        html.append("    <div class=\"mermaid-box\">\n");
        html.append("      <div class=\"mermaid\">\n");
        html.append(generateMermaidDefinition(callGraph, xmlMetadata));
        html.append("      </div>\n");
        html.append("    </div>\n");
        html.append("  </div>\n");

        // 2. Reachability Provenance Table Section
        html.append("  <div class=\"card\">\n");
        html.append("    <h2>Reachability Provenance &amp; Root Paths</h2>\n");
        html.append("    <input type=\"text\" class=\"search-input\" id=\"filterBox\" placeholder=\"Filter elements, [Java], [Kotlin], or paths...\" onkeyup=\"filterTable()\">\n");
        html.append("    <table id=\"provenanceTable\">\n");
        html.append("      <thead>\n");
        html.append("        <tr><th>Element</th><th>Language</th><th>Type</th><th>Compiler Status</th><th>Shortest Root Provenance Path</th></tr>\n");
        html.append("      </thead>\n");
        html.append("      <tbody>\n");

        // All classes
        for (String cls : callGraph.getDeclaredClasses()) {
            SourceLanguage lang = callGraph.getClassLanguage(cls);
            String langTag = formatLanguageBadge(lang);
            boolean isRoot = xmlMetadata.getEntryRootClasses().contains(cls) || callGraph.getRootClasses().contains(cls);
            boolean isReachable = callGraph.getReachableClasses().contains(cls);
            String status = isRoot ? "Root" : (isReachable ? "Reachable" : "Dead (Pruned)");
            String badgeClass = isRoot ? "badge-root" : (isReachable ? "badge-reachable" : "badge-dead");
            List<String> path = callGraph.getReachabilityPaths().get(cls);
            String pathStr = path != null ? formatProvenancePath(path, callGraph) : "<em>Unreachable from any root</em>";

            html.append("        <tr>\n");
            html.append("          <td><strong>").append(escapeHtml(cls)).append("</strong></td>\n");
            html.append("          <td>").append(langTag).append("</td>\n");
            html.append("          <td>Class</td>\n");
            html.append("          <td><span class=\"badge ").append(badgeClass).append("\">").append(status).append("</span></td>\n");
            html.append("          <td class=\"path-text\">").append(pathStr).append("</td>\n");
            html.append("        </tr>\n");
        }

        // Methods
        for (Map<String, MethodNode> methodMap : callGraph.getDeclaredMethods().values()) {
            for (MethodNode mn : methodMap.values()) {
                String fullId = mn.getFullId();
                SourceLanguage lang = mn.getLanguage();
                String langTag = formatLanguageBadge(lang);
                boolean isReachable = callGraph.getReachableMethods().contains(fullId);
                boolean isRoot = mn.isLifecycle() || mn.isXmlCallback() || mn.isRoomMethod()
                        || mn.isComposable() || mn.isSuspend() || callGraph.getRootMethods().contains(fullId);
                String status = isRoot ? "Root" : (isReachable ? "Reachable" : "Dead (Pruned)");
                String badgeClass = isRoot ? "badge-root" : (isReachable ? "badge-reachable" : "badge-dead");
                List<String> path = callGraph.getReachabilityPaths().get(fullId);
                String pathStr = path != null ? formatProvenancePath(path, callGraph) : "<em>Unreachable from any root</em>";

                html.append("        <tr>\n");
                html.append("          <td>").append(escapeHtml(fullId)).append("</td>\n");
                html.append("          <td>").append(langTag).append("</td>\n");
                html.append("          <td>Method</td>\n");
                html.append("          <td><span class=\"badge ").append(badgeClass).append("\">").append(status).append("</span></td>\n");
                html.append("          <td class=\"path-text\">").append(pathStr).append("</td>\n");
                html.append("        </tr>\n");
            }
        }

        html.append("      </tbody>\n");
        html.append("    </table>\n");
        html.append("  </div>\n");

        html.append("</div>\n");

        // Filter JS
        html.append("<script>\n");
        html.append("function filterTable() {\n");
        html.append("  let input = document.getElementById('filterBox');\n");
        html.append("  let filter = input.value.toLowerCase();\n");
        html.append("  let rows = document.getElementById('provenanceTable').getElementsByTagName('tr');\n");
        html.append("  for (let i = 1; i < rows.length; i++) {\n");
        html.append("    let text = rows[i].textContent.toLowerCase();\n");
        html.append("    rows[i].style.display = text.includes(filter) ? '' : 'none';\n");
        html.append("  }\n");
        html.append("}\n");
        html.append("</script>\n");

        html.append("</body>\n</html>\n");

        File graphFile = new File(outputDir, "dependency-tree.html");
        Files.writeString(graphFile.toPath(), html.toString(), StandardCharsets.UTF_8);
        return graphFile;
    }

    private String generateMermaidDefinition(CallGraph callGraph, XmlMetadata xmlMetadata) {
        StringBuilder sb = new StringBuilder();
        sb.append("        flowchart TD\n");

        Map<String, String> nodeIdMap = new HashMap<>();
        int idCounter = 1;

        // Collect all nodes
        Set<String> allNodes = new LinkedHashSet<>();
        allNodes.addAll(callGraph.getDeclaredClasses());
        for (Map<String, MethodNode> m : callGraph.getDeclaredMethods().values()) {
            for (MethodNode mn : m.values()) {
                allNodes.add(mn.getFullId());
            }
        }

        for (String node : allNodes) {
            String sanitizedId = "N" + (idCounter++);
            nodeIdMap.put(node, sanitizedId);
            SourceLanguage lang = resolveNodeLanguage(node, callGraph);
            String shortLabel = node.contains(".") ? node.substring(node.lastIndexOf('.') + 1) : node;
            String taggedLabel = "[" + lang.getDisplayName() + "] " + shortLabel;
            sb.append("          ").append(sanitizedId).append("[\"").append(escapeMermaid(taggedLabel)).append("\"]\n");
        }

        // Add class -> declared method edges
        for (String cls : callGraph.getDeclaredClasses()) {
            String fromId = nodeIdMap.get(cls);
            Map<String, MethodNode> methods = callGraph.getDeclaredMethods().get(cls);
            if (methods != null) {
                for (MethodNode mn : methods.values()) {
                    String mId = nodeIdMap.get(mn.getFullId());
                    if (fromId != null && mId != null) {
                        sb.append("          ").append(fromId).append(" -.-> ").append(mId).append("\n");
                    }
                }
            }
        }

        // Add method call & cross-language reachability edges (deduplicated)
        Set<String> emittedEdges = new HashSet<>();
        for (Map.Entry<String, List<String>> entry : callGraph.getReachabilityPaths().entrySet()) {
            List<String> path = entry.getValue();
            for (int i = 0; i < path.size() - 1; i++) {
                String from = stripPathPrefix(path.get(i));
                String to = stripPathPrefix(path.get(i + 1));

                String fId = nodeIdMap.get(from);
                String tId = nodeIdMap.get(to);
                if (fId != null && tId != null && !fId.equals(tId)) {
                    String edgeKey = fId + "==>" + tId;
                    if (emittedEdges.add(edgeKey)) {
                        sb.append("          ").append(fId).append(" ==> ").append(tId).append("\n");
                    }
                }
            }
        }

        // Apply visual styling classes
        sb.append("\n          %% Node Styling\n");
        for (String node : allNodes) {
            String sId = nodeIdMap.get(node);
            boolean isRoot = xmlMetadata.getEntryRootClasses().contains(node)
                    || callGraph.getRootClasses().contains(node)
                    || callGraph.getRootMethods().contains(node);
            boolean isReachable = node.contains("#")
                    ? callGraph.getReachableMethods().contains(node)
                    : callGraph.getReachableClasses().contains(node);

            if (isRoot) {
                sb.append("          style ").append(sId).append(" fill:#22c55e,stroke:#15803d,stroke-width:2px,color:#ffffff\n");
            } else if (isReachable) {
                sb.append("          style ").append(sId).append(" fill:#3b82f6,stroke:#1d4ed8,stroke-width:2px,color:#ffffff\n");
            } else {
                sb.append("          style ").append(sId).append(" fill:#ef4444,stroke:#b91c1c,stroke-width:1px,color:#ffffff,stroke-dasharray: 4 4\n");
            }
        }

        return sb.toString();
    }

    private SourceLanguage resolveNodeLanguage(String nodeId, CallGraph callGraph) {
        String classPart = nodeId.contains("#") ? nodeId.substring(0, nodeId.indexOf('#')) : nodeId;
        return callGraph.getClassLanguage(classPart);
    }

    private String formatLanguageBadge(SourceLanguage lang) {
        if (lang == SourceLanguage.KOTLIN) {
            return "<span class=\"lang-kotlin\">[Kotlin]</span>";
        }
        return "<span class=\"lang-java\">[Java]</span>";
    }

    private String formatProvenancePath(List<String> path, CallGraph callGraph) {
        List<String> formatted = new ArrayList<>();
        for (String step : path) {
            String raw = stripPathPrefix(step);
            if (callGraph.getDeclaredClasses().contains(raw) || raw.contains("#")) {
                SourceLanguage lang = resolveNodeLanguage(raw, callGraph);
                formatted.add(escapeHtml(step) + " [" + lang.getDisplayName() + "]");
            } else {
                formatted.add(escapeHtml(step));
            }
        }
        return String.join(" &rarr; ", formatted);
    }

    private String stripPathPrefix(String s) {
        if (s.startsWith("Class:")) return s.substring(6);
        if (s.startsWith("Dep:")) return s.substring(4);
        if (s.startsWith("Companion:")) return s.substring(10);
        if (s.startsWith("Object:")) return s.substring(7);
        if (s.startsWith("Owner:")) return s.substring(6);
        int arrow = s.indexOf(" -> ");
        if (arrow != -1) return s.substring(arrow + 4);
        return s;
    }

    private String escapeMermaid(String text) {
        return text.replace("\"", "'").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
