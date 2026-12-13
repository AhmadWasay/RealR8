# REALR8 DUAL FRONT-END (JAVA + KOTLIN) COMPILER AUDIT & CROSS-VERIFICATION PROMPT

```text
========================================================================================
SYSTEM SPECIFICATION: REALR8 — TRANSPARENT, LIFECYCLE-AWARE STATIC COMPILER OPTIMIZER
ARCHITECTURE: DUAL FRONT-END (JAVAPARSER AST + JETBRAINS KOTLIN PSI) + UNIFIED IR
ACADEMIC DOMAIN: UNIVERSITY SEMESTER PROJECT IN COMPILER CONSTRUCTION
TARGET COMPATIBILITY: Java 11+ (Built & Verified on OpenJDK 21 + Apache Maven 3.9.6)
CORE DEPENDENCIES:
  - com.github.javaparser:javaparser-symbol-solver-core:3.26.2  (Java AST Front-End)
  - org.jetbrains.kotlin:kotlin-compiler-embeddable:1.9.25      (Kotlin PSI Front-End)
  - javax.xml.parsers / org.w3c.dom                             (Built-in XML DOM Parser)
  - org.junit.jupiter:junit-jupiter:5.10.2                      (JUnit 5 Test Suite)
  - maven-shade-plugin:3.5.1 (ServicesResourceTransformer + ManifestResourceTransformer)
EXECUTABLE FAT JAR: target/realr8-1.0.0-shaded.jar (Main-Class: com.realr8.Main)
========================================================================================
```

---

## 1. CLI CONTRACT, GIT STATUS & BACKWARD-COMPATIBILITY GUARANTEES

1. **Git Status Check:** `git status` was checked prior to edits (`fatal: not a git repository`), so no Git branch existed to switch; backward compatibility was protected by keeping `sample-android-app/` and all existing Java public APIs (`DependencyAnalyzer.buildCallGraph(List<SourceUnit>, XmlMetadata)`, `ReportEmitter.emit(File, List<SourceUnit>, CallGraph, OptimizationMetrics)`, and all 3 original JUnit test suites) 100% intact.
2. **CLI Invocation:**
   ```bash
   java -jar target/realr8-1.0.0-shaded.jar <path-to-android-project> [output-directory]
   ```
   *(Default output directory: `<working-dir>/realr8-output`)*
3. **Strict Non-Destructive Guarantee:** Input Android projects are NEVER modified in place. Optimized `.java` and `.kt` files are emitted into `[output-directory]` preserving original `app/src/main/java` and `app/src/main/kotlin` directory paths; unreachable dead classes/files are omitted from output emission.
4. **Clean JVM Resource Disposal:** `KotlinProjectLoader` implements `AutoCloseable`, lazily initializes `KotlinCoreEnvironment` (zero Kotlin startup cost on pure-Java runs), sets `idea.use.native.fs.for.win=false` and `java.awt.headless=true`, and disposes its IntelliJ `Disposable` deterministically via `Disposer.dispose(...)` so CLI processes and JUnit tests terminate immediately with zero thread leaks.

---

## 2. COMPLETE SOURCE & SAMPLE REPOSITORY MAP (22 Main Classes, 6 Test Suites, 2 Sample Apps)

