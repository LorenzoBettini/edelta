package edelta.lib.tests;

import static edelta.lib.tests.StageValidationProbe.copyRule;
import static edelta.lib.tests.StageValidationProbe.root;
import static edelta.lib.tests.StageValidationProbe.roots;
import static edelta.lib.tests.StageValidationProbe.violations;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.emf.ecore.util.EObjectValidator;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import edelta.lib.EdeltaEngine;
import edelta.lib.EdeltaModelMigrator.CopyStage;
import edelta.lib.EdeltaRuntime;
import edelta.lib.tests.StageValidationProbe.ObservedMigrator;

/**
 * Probes standard EMF validation against the dynamic graph at copy completion.
 *
 * @author Lorenzo Bettini
 */
class StageValidationTest {
	@TempDir Path directory;

	@Test
	void missingDynamicPetriNetOutHasAnObjectAndFeatureDiagnostic() throws Exception {
		var fixture = new PetrinetValidationFixture(directory);
		var sourceNet = fixture.source.getContents().getFirst();
		var sourceBytes = Files.readAllBytes(fixture.input);
		assertThat(Diagnostician.INSTANCE.validate(sourceNet).getSeverity()).isEqualTo(Diagnostic.OK);
		try (var migrator = new ObservedMigrator(fixture.originals, stage -> {
			var net = root(stage);
			var transition = PetrinetValidationFixture.transition(net);
			var out = PetrinetValidationFixture.feature(transition, "out");
			assertThat(transition).isSameAs(
				stage.objectCopies().get(PetrinetValidationFixture.transition(sourceNet)));
			assertThat(out).isSameAs(stage.ecoreCopies().get(fixture.out));
			assertThat(transition.eIsSet(out)).isFalse();

			var diagnoses = roots(stage.targets(), true);
			assertThat(diagnoses).hasSize(1);
			var aggregate = diagnoses.getFirst();
			assertThat(aggregate.getData()).isEqualTo(List.of(net));
			assertThat(aggregate.getMessage()).isEqualTo(
				"Diagnosis of " + Diagnostician.INSTANCE.getObjectLabel(net));
			assertThat(violations(diagnoses)).singleElement().satisfies(leaf -> {
				assertThat(leaf.getSeverity()).isEqualTo(Diagnostic.ERROR);
				assertThat(leaf.getSource()).isEqualTo("org.eclipse.emf.ecore");
				assertThat(leaf.getCode()).isEqualTo(1);
				assertThat(leaf.getMessage()).isEqualTo(
					"The feature 'out' of '" + Diagnostician.INSTANCE.getObjectLabel(transition)
						+ "' with 0 values must have at least 1 values");
				assertThat(leaf.getData()).isEqualTo(List.of(transition, out));
				assertThat(leaf.getChildren()).isEmpty();
			});
			assertThat(transition.eResource().getURI()).isEqualTo(fixture.source.getURI());
			assertThat(transition.eResource().getURIFragment(transition))
				.isEqualTo("//@transitions.0");
			assertThat(Diagnostician.INSTANCE.getObjectLabel(transition))
				.contains("Transition", "#//@transitions.0");
		})) {
			fixture.evolve(migrator);
			copyRule(migrator, () -> {});
		}
		assertThat(fixture.out.getLowerBound()).isZero();
		assertThat(Files.readAllBytes(fixture.input)).isEqualTo(sourceBytes);
	}

