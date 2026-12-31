// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import javax.imageio.ImageIO;
import net.rptools.maptool.client.MapTool;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.builder.api.ConfigurationBuilderFactory;

/** Owns the startup diagnostics for one windowless MapTool process. */
final class NativeApplication {
    private NativeApplication() {}

    static LoggerContext initialize() {
        OfflinePreferencesFactory.install();
        var builder = ConfigurationBuilderFactory.newConfigurationBuilder();
        builder.setConfigurationName("native-headless");
        builder.add(builder.newAppender("diagnostics", "Console").addAttribute("target", "SYSTEM_ERR")
                .add(builder.newLayout("PatternLayout").addAttribute("pattern", "%level %logger - %msg%n")));
        builder.add(builder.newRootLogger(Level.INFO).add(builder.newAppenderRef("diagnostics")));
        var configuration = builder.build(false);
        configuration.getProperties().put("hostName", "headless");
        var context = Configurator.initialize(NativeApplication.class.getClassLoader(), configuration);
        if (context == null || context.getConfiguration() != configuration) {
            configuration.stop();
            throw new IllegalStateException("Headless logging configuration unavailable");
        }
        try {
            // MapTool's static preferences load image resources before this method can run.
            ImageIO.setUseCache(false);
            MapTool.initializeHeadlessApplication();
            LogManager.getLogger(NativeApplication.class).info("Native MapTool application initialized");
            return context;
        } catch (RuntimeException | Error failure) {
            context.close();
            throw failure;
        }
    }
}
