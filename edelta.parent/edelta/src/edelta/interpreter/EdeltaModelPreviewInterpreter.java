package edelta.interpreter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.validation.EObjectDiagnosticImpl;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.xbase.XAbstractFeatureCall;
import org.eclipse.xtext.xbase.XBlockExpression;
import org.eclipse.xtext.xbase.XExpression;
import org.eclipse.xtext.xbase.interpreter.IEvaluationContext;
import org.eclipse.xtext.xbase.interpreter.impl.InterpreterCanceledException;

import com.google.inject.Inject;

import edelta.edelta.EdeltaModifyEcoreOperation;
import edelta.edelta.EdeltaProgram;
import edelta.edelta.EdeltaTestModels;
import edelta.interpreter.EdeltaModelPreviewValidator.Input;
import edelta.interpreter.EdeltaModelPreviewValidator.Observation;
import edelta.interpreter.EdeltaModelPreviewValidator.Unavailable;
import edelta.lib.EdeltaDefaultRuntime;
import edelta.lib.EdeltaModelManager;
import edelta.lib.EdeltaModelMigrator;
import edelta.lib.EdeltaRuntime;
import edelta.resource.EdeltaModelSourceSelector;
import edelta.resource.derivedstate.EdeltaCopiedEPackagesMap;
import edelta.resource.derivedstate.EdeltaModelPreview;
import edelta.resource.derivedstate.EdeltaModelPreview.Model;
import edelta.resource.derivedstate.EdeltaModelPreview.ValidationIssue;
import edelta.validation.EdeltaValidator;

/**
 * Interprets an optional model preview with the derived state's exact Ecore copies.
 * The input and final model resource sets are private; the sandbox still owns the
 * copied EPackages during interpretation and returns them to the program afterward.
 *
 * @author Lorenzo Bettini
 */
public class EdeltaModelPreviewInterpreter extends EdeltaDefaultInterpreter {
	@Inject
	private EdeltaModelPreviewValidator previewValidator;

	@Inject
	private EdeltaFinalValidationSource finalSource;

	private CancelIndicator activeIndicator = CancelIndicator.NullImpl;
	private boolean validationCancelled;
	private Error validationError;
	private EdeltaModelSourceSelector.Result selection;
	private EdeltaModelPreview preview;
	private EdeltaTestModels declaration;
	private PreviewMigrator migrator;
	private EdeltaProgram activeProgram;
	private ResourceSet evolvingResources;
	private XExpression activeUserCall;
	private XExpression migrationExpression;
	private XBlockExpression lastEvaluatedOperationBody;
	private int callbackDepth;
	private final IdentityHashMap<Throwable, XExpression> failingExpressions =
		new IdentityHashMap<>();
	private CopyFailure copyFailure;
	private EObject sourceViolationExpression;

	private record CopyFailure(Path path, String objectContext) {}

	/**
	 * Configures one interpretation with selected originals. The interpreter
	 * releases their private resource set after migration, even on failure.
	 *
	 * @param selection selected original models and their source declarations
	 * @param preview derived-state storage for final models and failures
	 * @param declaration the program's test-model declaration
	 */
	public void configurePreview(EdeltaModelSourceSelector.Result selection,
			EdeltaModelPreview preview, EdeltaTestModels declaration) {
		this.selection = selection;
		this.preview = preview;
		this.declaration = declaration;
	}

	@Override
	protected EdeltaRuntime createRuntime(EdeltaCopiedEPackagesMap copies) {
		if (selection == null) {
			return super.createRuntime(copies);
		}
		var originals = new EdeltaModelManager();
		var evolving = new EdeltaModelManager() {
			@Override
			public Resource createModelResource(XMIResource prototype) {
				var target = super.createModelResource(prototype);
				// Remember ownership before callbacks or validation inspect attachment.
				evolvingResources = target.getResourceSet();
				return target;
			}
		};
		copies.values().stream()
			.map(copies::getOriginal)
			.filter(EPackage.class::isInstance)
			.map(EPackage.class::cast)
			.map(EPackage::eResource)
			.filter(Objects::nonNull)
			.distinct()
			.forEach(originals.getEcoreResources()::add);
		for (var copied : copies.values()) {
			evolving.loadEPackage(copied);
		}
		for (var selected : selection.selected()) {
			originals.getModelResources().add(selected.resource());
		}
		try {
			migrator = new PreviewMigrator(originals, evolving, copies);
			return new EdeltaDefaultRuntime(migrator);
		} catch (RuntimeException exception) {
			preview.addFailure(new EdeltaModelPreview.Failure("SETUP", declaration,
				null, exception));
			return super.createRuntime(copies);
		}
	}