	@Test
	void postCopyRepairsMissingReferenceAfterSelectedReferencesAreFixed() {
		var fixture = new StageMigrationFixture();
		var link = fixture.evolvedLink();
		var required = EcoreFactory.eINSTANCE.createEReference();
		required.setName("required");
		required.setEType(link.getEReferenceType());
		required.setLowerBound(1);
		link.getEContainingClass().getEStructuralFeatures().add(required);
		fixture.onCompletion = stage -> {
			assertThat(violations(roots(stage.targets(), true))).isEmpty();
			assertThat(stage.objectCopies().get(fixture.first).eGet(required, false))
				.isSameAs(stage.objectCopies().get(fixture.second));
		};
		try (var migrator = fixture.migrator) {
			copyRule(migrator, () -> {
				var copied = fixture.stages.getFirst();
				var first = copied.objects().get(fixture.first);
				var second = copied.objects().get(fixture.second);
				assertThat(first.eGet(link, false)).isSameAs(second);
				assertThat(second.eResource()).isNotSameAs(first.eResource());
				assertThat(violations(roots(copied.targets(), true))).hasSize(2);
				first.eSet(required, second);
				second.eSet(required, first);
			});
			assertThat(fixture.completed).hasSize(1);
			assertThat(fixture.stages).hasSize(2);
			migrator.copyModels();
			assertThat(fixture.stages).hasSize(3);
			assertThat(fixture.completed).hasSize(1);
			assertThat(violations(roots(fixture.stages.getLast().targets(), true))).isEmpty();
		}
		assertThat(fixture.first.eGet(fixture.link, false)).isSameAs(fixture.second);
	}

	@Test
	void failedCopyFailedPostCopyAndRejectedSourceWriteNeverValidate() {
		var failedCopy = new StageMigrationFixture();
		try (var migrator = failedCopy.migrator) {
			assertThatThrownBy(() -> migrator.copyRule(feature -> feature == failedCopy.value,
				(_, _, _) -> { throw new IllegalArgumentException("copy failed"); }))
				.hasMessage("copy failed");
			assertThat(failedCopy.stages).isEmpty();
			assertThat(failedCopy.completed).isEmpty();
		}
		var failedPostCopy = new StageMigrationFixture();
		try (var migrator = failedPostCopy.migrator) {
			assertThatThrownBy(() -> copyRule(migrator,
				() -> { throw new IllegalArgumentException("postCopy failed"); }))
				.hasMessage("postCopy failed");
			assertThat(failedPostCopy.stages).hasSize(1);
			assertThat(failedPostCopy.completed).isEmpty();
		}
		var rejectedWrite = new StageMigrationFixture();
		try (var migrator = rejectedWrite.migrator) {
			assertThatThrownBy(() -> copyRule(migrator, () -> {
				try {
					rejectedWrite.first.eSet(rejectedWrite.value, "illegal");
				} catch (IllegalStateException _) {
					// Completion must still see the source guard's latched violation.
				}
			})).hasMessageContaining("Migration source model is read-only");
			assertThat(rejectedWrite.stages).hasSize(1);
			assertThat(rejectedWrite.completed).isEmpty();
		}
	}

	@Test
	void laterRepairAndPersistentViolationMatchUnobservedEngine() throws Exception {
		for (var repair : List.of(true, false)) {
			var fixture = new PetrinetValidationFixture(directory);
			var sourceNet = fixture.source.getContents().getFirst();
			var before = Files.readAllBytes(fixture.input);
			var counts = new ArrayList<Integer>();
			var last = new ArrayList<CopyStage>();
			try (var migrator = new ObservedMigrator(fixture.originals, stage -> {
				counts.add(violations(roots(stage.targets(), true)).size());
				last.add(stage);
			})) {
				fixture.evolve(migrator);
				copyRule(migrator, () -> {});
				copyRule(migrator, () -> {
					if (repair) {
						var target = migrator.getEvolvingModelManager().getModelResources()
							.iterator().next().getContents().getFirst();
						PetrinetValidationFixture.repair(target);
					}
				});
				migrator.copyModels();
				var resources = migrator.getEvolvingModelManager().getModelResources();
				var result = resources.iterator().next().getContents().getFirst();
				var ordinary = new EdeltaEngine(other -> new EdeltaRuntime(other) {
					@Override protected void doExecute() {
						modelMigration(engineMigrator -> {
							fixture.evolve(engineMigrator);
							copyRule(engineMigrator, () -> {});
							copyRule(engineMigrator, () -> {
								if (repair) PetrinetValidationFixture.repair(engineMigrator
									.getEvolvingModelManager().getModelResources()
									.iterator().next().getContents().getFirst());
							});
						});
					}
				});
				ordinary.setSourceModelManager(fixture.originals);
				ordinary.execute();
				var observedOutput = directory.resolve("observed");
				var ordinaryOutput = directory.resolve("ordinary");
				migrator.getEvolvingModelManager().saveModels(observedOutput.toString());
				ordinary.saveModels(ordinaryOutput.toString());
				assertThat(Files.readAllBytes(observedOutput.resolve("net.xmi")))
					.isEqualTo(Files.readAllBytes(ordinaryOutput.resolve("net.xmi")));
				assertThat(counts).containsExactly(1, repair ? 0 : 1);
				assertThat(violations(roots(resources, true))).hasSize(repair ? 0 : 1);
				assertThat(result).isNotSameAs(root(last.getLast()));
			}
			assertThat(PetrinetValidationFixture.transition(sourceNet).eIsSet(fixture.out)).isFalse();
			assertThat(Files.readAllBytes(fixture.input)).isEqualTo(before);
		}
	}

