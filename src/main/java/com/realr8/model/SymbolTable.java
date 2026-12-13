package com.realr8.model;

import com.github.javaparser.ast.Node;

import java.util.*;

/**
 * Formal Lexical Symbol Table implementation for Compiler Construction.
 * <p>
 * Implements a hierarchical cactus stack of lexical scopes (Global -> Class -> Method -> Block/Loop).
 * Supports standard compiler symbol operations:
 * - Scope entry / exit
 * - Symbol declaration (with type, kind, AST node binding)
 * - Lexical lookup via static parent pointer traversal
 * - Reference tracking (read/write access counts)
 * - Identification of dead / unused identifiers
 */
public class SymbolTable {

    public enum ScopeType {
        GLOBAL,
        CLASS,
        METHOD,
        BLOCK,
        LOOP
    }

    public enum SymbolKind {
        CLASS,
        FIELD,
        METHOD,
        PARAMETER,
        LOCAL_VARIABLE
    }

    public static class Symbol {
        private final String name;
        private final String typeName;
        private final SymbolKind kind;
        private final int declarationLine;
        private final Node astNode;
        private int referenceCount;
        private boolean isConstant;
        private Object constantValue;

        public Symbol(String name, String typeName, SymbolKind kind, int declarationLine, Node astNode) {
            this.name = name;
            this.typeName = typeName;
            this.kind = kind;
            this.declarationLine = declarationLine;
            this.astNode = astNode;
            this.referenceCount = 0;
            this.isConstant = false;
            this.constantValue = null;
        }

        public Symbol(String name, String typeName, SymbolKind kind, int declarationLine) {
            this(name, typeName, kind, declarationLine, null);
        }

        public String getName() {
            return name;
        }

        public String getTypeName() {
            return typeName;
        }

        public SymbolKind getKind() {
            return kind;
        }

        public int getDeclarationLine() {
            return declarationLine;
        }

        public Node getAstNode() {
            return astNode;
        }

        public int getReferenceCount() {
            return referenceCount;
        }

        public void incrementReference() {
            this.referenceCount++;
        }

        public boolean isConstant() {
            return isConstant;
        }

        public void setConstant(boolean constant, Object value) {
            this.isConstant = constant;
            this.constantValue = value;
        }

        public Object getConstantValue() {
            return constantValue;
        }

        @Override
        public String toString() {
            return String.format("Symbol{%s : %s, kind=%s, refs=%d, line=%d}",
                    name, typeName, kind, referenceCount, declarationLine);
        }
    }

    public static class Scope {
        private final ScopeType type;
        private final String name;
        private final Scope parent;
        private final List<Scope> children = new ArrayList<>();
        private final Map<String, Symbol> symbols = new LinkedHashMap<>();

        public Scope(ScopeType type, String name, Scope parent) {
            this.type = type;
            this.name = name;
            this.parent = parent;
            if (parent != null) {
                parent.children.add(this);
            }
        }

        public ScopeType getType() {
            return type;
        }

        public String getName() {
            return name;
        }

        public Scope getParent() {
            return parent;
        }

        public List<Scope> getChildren() {
            return Collections.unmodifiableList(children);
        }

        public Map<String, Symbol> getSymbols() {
            return Collections.unmodifiableMap(symbols);
        }

        public boolean define(Symbol symbol) {
            if (symbols.containsKey(symbol.getName())) {
                return false; // Already defined in this immediate scope
            }
            symbols.put(symbol.getName(), symbol);
            return true;
        }

        public Symbol resolveLocal(String symbolName) {
            return symbols.get(symbolName);
        }

        /**
         * Lexical scope resolution: climbs the ancestor scope chain until found or reaches root.
         */
        public Symbol resolve(String symbolName) {
            Scope current = this;
            while (current != null) {
                Symbol sym = current.symbols.get(symbolName);
                if (sym != null) {
                    return sym;
                }
                current = current.parent;
            }
            return null;
        }
    }

    private final Scope rootScope;
    private Scope currentScope;
    private final List<Scope> allScopes = new ArrayList<>();

    public SymbolTable() {
        this.rootScope = new Scope(ScopeType.GLOBAL, "GLOBAL", null);
        this.currentScope = rootScope;
        this.allScopes.add(rootScope);
    }

    public Scope getRootScope() {
        return rootScope;
    }

    public Scope getCurrentScope() {
        return currentScope;
    }

    public Scope enterScope(ScopeType type, String name) {
        currentScope = new Scope(type, name, currentScope);
        allScopes.add(currentScope);
        return currentScope;
    }

    public Scope exitScope() {
        if (currentScope.getParent() != null) {
            currentScope = currentScope.getParent();
        }
        return currentScope;
    }

    public boolean define(Symbol symbol) {
        return currentScope.define(symbol);
    }

    public Symbol resolve(String name) {
        return currentScope.resolve(name);
    }

    public Symbol resolveCurrent(String name) {
        return currentScope.resolveLocal(name);
    }

    public boolean recordReference(String name) {
        Symbol sym = resolve(name);
        if (sym != null) {
            sym.incrementReference();
            return true;
        }
        return false;
    }

    /**
     * Finds all symbols of a given kind with zero references across all created scopes.
     */
    public List<Symbol> getUnusedSymbols(SymbolKind kind) {
        List<Symbol> unused = new ArrayList<>();
        for (Scope scope : allScopes) {
            for (Symbol symbol : scope.getSymbols().values()) {
                if (symbol.getKind() == kind && symbol.getReferenceCount() == 0) {
                    unused.add(symbol);
                }
            }
        }
        return unused;
    }

    public List<Scope> getAllScopes() {
        return Collections.unmodifiableList(allScopes);
    }
}
