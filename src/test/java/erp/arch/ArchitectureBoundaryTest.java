package erp.arch;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Tier 1 ArchUnit guardrails enforcing framework/pilot seam isolation from Milestone 1 onward.
 */
@AnalyzeClasses(packages = "erp", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureBoundaryTest {

    @ArchTest
    static final ArchRule frameworkCoreMustNeverDependOnPilotDomains =
            noClasses()
                    .that().resideInAPackage("erp.fw..")
                    .should().dependOnClassesThat().resideInAPackage("erp.pilot..")
                    .allowEmptyShould(true)
                    .because("erp.fw must stay 100% domain-agnostic for Phase 2 ERP modules");

    @ArchTest
    static final ArchRule databaseLayerMustNotDependOnWebOrTemplates =
            noClasses()
                    .that().resideInAPackage("erp.fw.db..")
                    .should().dependOnClassesThat().resideInAnyPackage("io.javalin..", "gg.jte..")
                    .allowEmptyShould(true)
                    .because("Database and transaction primitives must be decoupled from HTTP and HTML layers");
}
