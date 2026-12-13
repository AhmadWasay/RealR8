# RealR8: A Transparent, Lifecycle-Aware Static Optimizer for Android Apps

[![Java 11+](https://img.shields.io/badge/Java-11%2B-blue.svg)](https://openjdk.org/)
[![Build Tool: Maven](https://img.shields.io/badge/Build-Maven-orange.svg)](https://maven.apache.org/)
[![Compiler Theory: Course Project](https://img.shields.io/badge/Academic-Compiler%20Construction-purple.svg)]()

> **University Semester Project in Compiler Construction**  
> A transparent static compiler optimizer designed specifically for Android Java applications. RealR8 executes rigorous semantic analyses, control-flow optimizations, interprocedural dead-code elimination, and pattern patches without altering input project source files.

---

## 1. Project Overview & Formal Compiler Architecture

RealR8 operates as an ahead-of-time (AOT) static optimizer at the source AST level. Unlike traditional bytecode shrinkers that act as black boxes, RealR8 provides full provenance, transparency reports, and visualization for every optimization phase.

```
       +-----------------------------------------------------------+
       |                  INPUT ANDROID PROJECT                    |
       |     (AndroidManifest.xml + res/layout/*.xml + *.java)     |
       +-----------------------------------------------------------+
                                     |
                                     v
                       [PHASE 1: FRONTEND INGESTION]
            XmlAnalyzer (DOM/SAX)   +   JavaProjectLoader (JavaParser AST)
                                     |
                                     v
                      [PHASE 2: SEMANTIC ANALYSIS]
      DependencyAnalyzer (Call Graph G=(V,E))  +  ScopeAnalyzer (Cactus Symbol Tables)
                     BFS Reachability & Live Set Calculation
                                     |
                                     v
                     [PHASE 3: CORE OPTIMIZATIONS]
         - Tree Shaking / Dead Code Elimination (DCE)
         - Constant Folding & Propagation (Arithmetic, Boolean, String)
         - Dead Branch Elimination (if/while constant guard simplification)
         - Loop-Invariant Code Motion (LICM / Callback Hoisting)
                                     |
                                     v
                     [PHASE 4: PATTERN AST PATCHING]
         - Loop String Concatenation -> StringBuilder Buffer
         - Android Debug / Verbose Logging Stripping (Log.d / Log.v)
         - Lexical Dead Local Variable Elimination
         - Unused Import Pruning
                                     |
                                     v
                    [PHASE 5: CODEGEN & TRANSPARENCY]
         - Non-Destructive Source Emitter (Preserving Package Tree)
         - KeepRuleSynthesizer (ProGuard/R8 keep-rules.pro)
         - GraphVisualizer (Interactive dependency-tree.html via Mermaid.js)
         - ReportEmitter (optimization-report.html & optimization-report.md)
```

---

## 2. Directory Structure

```text
RealR8/
├── pom.xml                           # Maven build file with shade plugin for fat JAR
├── README.md                         # Architecture, compilation theory & viva guide
├── sample-android-app/               # Built-in realistic Android app for instant testing
│   └── app/src/main/
│       ├── AndroidManifest.xml       # Root components: Activity, Service, Receiver
│       ├── res/layout/
│       │   ├── activity_main.xml     # onClick callbacks & CustomBadgeView layout tags
│       │   └── activity_detail.xml
│       └── java/com/demo/app/
│           ├── MainActivity.java     # Entry point with loops, logs, constants, dead branches
│           ├── DetailActivity.java   # Reachable via Intent with dead methods & unused vars
│           ├── AnalyticsHelper.java  # Reachable helper with dead methods
│           ├── BackgroundSyncService.java # Android Service root
│           ├── NetworkReceiver.java  # Android BroadcastReceiver root
│           ├── CustomBadgeView.java  # XML-referenced custom View widget
│           └── DeadUtility.java      # Unreferenced dead code (Tree Shaking target)
└── src/
    ├── main/java/com/realr8/
    │   ├── Main.java                 # CLI runner orchestrating Steps 1–5
    │   ├── model/
    │   │   ├── OptimizationMetrics.java  # Quantitative telemetry (bytes, LOC, diffs)
    │   │   ├── PatchDiff.java            # Discrete before/after transformation diffs
    │   │   └── SymbolTable.java          # Hierarchical Class -> Method -> Block symbol table
    │   ├── frontend/
    │   │   ├── XmlAnalyzer.java          # Step 1a: Parses AndroidManifest & layout XML
    │   │   └── JavaProjectLoader.java    # Step 1b: Parses .java files into AST CompilationUnits
    │   ├── analysis/
    │   │   ├── DependencyAnalyzer.java   # Step 2a: Call Graph + BFS Reachability + Root Paths
    │   │   └── ScopeAnalyzer.java        # Step 2b: Cactus Symbol Tables & lexical variable usage
    │   ├── optimizer/
    │   │   ├── CoreOptimizer.java        # Step 3: Tree Shaking, Constant Folding, Dead Branches, LICM
    │   │   └── PatternPatcher.java       # Step 4: StringBuilder loops, Log stripping, Dead vars/imports
    │   └── output/
    │       ├── KeepRuleSynthesizer.java  # Step 5a: Generates valid ProGuard/R8 keep-rules.pro
    │       ├── GraphVisualizer.java      # Step 5b: Generates interactive dependency-tree.html
    │       └── ReportEmitter.java        # Step 5c: Non-destructive code generator & audit reports
    └── test/java/com/realr8/
        ├── XmlAnalyzerTest.java          # Tests XML cross-layer extraction
        ├── OptimizationPassesTest.java   # Tests individual compiler passes
        └── RealR8PipelineIntegrationTest.java # Tests complete pipeline end-to-end
```

---

## 3. Compiler Construction Theory Implemented

| Compiler Phase | Classical Concept | RealR8 Implementation |
|---|---|---|
| **Phase 1** | Abstract Syntax Trees (AST) | Uses JavaParser to construct strongly-typed AST nodes (`CompilationUnit`, `MethodDeclaration`, `BinaryExpr`). |
| **Phase 2a** | Interprocedural Call Graph & Live Analysis | Builds directed graph $G = (V, E)$. Computes BFS Reachability from Android roots (Manifest components, lifecycle methods, layout `android:onClick` handlers). Prunes $V \setminus L$. |
| **Phase 2b** | Lexical Scoping & Symbol Tables | Hierarchical cactus stack (`Global` $\to$ `Class` $\to$ `Method` $\to$ `Block` / `Loop`). Climbs parent pointers for lexical lookups; tracks read/write reference counts. |
| **Phase 3** | Constant Folding & Propagation | Bottom-up algebraic reduction on AST binary operators (`+`, `-`, `*`, `/`, `%`, `&&`, `||`, comparisons) and constant inlining of `static final` guards. |
| **Phase 3** | Control-Flow Simplification (DCE) | Eliminates dead `if (false)` guards, substitutes live `else` branches, and eliminates dead `while (false)` loops. |
| **Phase 3** | Loop-Invariant Code Motion (LICM) | Analyzes loop bodies for object allocations (e.g., anonymous listeners `View.OnClickListener`) invariant to induction variables and hoists them before the loop. |
| **Phase 4** | Peephole & AST Rewriting | Rewrites quadratic string concatenation (`+=`) inside loops into `java.lang.StringBuilder`. Strips `Log.d` / `Log.v` statements. |
| **Phase 5** | Non-Destructive Code Generation | Emits refactored ASTs to target destination preserving relative package structures while omitting pruned dead classes. Synthesizes formal keep-rules and dependency visual graphs. |

---

## 4. Build and Run Instructions

### Prerequisites
- **Java Development Kit (JDK):** Version 11 or higher (OpenJDK 11, 17, or 21 supported).
- **Apache Maven:** Version 3.6 or higher (`mvn`).

### Step 1: Compile and Package
Build the executable fat JAR using Maven:
```bash
mvn clean package
```
This produces `target/realr8-1.0.0-shaded.jar` containing all bundled dependencies.

### Step 2: Execute CLI
```bash
java -jar target/realr8-1.0.0-shaded.jar <path-to-android-project> [output-directory]
```

#### Example with Built-in Sample App:
```bash
java -jar target/realr8-1.0.0-shaded.jar sample-android-app realr8-output
```
*(If no output directory is specified, it defaults to `./realr8-output`)*

---

## 5. Non-Destructive Guarantee & Generated Artifacts

RealR8 **never** alters the source Android project in place. All optimized outputs are written to the output directory:

1. **Optimized Java Source Files (`<output-dir>/app/src/main/java/...`):**
   - Exact mirror of original package hierarchy.
   - Dead classes (e.g., `DeadUtility.java`) are completely tree-shaken and excluded from the output.
2. **`keep-rules.pro`:**
   - Production-ready ProGuard / R8 configuration preserving Manifest components, layout `onClick` handlers, and custom XML views.
3. **`dependency-tree.html`:**
   - Interactive dependency graph rendered with Mermaid.js showing green roots, blue reachable elements, and red pruned nodes, along with a searchable shortest-path provenance table.
4. **`optimization-report.html` & `optimization-report.md`:**
   - Quantitative metrics (byte size reduction %, LOC reduction %, transformation counts) and comprehensive audit diff log showing side-by-side Before/After code snippets.

---

## 6. Viva & Academic Demo Checklist

For presenting this project to an examiner or instructor:
1. **Show Call Graph BFS Reachability:** Open `realr8-output/dependency-tree.html` in any browser to demonstrate the visual distinction between Root nodes, Live nodes, and Dead nodes (`DeadUtility` and uncalled methods).
2. **Show Tree Shaking in File System:** Compare `sample-android-app/app/src/main/java/com/demo/app/DeadUtility.java` (present in input) against `realr8-output/app/src/main/java/com/demo/app/` (`DeadUtility.java` omitted).
3. **Show Constant Folding & Dead Branch Pruning:** Open `realr8-output/app/src/main/java/com/demo/app/MainActivity.java` and compare with `sample-android-app` to show:
   - `24 * 60 * 60` folded into constant.
   - `if (DEBUG_FLAG)` branch completely eliminated.
   - `if (10 > 20) ... else ...` folded directly into the live `else` branch body.
4. **Show Loop Optimizations:**
   - String concatenation transformed into `StringBuilder`.
   - `View.OnClickListener` hoisted outside the loop body (`hoisted_clickListener`).
5. **Show Automated Keep Rules:** Inspect `realr8-output/keep-rules.pro` to demonstrate cross-layer synthesis between `AndroidManifest.xml`, `activity_main.xml`, and the Java backend.
