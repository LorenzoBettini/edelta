package edelta.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.common.util.BasicDiagnostic;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EValidator;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.impl.DynamicEObjectImpl;
import org.eclipse.emf.ecore.impl.EFactoryImpl;
import org.eclipse.emf.ecore.impl.EStructuralFeatureImpl;
import org.eclipse.emf.ecore.resource.impl.ExtensibleURIConverterImpl;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EObjectValidator;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.junit.Test;

import edelta.interpreter.EdeltaModelPreviewValidator;
import edelta.interpreter.EdeltaModelPreviewValidator.Input;
import edelta.interpreter.EdeltaModelPreviewValidator.Unavailable;

/**
 * Exercises validation against the live identity graph and probes the non-resolving boundary.
 *
 * @author Lorenzo Bettini
 */
public class EdeltaModelPreviewValidatorTest {
	@Test
	public void allSelectedRootsAreValidatedOnceWithTheirOwnPaths() {
		var graph = new Graph();
		var link = graph.reference("link", true, false);
		var child = graph.reference("child", false, true);
		var name = EcoreFactory.eINSTANCE.createEAttribute();
		name.setName("name");
		name.setEType(EcorePackage.Literals.ESTRING);
		name.setLowerBound(1);
		graph.type.getEStructuralFeatures().add(name);
		var first = graph.model();
		first.eSet(name, "parent");
		var second = graph.pkg.getEFactoryInstance().create(graph.type);
		first.eSet(child, second);
		var cross = graph.pkg.getEFactoryInstance().create(graph.type);
		var other = graph.resource("other");
		other.getContents().add(cross);
		many(first, link).add(cross);
		var empty = graph.resource("empty");
		var inputs = List.of(graph.input(), new Input(Path.of("nested/same.model"), other),
			new Input(Path.of("empty.model"), empty));
		var batch = new EdeltaModelPreviewValidator().validate(graph.set, inputs, () -> false);
		assertThat(batch.unavailable()).isNull();
		assertThat(batch.observations()).hasSize(2).allSatisfy(observation -> {
			var finding = observation.finding();
			assertThat(finding.severity()).isEqualTo(Diagnostic.ERROR);
			assertThat(finding.message()).contains("required feature 'name'");
		});
		assertThat(batch.observations()).extracting(observation -> observation.finding().path())
			.containsExactly(Path.of("same.model"), Path.of("nested", "same.model"));
		assertThat(first.eGet(child, false)).isSameAs(second);
		assertThat(many(first, link).basicIterator().next()).isSameAs(cross);
	}