	@Override
	public void evaluateModifyEcoreOperations(EdeltaProgram program) {
		if (selection == null) {
			super.evaluateModifyEcoreOperations(program);
			return;
		}
		var finalCopy = false;
		var validatingFinal = false;
		activeProgram = program;
		try {
			var previousWarnings = List.copyOf(program.eResource().getWarnings());
			super.evaluateModifyEcoreOperations(program);
			if (validationError != null) throw validationError;
			if (preview.hasFailures() || validationCancelled ||
					interpretationTimedOut(previousWarnings)) return;
			finalCopy = true;
			copyFailure = null;
			migrator.copyModels();
			migrator.checkSourceModel();
			var resources = new ArrayList<>(migrator.getEvolvingModelManager().getModelResources());
			var models = EdeltaModelPreview.associate(selection.selected(), resources);
			var trace = migrator.trace.snapshot();
			var expected = evolvingResources;
			validatingFinal = true;
			var validation = validateFinalModels(models, expected, trace);
			if (validation == null) return;
			validatingFinal = false;
			preview.setModels(models, expected, validation.errors());
			preview.setMigrationExpressions(trace);
			validation.issues().forEach(preview::addValidationIssue);
		} catch (RuntimeException | Error exception) { // NOSONAR: we want to catch all exceptions, even unchecked ones
			if (!preview.hasFailures() && !validatingFinal) {
				recordPreviewFailure(finalCopy, exception);
			}
			if (validationError != null) throw validationError;
			throw exception;
		} finally {
			clearPreviewState();
		}
	}

	private void recordPreviewFailure(boolean finalCopy, Throwable exception) {
		var expression = migrator == null ? fallbackExpression() :
			migrator.failureExpression(exception, null);
		preview.addFailure(new EdeltaModelPreview.Failure(
			finalCopy ? "FINAL_COPY" : "INTERPRETATION", expression,
			failurePath(), exception, failureObjectContext()));
	}

	private void clearPreviewState() {
		if (migrator != null) {
			migrator.close();
			migrator.clearTrace();
		}
		if (migrator != null && preview.getModels().isEmpty()) {
			var resources = migrator.getEvolvingModelManager().getModelResources();
			for (var resource : resources) {
				resource.unload();
				var set = resource.getResourceSet();
				if (set != null) set.getResources().remove(resource);
			}
			resources.clear();
		}
		for (var resource : selection.resourceSet().getResources()) {
			resource.unload();
		}
		selection.resourceSet().getResources().clear();
		selection = null;
		preview = null;
		declaration = null;
		migrator = null;
		activeProgram = null;
		evolvingResources = null;
		activeUserCall = null;
		migrationExpression = null;
		lastEvaluatedOperationBody = null;
		callbackDepth = 0;
		validationCancelled = false;
		validationError = null;
		failingExpressions.clear();
		copyFailure = null;
		sourceViolationExpression = null;
	}

	@Override
	protected Object doEvaluate(XExpression expression, IEvaluationContext context,
			CancelIndicator indicator) {
		if (activeProgram == null) {
			return super.doEvaluate(expression, context, indicator);
		}
		var previousCall = activeUserCall;
		var previousIndicator = activeIndicator;
		activeIndicator = indicator;
		if (expression instanceof XBlockExpression body &&
				body.eContainer() instanceof EdeltaModifyEcoreOperation) {
			lastEvaluatedOperationBody = body;
		}
		if (expression instanceof XAbstractFeatureCall) {
			activeUserCall = expression;
		}
		try {
			var result = super.doEvaluate(expression, context, indicator);
			if (validationCancelled && callbackDepth == 0) throw new InterpreterCanceledException();
			return result;
		} catch (RuntimeException | Error exception) { // NOSONAR: we want to catch all exceptions, even unchecked ones
			if (callbackDepth > 0) {
				for (var cause = exception; cause != null; cause = cause.getCause()) {
					failingExpressions.putIfAbsent(cause, expression);
				}
			}
			throw exception;
		} finally {
			activeUserCall = previousCall;
			activeIndicator = previousIndicator;
		}
	}

	private EObject fallbackExpression() {
		return lastEvaluatedOperationBody != null ? lastEvaluatedOperationBody :
			activeProgram.getModifyEcoreOperations().getLast().getBody();
	}

	private Path failurePath() {
		if (copyFailure != null) {
			return copyFailure.path();
		}
		return selection.selected().size() == 1 ? selection.selected().getFirst().path() : null;
	}

	private String failureObjectContext() {
		return copyFailure != null ? copyFailure.objectContext() : null;
	}

