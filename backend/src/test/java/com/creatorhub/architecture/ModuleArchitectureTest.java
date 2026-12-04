package com.creatorhub.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.persistence.Entity;
import org.springframework.web.bind.annotation.RestController;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.modules.syntax.ModuleRuleDefinition.modules;

@AnalyzeClasses(packages = "com.creatorhub", importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleArchitectureTest {

    @ArchTest
    static final ArchRule modulesAreAcyclic =
            modules().definedByPackages("com.creatorhub.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule persistenceStaysInItsModule =
            modules().definedByPackages("com.creatorhub.(*)..").should().onlyDependOnEachOtherThroughClassesThat()
                    .resideOutsideOfPackages("com.creatorhub..entity..", "com.creatorhub..repository..");

    @ArchTest
    static final ArchRule sharedInfrastructureDoesNotDependOnBusinessModules =
            noClasses().that().resideInAnyPackage("com.creatorhub.shared..", "com.creatorhub.config..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "com.creatorhub.auth..", "com.creatorhub.user..", "com.creatorhub.creator..",
                            "com.creatorhub.membership..", "com.creatorhub.subscription..", "com.creatorhub.billing..",
                            "com.creatorhub.post..", "com.creatorhub.media..", "com.creatorhub.medialibrary..", "com.creatorhub.community..",
                            "com.creatorhub.notification..", "com.creatorhub.analytics..",
                            "com.creatorhub.moderation..", "com.creatorhub.admin..");

    @ArchTest
    static final ArchRule persistenceIsIndependentOfWeb =
            noClasses().that().resideInAnyPackage("com.creatorhub..entity..", "com.creatorhub..repository..")
                    .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web..", "jakarta.servlet..");

    @ArchTest
    static final ArchRule webContractsDoNotExposeEntities =
            noClasses().that().areAnnotatedWith(RestController.class).or().resideInAPackage("com.creatorhub..dto..")
                    .should().dependOnClassesThat().areAnnotatedWith(Entity.class);

    @ArchTest
    static final ArchRule onlyBillingIntegratesWithStripe =
            noClasses().that().resideOutsideOfPackage("com.creatorhub.billing..")
                    .should().dependOnClassesThat().resideInAPackage("com.stripe..");
}
