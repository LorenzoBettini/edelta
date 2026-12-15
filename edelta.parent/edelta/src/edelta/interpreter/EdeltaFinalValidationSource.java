package edelta.interpreter;

import static org.eclipse.emf.ecore.EcorePackage.Literals.ETYPED_ELEMENT__LOWER_BOUND;
import static org.eclipse.emf.ecore.EcorePackage.Literals.ETYPED_ELEMENT__UPPER_BOUND;

import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EObjectValidator;
import org.eclipse.xtext.xbase.XExpression;

import com.google.inject.Inject;

import edelta.edelta.EdeltaModifyEcoreOperation;
import edelta.edelta.EdeltaProgram;
import edelta.interpreter.EdeltaModelPreviewValidator.Observation;
import edelta.resource.derivedstate.EdeltaDerivedStateHelper;

/**
 * Locates final multiplicity findings using the preview's existing change evidence.
 *
 * @author Lorenzo Bettini
 */
public class EdeltaFinalValidationSource {
	@Inject
	private EdeltaDerivedStateHelper derivedState;

	/** Returns a located source for one final observation, or its input declaration. */
	public EObject source(EdeltaProgram program, Observation observation,
			Map<EObject, Map<EStructuralFeature, XExpression>> trace, EObject declaration) {
		var finding = observation.finding();
		var feature = observation.feature();
		if (feature == null || !EObjectValidator.DIAGNOSTIC_SOURCE.equals(finding.source()) ||
				finding.code() != EObjectValidator.EOBJECT__EVERY_MULTIPCITY_CONFORMS) {
			return declaration;
		}
		var object = observation.object();
		var value = object.eGet(feature, false);
		int count;
		if (feature.isMany()) {
			count = ((List<?>) value).size();
		} else {
			var present = feature.isUnsettable() ? object.eIsSet(feature) : value != null;
			count = present ? 1 : 0;
		}
		var expression = located(program, boundChange(program, feature, count));
		if (expression != null) return expression;
		// A proven difference ending in an empty property supplies evidence of
		// removal. A nonempty list might only have been reordered.
		if (count == 0 && (feature.isMany() || value == null) && feature.getLowerBound() > 0) {
			expression = located(program, trace.getOrDefault(object, Map.of()).get(feature));
		}
		return expression != null ? expression : declaration;
	}

	private XExpression boundChange(EdeltaProgram program, EStructuralFeature feature, int count) {
		var resource = program.eResource();
		var original = derivedState.getCopiedEPackagesMap(resource).getOriginal(feature);
		if (!(original instanceof EStructuralFeature before) || before.isMany() != feature.isMany())
			return null;
		var lower = count < feature.getLowerBound();
		var upper = feature.getUpperBound() > 0 && count > feature.getUpperBound();
		if (lower == upper || count < before.getLowerBound() ||
				(before.getUpperBound() > 0 && count > before.getUpperBound())) return null;
		var change = derivedState.getModifiedFeatures(resource).get(feature,
			lower ? ETYPED_ELEMENT__LOWER_BOUND : ETYPED_ELEMENT__UPPER_BOUND);
		return change == null || change.initial() ? null : change.expression();
	}

	private XExpression located(EdeltaProgram program, XExpression evidence) {
		var direct = EdeltaModelPreviewInterpreter.userMigrationExpression(program, evidence);
		if (direct != null || evidence == null || evidence.eResource() != program.eResource())
			return direct;
		for (var owner = evidence.eContainer(); owner != null; owner = owner.eContainer()) {
			if (owner instanceof EdeltaModifyEcoreOperation operation)
				return EdeltaModelPreviewInterpreter.userMigrationExpression(program, operation.getBody());
		}
		return null;
	}
}
