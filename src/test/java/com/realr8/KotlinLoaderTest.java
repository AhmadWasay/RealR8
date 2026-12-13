package com.realr8;

import com.realr8.frontend.KotlinProjectLoader;
import com.realr8.frontend.KotlinProjectLoader.KotlinSourceUnit;
import com.realr8.frontend.XmlAnalyzer;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import com.realr8.ir.IrClass;
import com.realr8.ir.IrMethod;
import com.realr8.ir.SourceLanguage;
import com.realr8.optimizer.SourcePatcher;
import com.realr8.optimizer.SourcePatcher.TextEdit;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

public class KotlinLoaderTest {

    @Test
    public void testLoadKotlinFilesFromBothJavaAndKotlinDirsAndExtractIr() throws Exception {
        File sampleApp = new File("sample-kotlin-android-app");
        assertTrue(sampleApp.exists(), "sample-kotlin-android-app directory should exist");

        XmlMetadata xmlMetadata = new XmlAnalyzer().analyzeProject(sampleApp);

        try (KotlinProjectLoader loader = new KotlinProjectLoader()) {
            List<KotlinSourceUnit> ktUnits = loader.loadProject(sampleApp);
            assertEquals(9, ktUnits.size(), "Should load all 9 .kt files across app/src/main/kotlin and app/src/main/java");

            // Confirm .kt files from BOTH kotlin/ and java/ directories were discovered
            boolean foundUnderKotlinDir = ktUnits.stream()
                    .anyMatch(u -> u.getRelativePath().toString().replace('\\', '/').contains("app/src/main/kotlin/"));
            boolean foundUnderJavaDir = ktUnits.stream()
                    .anyMatch(u -> u.getRelativePath().toString().replace('\\', '/').contains("app/src/main/java/com/demo/ktapp/KotlinMetricsRegistry.kt"));
            assertTrue(foundUnderKotlinDir, "Should scan .kt files under app/src/main/kotlin");
            assertTrue(foundUnderJavaDir, "Should scan .kt files under app/src/main/java");

            // Every loaded KtFile must have zero PsiErrorElement nodes
            for (KotlinSourceUnit unit : ktUnits) {
                assertTrue(loader.isSyntacticallyValid(unit.getKtFile()),
                        "Parsed Kotlin file should have zero PsiErrorElements: " + unit.getRelativePath());
            }

            // Extract Unified IR classes
            List<IrClass> irClasses = loader.extractIrClasses(ktUnits, xmlMetadata);
            Map<String, IrClass> byFqn = irClasses.stream()
                    .collect(Collectors.toMap(IrClass::getFullyQualifiedName, Function.identity(), (a, b) -> a));

            assertTrue(byFqn.containsKey("com.demo.ktapp.MainActivity"));
            assertEquals(SourceLanguage.KOTLIN, byFqn.get("com.demo.ktapp.MainActivity").getLanguage());

            // Companion object
            assertTrue(byFqn.containsKey("com.demo.ktapp.MainActivity.Companion"));
            assertTrue(byFqn.get("com.demo.ktapp.MainActivity.Companion").isCompanionObject());

            // Data class + Room @Entity
            IrClass ruleClass = byFqn.get("com.demo.ktapp.NotificationRule");
            assertNotNull(ruleClass);
            assertTrue(ruleClass.isDataClass(), "NotificationRule should be recognized as data class");
            assertTrue(ruleClass.hasAnnotation("Entity"), "NotificationRule should carry @Entity annotation");

            // Room @Dao
            IrClass daoClass = byFqn.get("com.demo.ktapp.NotificationRuleDao");
            assertNotNull(daoClass);
            assertTrue(daoClass.hasAnnotation("Dao"));
            assertTrue(daoClass.isInterface());

            // Singleton object
            IrClass registryObj = byFqn.get("com.demo.ktapp.KotlinMetricsRegistry");
            assertNotNull(registryObj);
            assertTrue(registryObj.isObject(), "KotlinMetricsRegistry should be recognized as object singleton");

            // Synthetic FileNameKt top-level facade
            IrClass formattingFacade = byFqn.get("com.demo.ktapp.FormattingUtilsKt");
            assertNotNull(formattingFacade, "Top-level functions should group under FormattingUtilsKt facade");
            assertTrue(formattingFacade.isTopLevelFacade());

            // @Composable top-level function
            IrClass entitiesFacade = byFqn.get("com.demo.ktapp.FilterEntitiesKt");
            assertNotNull(entitiesFacade);
            boolean hasComposable = entitiesFacade.getMethods().stream()
                    .anyMatch(m -> "FilterStatusChip".equals(m.getName()) && m.isComposable());
            assertTrue(hasComposable, "@Composable function should be flagged in IrMethod");

            // suspend function
            IrClass serviceClass = byFqn.get("com.demo.ktapp.NotificationFilterService");
            assertNotNull(serviceClass);
            boolean hasSuspend = serviceClass.getMethods().stream()
                    .anyMatch(m -> "syncFilterRulesAsync".equals(m.getName()) && m.isSuspend());
            assertTrue(hasSuspend, "suspend function should be flagged in IrMethod");

            // XML onClick callback on Kotlin class
            boolean hasOnClick = byFqn.get("com.demo.ktapp.MainActivity").getMethods().stream()
                    .anyMatch(m -> "onRunFilterClicked".equals(m.getName()) && m.isXmlCallback());
            assertTrue(hasOnClick, "onRunFilterClicked should be flagged as XML onClick callback");
        }
    }

    @Test
    public void testSourcePatcherOverlapValidationAndSafetyGateRollback() {
        // Overlapping edits must throw IllegalArgumentException
        assertThrows(IllegalArgumentException.class, () ->
                SourcePatcher.applyEdits("abcdef", List.of(
                        new TextEdit(1, 4, "X"),
                        new TextEdit(3, 5, "Y")
                ))
        );

        // Safety Gate must roll back syntactically broken Kotlin edits
        try (KotlinProjectLoader loader = new KotlinProjectLoader()) {
            String validKotlin = "package demo\nclass Sample {\n    fun ok(): Int = 1\n}\n";
            var ktFile = loader.parseText("Sample.kt", validKotlin);
            KotlinSourceUnit unit = new KotlinSourceUnit(
                    new File("Sample.kt"), new File("Sample.kt").toPath(), ktFile, validKotlin, validKotlin);

            // Attempt an edit that breaks Kotlin syntax (removes closing brace + corrupts fun keyword)
            boolean applied = SourcePatcher.applyWithSafetyGate(
                    unit, loader, new TextEdit(13, validKotlin.length(), "class {{{ broken syntax"), "BadEdit");

            assertFalse(applied, "Syntax Safety Gate must reject and roll back invalid Kotlin syntax");
            assertEquals(validKotlin, unit.getCurrentContent(), "Original valid Kotlin source must remain intact after rollback");
            assertTrue(loader.isSyntacticallyValid(unit.getKtFile()));
        }
    }
}