	@Test
	void directCopyFromIsVisibleAtFinalCopyWithoutCompletion() {
		var fixture = new StageMigrationFixture();
		var value = fixture.evolvedValue();
		value.setLowerBound(1);
		try (var migrator = fixture.migrator) {
			var target = migrator.getMigrated(fixture.first);
			migrator.copyFrom(target, value, fixture.first, fixture.value);
			migrator.copyModels();
			assertThat(fixture.completed).isEmpty();
			assertThat(fixture.invalidations).hasSize(1);
			assertThat(fixture.stages).hasSize(1);
			assertThat(violations(roots(fixture.stages.getFirst().targets(), true))).isEmpty();
			assertThat(target.eGet(value)).isEqualTo("hello");
		}
	}

	@Test
	void rootContextsAgreeOnResourceLocalIdsAndContainmentTraversal() {
		var children = EcoreFactory.eINSTANCE.createEReference();
		var fixture = new StageMigrationFixture(false, setup -> {
			setup.value.setID(true);
			var container = EcoreFactory.eINSTANCE.createEClass();
			container.setName("Container");
			container.getESuperTypes().add(setup.node);
			children.setName("children");
			children.setEType(setup.node);
			children.setContainment(true);
			children.setUpperBound(-1);
			container.getEStructuralFeatures().add(children);
			setup.epackage.getEClassifiers().add(container);
			setup.second.eSet(setup.value, "hello");
			var duplicate = EcoreUtil.create(container);
			duplicate.eSet(setup.value, "hello");
			duplicate.eSet(children, List.of(EcoreUtil.create(setup.node)));
			setup.first.eResource().getContents().add(duplicate);
			var empty = new XMIResourceImpl(URI.createURI("memory:/empty.xmi"));
			setup.first.eResource().getResourceSet().getResources().add(empty);
			setup.originals.getModelResources().add(empty);
		});
		fixture.evolvedValue().setLowerBound(1);
		fixture.onCompletion = stage -> {
			assertThat(stage.targets()).extracting(resource -> resource.getContents().size())
				.containsExactly(2, 1, 0);
			var independent = roots(stage.targets(), false);
			var shared = roots(stage.targets(), true);
			assertThat(shared).hasSize(3);
			var findings = violations(shared);
			assertThat(findings).extracting(Diagnostic::getMessage)
				.containsExactlyElementsOf(violations(independent).stream()
					.map(Diagnostic::getMessage).toList());
			assertThat(findings).extracting(Diagnostic::getCode)
				.containsExactlyInAnyOrder(EObjectValidator.EOBJECT__EVERY_MULTIPCITY_CONFORMS,
					EObjectValidator.EOBJECT__UNIQUE_ID);
			var first = stage.objectCopies().get(fixture.first);
			var second = stage.objectCopies().get(fixture.second);
			assertThat(first.eGet(fixture.evolvedLink(), false)).isSameAs(second);
			var duplicated = first.eResource().getContents().get(1);
			var child = duplicated.eContents().getFirst();
			assertThat(findings).anySatisfy(leaf ->
				assertThat(leaf.getData()).isEqualTo(List.of(child, fixture.evolvedValue())));
			assertThat(findings).anySatisfy(leaf -> assertThat(leaf.getData()).isEqualTo(List.of(
				duplicated, first, "hello")));
			var resourceSet = first.eResource().getResourceSet();
			assertThat(resourceSet.getResources()).containsExactlyElementsOf(
				Stream.concat(
					fixture.migrator.getEvolvingModelManager().getEcoreResources().stream(),
					stage.targets().stream()).toList());
		};
		try (var migrator = fixture.migrator) {
			copyRule(migrator, () -> {});
		}
	}

