package com.lcsalvess.dovaryn.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.lcsalvess.dovaryn.DovarynApplication;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.web.bind.annotation.RestController;

/**
 * Enforces architectural boundaries for test code.
 */
@SuppressWarnings("unused")
@AnalyzeClasses(
    packagesOf = DovarynApplication.class,
    importOptions = ImportOption.OnlyIncludeTests.class
)
public class TestCodeArchitectureTests {

  // Top-level test controllers inside the application package are picked up
  // by component scanning and leak their routes into other test contexts.
  @ArchTest
  public static final ArchRule TEST_CONTROLLERS_MUST_STAY_OUTSIDE_APPLICATION_PACKAGE =
      noClasses()
          .that().areAnnotatedWith(RestController.class)
          .and().areTopLevelClasses()
          .should().resideInAPackage("com.lcsalvess.dovaryn..")
          // No matching class is the expected state.
          .allowEmptyShould(true);
}
