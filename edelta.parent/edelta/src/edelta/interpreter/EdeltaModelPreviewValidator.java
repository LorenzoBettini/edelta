package edelta.interpreter;

import static org.eclipse.emf.ecore.EcorePackage.Literals.EGENERIC_TYPE__ECLASSIFIER;
import static org.eclipse.emf.ecore.EcorePackage.Literals.EGENERIC_TYPE__ETYPE_PARAMETER;
import static org.eclipse.emf.ecore.EcorePackage.Literals.EREFERENCE__EOPPOSITE;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EGenericType;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EValidator;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.impl.DynamicEObjectImpl;
import org.eclipse.emf.ecore.impl.EFactoryImpl;
import org.eclipse.emf.ecore.impl.EPackageImpl;
import org.eclipse.emf.ecore.impl.EStructuralFeatureImpl;
import org.eclipse.emf.ecore.impl.EValidatorRegistryImpl;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.emf.ecore.util.EcoreEList;
import org.eclipse.emf.ecore.util.EObjectValidator;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;

/**
 * Validates attached, self-contained graphs of ordinary dynamic XMI models.
 * Model identities and EMF diagnostics are local to a single call.
 *
 * @author Lorenzo Bettini
 */
public class EdeltaModelPreviewValidator {
	/** Input identity and display path for the duration of validation. */
	public record Input(Path path, Resource resource) {}

	/** A constraint finding with its original EMF severity and context. */
	public record Finding(Path path, String message, int severity, String source, int code,
			String objectLabel, String featureName) {}

	/** Bounded explanations for graphs for which no validation result is available. */
	public enum Unavailable {
		RESOURCES("the selected model resources are ambiguous or detached."),
		PROXY("the evolved model contains unresolved proxies."),
		EXTERNAL("the evolved model contains references outside the selected graph."),
		UNSUPPORTED("the evolved model uses unsupported EMF access."),
		FAILED("EMF could not complete validation.");

		private final String explanation;

		Unavailable(String explanation) {
			this.explanation = explanation;
		}

		/** @return the user-facing explanation */
		public String explanation() {
			return explanation;
		}
	}

	/** Findings are returned only after the whole batch succeeds. */
	public record Batch(List<Observation> observations, Unavailable unavailable) {
		public Batch {
			observations = List.copyOf(observations);
		}
	}

	/** Exact diagnostic data, valid only while processing this batch.
	 * An object with no feature denotes a directly identified object-only finding.
	 */
	public record Observation(Finding finding, EObject object, EStructuralFeature feature) {}

	private record ObjectContext(Path path, String label) {}
	private record Node(EObject object, EObject parent) {}

	private static final class UnsafeGraph extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final Unavailable reason;