	@Test
	public void proxyInspectionDoesNotReadResolveReplaceOrAddResources() {
		for (var multiple : List.of(false, true)) {
			for (var containment : List.of(false, true)) {
				for (var file : List.of("external.model", "missing.model")) {
					var graph = new Graph();
					var ref = graph.reference("target", multiple, containment);
					var owner = graph.model();
					var proxy = (InternalEObject) graph.pkg.getEFactoryInstance().create(graph.type);
					proxy.eSetProxyURI(URI.createURI("memory:/" + file + "#/"));
					if (multiple) many(owner, ref).add(proxy);
					else owner.eSet(ref, proxy);
					var reads = new ArrayList<URI>();
					var notifications = new ArrayList<Integer>();
					graph.set.getPackageRegistry().put(graph.pkg.getNsURI(), graph.pkg);
					graph.set.getResourceFactoryRegistry().getExtensionToFactoryMap().put(
						"model", new XMIResourceFactoryImpl());
					graph.set.setURIConverter(new ExtensibleURIConverterImpl() {
						@Override
						public InputStream createInputStream(URI uri, Map<?, ?> options)
								throws IOException {
							reads.add(uri);
							if (file.startsWith("missing")) throw new IOException("missing");
							return new ByteArrayInputStream(("""
								<graph:Node xmlns:graph="urn:preview-validator"/>
								""").getBytes(StandardCharsets.UTF_8));
						}
					});
					owner.eAdapters().add(new AdapterImpl() {
						@Override public void notifyChanged(Notification notification) {
							notifications.add(notification.getEventType());
						}
					});
					var resources = List.copyOf(graph.set.getResources());
					assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.PROXY);
					assertThat(reads).isEmpty();
					assertThat(notifications).isEmpty();
					assertThat(graph.set.getResources()).containsExactlyElementsOf(resources);
					assertThat(multiple ? many(owner, ref).basicIterator().next() :
						owner.eGet(ref, false)).isSameAs(proxy);
					if (!containment && !multiple) {
						// A resolving read supplies the positive control for the same proxy.
						var resolved = (InternalEObject) owner.eGet(ref, true);
						assertThat(reads).contains(URI.createURI("memory:/" + file));
						if (file.startsWith("external")) {
							assertThat(resolved).isNotSameAs(proxy);
							assertThat(notifications).contains(Notification.RESOLVE);
						} else {
							assertThat(resolved).isSameAs(proxy);
						}
					}
				}
			}
		}
	}

	@Test
	public void externalObjectsAndAmbiguousOrDetachedResourcesSkipTheWholeBatch() {
		var graph = new Graph();
		var ref = graph.reference("target", false, false);
		var owner = graph.model();
		var external = graph.resource("other");
		var target = graph.pkg.getEFactoryInstance().create(graph.type);
		external.getContents().add(target);
		owner.eSet(ref, target);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.EXTERNAL);
		var duplicate = new XMIResourceImpl(graph.resource.getURI());
		graph.set.getResources().add(duplicate);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.RESOURCES);
		graph.set.getResources().clear();
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.RESOURCES);
	}

	@Test
	public void cancellationDropsTheBatchBeforePreflightDuringTraversalAndAfterARoot() {
		var graph = new Graph();
		graph.model();
		graph.model();
		var inputs = List.of(graph.input());
		var preflightValidator = noInvocation();
		assertThatThrownBy(() -> preflightValidator.validate(graph.set, inputs, () -> true))
			.isInstanceOf(CancellationException.class);
		var checks = new AtomicInteger();
		assertThatThrownBy(() -> preflightValidator.validate(graph.set, inputs,
			() -> checks.incrementAndGet() == 5)).isInstanceOf(CancellationException.class);
		var calls = new AtomicInteger();
		var cancelled = new AtomicBoolean();
		var validator = withRoot(root -> {
			cancelled.set(calls.incrementAndGet() == 2);
			return finding(root);
		});
		assertThatThrownBy(() -> validator.validate(graph.set, inputs, cancelled::get))
			.isInstanceOf(CancellationException.class);
		assertThat(calls.get()).isEqualTo(2);
	}

	@Test
	public void thrownAndEncodedValidatorFailuresDiscardEarlierFindings() {
		var graph = new Graph();
		var first = graph.model();
		graph.model();
		for (var encoded : List.of(false, true)) {
			var result = graph.validate(withRoot(root -> {
				if (root == first) return finding(root);
				var cause = new IllegalStateException("private details");
				if (!encoded) throw cause;
				return new BasicDiagnostic(Diagnostic.ERROR, EObjectValidator.DIAGNOSTIC_SOURCE,
					-1, "failed", new Object[] {root, cause});
			}));
			assertThat(result.unavailable()).isEqualTo(Unavailable.FAILED);
			assertThat(result.observations()).isEmpty();
		}
	}

	@Test
	public void fatalAndCancelledDiagnosticsEscape() {
		var graph = new Graph();
		graph.model();
		var fatal = new AssertionError("fatal");
		var failingValidator = withRoot(root -> new BasicDiagnostic(
			Diagnostic.ERROR, EObjectValidator.DIAGNOSTIC_SOURCE, -1, "failed",
			new Object[] {root, fatal}));
		assertThatThrownBy(() -> graph.validate(failingValidator)).isSameAs(fatal);
		var cancellingValidator = withRoot(_ -> Diagnostic.CANCEL_INSTANCE);
		assertThatThrownBy(() -> graph.validate(cancellingValidator))
			.isInstanceOf(CancellationException.class);
	}

	@Test
	public void validatesUpperBoundsIdsAndOppositesWithoutChangingValues() {
		var graph = new Graph();
		var link = graph.reference("link", false, false);
		var back = graph.reference("back", false, false);
		var tags = graph.attribute("tags", EcorePackage.Literals.ESTRING);
		tags.setUpperBound(2);
		var id = graph.attribute("id", EcorePackage.Literals.ESTRING);
		id.setID(true);
		var first = graph.model();
		var second = graph.model();
		first.eSet(id, "duplicate");
		second.eSet(id, "duplicate");
		first.eSet(link, second);
		many(first, tags).addAll(List.of("a", "b", "c"));
		link.setEOpposite(back);
		back.setEOpposite(link);
		var batch = graph.validate(new EdeltaModelPreviewValidator());
		assertThat(batch.unavailable()).isNull();
		assertThat(batch.observations()).extracting(observation -> observation.finding().code()).contains(
			EObjectValidator.EOBJECT__EVERY_MULTIPCITY_CONFORMS,
			EObjectValidator.EOBJECT__UNIQUE_ID,
			EObjectValidator.EOBJECT__EVERY_BIDIRECTIONAL_REFERENCE_IS_PAIRED);
		assertThat(second.eGet(back, false)).isNull();
		assertThat(many(first, tags)).containsExactly("a", "b", "c");
	}

	@Test
	public void unsupportedTypesAndDelegatesAreRejectedBeforeReadingSettings() {
		var graph = new Graph();
		graph.model();
		EcoreUtil.setSettingDelegates(graph.pkg, List.of("custom"));
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		EcoreUtil.setSettingDelegates(graph.pkg, List.of());
		EcoreUtil.setValidationDelegates(graph.pkg, List.of("custom"));
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		EcoreUtil.setValidationDelegates(graph.pkg, List.of());
		EcoreUtil.setConversionDelegates(graph.pkg, List.of("custom"));
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		EcoreUtil.setConversionDelegates(graph.pkg, List.of());
		EValidator.Registry.INSTANCE.put(graph.pkg,
			(EValidator.Descriptor) () -> {
				throw new AssertionError("Validator descriptor must stay inactive");
			});
		try {
			assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		} finally {
			EValidator.Registry.INSTANCE.remove(graph.pkg);
		}
		graph.attribute("object", EcorePackage.Literals.EJAVA_OBJECT);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void diagnosticsKeepSpecificFindingsAndInheritTheirContext() {
		var graph = new Graph();
		var name = graph.attribute("name", EcorePackage.Literals.ESTRING);
		var object = graph.model();
		var second = graph.model();
		object.eSet(name, "same");
		second.eSet(name, "same");
		var batch = graph.validate(withRoot(root -> {
			var aggregate = new BasicDiagnostic();
			var wrapper = new BasicDiagnostic(Diagnostic.ERROR, "emf",
				EObjectValidator.EOBJECT__EVERY_DATA_VALUE_CONFORMS, "wrapper",
				new Object[] {root, name});
			wrapper.add(new BasicDiagnostic(Diagnostic.WARNING, "emf", 17, "leaf",
				new Object[] {"value"}));
			aggregate.add(wrapper);
			aggregate.add(new BasicDiagnostic(Diagnostic.INFO, "emf", 18, "info",
				new Object[] {}));
			return aggregate;
		}));
		var observations = batch.observations();
		assertThat(observations).hasSize(2).allSatisfy(observation -> {
			var finding = observation.finding();
			assertThat(finding.message()).isEqualTo("leaf");
			assertThat(finding.featureName()).isEqualTo("name");
			assertThat(finding.objectLabel()).isEqualTo("Node “same”");
		});
		assertThatThrownBy(observations::clear)
			.isInstanceOf(UnsupportedOperationException.class);
	}

	@Test
	public void diagnosticDataMustDirectlyIdentifyAnObjectOrAnExactPair() {
		var graph = new Graph();
		var property = graph.attribute("property", EcorePackage.Literals.ESTRING);
		var outside = EcoreUtil.create(graph.type);
		graph.resource("unselected").getContents().add(outside);
		var unrelated = EcoreFactory.eINSTANCE.createEAttribute();
		var model = graph.model();
		var second = graph.pkg.getEFactoryInstance().create(graph.type);
		var children = graph.reference("children", true, true);
		many(model, children).add(second);
		var batch = graph.validate(withRoot(root -> {
			var aggregate = new BasicDiagnostic();
			for (var data : List.of(List.of(root, property), List.of(second), List.of(),
				List.of("value"), List.of("value", property), List.of(outside),
				List.of(outside, property), List.of(root, "value"), List.of(root, unrelated),
				List.of(root, second))) {
				aggregate.add(new BasicDiagnostic(Diagnostic.ERROR, "emf", 17, "leaf", data.toArray()));
			}
			return aggregate;
		}));
		assertThat(batch.observations()).extracting(EdeltaModelPreviewValidator.Observation::object)
			.containsExactly(model, second, null, null, null, null, null, null, null, null);
		assertThat(batch.observations()).extracting(EdeltaModelPreviewValidator.Observation::feature)
			.containsExactly(property, null, null, null, null, null, null, null, null, null);
	}

	@Test
	public void wrappedCancellationAndInterruptArePreserved() {
		var graph = new Graph();
		graph.model();
		var cancellingValidator = withRoot(_ -> {
			throw new IllegalStateException(new OperationCanceledException());
		});
		var interruptingValidator = withRoot(_ -> {
			throw new IllegalStateException(new InterruptedException("interrupted"));
		});
		var preflightValidator = noInvocation();
		assertThatThrownBy(() -> graph.validate(cancellingValidator))
			.isInstanceOf(OperationCanceledException.class);
		try {
			assertThatThrownBy(() -> graph.validate(interruptingValidator))
				.isInstanceOf(CancellationException.class);
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
			assertThatThrownBy(() -> graph.validate(preflightValidator))
				.isInstanceOf(CancellationException.class);
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	public void rejectsUnrecognizedResourceAndObjectImplementations() {
		var graph = new Graph();
		assertThat(noInvocation().validate(null, List.of(graph.input()), () -> false)
			.unavailable()).isEqualTo(Unavailable.RESOURCES);
		assertThat(noInvocation().validate(graph.set, List.of(graph.input(), graph.input()),
			() -> false).unavailable()).isEqualTo(Unavailable.RESOURCES);
		var custom = new XMIResourceImpl(URI.createURI("memory:/custom.model")) {};
		graph.set.getResources().add(custom);
		assertThat(noInvocation().validate(graph.set,
			List.of(new Input(Path.of("custom.model"), custom)), () -> false).unavailable())
			.isEqualTo(Unavailable.UNSUPPORTED);
		graph.resource.getContents().add(new DynamicEObjectImpl(
			graph.type) {});
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void validatesOrdinaryInheritanceAndEnumsAndRejectsUnsupportedSchemaChanges() {
		var graph = new Graph();
		var inherited = EcoreFactory.eINSTANCE.createEClass();
		graph.pkg.getEClassifiers().add(inherited);
		graph.type.getESuperTypes().add(inherited);
		var enumeration = EcoreFactory.eINSTANCE.createEEnum();
		graph.pkg.getEClassifiers().add(enumeration);
		var attribute = graph.attribute("kind", enumeration);
		graph.model();
		assertThat(graph.validate(new EdeltaModelPreviewValidator()).unavailable()).isNull();
		enumeration.setInstanceClassName("unsupported.Enum");
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		enumeration.setInstanceClassName(null);
		graph.type.setInstanceClassName("unsupported.Node");
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		graph.type.setInstanceClassName(null);
		attribute.setEType(null);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void rejectsAnUnresolvedSchemaReferenceWithoutLoadingIt() {
		var graph = new Graph();
		var reference = graph.reference("ref", false, false);
		graph.model();
		var proxy = EcoreFactory.eINSTANCE.createEClass();
		((InternalEObject) proxy).eSetProxyURI(URI.createURI("memory:/external.ecore#//Node"));
		reference.getEGenericType().setEClassifier(proxy);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.PROXY);
		assertThat(reference.getEGenericType().eGet(
			EcorePackage.Literals.EGENERIC_TYPE__ECLASSIFIER, false)).isSameAs(proxy);
	}

	@Test
	public void rejectsGroupSettingsAndUnexpectedRawReferenceValues() {
		var graph = new Graph();
		var ref = graph.reference("ref", true, false);
		var internal = (EStructuralFeature.Internal) ref;
		var object = (DynamicEObjectImpl) graph.model();
		var ordinary = internal.getSettingDelegate();
		internal.setSettingDelegate(new EStructuralFeatureImpl.InternalSettingDelegateFeatureMapDelegator(
			ref, ref));
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		internal.setSettingDelegate((EStructuralFeature.Internal.SettingDelegate)
			Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] {EStructuralFeature.Internal.SettingDelegate.class},
				(_, _, _) -> { throw new AssertionError("custom delegate invoked"); }));
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		internal.setSettingDelegate(ordinary);
		object.eGet(ref, false);
		object.dynamicSet(0, List.of());
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		ref.setUpperBound(1);
		internal.setSettingDelegate(null);
		object.dynamicSet(0, "unexpected");
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void skipsKeyedReferencesAndCustomDatatypeFactories() {
		var graph = new Graph();
		var ref = graph.reference("ref", true, false);
		var key = graph.attribute("key", EcorePackage.Literals.ESTRING);
		graph.model();
		ref.getEKeys().add(key);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		ref.getEKeys().clear();
		var data = EcoreFactory.eINSTANCE.createEDataType();
		data.setInstanceClassName("java.lang.String");
		graph.pkg.getEClassifiers().add(data);
		key.setEType(data);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		key.setEType(EcorePackage.Literals.ESTRING);
		graph.pkg.setEFactoryInstance(new EFactoryImpl() {});
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void diagnosticCollectionHandlesDataFreeAndNestedDiagnostics() {
		var graph = new Graph();
		graph.model();
		var batch = graph.validate(withRoot(_ -> {
			var aggregate = new BasicDiagnostic();
			var parent = new BasicDiagnostic(Diagnostic.WARNING, "emf", 15, "parent",
				new Object[] {"scalar"});
			parent.add(new BasicDiagnostic(Diagnostic.WARNING, "emf", -1, "child",
				new Object[] {"scalar"}));
			aggregate.add(parent);
			return aggregate;
		}));
		assertThat(batch.unavailable()).isNull();
		assertThat(batch.observations()).extracting(observation -> observation.finding().message())
			.containsExactly("child", "parent");
	}

	@Test
	public void validatesOnlyAttachedAndConsistentlyContainedObjects() {
		var graph = new Graph();
		var ref = graph.reference("child", true, true);
		var owner = graph.model();
		var child = graph.pkg.getEFactoryInstance().create(graph.type);
		many(owner, ref).basicAdd(child, null);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.RESOURCES);

		var set = new ResourceSetImpl();
		graph.resource.basicSetResourceSet(set, null);
		assertThat(noInvocation().validate(set, List.of(graph.input()), () -> false).unavailable())
			.isEqualTo(Unavailable.RESOURCES);
	}

	@Test
	public void unselectedDuplicateUrisDoNotChangeTheSelectedGraph() {
		var graph = new Graph();
		graph.model();
		graph.resource("unrelated");
		graph.resource("unrelated");
		assertThat(graph.validate(new EdeltaModelPreviewValidator()).unavailable()).isNull();
	}

	@Test
	public void unsupportedSingleToManySettingShapeIsSkipped() {
		var graph = new Graph();
		var ref = graph.reference("link", false, false);
		var owner = graph.model();
		assertThat(owner.eGet(ref, false)).isNull(); // Warm the original scalar delegate.
		ref.setUpperBound(-1);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void rejectsDetachedAndRepeatedRootsEvenInASelectedResource() {
		var graph = new Graph();
		var contents = (InternalEList<EObject>) graph.resource.getContents();
		var unattached = graph.pkg.getEFactoryInstance().create(graph.type);
		contents.basicAdd(unattached, null);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.RESOURCES);
		contents.basicRemove(unattached, null);
		var attached = graph.model();
		contents.basicAdd(attached, null);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.RESOURCES);
	}

	@Test
	public void rejectsUnsupportedGenericAndMistypedSchemaBeforeValidation() {
		var graph = new Graph();
		var name = graph.attribute("name", EcorePackage.Literals.ESTRING);
		var reference = graph.reference("ref", false, false);
		graph.model();
		name.setEType(graph.type);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		name.setEType(EcorePackage.Literals.ESTRING);
		reference.setEType(EcorePackage.Literals.ESTRING);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		reference.setEType(graph.type);

		var generic = reference.getEGenericType();
		var argument = EcoreFactory.eINSTANCE.createEGenericType();
		generic.getETypeArguments().add(argument);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		generic.getETypeArguments().clear();
		var parameter = EcoreFactory.eINSTANCE.createETypeParameter();
		graph.type.getETypeParameters().add(parameter);
		generic.setETypeParameter(parameter);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		generic.setETypeParameter(null);
		generic.setEClassifier(graph.type);

		var parent = EcoreFactory.eINSTANCE.createEGenericType();
		parent.setEClassifier(EcorePackage.Literals.ESTRING);
		graph.type.getEGenericSuperTypes().add(parent);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void rejectsGeneratedSchemasAndCachedEnumConversionDelegates() {
		var graph = new Graph();
		var object = new DynamicEObjectImpl(EcorePackage.Literals.ECLASS);
		graph.resource.getContents().add(object);
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
		graph.resource.getContents().clear();

		var enumeration = EcoreFactory.eINSTANCE.createEEnum();
		graph.pkg.getEClassifiers().add(enumeration);
		graph.attribute("type", enumeration);
		graph.model();
		var delegate = EDataType.Internal.ConversionDelegate.class;
		((EDataType.Internal) enumeration).setConversionDelegate(
			delegate.cast(Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] {delegate},
				(_, _, _) -> { throw new AssertionError("custom converter invoked"); })));
		assertThat(graph.validate(noInvocation()).unavailable()).isEqualTo(Unavailable.UNSUPPORTED);
	}

	@Test
	public void blankAndUnsetNamesUseOrdinalsAndExternalDiagnosticDataIsIgnored() {
		var graph = new Graph();
		var name = graph.attribute("name", EcorePackage.Literals.ESTRING);
		var blank = graph.model();
		blank.eSet(name, " ");
		graph.model();
		var external = graph.pkg.getEFactoryInstance().create(graph.type);
		var outcome = graph.validate(withRoot(_ -> new BasicDiagnostic(Diagnostic.WARNING,
			"emf", 17, "test warning", new Object[] {external})));
		assertThat(outcome.observations()).extracting(observation -> observation.finding().objectLabel())
			.containsExactly("Node #1", "Node #2");
	}

	@Test
	public void cyclicExceptionCausesAreReportedAsUnavailable() {
		var graph = new Graph();
		graph.model();
		var first = new IllegalStateException("first");
		var second = new IllegalStateException("second", first);
		first.initCause(second);
		assertThat(graph.validate(withRoot(_ -> { throw first; })).unavailable())
			.isEqualTo(Unavailable.FAILED);
	}

	private static BasicDiagnostic finding(EObject root) {
		return new BasicDiagnostic(Diagnostic.WARNING, "emf", 17, "test warning",
			new Object[] {root});
	}

	private static EdeltaModelPreviewValidator noInvocation() {
		return withRoot(_ -> { throw new AssertionError("Unexpected validation"); });
	}

	private static EdeltaModelPreviewValidator withRoot(Function<EObject, Diagnostic> validate) {
		return new EdeltaModelPreviewValidator() {
			@Override protected Diagnostic validateRoot(EObject root, Function<EObject, String> labels) {
				return validate.apply(root);
			}
		};
	}

	@SuppressWarnings("unchecked")
	private static <T> InternalEList<T> many(EObject object,
			EStructuralFeature reference) {
		return (InternalEList<T>) object.eGet(reference, false);
	}

	private static final class Graph {
		private final ResourceSetImpl set = new ResourceSetImpl();
		private final XMIResourceImpl resource = resource("same");
		private final EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
		private final EClass type = EcoreFactory.eINSTANCE.createEClass();

		private Graph() {
			pkg.setName("graph");
			pkg.setNsURI("urn:preview-validator");
			pkg.getEClassifiers().add(type);
			type.setName("Node");
		}

		private XMIResourceImpl resource(String name) {
			var result = new XMIResourceImpl(URI.createURI("memory:/" + name + ".model"));
			set.getResources().add(result);
			return result;
		}

		private EObject model() {
			var object = pkg.getEFactoryInstance().create(type);
			resource.getContents().add(object);
			return object;
		}

		private Input input() {
			return new Input(Path.of("same.model"), resource);
		}

		private EAttribute attribute(String name,
				EDataType data) {
			var result = EcoreFactory.eINSTANCE.createEAttribute();
			result.setName(name);
			result.setEType(data);
			type.getEStructuralFeatures().add(result);
			return result;
		}

		private EReference reference(String name, boolean multiple, boolean containment) {
			var result = EcoreFactory.eINSTANCE.createEReference();
			result.setName(name);
			result.setEType(type);
			result.setContainment(containment);
			result.setResolveProxies(true);
			result.setUpperBound(multiple ? -1 : 1);
			type.getEStructuralFeatures().add(result);
			return result;
		}

		private EdeltaModelPreviewValidator.Batch validate(EdeltaModelPreviewValidator validator) {
			return validator.validate(set, List.of(input()), () -> false);
		}
	}
}
