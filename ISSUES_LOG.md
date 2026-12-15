# RealR8 Engineering Issue Log

| ID | Status | Component | Summary | Resolution / Next Step |
| :--- | :--- | :--- | :--- | :--- |
| **#1** | Resolved | `XmlAnalyzer`, `DependencyAnalyzer` | Room annotations (`@Entity`, `@Dao`, `@Database`) and `<provider>` tags needed safe-root protection against Tree Shaking. | Added `<provider>` extraction and Room/`@Override` root guards; verified in `OptimizationPassesTest`. |
| **#2** | Resolved | `CoreOptimizer`, `KotlinCoreOptimizer` | Initial LICM only handled explicit `for` loops; needed Android hot-callback hoisting and Kotlin `.kt` support. | Implemented Dual Front-End (Kotlin PSI + Unified IR), callback scope promotion (`static final` / `companion object`), and `SourcePatcher` PSI Safety Gate. |
| **#3** | Open | `KotlinCoreOptimizer` | `kotlinc` rejects `companion object` inside Kotlin `inner class` even though PSI parsing succeeds. | Guard `KtClass.isInner()` and hoist to enclosing outer class `companion object`. |
| **#4** | Open | `CoreOptimizer`, `KotlinCoreOptimizer` | Mutable hoisted objects (`Paint`, `SimpleDateFormat`) need mutability/escape checks for multi-threaded safety. | Planned intra-procedural read-only & escape analysis pass. |
| **#5** | In Progress | Documentation | Formalize team contribution matrix and issue tracking in repository. | Tracked via Pull Request linking this file and `CONTRIBUTIONS.md`. |