```text
RealR8/
├── pom.xml                                     # Java 11, JavaParser 3.26.2, kotlin-compiler-embeddable 1.9.25,
│                                               # JUnit 5.10.2, maven-shade-plugin (ServicesResourceTransformer + filters)
├── src/main/java/com/realr8/
│   ├── Main.java                               # 5-phase Dual Front-End + Unified IR CLI orchestrator
│   ├── ir/                                     # STEP 1: Language-Neutral Unified Intermediate Representation
│   │   ├── SourceLanguage.java                 # Enum { JAVA, KOTLIN }
│   │   ├── IrMethod.java                       # Method/function IR + annotations + CallReference(METHOD/CTOR/CLASS)
│   │   ├── IrClass.java                        # Class/interface/data class/object/companion/FileNameKt facade IR
│   │   └── IrProject.java                      # Unified IR container + XmlMetadata + cross-package FQN resolver
│   ├── model/
│   │   ├── OptimizationMetrics.java            # Tracks patch counts, byte/LOC sizes, and Java vs. Kotlin file counts
│   │   ├── PatchDiff.java                      # Discrete file/line/rule/before/after transformation audit record
│   │   └── SymbolTable.java                    # Hierarchical cactus stack (GLOBAL -> CLASS -> METHOD -> BLOCK/LOOP)
│   ├── frontend/
│   │   ├── XmlAnalyzer.java                    # Step 1a: DOM parser for Manifest (<activity>/<service>/<receiver>/<provider>)
│   │   │                                       #          & layout XMLs (android:onClick + custom Views)
│   │   ├── JavaProjectLoader.java              # Step 1b: JavaParser AST loader + extractIrClasses() Unified IR adapter
│   │   └── KotlinProjectLoader.java            # Step 1c: JetBrains KotlinCoreEnvironment + PsiManager PSI loader
│   │                                           #          (scans app/src/main/java & app/src/main/kotlin) + IR extractor
│   ├── analysis/
│   │   ├── DependencyAnalyzer.java             # Step 2a: Unified IR Cross-Language Call Graph G=(V,E) + fixpoint BFS
│   │   ├── ScopeAnalyzer.java                  # Step 2b: Java AST cactus SymbolTable builder (+ analyzeKotlin delegate)
│   │   └── KotlinScopeAnalyzer.java            # Step 2b: Kotlin PSI cactus SymbolTable builder & ref counter
│   ├── optimizer/
│   │   ├── CoreOptimizer.java                  # Step 3 (Java): Tree Shaking, Constant Folding, Dead Branches, LICM,
│   │   │                                       #                Lifecycle Callback Promotion
│   │   ├── PatternPatcher.java                 # Step 4 (Java): StringBuilder loops, Log.d/v strip, Dead vars & imports
│   │   ├── SourcePatcher.java                  # Safe offset-based TextEdit engine + descending apply + Safety Gate
│   │   ├── KotlinCoreOptimizer.java            # Step 3 (Kotlin): Passes K1-K5 (Tree Shaking, const val + folding,
│   │   │                                       #                  dead branches + post-return, loop LICM, callback hoisting)
│   │   └── KotlinPatternPatcher.java           # Step 4 (Kotlin): Loop StringBuilder, Log.d/v strip, side-effect-free
│   │                                           #                  dead vals, conservative unused import pruning
│   └── output/
│       ├── KeepRuleSynthesizer.java            # Step 5a: Java + Kotlin ProGuard/R8 keep-rules.pro generator
│       ├── GraphVisualizer.java                # Step 5b: Mermaid.js dependency-tree.html with [Java]/[Kotlin] tags
│       └── ReportEmitter.java                  # Step 5c: Non-destructive .java/.kt emitter + HTML/MD reports + Symbol Tables
├── src/test/java/com/realr8/
│   ├── XmlAnalyzerTest.java                    # Existing Java/XML test (preserved)
│   ├── OptimizationPassesTest.java             # Existing Java optimization test (preserved)
│   ├── RealR8PipelineIntegrationTest.java      # Existing Java end-to-end test (preserved)
│   ├── KotlinLoaderTest.java                   # New: Dual-dir .kt scan, PSI syntax check, IR extraction, Safety Gate rollback
│   ├── KotlinOptimizationPassesTest.java       # New: Cross-language reachability, Room/data/suspend/@Composable safety, K1-K5
│   └── MixedPipelineIntegrationTest.java       # New: Full mixed-project CLI run, path preservation, zero PsiErrorElements
├── sample-android-app/                         # Original pure-Java Android app (10 .java files — untouched)
└── sample-kotlin-android-app/                  # New mixed Kotlin + Java Android app (9 .kt + 1 .java + XMLs)
    └── app/src/main/
        ├── AndroidManifest.xml                 # MainActivity, NotificationFilterService, BootReceiver, FilterContentProvider
        ├── res/layout/activity_main.xml        # com.demo.ktapp.KotlinBadgeView + android:onClick="onRunFilterClicked"
        ├── java/com/demo/ktapp/
        │   ├── JavaAnalyticsBridge.java        # Java bridge called by Kotlin & calling back into Kotlin
        │   └── KotlinMetricsRegistry.kt        # Kotlin `object` singleton under java/ dir (tests dual-dir .kt scanning)
        └── kotlin/com/demo/ktapp/
            ├── MainActivity.kt                 # const val, folding, $template, dead branches, post-return, LICM, StringBuilder, logs
            ├── NotificationFilterService.kt    # onNotificationPosted + 1-hop helper isSpamPayload (arrayOf, Regex, Pattern.compile) + suspend fun
            ├── KotlinBadgeView.kt              # Custom Kotlin View: onDraw (Paint, intArrayOf) + dead helper
            ├── BootReceiver.kt                 # BroadcastReceiver root + constant fold + Log.d strip
            ├── FilterContentProvider.kt        # ContentProvider root (onCreate/query/getType/insert/delete/update)
            ├── FilterEntities.kt               # Room @Entity data class + @Dao interface + @Composable function
            ├── FormattingUtils.kt              # Top-level functions (FormattingUtilsKt facade: 1 live + 1 dead)
            └── DeadKotlinUtils.kt              # Completely unreachable Kotlin class (omitted by Tree Shaking)
```

