package com.realr8.ir;

import com.realr8.frontend.XmlAnalyzer.XmlMetadata;

import java.util.*;

/**
 * Top-level Unified Intermediate Representation (IR) container for an Android project.
 * <p>
 * Aggregates all {@link IrClass} nodes extracted by the Java and Kotlin front-ends
 * together with the cross-layer {@link XmlMetadata} from AndroidManifest.xml and layout XMLs.
 */
public class IrProject {

    private final XmlMetadata xmlContext;
    private final Map<String, IrClass> classesByFqn = new LinkedHashMap<>();
    private final Map<String, List<IrClass>> classesBySimpleName = new HashMap<>();

    public IrProject(XmlMetadata xmlContext) {
        this.xmlContext = xmlContext != null ? xmlContext : new XmlMetadata();
    }

    public XmlMetadata getXmlContext() {
        return xmlContext;
    }

    public void addClass(IrClass irClass) {
        if (irClass == null) return;
        classesByFqn.put(irClass.getFullyQualifiedName(), irClass);
        classesBySimpleName
                .computeIfAbsent(irClass.getSimpleName(), k -> new ArrayList<>())
                .add(irClass);
    }

    public void addAllClasses(Collection<IrClass> classes) {
        if (classes == null) return;
        for (IrClass irClass : classes) {
            addClass(irClass);
        }
    }

    public Collection<IrClass> getClasses() {
        return Collections.unmodifiableCollection(classesByFqn.values());
    }

    public Map<String, IrClass> getClassesByFqn() {
        return Collections.unmodifiableMap(classesByFqn);
    }

    public IrClass getClass(String fqn) {
        return classesByFqn.get(fqn);
    }

    public List<IrClass> findBySimpleName(String simpleName) {
        return classesBySimpleName.getOrDefault(simpleName, Collections.emptyList());
    }

    /**
     * Resolves a type/class hint (FQN or simple name) in the context of a calling class
     * using exact FQN match, explicit imports, same-package lookup, and unique simple name fallback.
     */
    public String resolveClassFqn(String hint, IrClass callerContext) {
        if (hint == null || hint.trim().isEmpty()) {
            return null;
        }
        String clean = hint.trim();
        // Strip generic arguments or Kotlin nullability/class suffix if any
        int lt = clean.indexOf('<');
        if (lt != -1) clean = clean.substring(0, lt).trim();
        if (clean.endsWith("?")) clean = clean.substring(0, clean.length() - 1).trim();

        // 1. Direct FQN match
        if (classesByFqn.containsKey(clean)) {
            return clean;
        }

        // 2. Explicit import match in caller context
        if (callerContext != null) {
            for (String imp : callerContext.getImports()) {
                if (imp.endsWith("." + clean) && classesByFqn.containsKey(imp)) {
                    return imp;
                }
            }
            // 3. Same-package match
            String pkg = callerContext.getPackageName();
            if (!pkg.isEmpty()) {
                String candidate = pkg + "." + clean;
                if (classesByFqn.containsKey(candidate)) {
                    return candidate;
                }
            }
        }

        // 4. Simple name match across project
        List<IrClass> matches = classesBySimpleName.get(clean);
        if (matches != null && !matches.isEmpty()) {
            return matches.get(0).getFullyQualifiedName();
        }

        // 5. Suffix match (e.g. Nested/Companion or qualified suffix)
        for (String declaredFqn : classesByFqn.keySet()) {
            if (declaredFqn.endsWith("." + clean)) {
                return declaredFqn;
            }
        }

        return null;
    }

    public List<IrClass> getClassesByLanguage(SourceLanguage language) {
        List<IrClass> list = new ArrayList<>();
        for (IrClass c : classesByFqn.values()) {
            if (c.getLanguage() == language) {
                list.add(c);
            }
        }
        return list;
    }
}