	@Test
	void dynamicManyValuedFeatureAllowsBoundViolationButEnforcesUniqueValues() {
		var fixture = new StageMigrationFixture();
		var tags = fixture.migrator.getMigrated(fixture.tags);
		tags.setUpperBound(2);
		fixture.onCompletion = stage -> {
			var leaf = violations(roots(stage.targets(), true));
			assertThat(leaf).singleElement().satisfies(diagnostic -> {
				assertThat(diagnostic.getCode())
					.isEqualTo(EObjectValidator.EOBJECT__EVERY_MULTIPCITY_CONFORMS);
				assertThat(diagnostic.getMessage()).contains("with 3 values may have at most 2");
				assertThat(diagnostic.getData()).isEqualTo(List.of(root(stage), tags));
			});
		};
		try (var migrator = fixture.migrator) {
			copyRule(migrator, () -> {
				var target = fixture.stages.getFirst().objects().get(fixture.first);
				target.eSet(tags, List.of("one", "one", "two", "three"));
				assertThat(target.eGet(tags)).isEqualTo(List.of("one", "two", "three"));
			});
		}
	}

	@Test
	void validationChecksOppositesAddedToExistingOneWayData() {
		var fixture = new StageMigrationFixture();
		var link = fixture.evolvedLink();
		var inverse = EcoreFactory.eINSTANCE.createEReference();
		inverse.setName("inverse");
		inverse.setEType(link.getEReferenceType());
		link.getEContainingClass().getEStructuralFeatures().add(inverse);
		fixture.onCompletion = stage -> {
			var first = root(stage);
			var second = stage.objectCopies().get(fixture.second);
			assertThat(violations(roots(stage.targets(), true))).singleElement()
				.satisfies(leaf -> {
					assertThat(leaf.getCode())
						.isEqualTo(EObjectValidator.EOBJECT__EVERY_BIDIRECTIONAL_REFERENCE_IS_PAIRED);
					assertThat(leaf.getData()).isEqualTo(List.of(first, link, second, inverse));
				});
			assertThat(second.eGet(inverse, false)).isNull();
		};
		try (var migrator = fixture.migrator) {
			copyRule(migrator, () -> {
				link.setEOpposite(inverse);
				inverse.setEOpposite(link);
			});
		}
	}

	@Test
	void validationSeesChangedBoundsAndBackupRecreatesTheSettingDelegate() {
		var fixture = new StageMigrationFixture(true);
		var tags = (EStructuralFeature.Internal) fixture.migrator.getMigrated(fixture.tags);
		var delegates = new ArrayList<EStructuralFeature.Internal.SettingDelegate>();
		fixture.onCompletion = stage -> {
			delegates.add(tags.getSettingDelegate());
			assertThat(violations(roots(stage.targets(), true))).hasSize(delegates.size() - 1);
		};
		try (var migrator = fixture.migrator) {
			copyRule(migrator, () -> {});
			var warmed = tags.getSettingDelegate();
			assertThat(warmed).isNotSameAs(delegates.getFirst());
			tags.setLowerBound(1);
			copyRule(migrator, () -> {});
			assertThat(delegates.getLast()).isSameAs(warmed);
			assertThat(tags.getSettingDelegate()).isNotSameAs(delegates.getLast());
			migrator.copyModels();
			assertThat(violations(roots(fixture.stages.getLast().targets(), true))).hasSize(1);
		}
	}

	@Test
	void defaultValidationDoesNotTreatAnAlreadyInterruptedThreadAsCancelled() {
		var fixture = new StageMigrationFixture();
		fixture.evolvedLink().setLowerBound(1);
		fixture.onCompletion = stage -> {
			Thread.currentThread().interrupt();
			try {
				assertThat(violations(roots(stage.targets(), true))).hasSize(1);
				assertThat(Thread.currentThread().isInterrupted()).isTrue();
			} finally {
				Thread.interrupted();
			}
		};
		try (var migrator = fixture.migrator) {
			copyRule(migrator, () -> {});
		}
	}
}
