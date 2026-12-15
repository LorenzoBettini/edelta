package edelta.interpreter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.function.Consumer;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.xbase.XAbstractFeatureCall;
import org.eclipse.xtext.xbase.XBlockExpression;
import org.eclipse.xtext.xbase.XExpression;
import org.eclipse.xtext.xbase.interpreter.IEvaluationContext;

import edelta.edelta.EdeltaModifyEcoreOperation;
import edelta.edelta.EdeltaProgram;
import edelta.edelta.EdeltaTestModels;
import edelta.lib.EdeltaDefaultRuntime;
import edelta.lib.EdeltaModelManager;
import edelta.lib.EdeltaModelMigrator;
import edelta.lib.EdeltaRuntime;
import edelta.resource.EdeltaModelSourceSelector;
import edelta.resource.derivedstate.EdeltaCopiedEPackagesMap;
import edelta.resource.derivedstate.EdeltaModelPreview;

/**
 * Interprets an optional model preview with the derived state's exact Ecore copies.
 * The input and final model resource sets are private; the sandbox still owns the
 * copied EPackages during interpretation and returns them to the program afterward.
 *
 * @author Lorenzo Bettini
 */
public class EdeltaModelPreviewInterpreter extends EdeltaDefaultInterpreter {
	private EdeltaModelSourceSelector.Result selection;
	private EdeltaModelPreview preview;
	private EdeltaTestModels declaration;
	private PreviewMigrator migrator;
	private EdeltaProgram activeProgram;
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
		var evolving = new EdeltaModelManager();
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
		activeProgram = program;
		try {
			super.evaluateModifyEcoreOperations(program);
			if (!preview.hasFailures()) {
				finalCopy = true;
				copyFailure = null;
				migrator.copyModels();
				migrator.checkSourceModel();
				publishFinalModels();
			}
		} catch (RuntimeException | Error exception) { // NOSONAR: we want to catch all exceptions, even unchecked ones
			if (!preview.hasFailures()) {
				preview.addFailure(new EdeltaModelPreview.Failure(
					finalCopy ? "FINAL_COPY" : "INTERPRETATION",
					migrator == null ? fallbackExpression() :
						migrator.failureExpression(exception, null),
					failurePath(), exception, failureObjectContext()));
			}
			throw exception;
		} finally {
			clearPreviewState();
		}
	}

	private void clearPreviewState() {
		if (migrator != null) {
			migrator.close();
			migrator.clearTrace();
		}
		if (preview.hasFailures() && migrator != null) {
			for (var resource : migrator.getEvolvingModelManager().getModelResources()) {
				resource.unload();
			}
			migrator.getEvolvingModelManager().clearModels();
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
		activeUserCall = null;
		migrationExpression = null;
		lastEvaluatedOperationBody = null;
		callbackDepth = 0;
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
		if (expression instanceof XBlockExpression body &&
				body.eContainer() instanceof EdeltaModifyEcoreOperation) {
			lastEvaluatedOperationBody = body;
		}
		if (expression instanceof XAbstractFeatureCall) {
			activeUserCall = expression;
		}
		try {
			return super.doEvaluate(expression, context, indicator);
		} catch (RuntimeException | Error exception) { // NOSONAR: we want to catch all exceptions, even unchecked ones
			if (callbackDepth > 0) {
				for (var cause = exception; cause != null; cause = cause.getCause()) {
					failingExpressions.putIfAbsent(cause, expression);
				}
			}
			throw exception;
		} finally {
			activeUserCall = previousCall;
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

	private void publishFinalModels() {
		var resources = new ArrayList<>(migrator.getEvolvingModelManager().getModelResources());
		preview.setModels(EdeltaModelPreview.associate(selection.selected(), resources));
		// Only the final copy's identities belong in the outline. Once published,
		// the migrator's working trace can be discarded in the outer finally block.
		preview.setMigrationExpressions(migrator.trace.snapshot());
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
		private final EdeltaModelMigrationTrace trace =
			new EdeltaModelMigrationTrace(() -> migrationExpression);

		private PreviewMigrator(EdeltaModelManager originals, EdeltaModelManager evolving,
				EdeltaCopiedEPackagesMap copies) {
			super(originals, evolving, copies.getOriginalToCopyMap());
			setMigrationObserver(trace);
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