---

## 3. DETAILED TECHNICAL SPECIFICATIONS TO CROSS-VERIFY

### A. Unified IR & Dual Front-End Ingestion
- **`JavaProjectLoader.extractIrClasses(...)`**:
  - Converts every Java `ClassOrInterfaceDeclaration` into `IrClass(SourceLanguage.JAVA)`.
  - Infers local variable & field types to resolve receiver method calls (`repo.save()`), and normalizes Kotlin-from-Java interop idioms (`KotlinMetricsRegistry.INSTANCE.incrementEventCount()` $\to$ `KotlinMetricsRegistry#incrementEventCount`, `MainActivity.Companion.createTag()` $\to$ `MainActivity#createTag` + `MainActivity.Companion#createTag`, `FormattingUtilsKt.formatBadgeSummary(...)` $\to$ `FormattingUtilsKt#formatBadgeSummary`).
- **`KotlinProjectLoader`**:
  - Normalizes `\r\n` $\to$ `\n` before parsing into `KtFile` so PSI `TextRange` offsets align 1:1 with `currentContent` string indices on Windows and Unix.
  - Scans `app/src/main/java` and `app/src/main/kotlin` (deduplicated via normalized canonical paths).
  - Extracts `KtClass` (`isDataClass`, `isInterface`), `KtObjectDeclaration` (`isObject`, `isCompanionObject`, `enclosingClassFqn`), and top-level `KtNamedFunction`s grouped under synthetic `<FileName>Kt` (honoring `@file:JvmName` if present).
  - Recognizes Kotlin calls without `new` (`JavaAnalyticsBridge()`, `NotificationRule(...)`), class literals (`DetailActivity::class.java`), qualified calls (`JavaAnalyticsBridge.recordLaunch(...)`), safe-qualified calls (`helper?.run()`), and type references.

### B. Cross-Language Dependency Analysis & Lexical Scoping
- **`DependencyAnalyzer.buildCallGraph(IrProject)`**:
  - Builds a single unified directed Call Graph $G = (V, E)$ across Java and Kotlin nodes.
  - Runs a **fixpoint BFS** loop from safe roots so activating a newly-reached class automatically activates and traverses its lifecycle hooks, `override` methods, constructors, and nested `companion object` / `object` declarations.
  - **Safe Root Protections:**
    - Manifest components (`<activity>`, `<service>`, `<receiver>`, `<provider>`) + Layout custom Views + XML `android:onClick` callbacks (Java & Kotlin).
    - Room annotations: `@Entity`, `@Dao`, `@Database`, `@Query`, `@Insert`, `@Update`, `@Delete`.
    - Kotlin-specific protections:
      - `override fun` inside live classes.
      - `data class` declarations (protects compiler-generated `copy`, `equals`, `hashCode`, `componentN`).
      - Top-level `object` singletons and `companion object` / nested `object` declarations inside live classes.
      - `@Composable` and `suspend` functions (conservatively protected as safe roots).
