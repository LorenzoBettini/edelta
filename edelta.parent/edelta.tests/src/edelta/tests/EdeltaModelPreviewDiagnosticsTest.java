package edelta.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EObjectValidator;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.DerivedStateAwareResource;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.validation.Issue;
import org.eclipse.xtext.workspace.FileProjectConfig;
import org.eclipse.xtext.workspace.ProjectConfigAdapter;
import org.eclipse.xtext.xbase.XBlockExpression;
import org.eclipse.xtext.xbase.XbaseFactory;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

import com.google.inject.Inject;
import com.google.inject.Provider;

import edelta.edelta.EdeltaProgram;
import edelta.interpreter.EdeltaFinalValidationSource;
import edelta.interpreter.EdeltaModelPreviewValidator.Finding;
import edelta.interpreter.EdeltaModelPreviewValidator.Observation;
import edelta.lib.EdeltaModelManager;
import edelta.lib.EdeltaEngine;
import edelta.lib.EdeltaDefaultRuntime;
import edelta.resource.derivedstate.EdeltaModelPreview;
import edelta.validation.EdeltaValidator;

/**
 * Checks source-located preview issues and their derived-state lifetime.
 *
 * @author Lorenzo Bettini
 */
@RunWith(XtextRunner.class)
@InjectWith(EdeltaInjectorProvider.class)
public class EdeltaModelPreviewDiagnosticsTest extends EdeltaAbstractTest {
	private static final Path DATA = Path.of("../edelta.testdata/testdata/simpleTestData");

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	@Inject
	private Provider<XtextResourceSet> resourceSetProvider;