	private boolean interpretationTimedOut(List<Resource.Diagnostic> previousWarnings) {
		return activeProgram.eResource().getWarnings().stream().anyMatch(warning ->
			warning instanceof EObjectDiagnosticImpl issue &&
			EdeltaValidator.INTERPRETER_TIMEOUT.equals(issue.getCode()) &&
			!previousWarnings.contains(warning));
	}

	private record FinalValidation(List<ValidationIssue> issues,
			Map<EObject, Set<EStructuralFeature>> errors) {}

	/** Returns the final batch, or {@code null} if validation stopped before publication. */
	private FinalValidation validateFinalModels(List<Model> models,
			ResourceSet expected, Map<EObject, Map<EStructuralFeature, XExpression>> trace) {
		var timeout = createTimeoutGuard();
		FinalValidation validation;
		try (timeout) {
			var batch = validateModels(expected, models);
			var issues = new ArrayList<ValidationIssue>();
			var errors = new IdentityHashMap<EObject, Set<EStructuralFeature>>();
			if (batch.unavailable() != null) {
				issues.add(new ValidationIssue(selectionFallback(), null, batch.unavailable(), true));
			} else {
				Set<Resource> selected = Collections.newSetFromMap(new IdentityHashMap<>());
				models.forEach(model -> selected.add(model.resource()));
				for (var observation : batch.observations()) {
					EdeltaModelPreviewValidator.checkCancellation(activeIndicator::isCanceled);
					var finding = observation.finding();
					var entry = selection.sourceEntries().get(finding.path());
					issues.add(new ValidationIssue(finalSource.source(activeProgram, observation,
						trace, entry), finding, null, true));
					indexFinalError(observation, selected, errors);
				}
			}
			EdeltaModelPreviewValidator.checkCancellation(activeIndicator::isCanceled);
			validation = new FinalValidation(issues, errors);
		} catch (CancellationException | OperationCanceledException _) {
			validation = null;
		}
		if (timeout.timedOut()) {
			activeProgram.eResource().getWarnings().add(new EdeltaInterpreterDiagnostic(
				Severity.WARNING, EdeltaValidator.MODEL_PREVIEW_FINAL_VALIDATION_TIMEOUT,
				"Timeout while validating the final model preview.", selectionFallback(), null, -1,
				new String[0]));
			return null; // NOSONAR: an empty batch means validation succeeded without findings.
		}
		return validation;
	}

	private void indexFinalError(Observation observation, Set<Resource> selected,
			Map<EObject, Set<EStructuralFeature>> errors) {
		var owner = observation.object();
		if (observation.finding().severity() != Diagnostic.ERROR || owner == null ||
				!selected.contains(owner.eResource())) return;
		var features = errors.computeIfAbsent(owner,
			_ -> Collections.newSetFromMap(new IdentityHashMap<>()));
		var feature = observation.feature();
		if (feature != null) features.add(feature);
	}

	private EdeltaModelPreviewValidator.Batch validateModels(ResourceSet expected, List<Model> models) {
		var inputs = models.stream().map(model -> new Input(model.sourcePath(), model.resource()))
			.toList();
		var batch = previewValidator.validate(expected, inputs, activeIndicator::isCanceled);
		EdeltaModelPreviewValidator.checkCancellation(activeIndicator::isCanceled);
		return batch;
	}

	private EObject selectionFallback() {
		var selected = selection.selected();
		return selected.size() == 1 ? selected.getFirst().entry() : declaration;
	}

	/**
	 * Returns a source token only for a parsed expression owned by this program.
	 * A migration executed inside an imported library can be attributed to the
	 * user's call into that library, but never to a library-local AST offset.
	 *
	 * @param program the currently edited program
	 * @param candidate the active caller
	 * @return the eligible user expression, or {@code null}
	 */
	public static XExpression userMigrationExpression(EdeltaProgram program, XExpression candidate) {
		if (candidate == null || program == null || program.eResource() == null
				|| candidate.eResource() != program.eResource()
				|| !EcoreUtil.isAncestor(program, candidate)) return null;
		var node = NodeModelUtils.findActualNodeFor(candidate);
		return node != null && node.getLength() > 0 ? candidate : null;
	}

	/** Records callback failures before Xbase or the safe interpreter can recover. */
	private class PreviewMigrator extends EdeltaModelMigrator {
		private final PreviewObserver observer = new PreviewObserver();
		private final EdeltaModelMigrationTrace trace =
			new EdeltaModelMigrationTrace(() -> migrationExpression);