- **`KotlinScopeAnalyzer`**:
  - Uses `KtTreeVisitorVoid` to enter/exit `GLOBAL -> CLASS -> METHOD -> BLOCK/LOOP` scopes in `SymbolTable`.
  - Records fields, primary-constructor `val`/`var` properties, parameters, loop parameters, and local `val`/`var` declarations.
  - Counts lexical usages via `KtNameReferenceExpression` while excluding imports, package headers, type annotations, named argument labels (`foo(bar = 1)`), annotations, and qualified non-`this` selectors (`other.prop`).

### C. Safe Offset-Based Kotlin Rewriting & Syntax Safety Gate
- **`SourcePatcher`**:
  - `applyEdits(source, edits)` validates bounds and throws `IllegalArgumentException` on overlapping `TextEdit` spans, then applies replacements in descending `startOffset` order so untouched formatting and comments remain intact.
  - `applyWithSafetyGate(unit, loader, edits, label)` applies edits, re-parses the patched source into a fresh `KtFile` PSI tree, inspects `PsiTreeUtil.findChildrenOfType(ktFile, PsiErrorElement.class)`, and **rolls back the edit** with a warning if any `PsiErrorElement` is found.
  - Re-parsing between passes guarantees PSI offsets never go stale.

### D. Kotlin Optimization Passes
1. **`KotlinCoreOptimizer` (5 Passes):**
   - **Pass K1 (Tree Shaking):** Prunes unreachable helper `KtNamedFunction`s inside live files (`deadHelperInMain`, `unusedBadgeReset`, `unusedTopLevelFormat`); strictly preserves `override`, constructors, Room, `android:onClick`, `suspend`, `@Composable`, `data class` members, and externally referenced `companion object` factory methods (`MainActivity.Companion.createTag`). Completely dead `.kt` files (`DeadKotlinUtils.kt`) are omitted by `ReportEmitter`.
   - **Pass K2 (Constant Folding & `const val` Inlining):** Inlines `private const val` literals (`DEBUG_MODE`, `BASE_TIMEOUT_SEC`) and folds constant arithmetic (`60 * 1000 -> 60000`, `24 * 60 * 60 -> 86400`, `5 * 10 + 4 -> 54`, `100 + 25 -> 125`), boolean comparisons (`10 > 20 -> false`), and plain string concatenations (`"Welcome to " + "RealR8" + " Kotlin!" -> "Welcome to RealR8 Kotlin!"`), strictly skipping Kotlin `$template` interpolated strings and guarding against division by zero.
   - **Pass K3 (Dead Branch & Unreachable Code):** Eliminates `if (false)` (preserving `else` branch when present), simplifies `if (true)`, removes `while (false)`, and strips statements immediately following unconditional `return` or `throw` (`val deadAfterReturn = 999`).
   - **Pass K4 (Explicit Loop LICM):** Detects loop-invariant `val clickListener = object : View.OnClickListener { ... }` inside `for`/`while` loops and hoists it before the loop as `val hoisted_clickListener = ...`.
   - **Pass K5 (Lifecycle-Aware Callback Scope Promotion — Novelty Pillar A):** Targets hot callbacks (`onDraw`, `onBindViewHolder`, `onSensorChanged`, `onNotificationPosted`, `onTouchEvent`, `onScroll`, `getView`) and 1-hop helper functions (`isSpamPayload`). Promotes constant `arrayOf`/`listOf`/`intArrayOf`, `Regex("literal")`, `Pattern.compile("literal")`, `Paint()`, and `SimpleDateFormat("literal")` into `companion object` as `private val HOISTED_*` fields (creating or appending to `companion object`, or emitting file-level `private val` for top-level functions) and rebinds all local references.
