package edelta.tests.injectors;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.eclipse.emf.common.util.Diagnostic;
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
		@Override
		public Batch validate(ResourceSet expected, List<Input> inputs, BooleanSupplier cancelled) {
			return switch (inputs.getFirst().path().getFileName().toString()) {
			case "cancel.xmi" -> throw new CancellationException();
			case "fatal.xmi", "caught-fatal.xmi" -> throw new AssertionError("fatal validation error");
			case "unavailable.xmi", "operation-fallback.xmi" ->
				new Batch(List.of(), Unavailable.FAILED);
			case "warning.xmi" -> new Batch(List.of(new Finding(inputs.getFirst().path(),
				"test warning", Diagnostic.WARNING, "emf", 17, "MyClass", null)), null);
			default -> super.validate(expected, inputs, cancelled);
			};
		}
	}
}