		private PreviewMigrator(EdeltaModelManager originals, EdeltaModelManager evolving,
				EdeltaCopiedEPackagesMap copies) {
			super(originals, evolving, copies.getOriginalToCopyMap());
			setMigrationObserver(observer);
		}

		private final class PreviewObserver implements MigrationObserver {
			private ResourceSet expectedTargets;

			@Override
			public void copied(CopyStage stage) {
				trace.copied(stage);
				expectedTargets = stage.userOperation() ? evolvingResources : null;
			}

			@Override
			public void completed(CopyStage stage) {
				var current = trace.isCurrentUserStage(stage);
				trace.completed(stage);
				if (!current || validationCancelled) return;
				try {
					EdeltaModelPreviewValidator.checkCancellation(activeIndicator::isCanceled);
					validateTargets(stage);
				} catch (CancellationException | OperationCanceledException _) {
					// Finish the successful migration's bookkeeping before Xbase handles cancellation.
					validationCancelled = true;
				} catch (Error error) { // NOSONAR: we need to catch also Error
					// Preserve the original error across Xbase's reflective invocation.
					validationError = error;
					throw error;
				}
			}

			private void validateTargets(CopyStage stage) {
				List<Model> models;
				try {
					models = EdeltaModelPreview.associate(selection.selected(), stage.targets());
				} catch (IllegalStateException _) {
					recordUnavailable(Unavailable.RESOURCES);
					return;
				}
				var batch = validateModels(expectedTargets, models);
				if (batch.unavailable() != null) {
					recordUnavailable(batch.unavailable());
				} else {
					for (var observation : batch.observations()) {
						var finding = observation.finding();
						var entry = selection.sourceEntries().get(finding.path());
						preview.addValidationIssue(new ValidationIssue(validationSource(entry),
							finding, null, false));
					}
				}
			}

			private void recordUnavailable(Unavailable reason) {
				EdeltaModelPreviewValidator.checkCancellation(activeIndicator::isCanceled);
				preview.addValidationIssue(new ValidationIssue(validationSource(selectionFallback()),
					null, reason, false));
			}

			private EObject validationSource(EObject fallback) {
				if (migrationExpression != null) return migrationExpression;
				var operation = userMigrationExpression(activeProgram, lastEvaluatedOperationBody);
				return operation != null ? operation : fallback;
			}

			@Override
			public void lineageInvalidated() {
				expectedTargets = null;
				trace.lineageInvalidated();
			}
		}

		private void clearTrace() {
			trace.lineageInvalidated();
		}

		private EObject failureExpression(Throwable exception, XExpression caller) {
			if (sourceViolationExpression != null)
				return sourceViolationExpression;
			for (var cause = exception; cause != null; cause = cause.getCause()) {
				var expression = userMigrationExpression(activeProgram,
					failingExpressions.get(cause));
				if (expression != null) {
					return expression;
				}
			}
			var userCaller = userMigrationExpression(activeProgram, caller);
			return userCaller != null ? userCaller : fallbackExpression();
		}

		@Override
		protected void onSourceModelMutation(IllegalStateException violation) {
			// Capture now: a user callback may catch the adapter exception, after
			// which the interpreter's current expression will have moved on.
			sourceViolationExpression = userMigrationExpression(activeProgram, activeUserCall);
		}

		@Override
		public void runMigrationCallback(Consumer<EdeltaModelMigrator> callback) {
			var caller = activeUserCall;
			var previousMigrationExpression = migrationExpression;
			// Freeze the user call for this synchronous callback. The interpreter's
			// activeUserCall changes while it evaluates nested/library expressions.
			migrationExpression = userMigrationExpression(activeProgram, caller);
			if (callbackDepth++ == 0) {
				failingExpressions.clear();
				copyFailure = null;
			}
			try {
				super.runMigrationCallback(callback);
			} catch (RuntimeException | Error exception) { // NOSONAR: we want to catch all exceptions, even unchecked ones
				if (!preview.hasFailures()) {
					preview.addFailure(new EdeltaModelPreview.Failure("MIGRATION",
						failureExpression(exception, caller), failurePath(), exception,
						failureObjectContext()));
				}
				throw exception;
			} finally {
				migrationExpression = previousMigrationExpression;
				if (--callbackDepth == 0) {
					failingExpressions.clear();
					copyFailure = null;
				}
			}
		}

		@Override
		protected void onModelCopyFailure(Resource source, EObject root, Throwable cause) {
			var path = Path.of(source.getURI().toFileString());
			var context = root == null ? null : root.eClass().getName() +
				" at " + source.getURIFragment(root);
			copyFailure = new CopyFailure(path, context);
		}
	}
}
