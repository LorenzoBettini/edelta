package edelta.lib.tests;

import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.Diagnostician;

import edelta.lib.EdeltaModelManager;
import edelta.lib.EdeltaModelMigrator;
import edelta.lib.EdeltaModelMigrator.CopyStage;

/**
 * Runs the standard EMF traversal once per root and retains its tree for assertions.
 *
 * @author Lorenzo Bettini
 */
final class StageValidationProbe {
	private StageValidationProbe() {}

	static List<Diagnostic> roots(Collection<Resource> resources, boolean shareContext) {
		var diagnostician = Diagnostician.INSTANCE;
		var sharedContext = diagnostician.createDefaultContext();
		return resources.stream().flatMap(resource -> resource.getContents().stream())
			.map(root -> {
				var diagnostic = diagnostician.createDefaultDiagnostic(root);
				var context = shareContext ? sharedContext : diagnostician.createDefaultContext();
				diagnostician.validate(root, diagnostic, context);
				return (Diagnostic) diagnostic;
			}).toList();
	}

	static List<Diagnostic> violations(List<Diagnostic> roots) {
		return roots.stream().flatMap(StageValidationProbe::leaves)
			.filter(diagnostic -> diagnostic.getSeverity() != Diagnostic.OK).toList();
	}

	private static Stream<Diagnostic> leaves(Diagnostic diagnostic) {
		return diagnostic.getChildren().isEmpty() ? Stream.of(diagnostic)
			: diagnostic.getChildren().stream().flatMap(StageValidationProbe::leaves);
	}

	static void copyRule(EdeltaModelMigrator migrator, Runnable postCopy) {
		migrator.copyRule(_ -> false, (_, _, _) -> {}, postCopy);
	}

	static class ObservedMigrator extends EdeltaModelMigrator {
		ObservedMigrator(EdeltaModelManager originals, Consumer<CopyStage> complete) {
			super(originals);
			setMigrationObserver(new MigrationObserver() {
				@Override public void copied(CopyStage stage) {
					// Observe only the completed stage, after post-copy callbacks.
				}
				@Override public void completed(CopyStage stage) {
					complete.accept(stage);
				}
				@Override public void lineageInvalidated() {
					// This probe does not track model lineage.
				}
			});
		}
	}

	static EObject root(CopyStage stage) {
		return stage.targets().getFirst().getContents().getFirst();
	}
}
