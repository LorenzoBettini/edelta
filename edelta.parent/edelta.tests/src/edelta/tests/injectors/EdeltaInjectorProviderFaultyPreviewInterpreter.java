package edelta.tests.injectors;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.BasicDiagnostic;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.impl.ExtensibleURIConverterImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.ecore.resource.ResourceSet;

import com.google.inject.Binder;

import edelta.EdeltaRuntimeModule;
import edelta.interpreter.EdeltaInterpreter;
import edelta.interpreter.EdeltaModelPreviewValidator;
import edelta.tests.EdeltaInjectorProvider;
import edelta.tests.additional.EdeltaFaultInjectingPreviewInterpreter;

/**
 * Runs derived state with controlled preview failures.
 *
 * @author Lorenzo Bettini
 */
public class EdeltaInjectorProviderFaultyPreviewInterpreter extends EdeltaInjectorProvider {
	public static final URI UNSELECTED = URI.createURI("memory:/unselected-target.xmi");

	@Override
	protected EdeltaRuntimeModule createRuntimeModule() {
		return new EdeltaRuntimeModule() {
			@Override
			public void configure(Binder binder) {
				super.configure(binder);
				binder.bind(EdeltaModelPreviewValidator.class).to(FaultyValidation.class);
			}

			@Override
			public Class<? extends EdeltaInterpreter> bindEdeltaInterpreter() {
				return EdeltaFaultInjectingPreviewInterpreter.class;
			}
		};
	}

	public static class FaultyValidation extends EdeltaModelPreviewValidator {
		private String file;
		private int batches;
		private int roots;
		private boolean unsafe;

		@Override
		public Batch validate(ResourceSet expected, List<Input> inputs, BooleanSupplier cancelled) {
			file = inputs.getFirst().path().getFileName().toString();
			batches++;
			unsafe = switch (file) {
				case "safe-then-unsafe.xmi" -> batches == 2;
				case "unsafe-then-safe.xmi" -> batches == 1;
				default -> List.of("external.xmi", "missing-proxy.xmi", "nonproxy.xmi",
					"ambiguous.xmi", "final-detached.xmi").contains(file);
			};
			if (unsafe) return checkUnsafe(expected, inputs, cancelled);
			return switch (file) {
			case "cancel.xmi" -> throw new CancellationException();
			case "fatal.xmi", "caught-fatal.xmi", "final-fatal.xmi" -> throw new AssertionError("fatal validation error");
			case "unavailable.xmi", "operation-fallback.xmi" ->
				new Batch(List.of(), Unavailable.FAILED);
			case "foreign-error.xmi" -> foreignError(expected, inputs.getFirst());
			default -> super.validate(expected, inputs, cancelled);
			};
		}
		@Override
		protected Diagnostic validateRoot(EObject root, Function<EObject, String> labels) {
			assertThat(unsafe).isFalse();
			if (file.equals("final-timeout.xmi") && ++roots == 2) {
				var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (!Thread.currentThread().isInterrupted() && System.nanoTime() < deadline)
					LockSupport.parkNanos(10_000_000);
				assertThat(Thread.currentThread().isInterrupted()).isTrue();
			}
			if (file.equals("final-cancel.xmi") && ++roots == 2)
				return new BasicDiagnostic(Diagnostic.CANCEL, "test", 0, "cancel", new Object[0]);
			if (file.equals("final-thrown.xmi")) throw new IllegalStateException("validation failed");
			if (file.equals("warning.xmi"))
				return new BasicDiagnostic(Diagnostic.WARNING, "emf", 17, "test warning",
					new Object[] {root});
			if (file.equals("object-errors.xmi")) {
				var diagnostic = new BasicDiagnostic();
				diagnostic.add(new BasicDiagnostic(Diagnostic.ERROR, "emf", 17, "object only",
					new Object[] {root}));
				diagnostic.add(new BasicDiagnostic(Diagnostic.ERROR, "emf", 18, "ambiguous",
					new Object[] {root, EcoreUtil.create(root.eClass())}));
				return diagnostic;
			}
			if (file.equals("final-encoded.xmi"))
				return new BasicDiagnostic(Diagnostic.ERROR, "emf", -1, "failed",
					new Object[] {new IllegalStateException("validation failed")});
			return super.validateRoot(root, labels);
		}

		private Batch foreignError(ResourceSet expected, Input input) {
			var other = new XMIResourceImpl(UNSELECTED);
			expected.getResources().add(other);
			var object = EcoreUtil.create(input.resource().getContents().getFirst().eClass());
			other.getContents().add(object);
			var finding = new Finding(input.path(), "foreign error", Diagnostic.ERROR, "emf", 17,
				"MyClass", null);
			return new Batch(List.of(new Observation(finding, object, null)), null);
		}

		@SuppressWarnings("unchecked")
		private Batch checkUnsafe(ResourceSet expected, List<Input> inputs, BooleanSupplier cancelled) {
			var resource = inputs.getFirst().resource();
			if (file.equals("ambiguous.xmi")) {
				expected.getResources().add(new XMIResourceImpl(resource.getURI()));
			} else if (file.equals("final-detached.xmi")) {
				expected.getResources().remove(resource);
			} else {
				var type = resource.getContents().getFirst().eClass();
				var pkg = type.getEPackage();
				var owner = EcoreUtil.create((EClass) pkg.getEClassifier("MyRoot"));
				var target = (InternalEObject) EcoreUtil.create(type);
				if (!file.equals("nonproxy.xmi"))
					target.eSetProxyURI(URI.createURI("memory:/unselected.xmi#/"));
				var ref = owner.eClass().getEStructuralFeature("myReferences");
				var values = (InternalEList<EObject>) owner.eGet(ref, false);
				values.add(target);
				resource.getContents().add(owner);
				var reads = new AtomicInteger();
				var notifications = new AtomicInteger();
				var converter = expected.getURIConverter();
				expected.getPackageRegistry().put(pkg.getNsURI(), pkg);
				expected.setURIConverter(new ExtensibleURIConverterImpl() {
					@Override
					public InputStream createInputStream(URI uri, Map<?, ?> options) throws IOException {
						reads.incrementAndGet();
						if (file.equals("missing-proxy.xmi")) throw new IOException("missing");
						return new ByteArrayInputStream(("<mypackage:Renamed xmlns:mypackage="
							+ "\"http://my.package.org\"/>").getBytes(StandardCharsets.UTF_8));
					}
				});
				var adapter = new AdapterImpl() {
					@Override
					public void notifyChanged(Notification notification) {
						notifications.incrementAndGet();
					}
				};
				owner.eAdapters().add(adapter);
				var resources = List.copyOf(expected.getResources());
				var rootsBefore = List.copyOf(resource.getContents());
				var batch = super.validate(expected, inputs, cancelled);
				assertThat(reads.get()).isZero();
				assertThat(notifications.get()).isZero();
				assertThat(values.basicIterator().next()).isSameAs(target);
				assertThat(expected.getResources()).containsExactlyElementsOf(resources);
				assertThat(resource.getContents()).containsExactlyElementsOf(rootsBefore);
				owner.eAdapters().remove(adapter);
				expected.setURIConverter(converter);
				if (file.equals("unsafe-then-safe.xmi")) resource.getContents().remove(owner);
				return batch;
			}
			return super.validate(expected, inputs, cancelled);
		}

	}
}
