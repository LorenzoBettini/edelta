package edelta.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static edelta.edelta.EdeltaPackage.Literals.EDELTA_TEST_MODEL_PATH__PATH;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.DerivedStateAwareResource;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.validation.Issue;
import org.eclipse.xtext.workspace.FileProjectConfig;
import org.eclipse.xtext.workspace.ProjectConfigAdapter;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.google.inject.Provider;

import edelta.edelta.EdeltaProgram;
import edelta.lib.EdeltaModelManager;
import edelta.resource.derivedstate.EdeltaModelPreview;
import edelta.tests.injectors.EdeltaInjectorProviderFaultyPreviewInterpreter;
import edelta.validation.EdeltaValidator;

/**
 * Verifies preview failures retain normal evolved Ecore and release private models.
 *
 * @author Lorenzo Bettini
 */
@RunWith(XtextRunner.class)
@InjectWith(EdeltaInjectorProviderFaultyPreviewInterpreter.class)
public class EdeltaModelPreviewFailureTest extends EdeltaAbstractTest {
	private static final Path DATA = Path.of("../edelta.testdata/testdata/simpleTestData");

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	@Inject
	private Provider<XtextResourceSet> resourceSetProvider;

	@Test
	public void setupFailureFallsBackToEcoreInterpretation() throws Exception {
		var program = parse("setup.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly("SETUP");
		assertThat(derivedStateHelper.getCopiedEPackagesMap(program.eResource())
			.get("mypackage").getEClassifier("Renamed")).isNotNull();
		var issues = validationTestHelper.validate(program).stream()
			.filter(issue -> EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE.equals(issue.getCode()))
			.toList();
		assertThat(issues).hasSize(1);
		assertThat(issues.getFirst().getSeverity()).isEqualTo(Severity.ERROR);
		assertThat(issues.getFirst().getMessage()).contains("initialize model preview");
	}

	@Test
	public void finalCopyFailurePublishesNoPartialModels() throws Exception {
		var program = parse("final.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly("FINAL_COPY");
		assertThat(derivedStateHelper.getCopiedEPackagesMap(program.eResource())
			.get("mypackage").getEClassifier("Renamed")).isNotNull();
		var issues = validationTestHelper.validate(program).stream()
			.filter(issue -> EdeltaValidator.MODEL_PREVIEW_FAILURE.equals(issue.getCode()))
			.toList();
		assertThat(issues).hasSize(1);
		var issue = issues.getFirst();
		var body = program.getModifyEcoreOperations().getFirst().getBody();
		var node = NodeModelUtils.getNode(body);
		assertThat(issue.getSeverity()).isEqualTo(Severity.ERROR);
		assertThat(issue.getOffset()).isEqualTo(node.getOffset());
		assertThat(issue.getLength()).isEqualTo(node.getLength());
		assertThat(issue.getMessage()).contains("final copy", "final.xmi");
	}

	@Test
	public void earlyRuntimeFailureUsesOperationBodyWithoutMigrator() throws Exception {
		var program = parse("pre-runtime.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly("INTERPRETATION");
		var issue = validationTestHelper.validate(program).stream()
			.filter(i -> EdeltaValidator.MODEL_PREVIEW_FAILURE.equals(i.getCode()))
			.findFirst().orElseThrow();
		var body = program.getModifyEcoreOperations().getFirst().getBody();
		assertThat(issue.getSeverity()).isEqualTo(Severity.ERROR);
		assertThat(issue.getOffset()).isEqualTo(NodeModelUtils.getNode(body).getOffset());
		assertThat(issue.getLength()).isEqualTo(NodeModelUtils.getNode(body).getLength());
		assertThat(issue.getMessage()).contains("runtime setup before migrator assignment");
	}

	@Test
	public void finalCopyFailureBeforeRootHasNoObjectContext() throws Exception {
		var program = parse("before-root.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly("FINAL_COPY");
		assertThat(preview.getFailures().getFirst().objectContext()).isNull();
		var issue = validationTestHelper.validate(program).stream()
			.filter(i -> EdeltaValidator.MODEL_PREVIEW_FAILURE.equals(i.getCode()))
			.findFirst().orElseThrow();
		assertThat(issue.getMessage()).contains("before-root.xmi", "copy setup failure")
			.doesNotContain("resource root");
	}

	@Test
	public void callbackWithoutActiveExpressionUsesOperationBody() throws Exception {
		var program = parse("callback.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly("MIGRATION");
		var issue = validationTestHelper.validate(program).stream()
			.filter(i -> EdeltaValidator.MODEL_PREVIEW_FAILURE.equals(i.getCode()))
			.findFirst().orElseThrow();
		var body = program.getModifyEcoreOperations().getFirst().getBody();
		assertThat(issue.getOffset()).isEqualTo(NodeModelUtils.getNode(body).getOffset());
		assertThat(issue.getMessage()).contains("callback.xmi", "callback without source");
	}

	@Test
	public void cancelledValidationUsesTheInterpreterCancellationPath() throws Exception {
		var program = parse("cancel.xmi");
		var issues = validationTestHelper.validate(program);
		assertThat(issues).anyMatch(issue -> EdeltaValidator.INTERPRETER_TIMEOUT.equals(issue.getCode()))
			.noneMatch(issue -> EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode()));
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getFailures()).isEmpty();
		assertThat(preview.getModels()).isEmpty();
	}

	@Test
	public void unavailableValidationUsesTheSelectedInputFallback() throws Exception {
		var program = parse("unavailable.xmi");
		var issues = validationTestHelper.validate(program);
		assertThat(issues).filteredOn(issue ->
			EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode())).singleElement()
			.satisfies(issue -> {
				var node = NodeModelUtils.findNodesForFeature(program.getTestModels().getPaths().getFirst(),
					EDELTA_TEST_MODEL_PATH__PATH).getFirst();
				assertThat(issue.getOffset()).isEqualTo(node.getOffset());
				assertThat(issue.getLength()).isEqualTo(node.getLength());
				assertThat(issue.getMessage()).contains("EMF could not complete validation");
			});
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getFailures()).isEmpty();
		assertThat(preview.getModels()).hasSize(1);
	}

	@Test
	public void fatalValidationErrorEscapesTheInterpreter() {
		assertThatThrownBy(() -> parse("fatal.xmi"))
			.isInstanceOf(AssertionError.class).hasMessage("fatal validation error");
	}

	@Test
	public void unavailableWarningCanUseTheExecutedOperation() throws Exception {
		var program = parse("operation-fallback.xmi");
		var node = NodeModelUtils.getNode(program.getModifyEcoreOperations().getFirst().getBody());
		assertThat(validationTestHelper.validate(program)).filteredOn(issue ->
			EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode()))
			.singleElement().satisfies(issue -> {
				assertThat(issue.getOffset()).isEqualTo(node.getOffset());
				assertThat(issue.getLength()).isEqualTo(node.getLength());
			});
	}

