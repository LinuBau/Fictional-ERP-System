package erp.arch;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import erp.fw.core.Workflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

/**
 * Tier 1 ArchUnit guardrails enforcing framework/pilot seam isolation and 100% stateless Workflows.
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
    static final ArchRule engineAndDatabaseLayersMustNotDependOnWebOrTemplates =
            noClasses()
                    .that().resideInAnyPackage("erp.fw.core..", "erp.fw.db..", "erp.fw.audit..", "erp.fw.auth..")
                    .should().dependOnClassesThat().resideInAnyPackage("io.javalin..", "gg.jte..", "jakarta.servlet..")
                    .allowEmptyShould(true)
                    .because("Transactional engine primitives must be decoupled from HTTP and HTML layers");

    @ArchTest
    static final ArchRule workflowImplementationsMustHaveOnlyFinalFields =
            fields()
                    .that().areDeclaredInClassesThat().implement(Workflow.class)
                    .should().beFinal()
                    .allowEmptyShould(true)
                    .because("Workflows are singleton stateless components executed concurrently by virtual threads");

    @ArchTest
    static final ArchRule workflowImplementationsMustNotHoldThreadLocalsOrMutableCollections =
            noFields()
                    .that().areDeclaredInClassesThat().implement(Workflow.class)
                    .should().haveRawType(ThreadLocal.class)
                    .orShould().haveRawType(ArrayList.class)
                    .orShould().haveRawType(HashMap.class)
                    .orShould().haveRawType(HashSet.class)
                    .orShould().haveRawType(ConcurrentHashMap.class)
                    .allowEmptyShould(true)
                    .because("All workflow state must arrive via immutable WorkflowContext and input record I");

    @ArchTest
    static final ArchRule workflowImplementationsMustNotDependOnHttpOrTemplates =
            classes()
                    .that().implement(Workflow.class)
                    .should().onlyDependOnClassesThat()
                    .resideOutsideOfPackages("io.javalin..", "gg.jte..", "jakarta.servlet..")
                    .allowEmptyShould(true)
                    .because("Workflows execute pure domain + SQL logic without touching HTTP or HTML views");
}