		private UnsafeGraph(Unavailable reason) {
			super(null, null, false, false);
			this.reason = reason;
		}
	}

	/** Validates the complete selected graph, or throws on cancellation. */
	public Batch validate(ResourceSet expected, List<Input> inputs, BooleanSupplier cancelled) {
		try {
			checkCancellation(cancelled);
			var roots = new ArrayList<EObject>();
			var objects = new IdentityHashMap<EObject, ObjectContext>();
			inspect(expected, inputs, roots, objects, cancelled);
			checkCancellation(cancelled);
			var findings = new ArrayList<Observation>();
			for (var root : roots) {
				checkCancellation(cancelled);
				var diagnostic = validateRoot(root, object -> objects.get(object).label());
				checkCancellation(cancelled);
				collect(diagnostic, objects.get(root), null, objects, findings, cancelled, true);
			}
			checkCancellation(cancelled);
			return new Batch(findings, null);
		} catch (UnsafeGraph exception) {
			checkCancellation(cancelled);
			return new Batch(List.of(), exception.reason);
		} catch (RuntimeException exception) {
			checkFailure(exception);
			checkCancellation(cancelled);
			return new Batch(List.of(), Unavailable.FAILED);
		}
	}

	/** Invokes standard EMF validation with labels obtained during preflight. */
	protected Diagnostic validateRoot(EObject root, Function<EObject, String> labels) {
		return new Diagnostician(new EValidatorRegistryImpl()) {
			@Override
			public String getObjectLabel(EObject object) {
				return labels.apply(object);
			}
		}.validate(root);
	}

	private void inspect(ResourceSet expected, List<Input> inputs, List<EObject> roots,
			Map<EObject, ObjectContext> objects, BooleanSupplier cancelled) {
		if (expected == null) throw new UnsafeGraph(Unavailable.RESOURCES);
		var attached = inspectAttachedResources(expected, inputs, cancelled);
		var targets = EdeltaModelPreviewValidator.<Resource>identitySet();
		var classes = EdeltaModelPreviewValidator.<EClass>identitySet();
		var references = EdeltaModelPreviewValidator.<EObject>identitySet();
		for (var input : inputs) {
			checkCancellation(cancelled);
			var resource = input.resource();
			if (resource.getResourceSet() != expected || !attached.contains(resource) ||
					!targets.add(resource))
				throw new UnsafeGraph(Unavailable.RESOURCES);
			if (resource.getClass() != XMIResourceImpl.class)
				throw new UnsafeGraph(Unavailable.UNSUPPORTED);
			inspectContents(input, roots, objects, classes, references, cancelled);
		}
		for (var target : references) {
			checkCancellation(cancelled);
			if (!objects.containsKey(target)) throw new UnsafeGraph(Unavailable.EXTERNAL);
		}
	}

	private Set<Resource> inspectAttachedResources(ResourceSet expected, List<Input> inputs,
			BooleanSupplier cancelled) {
		var attached = EdeltaModelPreviewValidator.<Resource>identitySet();
		var uris = new HashSet<URI>();
		for (var resource : expected.getResources()) {
			checkCancellation(cancelled);
			attached.add(resource);
			var uri = resource.getURI();
			// A repeated URI is relevant only when it names a selected input.
			if (!uris.add(uri) &&
					inputs.stream().anyMatch(input -> Objects.equals(uri, input.resource().getURI())))
				throw new UnsafeGraph(Unavailable.RESOURCES);
		}
		return attached;
	}

	/** Walks each root and its containment tree in order without resolving references. */
	private void inspectContents(Input input, List<EObject> roots,
			Map<EObject, ObjectContext> objects, Set<EClass> classes, Set<EObject> references,
			BooleanSupplier cancelled) {
		var resource = input.resource();
		var contents = ((InternalEList<EObject>) resource.getContents()).basicIterator();
		var pending = new ArrayDeque<Node>();
		var ordinal = 0;
		while (contents.hasNext()) {
			var root = contents.next();
			roots.add(root);
			pending.add(new Node(root, null));
			while (!pending.isEmpty()) {
				checkCancellation(cancelled);
				var node = pending.removeFirst();
				checkAttachment(node, resource, objects);
				var object = node.object();
				var type = object.eClass();
				checkClass(type, classes, cancelled);
				checkSettings(type, cancelled);
				objects.put(object, new ObjectContext(input.path(), label(object, ++ordinal)));
				inspectReferences(object, type, pending, references, cancelled);
			}
		}
	}

	private void checkAttachment(Node node, Resource resource, Map<EObject, ObjectContext> objects) {
		var object = node.object();
		checkProxy(object);
		if (object.getClass() != DynamicEObjectImpl.class)
			throw new UnsafeGraph(Unavailable.UNSUPPORTED);
		var internal = (InternalEObject) object;
		if (internal.eInternalContainer() != node.parent() ||
				object.eResource() != resource || objects.containsKey(object))
			throw new UnsafeGraph(Unavailable.RESOURCES);
	}

	private void inspectReferences(EObject object, EClass type, ArrayDeque<Node> pending,
			Set<EObject> references, BooleanSupplier cancelled) {
		for (var reference : type.getEAllReferences()) {
			checkCancellation(cancelled);
			var value = object.eGet(reference, false);
			if (reference.isMany()) {
				if (value == null || value.getClass() != EcoreEList.Dynamic.class)
					throw new UnsafeGraph(Unavailable.UNSUPPORTED);
				var list = (InternalEList<?>) value;
				for (var iterator = list.basicIterator(); iterator.hasNext();) {
					checkCancellation(cancelled);
					inspectReference(object, reference, iterator.next(), pending, references);
				}
			} else if (value != null) {
				inspectReference(object, reference, value, pending, references);
			}
		}
	}

	private void inspectReference(EObject owner, EReference reference, Object value,
			ArrayDeque<Node> pending, Set<EObject> references) {
		if (!(value instanceof EObject target)) throw new UnsafeGraph(Unavailable.UNSUPPORTED);
		checkProxy(target);
		if (reference.isContainment()) pending.addLast(new Node(target, owner));
		else references.add(target);
	}

	private void checkClass(EClass type, Set<EClass> checked, BooleanSupplier cancelled) {
		checkProxy(type);
		if (!checked.add(type)) return;
		checkCancellation(cancelled);
		checkPackage(type.getEPackage());
		if (type.getInstanceClassName() != null)
			throw new UnsafeGraph(Unavailable.UNSUPPORTED);
		for (var parent : type.getEGenericSuperTypes()) {
			checkType(parent);
			if (!(parent.eGet(EGENERIC_TYPE__ECLASSIFIER, false) instanceof EClass parentType))
				throw new UnsafeGraph(Unavailable.UNSUPPORTED);
			checkClass(parentType, checked, cancelled);
		}
		for (var feature : type.getEStructuralFeatures()) {
			checkCancellation(cancelled);
			checkFeature(feature, checked, cancelled);
		}
	}

	private void checkFeature(EStructuralFeature feature, Set<EClass> checked,
			BooleanSupplier cancelled) {
		checkProxy(feature);
		var generic = feature.getEGenericType();
		checkType(generic);
		var classifier = generic.eGet(EGENERIC_TYPE__ECLASSIFIER, false);
		if (feature instanceof EAttribute) {
			if (!(classifier instanceof EDataType data) || !supportedData(data))
				throw new UnsafeGraph(Unavailable.UNSUPPORTED);
			return;
		}
		var reference = (EReference) feature;
		if (!(classifier instanceof EClass referenced) || !reference.getEKeys().isEmpty())
			throw new UnsafeGraph(Unavailable.UNSUPPORTED);
		var opposite = (EReference) reference.eGet(EREFERENCE__EOPPOSITE, false);
		if (opposite != null) {
			checkProxy(opposite);
			checkClass(opposite.getEContainingClass(), checked, cancelled);
		}
		checkClass(referenced, checked, cancelled);
	}

	private void checkSettings(EClass type, BooleanSupplier cancelled) {
		// Creating an ordinary lazy delegate can consult opposite or inherited metadata.
		for (var feature : type.getEAllStructuralFeatures()) {
			checkCancellation(cancelled);
			var delegate = ((EStructuralFeature.Internal) feature).getSettingDelegate().getClass();
			if (delegate.getEnclosingClass() != EStructuralFeatureImpl.class ||
					delegate == EStructuralFeatureImpl.InternalSettingDelegateFeatureMapDelegator.class)
				throw new UnsafeGraph(Unavailable.UNSUPPORTED);
		}
	}

	private void checkPackage(EPackage pkg) {
		checkProxy(pkg);
		if (pkg.getClass() != EPackageImpl.class ||
				pkg.getEFactoryInstance().getClass() != EFactoryImpl.class ||
				EValidator.Registry.INSTANCE.containsKey(pkg) ||
				!EcoreUtil.getSettingDelegates(pkg).isEmpty() ||
				!EcoreUtil.getValidationDelegates(pkg).isEmpty() ||
				!EcoreUtil.getConversionDelegates(pkg).isEmpty())
			throw new UnsafeGraph(Unavailable.UNSUPPORTED);
	}

	private boolean supportedData(EDataType type) {
		if (type instanceof EEnum) {
			checkPackage(type.getEPackage());
			return type.getInstanceClassName() == null &&
				((EDataType.Internal) type).getConversionDelegate() == null;
		}
		if (type.getEPackage() != EcorePackage.eINSTANCE) return false;
		return switch (type.getClassifierID()) {
		case EcorePackage.ESTRING, EcorePackage.EBOOLEAN, EcorePackage.EBOOLEAN_OBJECT,
				EcorePackage.EINT, EcorePackage.EINTEGER_OBJECT, EcorePackage.ELONG,
				EcorePackage.ELONG_OBJECT, EcorePackage.EDOUBLE, EcorePackage.EDOUBLE_OBJECT,
				EcorePackage.EFLOAT, EcorePackage.EFLOAT_OBJECT, EcorePackage.ESHORT,
				EcorePackage.ESHORT_OBJECT, EcorePackage.EBYTE, EcorePackage.EBYTE_OBJECT,
				EcorePackage.ECHAR, EcorePackage.ECHARACTER_OBJECT, EcorePackage.EDATE,
				EcorePackage.EBIG_INTEGER, EcorePackage.EBIG_DECIMAL, EcorePackage.EBYTE_ARRAY -> true;
		default -> false;
		};
	}

	private void checkType(EGenericType generic) {
		checkProxy(generic);
		if (!generic.getETypeArguments().isEmpty() ||
				generic.eGet(EGENERIC_TYPE__ETYPE_PARAMETER, false) != null)
			throw new UnsafeGraph(Unavailable.UNSUPPORTED);
		checkProxy((EObject) generic.eGet(EGENERIC_TYPE__ECLASSIFIER, false));
	}

	private static void checkProxy(EObject object) {
		if (object == null) throw new UnsafeGraph(Unavailable.UNSUPPORTED);
		if (object.eIsProxy()) throw new UnsafeGraph(Unavailable.PROXY);
	}

	private String label(EObject object, int ordinal) {
		var type = object.eClass();
		if (type.getEStructuralFeature("name") instanceof EAttribute name &&
				object.eGet(name, false) instanceof String value && !value.isBlank()) {
			return type.getName() + " “" + value.substring(0, Math.min(60, value.length()))
				.replaceAll("\\p{Cntrl}", " ") + "”";
		}
		return type.getName() + " #" + ordinal;
	}

	private boolean collect(Diagnostic diagnostic, ObjectContext context, String feature,
			Map<EObject, ObjectContext> objects, List<Observation> findings,
			BooleanSupplier cancelled, boolean root) {
		checkCancellation(cancelled);
		if (diagnostic.getSeverity() == Diagnostic.CANCEL) throw new CancellationException();
		var diagnosticData = Objects.requireNonNullElse(diagnostic.getData(), List.of());
		if (diagnostic.getCode() == -1) checkDiagnosticFailure(diagnosticData);
		context = diagnosticContext(diagnosticData, objects, context);
		feature = diagnosticFeature(diagnosticData, feature);
		var actionableChild = false;
		for (var child : diagnostic.getChildren()) {
			actionableChild |= collect(child, context, feature, objects, findings, cancelled, false);
		}
		if (root && diagnostic.getCode() == 0) return actionableChild;
		if (actionableChild && diagnostic.getCode() ==
				EObjectValidator.EOBJECT__EVERY_DATA_VALUE_CONFORMS) return true;
		var severity = diagnostic.getSeverity();
		if (severity != Diagnostic.ERROR && severity != Diagnostic.WARNING) return actionableChild;
		var finding = new Finding(context.path(), diagnostic.getMessage(), severity,
			diagnostic.getSource(), diagnostic.getCode(), context.label(), feature);
		findings.add(observation(finding, diagnosticData, objects));
		return true;
	}

	private void checkDiagnosticFailure(List<?> data) {
		for (var value : data) {
			if (value instanceof Throwable cause) {
				checkFailure(cause);
				throw new UnsafeGraph(Unavailable.FAILED);
			}
		}
	}

	private ObjectContext diagnosticContext(List<?> data, Map<EObject, ObjectContext> objects,
			ObjectContext inherited) {
		for (var value : data) {
			if (value instanceof EObject object && objects.containsKey(object)) {
				return objects.get(object);
			}
		}
		return inherited;
	}

	private String diagnosticFeature(List<?> data, String inherited) {
		for (var value : data) {
			if (value instanceof EStructuralFeature feature) {
				return feature.getName();
			}
		}
		return inherited;
	}

	private Observation observation(Finding finding, List<?> data,
			Map<EObject, ObjectContext> objects) {
		if (!data.isEmpty() && data.getFirst() instanceof EObject owner &&
				objects.containsKey(owner)) {
			if (data.size() == 1) return new Observation(finding, owner, null);
			if (data.size() == 2 && data.get(1) instanceof EStructuralFeature property &&
					owner.eClass().getEAllStructuralFeatures().contains(property)) {
				return new Observation(finding, owner, property);
			}
		}
		return new Observation(finding, null, null);
	}

	static void checkCancellation(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean())
			throw new CancellationException();
	}

	private static void checkFailure(Throwable exception) {
		var seen = identitySet();
		for (var cause = exception; cause != null && seen.add(cause); cause = cause.getCause()) {
			switch (cause) {
			case Error error -> throw error;
			case CancellationException cancellation -> throw cancellation;
			case OperationCanceledException cancellation -> throw cancellation;
			case InterruptedException interruption -> {
				Thread.currentThread().interrupt();
				throw new CancellationException(interruption.getMessage());
			}
			default -> {
				// Ordinary exceptions may wrap one of the conditions above.
			}
			}
		}
	}

	private static <T> Set<T> identitySet() {
		return Collections.newSetFromMap(new IdentityHashMap<>());
	}
}