	@Test
	public void failingMigrationLambdaPointsToTheFailingCall() throws Exception {
		var root = project();
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				modelMigration[
					transformAttributeValueRule(isRelatedTo(attribute), [value |
						Integer.parseInt(value.toString).toString
					])
				]
			}
			""";
		var program = parse(root, source);
		var issue = onlyPreviewIssue(program);
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FAILURE, source,
			"Integer.parseInt(value.toString)");
		assertThat(issue.getMessage())
			.startsWith("Model preview migration failed for '")
			.contains("MyClass.xmi' (resource root MyClass",
				"NumberFormatException: For input string:")
			.doesNotContain("\n  at java.", "\n  at org.eclipse.");
		assertThat(issue.getMessage().lines().filter(line -> line.startsWith("  at ")).toList())
			.hasSizeLessThanOrEqualTo(3);
		assertFailedPreview(program, "MIGRATION");
		var modelPath = root.resolve("models/MyClass.xmi");
		Files.writeString(modelPath, Files.readString(modelPath)
			.replace("My Attribute Value", "42"));
		var resource = (DerivedStateAwareResource) program.eResource();
		resource.discardDerivedState();
		resource.installDerivedState(false);
		assertThat(previewIssues(program)).isEmpty();
		assertThat(derivedStateHelper.getModelPreview(resource).getModels()).hasSize(1);
	}

	@Test
	public void sourceWritePointsToTheOffendingExpression() throws Exception {
		var root = project();
		var input = root.resolve("models/MyClass.xmi");
		var original = Files.readString(input);
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				modelMigration[
					copyRule(isRelatedTo(attribute), [feature, oldObj, newObj |
						oldObj.eSet(feature, "illegal")
					])
				]
			}
			""";
		var program = parse(root, source);
		var issue = onlyPreviewIssue(program);
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FAILURE, source,
			"oldObj.eSet(feature, \"illegal\")");
		assertThat(issue.getMessage()).contains("Migration source model is read-only:");
		assertFailedPreview(program, "MIGRATION");
		assertThat(Files.readString(input)).isEqualTo(original);
	}

	@Test
	public void caughtSourceWriteStillPointsToTheOriginalExpression() throws Exception {
		var root = project();
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				modelMigration[
					copyRule(isRelatedTo(attribute), [feature, oldObj, newObj |
						try {
							oldObj.eSet(feature, "caught")
						} catch (IllegalStateException e) {}
					])
				]
			}
			""";
		var program = parse(root, source);
		var issue = onlyPreviewIssue(program);
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FAILURE, source,
			"oldObj.eSet(feature, \"caught\")");
		assertThat(issue.getMessage()).contains("Migration source model is read-only:");
		assertFailedPreview(program, "MIGRATION");
	}

	@Test
	public void librarySourceWritePointsToTheUserInvocation() throws Exception {
		var root = project();
		var resourceSet = resourceSet(root);
		var library = parseHelper.parse("""
			import org.eclipse.emf.ecore.EAttribute
			package example
			def mutate(EAttribute feature) {
				modelMigration[
					copyRule(isRelatedTo(feature), [oldFeature, oldObj, newObj |
						oldObj.eSet(oldFeature, "library write")
					])
				]
			}
			""", URI.createFileURI(root.resolve("src/SourceWritingRefactorings.edelta").toString()),
			resourceSet);
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			use example.SourceWritingRefactorings as extension refactorings
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				refactorings.mutate(attribute)
			}
			""";
		var program = parse(root, source, resourceSet);
		var issue = onlyPreviewIssue(program);
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FAILURE, source,
			"refactorings.mutate(attribute)");
		assertFailedPreview(program, "MIGRATION");
		assertThat(library.eResource().getErrors()).noneMatch(d ->
			d instanceof org.eclipse.xtext.validation.EObjectDiagnosticImpl diagnostic &&
			EdeltaValidator.MODEL_PREVIEW_FAILURE.equals(diagnostic.getCode()));
	}

	@Test
	public void failureInSecondModelNamesTheSecondXmiFile() throws Exception {
		var root = project();
		Files.writeString(root.resolve("models/MyRoot.xmi"), Files.readString(
			DATA.resolve("MyRoot.xmi"))
			.replace("contained not referred", "1")
			.replace("contained referred", "2"));
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyRoot.xmi" "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				modelMigration[
					transformAttributeValueRule(isRelatedTo(attribute), [value |
						Integer.parseInt(value.toString).toString
					])
				]
			}
			""";
		var program = parse(root, source);
		var issue = onlyPreviewIssue(program);
		assertThat(issue.getMessage()).contains("MyClass.xmi", "MyClass");
		assertThat(issue.getMessage()).doesNotContain("MyRoot.xmi");
		assertFailedPreview(program, "MIGRATION");
	}

	@Test
	public void interpretationFailureUsesTheOperationThatActuallyRan() throws Exception {
		var root = project();
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore first epackage mypackage {
				throw new NullPointerException("first operation failed")
			}
			modifyEcore second epackage mypackage {
				val unrelated = 42
			}
			""";
		var program = parse(root, source);
		var issue = onlyPreviewIssue(program);
		var firstBody = program.getModifyEcoreOperations().getFirst().getBody();
		var firstNode = NodeModelUtils.getNode(firstBody);
		assertThat(issue.getOffset()).isEqualTo(firstNode.getOffset());
		assertThat(issue.getLength()).isEqualTo(firstNode.getLength());
		assertThat(issue.getMessage())
			.startsWith("Model preview interpretation failed for '")
			.contains("MyClass.xmi'", "NullPointerException: first operation failed");
		assertFailedPreview(program, "INTERPRETATION");
	}

	@Test
	public void importedRefactoringFailurePointsToUserInvocation() throws Exception {
		var root = project();
		Files.copy(DATA.resolve("MyRoot.xmi"), root.resolve("models/MyRoot.xmi"));
		var resourceSet = resourceSet(root);
		var library = parseHelper.parse("""
			import org.eclipse.emf.ecore.EPackage
			package example
			def fail(EPackage it) {
				modelMigration[throw new IllegalStateException("library failure")]
			}
			""", URI.createFileURI(root.resolve("src/FailingRefactorings.edelta").toString()),
			resourceSet);
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" "models/MyRoot.xmi" }
			use example.FailingRefactorings as extension refactorings
			modifyEcore evolve epackage mypackage {
				val unrelated = 42
				refactorings.fail(it)
			}
			""";
		var program = parse(root, source, resourceSet);
		var issue = onlyPreviewIssue(program);
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FAILURE, source,
			"refactorings.fail(it)");
		assertThat(issue.getMessage())
			.startsWith("Model preview migration failed for ")
			.contains("MyClass.xmi", "MyRoot.xmi",
				"IllegalStateException: library failure");
		assertThat(library.eResource().getErrors()).noneMatch(d ->
			d instanceof org.eclipse.xtext.validation.EObjectDiagnosticImpl diagnostic &&
			EdeltaValidator.MODEL_PREVIEW_FAILURE.equals(diagnostic.getCode()));
		assertFailedPreview(program, "MIGRATION");
	}

	@Test
	public void missingAndMalformedInputsPointToTheirOwnQuotedEntries() throws Exception {
		var root = project();
		Files.writeString(root.resolve("models/broken.xmi"), "<broken");
		var source = """
			metamodel "mypackage"
			testmodels { "models/missing.xmi" "models/broken.xmi" }
			modifyEcore evolve epackage mypackage {}
			""";
		var program = parse(root, source);
		var issues = previewIssues(program);
		assertThat(issues).hasSize(2);
		assertIssue(issues.get(0), EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE, source,
			"\"models/missing.xmi\"");
		assertThat(issues.get(0).getMessage()).contains("missing.xmi", "does not exist");
		assertIssue(issues.get(1), EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE, source,
			"\"models/broken.xmi\"");
		assertThat(issues.get(1).getMessage()).contains("broken.xmi", "Malformed XMI");
		assertThat(derivedStateHelper.getModelPreview(program.eResource()).getModels()).isEmpty();
	}

	@Test
	public void invalidPathPointsToItsQuotedEntry() throws Exception {
		var root = project();
		var source = """
			metamodel "mypackage"
			testmodels { "../outside.xmi" }
			modifyEcore evolve epackage mypackage {}
			""";
		var issue = onlyPreviewIssue(parse(root, source));
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE, source,
			"\"../outside.xmi\"");
		assertThat(issue.getMessage()).contains("Invalid", "outside.xmi");
	}

	@Test
	public void blankPathStillProducesALocatedPreviewIssue() throws Exception {
		var root = project();
		var source = """
			metamodel "mypackage"
			testmodels { " " }
			modifyEcore evolve epackage mypackage {}
			""";
		var issue = onlyPreviewIssue(parse(root, source));
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE, source, "\" \"");
		assertThat(issue.getMessage()).contains("Invalid model preview input");
	}

	@Test
	public void mixedNamespaceAndFailedLoadAreInputIssues() throws Exception {
		var root = project();
		Files.writeString(root.resolve("models/mixed.xmi"), """
			<xmi:XMI xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:mypackage="http://my.package.org" xmlns:other="http://other.example">
			 <mypackage:MyClass/><other:Unknown/>
			</xmi:XMI>
			""");
		Files.writeString(root.resolve("models/unknown.xmi"), """
			<mypackage:Unknown xmlns:mypackage="http://my.package.org"/>
			""");
		var source = """
			metamodel "mypackage"
			testmodels { "models/mixed.xmi" "models/unknown.xmi" }
			modifyEcore evolve epackage mypackage {}
			""";
		var issues = previewIssues(parse(root, source));
		assertThat(issues).hasSize(2);
		assertIssue(issues.get(0), EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE, source,
			"\"models/mixed.xmi\"");
		assertThat(issues.get(0).getMessage()).contains("unknown namespace");
		assertIssue(issues.get(1), EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE, source,
			"\"models/unknown.xmi\"");
		assertThat(issues.get(1).getMessage()).contains("Cannot load");
	}

	@Test
	public void unreadableInputPointsToItsQuotedEntry() throws Exception {
		var root = project();
		var path = root.resolve("models/unreadable.xmi");
		Files.copy(DATA.resolve("MyClass.xmi"), path);
		Assume.assumeTrue(Files.getFileStore(path).supportsFileAttributeView("posix"));
		var original = Files.getPosixFilePermissions(path);
		try {
			Files.setPosixFilePermissions(path, Set.of());
			var source = """
				metamodel "mypackage"
				testmodels { "models/unreadable.xmi" }
				modifyEcore evolve epackage mypackage {}
				""";
			var issue = onlyPreviewIssue(parse(root, source));
			assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE, source,
				"\"models/unreadable.xmi\"");
			assertThat(issue.getMessage()).contains("Cannot read", "unreadable.xmi");
		} finally {
			Files.setPosixFilePermissions(path, original);
		}
	}

	@Test
	public void correctedInputClearsIssueAndReinstallationDoesNotDuplicateIt() throws Exception {
		var root = project();
		var source = """
			metamodel "mypackage"
			testmodels { "models/fixed.xmi" }
			modifyEcore evolve epackage mypackage {}
			""";
		var program = parse(root, source);
		assertThat(previewIssues(program)).hasSize(1);
		var resource = (DerivedStateAwareResource) program.eResource();
		resource.discardDerivedState();
		resource.installDerivedState(false);
		assertThat(previewIssues(program)).hasSize(1);
		Files.copy(DATA.resolve("MyClass.xmi"), root.resolve("models/fixed.xmi"));
		resource.discardDerivedState();
		resource.installDerivedState(false);
		assertThat(previewIssues(program)).isEmpty();
		assertThat(derivedStateHelper.getModelPreview(resource).getModels()).hasSize(1);
		resource.discardDerivedState();
		resource.installDerivedState(false);
		assertThat(previewIssues(program)).isEmpty();
	}

	@Test
	public void programWithoutPreviewHasNoPreviewDiagnostics() throws Exception {
		var root = project();
		var source = """
			metamodel "mypackage"
			modifyEcore evolve epackage mypackage {
				modelMigration[throw new IllegalStateException("must not run")]
			}
			""";
		var program = parse(root, source);
		assertThatCode(() -> validationTestHelper.validate(program)).doesNotThrowAnyException();
		assertThat(previewIssues(program)).isEmpty();
		assertThat(validationWarnings(program)).isEmpty();
		assertThat(derivedStateHelper.getModelPreview(program.eResource()).getFailures()).isEmpty();
	}

	@Test
	public void intermediateViolationPointsToMigrationAndSurvivesRepair() throws Exception {
		var root = project();
		var migration = """
			modelMigration[
				copyRule(isRelatedTo(attribute), [feature, oldObj, newObj | {}])
				createInstanceRule(isRelatedTo(type), [oldObj |
					org.eclipse.emf.ecore.util.EcoreUtil.create(type) => [
						eSet(attribute, "repaired")
					]
				])
			]""";
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				val type = ecoreref(MyClass)
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				attribute.lowerBound = 1
			""" + migration + "\n}";
		var program = parse(root, source);
		var issue = onlyValidationWarning(program);
		assertThat(finalIssues(program)).isEmpty();
		assertThat(issue.getOffset()).isEqualTo(source.indexOf(migration));
		assertThat(issue.getLength()).isEqualTo(migration.length());
		assertThat(issue.getMessage()).isEqualTo("Model 'models/MyClass.xmi' is invalid after "
			+ "this migration: The required feature 'myClassStringAttribute' of 'MyClass #1' must be set");
		var resource = (DerivedStateAwareResource) program.eResource();
		var preview = derivedStateHelper.getModelPreview(resource);
		assertThat(preview.hasFailures()).isFalse();
		var model = preview.getModels().getFirst().resource().getContents().getFirst();
		assertThat(model.eGet(model.eClass().getEStructuralFeature("myClassStringAttribute")))
			.isEqualTo("repaired");
		assertThat(preview.hasFinalError(model)).isFalse();

		resource.discardDerivedState();
		assertThat(preview.getValidationIssues()).isEmpty();
		assertThat(resource.getWarnings()).isEmpty();
		resource.installDerivedState(false);
		assertThat(onlyValidationWarning(program).getMessage()).isEqualTo(issue.getMessage());

		var corrected = source.replace("attribute.lowerBound = 1", "attribute.lowerBound = 0");
		resource.reparse(corrected);
		assertThat(validationWarnings((EdeltaProgram) resource.getContents().getFirst())).isEmpty();
	}

	@Test
	public void interpretedLibraryWarningUsesTheUserInvocation() throws Exception {
		var root = project();
		var set = resourceSet(root);
		parseHelper.parse("""
			import org.eclipse.emf.ecore.EAttribute
			package example
			def drop(EAttribute feature) {
				modelMigration[copyRule(isRelatedTo(feature), [f, oldObj, newObj | {}])]
			}
			""", URI.createFileURI(root.resolve("src/Dropping.edelta").toString()), set);
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			use example.Dropping as extension library
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				attribute.lowerBound = 1
				library.drop(attribute)
			}
			""";
		var program = parse(root, source, set);
		var issue = onlyValidationWarning(program);
		assertThat(issue.getOffset()).isEqualTo(source.indexOf("library.drop(attribute)"));
		assertThat(issue.getLength()).isEqualTo("library.drop(attribute)".length());
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.hasFailures()).isFalse();
		var object = preview.getModels().getFirst().resource().getContents().getFirst();
		assertThat(object.eGet(object.eClass().getEStructuralFeature("myClassStringAttribute")))
			.isNull();
	}

	@Test
	public void nestedCompletionReportsOnlyTheCurrentAmbiguousStage() throws Exception {
		var root = project();
		var program = parse(root, """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				modelMigration[
					copyRule([false], [f, oldObj, newObj | {}], [
						copyRule([false], [f, oldObj, newObj | {}])
					])
				]
			}
			""");
		var issue = onlyValidationWarning(program);
		assertThat(issue.getMessage()).contains("validation skipped", "ambiguous or detached");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly("FINAL_COPY");
		assertThat(preview.getModels()).isEmpty();
	}

	@Test
	public void postCopyRepairAndAutomaticCopyProduceNoStageWarnings() throws Exception {
		var root = project();
		var program = parse(root, """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				attribute.lowerBound = 1
				val targets = newArrayList
				modelMigration[
					copyRule(isRelatedTo(attribute), [f, oldObj, newObj |
						targets.add(newObj)
					], [
						targets.forEach[eSet(attribute, "repaired")]
					])
				]
			}
			""");
		assertThat(validationWarnings(program)).isEmpty();
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getFailures()).isEmpty();
		var model = preview.getModels().getFirst().resource().getContents().getFirst();
		assertThat(model.eGet(model.eClass().getEStructuralFeature("myClassStringAttribute")))
			.isEqualTo("repaired");
	}

	@Test
	public void automaticRequiredBoundReportsAnExactFinalErrorAndKeepsTheModel() throws Exception {
		var root = project();
		var file = root.resolve("models/MyClass.xmi");
		var input = Files.readString(file).replace("myClassStringAttribute=\"My Attribute Value\"", "");
		Files.writeString(file, input);
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				val attribute = getEAttribute("mypackage", "MyClass", "myClassStringAttribute")
				attribute.lowerBound = 1
				getEClass("mypackage", "MyClass").name = "Renamed"
			}
			""";
		var program = parse(root, source);
		var issue = finalIssues(program).getFirst();
		assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION, source,
			"attribute.lowerBound = 1");
		assertThat(issue.getMessage()).isEqualTo("Model 'models/MyClass.xmi' is invalid after "
			+ "final evolution: The required feature 'myClassStringAttribute' of 'Renamed #1' must be set");
		assertThat(validationWarnings(program)).isEmpty();
		var resource = (DerivedStateAwareResource) program.eResource();
		var preview = derivedStateHelper.getModelPreview(resource);
		assertThat(preview.getModels()).hasSize(1);
		assertThat(preview.getFailures()).isEmpty();
		var old = preview.getModels().getFirst().resource().getContents().getFirst();
		var required = old.eClass().getEStructuralFeature("myClassStringAttribute");
		assertThat(preview.hasFinalError(old)).isTrue();
		assertThat(preview.hasFinalError(old, required)).isTrue();
		var reinstalled = assertFinalErrorReinstalled(resource, preview, old, required);
		resource.reparse(source.replace("lowerBound = 1", "lowerBound = 0"));
		assertThat(finalIssues((EdeltaProgram) resource.getContents().getFirst())).isEmpty();
		var repaired = derivedStateHelper.getModelPreview(resource);
		assertThat(repaired.hasFinalError(repaired.getModels().getFirst().resource()
			.getContents().getFirst())).isFalse();
		assertThat(repaired.hasFinalError(reinstalled)).isFalse();
		resource.reparse(source.replace("testmodels { \"models/MyClass.xmi\" }", ""));
		assertThat(finalIssues((EdeltaProgram) resource.getContents().getFirst())).isEmpty();
		assertThat(Files.readString(file)).isEqualTo(input);
	}

	private EObject assertFinalErrorReinstalled(DerivedStateAwareResource resource,
			EdeltaModelPreview preview, EObject old, EStructuralFeature required) {
		resource.discardDerivedState();
		assertThat(resource.getErrors()).isEmpty();
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.hasFinalError(old)).isFalse();
		assertThat(preview.hasFinalError(old, required)).isFalse();
		resource.installDerivedState(false);
		resource.installDerivedState(false);
		assertThat(preview.getFailures()).isEmpty();
		assertThat(preview.getModels()).hasSize(1);
		assertThat(preview.getValidationIssues()).as("Findings after reinstall, warnings %s, errors %s",
			resource.getWarnings(), resource.getErrors()).hasSize(1);
		assertThat(finalIssues((EdeltaProgram) resource.getContents().getFirst())).hasSize(1);
		var reinstalled = preview.getModels().getFirst().resource().getContents().getFirst();
		assertThat(reinstalled).isNotSameAs(old);
		assertThat(preview.hasFinalError(old)).isFalse();
		assertThat(preview.hasFinalError(reinstalled)).isTrue();
		return reinstalled;
	}

	@Test
	public void preexistingErrorsUseFinalIdentitiesAcrossSelectedFiles() throws Exception {
		var root = project();
		var path = root.resolve("models/MyClass.xmi");
		var invalid = Files.readString(path).replace("myClassStringAttribute=\"My Attribute Value\"", "");
		Files.writeString(path, invalid);
		Files.writeString(root.resolve("models/duplicate.xmi"), invalid);
		Files.copy(DATA.resolve("MyClass.xmi"), root.resolve("models/valid.xmi"));
		var program = parse(root, """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" "models/duplicate.xmi" "models/valid.xmi" }
			modifyEcore evolve epackage mypackage {}
			""", requiredAttribute(root));
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		var models = preview.getModels();
		assertThat(models).hasSize(3);
		for (var model : models.subList(0, 2)) {
			var owner = model.resource().getContents().getFirst();
			var feature = owner.eClass().getEStructuralFeature("myClassStringAttribute");
			assertThat(preview.hasFinalError(owner)).isTrue();
			assertThat(preview.hasFinalError(owner, feature)).isTrue();
			assertThat(preview.getMigrationExpression(owner, feature)).isNull();
		}
		var valid = models.getLast().resource().getContents().getFirst();
		assertThat(preview.hasFinalError(valid)).isFalse();
		assertThat(preview.hasFinalError(valid,
			valid.eClass().getEStructuralFeature("myClassStringAttribute"))).isFalse();
		assertThat(finalIssues(program)).hasSize(2);
	}

	@Test
	public void requiredContainmentErrorsKeepTheExactOwnerAndFeature() throws Exception {
		var root = project();
		Files.writeString(root.resolve("models/container.xmi"), """
			<mypackage:MyRoot xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:mypackage="http://my.package.org"/>
			""");
		var program = parse(root, """
			metamodel "mypackage"
			testmodels { "models/container.xmi" }
			modifyEcore evolve epackage mypackage {
				ecoreref(MyRoot.myContents).lowerBound = 1
			}
			""");
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		var owner = preview.getModels().getFirst().resource().getContents().getFirst();
		assertThat(preview.hasFinalError(owner)).isTrue();
		assertThat(preview.hasFinalError(owner, owner.eClass().getEStructuralFeature("myContents")))
			.isTrue();
		assertThat(preview.hasFinalError(owner, owner.eClass().getEStructuralFeature("myReferences")))
			.isFalse();
	}

	@Test
	public void libraryRemovalUsesExactTokenDespiteLaterUnrelatedMigration() throws Exception {
		var root = project();
		var set = requiredAttribute(root);
		parseHelper.parse("""
			import org.eclipse.emf.ecore.EAttribute
			package example
			def drop(EAttribute feature) {
				modelMigration[copyRule(isRelatedTo(feature), [f, oldObj, newObj | {}])]
			}
			""", URI.createFileURI(root.resolve("src/Dropping.edelta").toString()), set);
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			use example.Dropping as extension library
			modifyEcore evolve epackage mypackage {
				val attribute = ecoreref(MyClass.myClassStringAttribute)
				library.drop(attribute)
				modelMigration[copyRule([false], [f, oldObj, newObj | {}])]
			}
			""";
		var program = parse(root, source, set);
		assertThat(validationWarnings(program)).hasSize(2);
		assertThat(finalIssues(program)).singleElement().satisfies(issue ->
			assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION, source,
				"library.drop(attribute)"));
	}

	@Test
	public void preexistingInvalidityAndNoOpUseTheDeclaredPath() throws Exception {
		var root = project();
		var file = root.resolve("models/MyClass.xmi");
		Files.writeString(file, Files.readString(file)
			.replace("myClassStringAttribute=\"My Attribute Value\"", ""));
		var source = """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage {
				ecoreref(MyClass).name = "Renamed"
				modelMigration[copyRule([false], [f, oldObj, newObj | {}])]
			}
			""";
		var program = parse(root, source, requiredAttribute(root));
		assertThat(finalIssues(program)).singleElement().satisfies(issue ->
			assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION, source,
				"\"models/MyClass.xmi\""));
	}

	@Test
	public void finalPetriNetValidationFindsEachMandatoryOutReference() throws Exception {
		var root = project();
		var set = resourceSet(root);
		var ecorePath = "../edelta.examples/expectations/Petrinet.ecore";
		var metamodel = new EdeltaModelManager().loadEcoreFile(ecorePath);
		set.getResources().add(metamodel);
		var pkg = (EPackage) metamodel.getContents().getFirst();
		((EClass) pkg.getEClassifier("Transition")).getEStructuralFeature("out").setLowerBound(0);
		var model = root.resolve("models/net.xmi");
		var xmi = new XMIResourceImpl(URI.createFileURI(model.toString()));
		for (var i = 0; i < 2; i++) {
			var net = EcoreUtil.create((EClass) pkg.getEClassifier("Petrinet"));
			var place = EcoreUtil.create((EClass) pkg.getEClassifier("Place"));
			var transition = EcoreUtil.create((EClass) pkg.getEClassifier("Transition"));
			var arc = EcoreUtil.create((EClass) pkg.getEClassifier("PTArc"));
			transition.eSet(transition.eClass().getEStructuralFeature("name"), "submit");
			transition.eSet(transition.eClass().getEStructuralFeature("net"), net);
			place.eSet(place.eClass().getEStructuralFeature("net"), net);
			arc.eSet(arc.eClass().getEStructuralFeature("net"), net);
			arc.eSet(arc.eClass().getEStructuralFeature("src"), place);
			arc.eSet(arc.eClass().getEStructuralFeature("dst"), transition);
			xmi.getContents().add(net);
		}
		xmi.save(Map.of());
		var input = Files.readString(model);
		var source = """
			metamodel "petrinet"
			testmodels { "models/net.xmi" }
			modifyEcore evolve epackage petrinet {
				ecoreref(Transition.out).lowerBound = 1
			}
			""";
		var program = parse(root, source, set);
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(finalIssues(program)).hasSize(2).allSatisfy(issue -> {
			assertIssue(issue, EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION, source,
				"ecoreref(Transition.out).lowerBound = 1");
			assertThat(issue.getMessage()).isEqualTo("Model 'models/net.xmi' is invalid after "
				+ "final evolution: The feature 'out' of 'Transition “submit”' with 0 values must have at least 1 values");
		});
		assertThat(preview.getValidationIssues()).allSatisfy(issue -> assertThat(issue.finding().code())
			.isEqualTo(EObjectValidator.EOBJECT__EVERY_MULTIPCITY_CONFORMS));
		assertThat(preview.getModels().getFirst().resource().getContents()).hasSize(2);
		for (var net : preview.getModels().getFirst().resource().getContents()) {
			assertThat(preview.hasFinalError(net)).isFalse();
			assertThat(net.eContents().stream().filter(preview::hasFinalError))
				.singleElement().satisfies(transition -> {
					assertThat(transition.eClass().getName()).isEqualTo("Transition");
					assertThat(preview.hasFinalError(transition,
						transition.eClass().getEStructuralFeature("out"))).isTrue();
					assertThat(preview.hasFinalError(transition,
						transition.eClass().getEStructuralFeature("name"))).isFalse();
				});
		}
		assertThat(Files.readString(model)).isEqualTo(input);
		var engine = new EdeltaEngine(EdeltaDefaultRuntime::new);
		var engineEcore = engine.loadEcoreFile(ecorePath);
		engineEcore.getResourceSet().getPackageRegistry().put(pkg.getNsURI(),
			engineEcore.getContents().getFirst());
		engine.loadModelFile(model.toString());
		engine.execute();
		var ordinary = engine.getEvolvingModelManager().getModelResources().iterator().next();
		var ordinaryBytes = new ByteArrayOutputStream();
		var previewBytes = new ByteArrayOutputStream();
		ordinary.save(ordinaryBytes, Map.of());
		preview.getModels().getFirst().resource().save(previewBytes, Map.of());
		assertThat(previewBytes.toByteArray()).isEqualTo(ordinaryBytes.toByteArray());
		assertThat(ordinary.getErrors()).isEmpty();

	}

	@Inject
	private EdeltaFinalValidationSource finalSource;

	@Test
	public void upperBoundEvidenceMustExplainTheFinalMultiplicity() throws Exception {
		var program = parse(project(), """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			modifyEcore evolve epackage mypackage { "bound" }
			""");
		var resource = program.eResource();
		var copies = derivedStateHelper.getCopiedEPackagesMap(resource);
		var type = (EClass) copies.get("mypackage").getEClassifier("MyClass");
		var feature = type.getEStructuralFeature("myClassStringAttribute");
		var original = (EStructuralFeature) copies.getOriginal(feature);
		var body = (XBlockExpression) program.getModifyEcoreOperations().getFirst().getBody();
		var expression = body.getExpressions().getFirst();
		var entry = program.getTestModels().getPaths().getFirst();
		feature.setUpperBound(2);
		((EStructuralFeature.Internal) feature).setSettingDelegate(null);
		var object = EcoreUtil.create(type);
		object.eSet(feature, List.of("one", "two", "three"));
		var finding = new Finding(Path.of("models/MyClass.xmi"), "upper bound", Diagnostic.ERROR,
			EObjectValidator.DIAGNOSTIC_SOURCE,
			EObjectValidator.EOBJECT__EVERY_MULTIPCITY_CONFORMS, "MyClass", feature.getName());
		var observation = new Observation(finding, object, feature);
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(entry);
		original.setUpperBound(3);
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(entry);
		var changes = derivedStateHelper.getModifiedFeatures(resource);
		changes.recordInitial(feature, expression);
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(entry);
		changes.recordChange(feature, EcorePackage.Literals.ETYPED_ELEMENT__UPPER_BOUND, expression);
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(expression);
		original.setUpperBound(2);
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(entry);
		original.setUpperBound(-1);
		feature.setUpperBound(-1);
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(entry);
		feature.setUpperBound(4);
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(entry);
		object.eSet(feature, List.of());
		assertThat(finalSource.source(program, observation, Map.of(), entry)).isSameAs(entry);
	}

	@Test
	public void finalAttributionRejectsUnprovenPropertiesAndUsesOnlyRelatedLocations() throws Exception {
		var program = parse(project(), """
			metamodel "mypackage"
			testmodels { "models/MyClass.xmi" }
			def helper() {}
			modifyEcore evolve epackage mypackage { "operation" }
			""");
		var resource = program.eResource();
		var copies = derivedStateHelper.getCopiedEPackagesMap(resource);
		var type = (EClass) copies.get("mypackage").getEClassifier("MyClass");
		var added = EcoreFactory.eINSTANCE.createEAttribute();
		added.setName("added");
		added.setEType(EcorePackage.Literals.ESTRING);
		added.setLowerBound(1);
		added.setUnsettable(true);
		type.getEStructuralFeatures().add(added);
		var object = EcoreUtil.create(type);
		var entry = program.getTestModels().getPaths().getFirst();
		var unrelated = XbaseFactory.eINSTANCE.createXStringLiteral();
		var body = (XBlockExpression) program.getModifyEcoreOperations().getFirst().getBody();
		var helper = (XBlockExpression) program.getOperations().getFirst().getBody();
		var withoutNode = XbaseFactory.eINSTANCE.createXStringLiteral();
		body.getExpressions().add(withoutNode);
		var finding = new Finding(Path.of("models/MyClass.xmi"), "required", Diagnostic.ERROR,
			EObjectValidator.DIAGNOSTIC_SOURCE,
			EObjectValidator.EOBJECT__EVERY_MULTIPCITY_CONFORMS, "MyClass", "added");
		var observation = new Observation(finding, object, added);
		assertThat(finalSource.source(program, observation, Map.of(object, Map.of(added, unrelated)), entry))
			.isSameAs(entry);
		assertThat(finalSource.source(program, observation, Map.of(object, Map.of(added, withoutNode)), entry))
			.isSameAs(body);
		helper.getExpressions().add(withoutNode);
		assertThat(finalSource.source(program, observation, Map.of(object, Map.of(added, withoutNode)), entry))
			.isSameAs(entry);
		body.getExpressions().add(withoutNode);
		added.setDefaultValueLiteral("default");
		((EStructuralFeature.Internal) added).setSettingDelegate(null);
		var withDefault = EcoreUtil.create(type);
		assertThat(finalSource.source(program, new Observation(finding, withDefault, added),
			Map.of(withDefault, Map.of(added, withoutNode)), entry)).isSameAs(entry);
		withDefault.eSet(added, "set");
		assertThat(finalSource.source(program, new Observation(finding, withDefault, added),
			Map.of(withDefault, Map.of(added, withoutNode)), entry)).isSameAs(entry);
		added.setLowerBound(0);
		assertThat(finalSource.source(program, observation,
			Map.of(object, Map.of(added, withoutNode)), entry)).isSameAs(entry);
		var scalar = type.getEStructuralFeature("myClassStringAttribute");
		object.eSet(scalar, "present");
		assertThat(finalSource.source(program, new Observation(finding, object, scalar),
			Map.of(object, Map.of(scalar, withoutNode)), entry)).isSameAs(entry);
		for (var source : List.of("other", EObjectValidator.DIAGNOSTIC_SOURCE)) {
			var other = new Finding(finding.path(), finding.message(), finding.severity(), source, 12,
				finding.objectLabel(), finding.featureName());
			assertThat(finalSource.source(program, new Observation(other, object, added),
				Map.of(object, Map.of(added, withoutNode)), entry)).isSameAs(entry);
		}
	}

	private XtextResourceSet requiredAttribute(Path root) {
		var set = resourceSet(root);
		var pkg = (EPackage) set.getResources().getFirst().getContents().getFirst();
		((EClass) pkg.getEClassifier("MyClass"))
			.getEStructuralFeature("myClassStringAttribute").setLowerBound(1);
		return set;
	}

	private List<Issue> finalIssues(EdeltaProgram program) {
		return validationTestHelper.validate(program).stream()
			.filter(issue -> EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION.equals(issue.getCode()))
			.toList();
	}

	@Test
	public void previewDiagnosticCleanupPreservesUnrelatedErrorsAndWarnings() throws Exception {
		var program = parse(project(), """
			metamodel "mypackage"
			modifyEcore evolve epackage mypackage {}
			""");
		var resource = program.eResource();
		var helper = new edelta.interpreter.EdeltaInterpreterDiagnosticHelper();
		for (var severity : List.of(Severity.ERROR, Severity.WARNING)) {
			var diagnostics = severity == Severity.ERROR ? resource.getErrors() : resource.getWarnings();
			var unrelated = new edelta.interpreter.EdeltaInterpreterDiagnostic(severity,
				"unrelated", "unrelated", program, null, -1, new String[0]);
			diagnostics.add(unrelated);
			for (var code : List.of(EdeltaValidator.MODEL_PREVIEW_FAILURE,
					EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE,
					EdeltaValidator.MODEL_PREVIEW_VALIDATION, EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION,
					EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION_UNAVAILABLE,
					EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION_TIMEOUT)) {
				diagnostics.add(new edelta.interpreter.EdeltaInterpreterDiagnostic(severity,
					code, "preview", program, null, -1, new String[0]));
			}
			helper.clearPreviewDiagnostics(resource);
			assertThat(diagnostics).containsExactly(unrelated);
		}
	}

	private Issue onlyValidationWarning(EdeltaProgram program) {
		var issues = validationWarnings(program);
		assertThat(issues).hasSize(1);
		var issue = issues.getFirst();
		assertThat(issue.getSeverity()).isEqualTo(Severity.WARNING);
		return issue;
	}

	private List<Issue> validationWarnings(EdeltaProgram program) {
		return validationTestHelper.validate(program).stream()
			.filter(issue -> EdeltaValidator.MODEL_PREVIEW_VALIDATION.equals(issue.getCode()))
			.toList();
	}

	private Path project() throws Exception {
		var root = folder.getRoot().toPath();
		Files.createDirectories(root.resolve("src"));
		Files.createDirectories(root.resolve("models"));
		Files.copy(DATA.resolve("MyClass.xmi"), root.resolve("models/MyClass.xmi"));
		return root;
	}

	private XtextResourceSet resourceSet(Path root) {
		var resourceSet = resourceSetProvider.get();
		ProjectConfigAdapter.install(resourceSet,
			new FileProjectConfig(root.toFile(), "preview"));
		var ecore = new EdeltaModelManager().loadEcoreFile(DATA.resolve("My.ecore").toString());
		resourceSet.getResources().add(ecore);
		return resourceSet;
	}

	private EdeltaProgram parse(Path root, String source) throws Exception {
		return parse(root, source, resourceSet(root));
	}

	private EdeltaProgram parse(Path root, String source, XtextResourceSet resourceSet)
			throws Exception {
		return parseHelper.parse(source,
			URI.createFileURI(root.resolve("src/Preview.edelta").toString()), resourceSet);
	}

	private List<Issue> previewIssues(EdeltaProgram program) {
		return validationTestHelper.validate(program).stream()
			.filter(issue -> EdeltaValidator.MODEL_PREVIEW_INPUT_FAILURE.equals(issue.getCode()) ||
				EdeltaValidator.MODEL_PREVIEW_FAILURE.equals(issue.getCode()))
			.toList();
	}

	private Issue onlyPreviewIssue(EdeltaProgram program) {
		var issues = previewIssues(program);
		assertThat(issues).hasSize(1);
		return issues.getFirst();
	}

	private void assertIssue(Issue issue, String code, String source, String text) {
		assertThat(issue.getCode()).isEqualTo(code);
		assertThat(issue.getSeverity()).isEqualTo(Severity.ERROR);
		assertThat(issue.getOffset()).isEqualTo(source.indexOf(text));
		assertThat(issue.getLength()).isEqualTo(text.length());
	}

	private void assertFailedPreview(EdeltaProgram program, String code) {
		var preview = derivedStateHelper.getModelPreview(program.eResource());
		assertThat(preview.getModels()).isEmpty();
		assertThat(preview.getFailures()).extracting(EdeltaModelPreview.Failure::code)
			.containsExactly(code);
	}
}
