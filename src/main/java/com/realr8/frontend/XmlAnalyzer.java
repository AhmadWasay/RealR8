package com.realr8.frontend;

import org.w3c.dom.*;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.*;

/**
 * Step 1a: Frontend XML Analyzer.
 * <p>
 * Implements lexical and syntactic extraction of Android cross-layer entry points:
 * - AndroidManifest.xml: Extracts declared application components (Activities, Services,
 *   BroadcastReceivers, ContentProviders) and identifies the main launch intents.
 * - res/layout/*.xml: Extracts declarative 'android:onClick' reflection callbacks and
 *   custom View class instantiations that link XML UI layouts to Java bytecode.
 */
public class XmlAnalyzer {

    public enum ComponentType {
        ACTIVITY,
        SERVICE,
        RECEIVER,
        PROVIDER
    }

    public static class AndroidComponent {
        private final String fullyQualifiedName;
        private final ComponentType type;
        private final boolean isLauncher;

        public AndroidComponent(String fullyQualifiedName, ComponentType type, boolean isLauncher) {
            this.fullyQualifiedName = fullyQualifiedName;
            this.type = type;
            this.isLauncher = isLauncher;
        }

        public String getFullyQualifiedName() {
            return fullyQualifiedName;
        }

        public ComponentType getType() {
            return type;
        }

        public boolean isLauncher() {
            return isLauncher;
        }

        @Override
        public String toString() {
            return String.format("%s (%s%s)", fullyQualifiedName, type, isLauncher ? ", LAUNCHER" : "");
        }
    }

    public static class XmlMetadata {
        private String packageName = "";
        private final Map<String, AndroidComponent> components = new LinkedHashMap<>();
        private final Set<String> onClickCallbacks = new LinkedHashSet<>();
        private final Set<String> customViewClasses = new LinkedHashSet<>();

        public String getPackageName() {
            return packageName;
        }

        public Map<String, AndroidComponent> getComponents() {
            return Collections.unmodifiableMap(components);
        }

        public Set<String> getOnClickCallbacks() {
            return Collections.unmodifiableSet(onClickCallbacks);
        }

        public Set<String> getCustomViewClasses() {
            return Collections.unmodifiableSet(customViewClasses);
        }

        public Set<String> getEntryRootClasses() {
            Set<String> roots = new LinkedHashSet<>(components.keySet());
            roots.addAll(customViewClasses);
            return roots;
        }
    }

    private final DocumentBuilderFactory factory;

    public XmlAnalyzer() {
        this.factory = DocumentBuilderFactory.newInstance();
        try {
            // Secure XML parser configuration against XXE injection
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setNamespaceAware(true);
        } catch (Exception e) {
            // Fallback if specific features are unsupported
            factory.setNamespaceAware(true);
        }
    }

    /**
     * Parses the Android project root or src/main directory to discover and analyze
     * AndroidManifest.xml and all res/layout/*.xml files.
     */
    public XmlMetadata analyzeProject(File projectDir) {
        XmlMetadata metadata = new XmlMetadata();

        File manifestFile = findAndroidManifest(projectDir);
        if (manifestFile != null && manifestFile.exists()) {
            parseManifest(manifestFile, metadata);
        }

        List<File> layoutFiles = findLayoutFiles(projectDir);
        for (File layoutFile : layoutFiles) {
            parseLayout(layoutFile, metadata);
        }

        return metadata;
    }

    private File findAndroidManifest(File root) {
        // Direct check
        File direct = new File(root, "AndroidManifest.xml");
        if (direct.exists()) return direct;

        File appSrcMain = new File(root, "app/src/main/AndroidManifest.xml");
        if (appSrcMain.exists()) return appSrcMain;

        File srcMain = new File(root, "src/main/AndroidManifest.xml");
        if (srcMain.exists()) return srcMain;

        // Recursive search fallback
        return searchFileRecursively(root, "AndroidManifest.xml");
    }