	@Test
	public void emfWarningDoesNotClaimInvalidity() throws Exception {
		var program = parse("warning.xmi");
		assertThat(validationTestHelper.validate(program)).filteredOn(issue ->
			EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode()))
			.singleElement().satisfies(issue -> {
				assertThat(issue.getSeverity()).isEqualTo(Severity.WARNING);
				assertThat(issue.getMessage()).isEqualTo("Model 'models/warning.xmi' has a "
					+ "validation warning after this migration: test warning");
			});
		assertThat(validationTestHelper.validate(program)).filteredOn(issue ->
			EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION.equals(issue.getCode()))
			.singleElement().satisfies(issue -> {
				assertThat(issue.getSeverity()).isEqualTo(Severity.WARNING);
				assertThat(issue.getMessage()).isEqualTo("Model 'models/warning.xmi' has a "
					+ "validation warning after final evolution: test warning");
			});
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		var object = preview.getModels().getFirst().resource().getContents().getFirst();
		assertThat(preview.hasFinalError(object)).isFalse();
	}

	@Test
	public void objectOnlyErrorsKeepTheInputDeclarationAttribution() throws Exception {
		var program = parse("object-errors.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		var object = preview.getModels().getFirst().resource().getContents().getFirst();
		assertThat(preview.hasFinalError(object)).isTrue();
		assertThat(object.eClass().getEAllStructuralFeatures())
			.noneMatch(feature -> preview.hasFinalError(object, feature));
		var declaration = program.getTestModels().getPaths().getFirst();
		assertThat(preview.getValidationIssues()).hasSize(2).allSatisfy(issue ->
			assertThat(issue.source()).isSameAs(declaration));
	}

	@Test
	public void finalIndexRejectsAnUnselectedResourceInTheSameResourceSet() throws Exception {
		var program = parse("foreign-error.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		var model = preview.getModels().getFirst().resource();
		var other = model.getResourceSet().getResource(
			EdeltaInjectorProviderFaultyPreviewInterpreter.UNSELECTED, false);
		assertThat(preview.hasFinalError(other.getContents().getFirst())).isFalse();
		assertThat(preview.hasFinalError(model.getContents().getFirst())).isFalse();
		assertThat(preview.getValidationIssues()).singleElement().satisfies(issue ->
			assertThat(issue.finding().message()).isEqualTo("foreign error"));
	}

	@Test
	public void caughtFatalValidatorErrorStillStopsPublication() {
		assertThatThrownBy(() -> parse("caught-fatal.xmi"))
			.isInstanceOf(AssertionError.class).hasMessage("fatal validation error");
	}

	@Test
	public void unstagedDirectCopyEmitsNoValidationWarning() throws Exception {
		var program = parse("unstaged.xmi");
		assertThat(validationTestHelper.validate(program)).noneMatch(issue ->
			EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode()));
		assertThat(derivedStateHelper.getModelPreview(program.eResource()).getModels()).hasSize(1);
	}

	@Test
	public void detachedCurrentStageWarnsBeforeExistingMigrationFailure() throws Exception {
		var program = parse("detached.xmi");
		var issues = validationTestHelper.validate(program);
		assertThat(issues).filteredOn(issue ->
			EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode()))
			.singleElement().satisfies(issue -> {
				assertThat(issue.getSeverity()).isEqualTo(Severity.WARNING);
				assertThat(issue.getMessage()).contains("ambiguous or detached");
			});
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly("MIGRATION");
		assertThat(preview.getModels()).isEmpty();
	}

	@Test
	public void unlocatedWarningForMultipleInputsUsesTheirDeclarationBlock() throws Exception {
		var program = parse("unavailable.xmi", true);
		var node = NodeModelUtils.getNode(program.getTestModels());
		assertThat(validationTestHelper.validate(program)).filteredOn(issue ->
			EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode()))
			.singleElement().satisfies(issue -> {
				assertThat(issue.getOffset()).isEqualTo(node.getOffset());
				assertThat(issue.getLength()).isEqualTo(node.getLength());
			});
		assertThat(derivedStateHelper.getModelPreview(program.eResource()).getModels()).hasSize(2);
	}

	@Test
	public void finalCancellationAndTimeoutDiscardEarlierRootFindings() throws Exception {
		for (var name : new String[] {"final-cancel.xmi", "final-timeout.xmi"}) {
			var program = parse(name, true);
			var preview = derivedStateHelper.getModelPreview(program.eResource());
			assertThat(preview.getModels()).isEmpty();
			assertThat(preview.getFailures()).isEmpty();
			assertThat(preview.getValidationIssues()).isEmpty();
			assertThat(Thread.currentThread().isInterrupted()).isFalse();
			assertThat(validationTestHelper.validate(program).stream()
				.filter(issue -> EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION_TIMEOUT.equals(issue.getCode()))
				.map(Issue::getMessage).toList())
				.containsExactlyElementsOf(name.contains("timeout") ?
					List.of("Timeout while validating the final model preview.") : List.of());
			var resource = (DerivedStateAwareResource) program.eResource();
			resource.discardDerivedState();
			assertThat(resource.getWarnings()).isEmpty();
			Files.delete(folder.getRoot().toPath().resolve("models/extra.xmi"));
		}
	}

	@Test
	public void precedingOperationTimeoutPreventsFinalValidation() throws Exception {
		var program = parse("operation-timeout.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.getValidationIssues()).isEmpty();
		assertThat(preview.getFailures()).isEmpty();
		assertThat(validationTestHelper.validate(program)).anyMatch(issue ->
			EdeltaValidator.INTERPRETER_TIMEOUT.equals(issue.getCode()));
		assertThat(Thread.currentThread().isInterrupted()).isFalse();
	}

	@Test
	public void earlierWarningsDoNotCancelTheCurrentPreview() throws Exception {
		var program = parse("previous-warnings.xmi");
		assertThat(derivedStateHelper.getModelPreview(program.eResource()).getModels()).hasSize(1);
	}

	@Test
	public void fatalErrorFromFinalValidationEscapesTheInterpreter() {
		assertThatThrownBy(() -> parse("final-fatal.xmi"))
			.isInstanceOf(AssertionError.class).hasMessage("fatal validation error");
	}

	@Test
	public void finalUnavailableOutcomesKeepThePreviewAndUseTheDeclaredPath() throws Exception {
		for (var name : new String[] {"external.xmi", "missing-proxy.xmi", "nonproxy.xmi",
				"ambiguous.xmi", "final-detached.xmi", "final-thrown.xmi", "final-encoded.xmi",
				"safe-then-unsafe.xmi"}) {
			var program = parse(name);
			var preview = derivedStateHelper.getModelPreview(program.eResource());
			assertThat(preview.getFailures()).isEmpty();
			assertThat(preview.getModels()).hasSize(1);
			var node = NodeModelUtils.findNodesForFeature(program.getTestModels().getPaths().getFirst(),
				EDELTA_TEST_MODEL_PATH__PATH).getFirst();
			assertThat(validationTestHelper.validate(program)).filteredOn(issue ->
				EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION_UNAVAILABLE.equals(issue.getCode()))
				.singleElement().satisfies(issue -> {
					assertThat(issue.getSeverity()).isEqualTo(Severity.WARNING);
					assertThat(issue.getOffset()).isEqualTo(node.getOffset());
					assertThat(issue.getLength()).isEqualTo(node.getLength());
					assertThat(issue.getMessage()).startsWith("Final model validation skipped: ");
				});
			assertThat(preview.getValidationIssues()).hasSize(1);
			assertThat(preview.getModels().getFirst().resource().getContents())
				.noneMatch(preview::hasFinalError);
			((DerivedStateAwareResource) program.eResource()).discardDerivedState();
		}
	}

	@Test
	public void safeFinalGraphIsValidatedAfterAnUnavailableStage() throws Exception {
		var program = parse("unsafe-then-safe.xmi");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).hasSize(1);
		assertThat(preview.getValidationIssues()).extracting(EdeltaModelPreview.ValidationIssue::finalPhase)
			.containsExactly(false, true);
		assertThat(preview.getValidationIssues().getLast().finding().severity())
			.isEqualTo(Diagnostic.ERROR);
	}

	private EdeltaProgram parse(String fileName) throws Exception {
		return parse(fileName, false);
	}

	private EdeltaProgram parse(String fileName, boolean multiple) throws Exception {
		var root = folder.getRoot().toPath();
		Files.createDirectories(root.resolve("src"));
		Files.createDirectories(root.resolve("models"));
		Files.copy(DATA.resolve("MyClass.xmi"), root.resolve("models/" + fileName));
		if (fileName.equals("final-cancel.xmi") || fileName.equals("final-timeout.xmi")) {
			var model = root.resolve("models/" + fileName);
			Files.writeString(model, Files.readString(model)
				.replace("myClassStringAttribute=\"My Attribute Value\"", ""));
		}
		var extra = multiple ? "\"models/extra.xmi\"" : "";
		if (multiple) Files.copy(DATA.resolve("MyClass.xmi"), root.resolve("models/extra.xmi"));
		var resourceSet = resourceSetProvider.get();
		ProjectConfigAdapter.install(resourceSet,
			new FileProjectConfig(root.toFile(), "preview"));
		var ecore = new EdeltaModelManager().loadEcoreFile(DATA.resolve("My.ecore").toString());
		resourceSet.getResources().add(ecore);
		return parseHelper.parse("""
			metamodel "mypackage"
			testmodels { "models/%s" %s }
			modifyEcore evolve epackage mypackage {
				ecoreref(MyClass).name = "Renamed"
				%s
			}
			""".formatted(fileName, extra, switch (fileName) {
				case "operation-timeout.xmi" ->
					"new java.util.concurrent.CountDownLatch(1).await()";
				case "final-cancel.xmi", "final-timeout.xmi" ->
					"""
					val attr = ecoreref(Renamed.myClassStringAttribute)
					attr.lowerBound = 1
					attr.name = "required"
					""";
				case "unsafe-then-safe.xmi" -> """
					val attr = ecoreref(Renamed.myClassStringAttribute)
					attr.lowerBound = 1
					modelMigration[copyRule(isRelatedTo(attr), [f, oldObj, newObj | {}])]
					""";
				case "fatal.xmi", "warning.xmi", "safe-then-unsafe.xmi" ->
					"modelMigration[copyRule([false], [f, oldObj, newObj | {}])]";
				case "cancel.xmi" -> """
					modelMigration[
						copyRule([false], [f, oldObj, newObj | {}])
						copyRule([false], [f, oldObj, newObj | {}])
					]
					""";
				case "caught-fatal.xmi" -> """
					try {
						modelMigration[copyRule([false], [f, oldObj, newObj | {}])]
					} catch (AssertionError caught) {}
					""";
				default -> "";
			}),
			URI.createFileURI(root.resolve("src/Preview.edelta").toString()), resourceSet);
	}
}
