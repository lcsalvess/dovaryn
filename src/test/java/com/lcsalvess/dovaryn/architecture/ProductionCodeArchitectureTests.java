package com.lcsalvess.dovaryn.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.lcsalvess.dovaryn.DovarynApplication;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Set;
import org.slf4j.Logger;

/**
 * Enforces architectural rules on production code, including package
 * boundaries, cycle-free slices and safe exception logging.
 */
@SuppressWarnings("unused")
@AnalyzeClasses(
    packagesOf = DovarynApplication.class,
    importOptions = ImportOption.DoNotIncludeTests.class
)
public class ProductionCodeArchitectureTests {

  @ArchTest
  public static final ArchRule CONTROLLERS_MUST_NOT_ACCESS_REPOSITORIES =
      noClasses()
          .that().resideInAPackage("..controller..")
          .should().dependOnClassesThat()
          .resideInAPackage("..repository..");

  @ArchTest
  public static final ArchRule SERVICES_MUST_NOT_DEPEND_ON_CONTROLLERS =
      noClasses()
          .that().resideInAPackage("..service..")
          .should().dependOnClassesThat()
          .resideInAPackage("..controller..");

  @ArchTest
  public static final ArchRule REPOSITORIES_MUST_NOT_DEPEND_ON_SERVICES =
      noClasses()
          .that().resideInAPackage("..repository..")
          .should().dependOnClassesThat()
          .resideInAPackage("..service..");

  @ArchTest
  public static final ArchRule ENTITIES_MUST_NOT_DEPEND_ON_APPLICATION_LAYERS =
      noClasses()
          .that().resideInAPackage("..entity..")
          .should().dependOnClassesThat()
          .resideInAnyPackage(
              "..controller..",
              "..service..",
              "..repository..",
              "..dto.."
          );

  private static final Set<String> LOG_METHODS =
      Set.of("trace", "debug", "info", "warn", "error");

  private static final DescribedPredicate<JavaMethodCall> LOG_CALL_WITH_THROWABLE =
      DescribedPredicate.describe(
          "log a Throwable argument",
          call -> call.getTargetOwner().isAssignableTo(Logger.class)
              && LOG_METHODS.contains(call.getName())
              && call.getTarget().getRawParameterTypes().stream()
                  .anyMatch(type -> type.isAssignableTo(Throwable.class))
      );

  // Exceptions can carry sensitive data. Log sanitized metadata instead,
  // such as the exception type. Calls that pass a Throwable through an
  // Object parameter are covered by the NoThrowableInLogCalls Checkstyle rule.
  @ArchTest
  public static final ArchRule LOGGERS_MUST_NOT_RECEIVE_THROWABLES =
      noClasses()
          .should().callMethodWhere(LOG_CALL_WITH_THROWABLE);

  @ArchTest
  public static final ArchRule PACKAGES_MUST_BE_FREE_OF_CYCLES =
      slices()
          .matching("com.lcsalvess.dovaryn.(*)..")
          .should()
          .beFreeOfCycles();

  @ArchTest
  public static final ArchRule SERVICES_MUST_NOT_DEPEND_ON_WEB =
      noClasses()
          .that().resideInAPackage("..service..")
          .should().dependOnClassesThat()
          .resideInAPackage("..web..");

  @ArchTest
  public static final ArchRule SERVICES_MUST_NOT_DEPEND_ON_EXTERNAL_INTEGRATIONS =
      noClasses()
          .that().resideInAPackage("..service..")
          .should().dependOnClassesThat()
          .resideInAPackage("..external..");
}
