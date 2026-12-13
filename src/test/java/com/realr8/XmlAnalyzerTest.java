package com.realr8;

import com.realr8.frontend.XmlAnalyzer;
import com.realr8.frontend.XmlAnalyzer.XmlMetadata;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

public class XmlAnalyzerTest {

    @Test
    public void testAnalyzeManifestAndLayouts() {
        File sampleApp = new File("sample-android-app");
        assertTrue(sampleApp.exists(), "sample-android-app directory should exist");

        XmlAnalyzer analyzer = new XmlAnalyzer();
        XmlMetadata metadata = analyzer.analyzeProject(sampleApp);

        assertEquals("com.demo.app", metadata.getPackageName());
        assertTrue(metadata.getComponents().containsKey("com.demo.app.MainActivity"));
        assertTrue(metadata.getComponents().containsKey("com.demo.app.DetailActivity"));
        assertTrue(metadata.getComponents().containsKey("com.demo.app.BackgroundSyncService"));
        assertTrue(metadata.getComponents().containsKey("com.demo.app.NetworkReceiver"));
        assertTrue(metadata.getComponents().containsKey("com.demo.app.AppDataProvider"));

        assertTrue(metadata.getComponents().get("com.demo.app.MainActivity").isLauncher());
        assertFalse(metadata.getComponents().get("com.demo.app.DetailActivity").isLauncher());

        assertTrue(metadata.getOnClickCallbacks().contains("onCalculateClicked"));
        assertTrue(metadata.getOnClickCallbacks().contains("onOpenDetailClicked"));

        assertTrue(metadata.getCustomViewClasses().contains("com.demo.app.CustomBadgeView"));
    }
}