2. **`KotlinPatternPatcher` (4 Passes + Final Syntax Safety Gate):**
   - **Loop StringBuilder:** Converts `var reportSummary = ""; for (...) { reportSummary += "Alert #$i; " }` to `val reportSummary_builder = StringBuilder(reportSummary)` + `.append(...)` + `reportSummary = reportSummary_builder.toString()` when safe (skips and logs a suggestion if `reportSummary` is read mid-loop).
   - **Debug Log Stripping:** Removes `Log.d(...)` and `Log.v(...)` statements while preserving `Log.i`, `Log.w`, and `Log.e`.
   - **Dead Local Variable Removal:** Eliminates unused local `val`/`var` declarations (`unusedCounter`, `unusedTag`) ONLY when their initializer is strictly side-effect-free (preserves `val launchCode = JavaAnalyticsBridge.recordLaunch("MainActivity")`).
   - **Unused Import Pruning:** Removes unused capitalized class imports (`java.util.Date`, `java.util.HashMap`, `java.util.LinkedList`, plus `android.util.Log` where all logs were stripped) while conservatively retaining wildcard (`*`), aliased (`as`), and lowercase extension/operator imports.
   - **Final Safety Gate:** Re-parses every emitted `.kt` file to verify zero `PsiErrorElement` nodes.