    private File searchFileRecursively(File dir, String targetName) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return null;
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File f : files) {
            if (f.isFile() && f.getName().equals(targetName)) {
                return f;
            } else if (f.isDirectory() && !f.getName().equals(".git") && !f.getName().equals("build") && !f.getName().equals("target")) {
                File found = searchFileRecursively(f, targetName);
                if (found != null) return found;
            }
        }
        return null;
    }

    private List<File> findLayoutFiles(File root) {
        List<File> layoutFiles = new ArrayList<>();
        findLayoutFilesRecursive(root, layoutFiles);
        return layoutFiles;
    }

    private void findLayoutFilesRecursive(File dir, List<File> results) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                if (f.getName().startsWith("layout") && f.getParentFile() != null && f.getParentFile().getName().equals("res")) {
                    File[] xmls = f.listFiles((d, name) -> name.toLowerCase().endsWith(".xml"));
                    if (xmls != null) {
                        results.addAll(Arrays.asList(xmls));
                    }
                } else if (!f.getName().equals(".git") && !f.getName().equals("build") && !f.getName().equals("target")) {
                    findLayoutFilesRecursive(f, results);
                }
            }
        }
    }

    private void parseManifest(File manifestFile, XmlMetadata metadata) {
        try (InputStream is = new FileInputStream(manifestFile)) {
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(is);
            doc.getDocumentElement().normalize();

            Element manifestElem = doc.getDocumentElement();
            String pkg = manifestElem.getAttribute("package");
            metadata.packageName = (pkg != null) ? pkg.trim() : "";

            parseComponentTags(doc, "activity", ComponentType.ACTIVITY, metadata);
            parseComponentTags(doc, "service", ComponentType.SERVICE, metadata);
            parseComponentTags(doc, "receiver", ComponentType.RECEIVER, metadata);
            parseComponentTags(doc, "provider", ComponentType.PROVIDER, metadata);
        } catch (Exception e) {
            System.err.println("[XmlAnalyzer] Warning: Failed to parse manifest: " + manifestFile.getAbsolutePath() + " (" + e.getMessage() + ")");
        }
    }

    private void parseComponentTags(Document doc, String tagName, ComponentType type, XmlMetadata metadata) {
        NodeList nodes = doc.getElementsByTagName(tagName);
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE) {
                Element elem = (Element) node;
                String rawName = getAttributeWithNamespaceFallback(elem, "name");
                if (rawName == null || rawName.trim().isEmpty()) {
                    continue;
                }
                rawName = rawName.trim();
                String resolvedName = resolveClassName(metadata.packageName, rawName);

                boolean isLauncher = false;
                if (type == ComponentType.ACTIVITY) {
                    isLauncher = checkIsLauncherActivity(elem);
                }

                AndroidComponent component = new AndroidComponent(resolvedName, type, isLauncher);
                metadata.components.put(resolvedName, component);
            }
        }
    }

    private boolean checkIsLauncherActivity(Element activityElem) {
        NodeList intentFilters = activityElem.getElementsByTagName("intent-filter");
        for (int i = 0; i < intentFilters.getLength(); i++) {
            Element filter = (Element) intentFilters.item(i);
            boolean hasMain = false;
            boolean hasLauncher = false;

            NodeList actions = filter.getElementsByTagName("action");
            for (int a = 0; a < actions.getLength(); a++) {
                String actName = getAttributeWithNamespaceFallback((Element) actions.item(a), "name");
                if ("android.intent.action.MAIN".equals(actName)) {
                    hasMain = true;
                }
            }

            NodeList categories = filter.getElementsByTagName("category");
            for (int c = 0; c < categories.getLength(); c++) {
                String catName = getAttributeWithNamespaceFallback((Element) categories.item(c), "name");
                if ("android.intent.category.LAUNCHER".equals(catName)) {
                    hasLauncher = true;
                }
            }

            if (hasMain && hasLauncher) {
                return true;
            }
        }
        return false;
    }

    private void parseLayout(File layoutFile, XmlMetadata metadata) {
        try (InputStream is = new FileInputStream(layoutFile)) {
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(is);
            doc.getDocumentElement().normalize();

            traverseLayoutNodes(doc.getDocumentElement(), metadata);
        } catch (Exception e) {
            System.err.println("[XmlAnalyzer] Warning: Failed to parse layout: " + layoutFile.getAbsolutePath() + " (" + e.getMessage() + ")");
        }
    }

    private void traverseLayoutNodes(Node node, XmlMetadata metadata) {
        if (node.getNodeType() == Node.ELEMENT_NODE) {
            Element elem = (Element) node;
            String nodeName = elem.getNodeName();

            // Check if node is a custom Java View class (contains dot)
            if (nodeName.contains(".")) {
                metadata.customViewClasses.add(nodeName.trim());
            }

            // Extract android:onClick attribute
            String onClick = getAttributeWithNamespaceFallback(elem, "onClick");
            if (onClick != null && !onClick.trim().isEmpty()) {
                metadata.onClickCallbacks.add(onClick.trim());
            }
        }

        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            traverseLayoutNodes(children.item(i), metadata);
        }
    }

    private String getAttributeWithNamespaceFallback(Element elem, String localName) {
        if (elem.hasAttributeNS("http://schemas.android.com/apk/res/android", localName)) {
            return elem.getAttributeNS("http://schemas.android.com/apk/res/android", localName);
        }
        if (elem.hasAttribute("android:" + localName)) {
            return elem.getAttribute("android:" + localName);
        }
        if (elem.hasAttribute(localName)) {
            return elem.getAttribute(localName);
        }
        return null;
    }

    private String resolveClassName(String packageName, String rawName) {
        if (rawName.startsWith(".")) {
            return packageName + rawName;
        } else if (!rawName.contains(".")) {
            return packageName + "." + rawName;
        }
        return rawName;
    }
}
