package erp.fw.web;

import io.javalin.Javalin;

/**
 * Extension seam allowing domain modules (Phase 1 Music Pilot, Phase 2 ERP Core & custom modules)
 * to register HTML routes on ErpWebServer without coupling erp.fw to any domain package.
 */
@FunctionalInterface
public interface WebModule {
    void registerRoutes(Javalin app, WebSupport web);
}