### E. Updated Output Emitters
- **`ReportEmitter`**: Emits both `.java` and `.kt` preserving `app/src/main/java` and `app/src/main/kotlin`; shows a Java vs. Kotlin file breakdown table in `optimization-report.html` & `optimization-report.md`; displays both `[Java]` and `[Kotlin]` scopes inside the collapsible Lexical Symbol Table inspector; uses ```` ```kotlin ```` fences for `.kt` diffs.
- **`GraphVisualizer`**: Labels every Mermaid node and provenance table row with `[Java]` / `[Kotlin]`.
- **`KeepRuleSynthesizer`**: Emits valid `-keep` rules for Kotlin Manifest components, custom Views, `onClick` handlers, Room `@Entity`/`@Dao`/`@Database`, Kotlin `data class` (`component*`/`copy*`), singleton `object` (`INSTANCE`), and `kotlin.Metadata`.

---

## 4. REPRODUCIBLE CROSS-VERIFICATION COMMANDS & EXPECTED METRICS

### Step 1: Build Fat JAR & Run All 6 Test Suites (7 Tests)
```bash
mvn clean package
```
**Expected Results:**
- `KotlinLoaderTest` (2 tests): PASS (including Syntax Safety Gate rollback verification)
- `KotlinOptimizationPassesTest` (1 test): PASS
- `MixedPipelineIntegrationTest` (1 test): PASS
- `OptimizationPassesTest` (1 test): PASS
- `RealR8PipelineIntegrationTest` (1 test): PASS
- `XmlAnalyzerTest` (1 test): PASS
- **Total:** `Tests run: 7, Failures: 0, Errors: 0, Skipped: 0` &rarr; `BUILD SUCCESS`
- Artifact generated: `target/realr8-1.0.0-shaded.jar`

### Step 2: Run Fat JAR on Original Pure-Java App (`sample-android-app`)
```bash
java -jar target/realr8-1.0.0-shaded.jar sample-android-app realr8-output
```
**Expected Summary:**
- `Source Files Analyzed: 10 Java (.java), 0 Kotlin (.kt)`
- `Source Files Emitted: 9 Java (.java), 0 Kotlin (.kt)` (`DeadUtility.java` pruned)
- `Total AST/PSI Patches: 64`
- `Byte Size Reduction: 11292 B -> 7839 B (30.6%)`
- `LOC Reduction: 303 -> 219 lines (27.7%)`
- Breakdown: `1` dead class, `3` dead methods, `15` constants folded, `5` dead branches, `4` callbacks hoisted, `1` loop StringBuilder, `9` logs stripped, `8` dead vars, `18` unused imports.

### Step 3: Run Fat JAR on Mixed Kotlin + Java App (`sample-kotlin-android-app`)
```bash
java -jar target/realr8-1.0.0-shaded.jar sample-kotlin-android-app realr8-kotlin-output
```
**Expected Summary:**
- `Source Files Analyzed: 1 Java (.java), 9 Kotlin (.kt)`
- `Source Files Emitted: 1 Java (.java), 8 Kotlin (.kt)` (`DeadKotlinUtils.kt` pruned)
- `Total AST/PSI Patches: 47`
- `Byte Size Reduction: 10470 B -> 8628 B (17.6%)`
- `LOC Reduction: 265 -> 216 lines (18.5%)`
- Breakdown: `1` dead class/file, `4` dead methods, `15` constants folded/inlined, `4` dead branches/post-return, `6` callbacks hoisted (1 explicit loop LICM + 5 hot-callback/1-hop promotions), `1` loop StringBuilder, `6` logs stripped, `4` dead vars, `6` unused imports.

### Step 4: Manual Spot-Check Checklist on `realr8-kotlin-output/`
1. **Non-Destructive & Path Preservation:**
   - `sample-kotlin-android-app/app/src/main/kotlin/com/demo/ktapp/DeadKotlinUtils.kt` still exists untouched.
   - `realr8-kotlin-output/app/src/main/kotlin/com/demo/ktapp/DeadKotlinUtils.kt` does NOT exist.
   - `realr8-kotlin-output/app/src/main/java/com/demo/ktapp/KotlinMetricsRegistry.kt` preserved under `java/`.
   - `realr8-kotlin-output/app/src/main/java/com/demo/ktapp/JavaAnalyticsBridge.java` preserved under `java/` with `10 * 60` folded to `600`, `Log.d` stripped, `Vector` import pruned, and `unusedJavaBridgeHelper` removed.
2. **Lifecycle Callback Hoisting (`NotificationFilterService.kt` & `KotlinBadgeView.kt`):**
   - `NotificationFilterService.kt` has a `companion object` containing `HOISTED_SPAM_WORDS`, `HOISTED_FILTER_REGEX`, and 1-hop helper `HOISTED_PROMO_URL_PATTERN`, while `suspend fun syncFilterRulesAsync()` remains intact with `return 125`.
   - `KotlinBadgeView.kt` has a `companion object` containing `HOISTED_BADGE_PAINT` and `HOISTED_BADGE_LEVELS`, with `unusedBadgeReset` pruned.
3. **Kotlin Passes (`MainActivity.kt`):**
   - `timeoutMs = 60000`, `secondsInDay = 86400`, `banner = "Welcome to RealR8 Kotlin!"`, intact `$timeoutMs` interpolation, `Log.w` preserved, `Log.d`/`Log.v` stripped, dead branches and `deadAfterReturn` removed, `reportSummary_builder` StringBuilder rewrite, `hoisted_clickListener` hoisted before loop, `launchCode = JavaAnalyticsBridge.recordLaunch(...)` preserved, `unusedCounter`/`unusedTag` removed, `deadHelperInMain` pruned, `companion object` `createTag()` preserved.
4. **Room & Safe Roots (`FilterEntities.kt` & `FilterContentProvider.kt`):**
   - `NotificationRule` (`@Entity data class`), `NotificationRuleDao` (`@Dao` + `@Query`/`@Insert`/`@Update`/`@Delete`), `@Composable fun FilterStatusChip`, and `FilterContentProvider` all preserved intact.
5. **Cross-Language Artifacts:**
   - `realr8-kotlin-output/dependency-tree.html`: Mermaid graph & provenance table show `[Java]` and `[Kotlin]` tags.
   - `realr8-kotlin-output/optimization-report.html`: Java vs. Kotlin file breakdown + collapsible Java & Kotlin Lexical Symbol Tables + 47 before/after diffs.
   - `realr8-kotlin-output/keep-rules.pro`: Includes `kotlin.Metadata`, Room rules, Kotlin Manifest components, `KotlinBadgeView`, `onRunFilterClicked`, `NotificationRule`, and `KotlinMetricsRegistry`.
