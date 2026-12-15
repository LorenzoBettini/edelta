package edelta.lib.tests;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;

import edelta.lib.EdeltaModelManager;
import edelta.lib.EdeltaModelMigrator;

/**
 * A minimal instance of the example's evolved Petri net metamodel.
 *
 * @author Lorenzo Bettini
 */
final class PetrinetValidationFixture {
	private static final Path METAMODEL =
		Path.of("../edelta.examples/expectations/Petrinet.ecore");

	final EdeltaModelManager originals = new EdeltaModelManager();
	final Path input;
	final Resource source;
	final EReference out;

	PetrinetValidationFixture(Path directory) throws IOException {
		var pkg = (EPackage) originals.loadEcoreFile(METAMODEL.toString()).getContents().getFirst();
		var net = EcoreUtil.create((EClass) pkg.getEClassifier("Petrinet"));
		var transition = EcoreUtil.create((EClass) pkg.getEClassifier("Transition"));
		var place = EcoreUtil.create((EClass) pkg.getEClassifier("Place"));
		var arc = EcoreUtil.create((EClass) pkg.getEClassifier("PTArc"));
		out = (EReference) feature(transition, "out");
		out.setLowerBound(0);
		set(transition, "name", "submit");
		set(transition, "net", net);
		set(place, "net", net);
		set(arc, "net", net);
		set(arc, "src", place);
		set(arc, "dst", transition);
		input = directory.resolve("net.xmi");
		source = originals.createModelResource(
			new XMIResourceImpl(URI.createFileURI(input.toString())));
		source.getContents().add(net);
		source.save(Map.of(XMIResource.OPTION_SCHEMA_LOCATION, true));
	}

	void evolve(EdeltaModelMigrator migrator) {
		migrator.getMigrated(out).setLowerBound(1);
	}

	static EObject transition(EObject net) {
		return (EObject) ((List<?>) net.eGet(feature(net, "transitions"))).getFirst();
	}

	static void repair(EObject net) {
		var arc = EcoreUtil.create((EClass) net.eClass().getEPackage().getEClassifier("TPArc"));
		set(arc, "net", net);
		set(arc, "src", transition(net));
		set(arc, "dst", ((List<?>) net.eGet(feature(net, "places"))).getFirst());
	}

	static EStructuralFeature feature(EObject object, String name) {
		return object.eClass().getEStructuralFeature(name);
	}

	private static void set(EObject object, String name, Object value) {
		object.eSet(feature(object, name), value);
	}
}
