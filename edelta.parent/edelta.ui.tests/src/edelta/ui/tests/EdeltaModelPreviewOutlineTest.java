package edelta.ui.tests;

import static org.assertj.core.api.BDDAssertions.then;
import static org.eclipse.xtext.ui.testing.util.IResourcesSetupUtil.createFile;
import static org.eclipse.xtext.ui.testing.util.IResourcesSetupUtil.waitForBuild;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.preference.JFacePreferences;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.viewers.ILabelProvider;
import org.eclipse.jface.viewers.StyledString;
import org.eclipse.jface.viewers.TreeSelection;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.xtext.testing.InjectWith;
import org.eclipse.xtext.testing.XtextRunner;
import org.eclipse.xtext.testing.util.ParseHelper;
import org.eclipse.xtext.ui.PluginImageHelper;
import org.eclipse.xtext.ui.editor.XtextEditor;
import org.eclipse.xtext.ui.editor.outline.IOutlineNode;
import org.eclipse.xtext.ui.editor.outline.impl.OutlineNodeElementOpener;
import org.eclipse.xtext.ui.editor.outline.impl.OutlineNodeLabelProvider;
import org.eclipse.xtext.ui.editor.outline.impl.OutlinePage;
import org.eclipse.xtext.xbase.XbaseFactory;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.google.inject.Inject;

import edelta.edelta.EdeltaProgram;
import edelta.resource.derivedstate.EdeltaDerivedStateHelper;
import edelta.resource.derivedstate.EdeltaModelPreview;
import edelta.ui.internal.EdeltaActivator;
import edelta.ui.outline.EdeltaModelOutlineStyling;
import edelta.ui.outline.EdeltaOutlineTreeProvider.EcoreOutlineNode;
import edelta.ui.outline.EdeltaOutlineTreeProvider.EcorePropertyOutlineNode;
import edelta.ui.outline.EdeltaOutlineTreeProvider.MetamodelGroupOutlineNode;
import edelta.ui.outline.EdeltaOutlineTreeProvider.ModelGroupOutlineNode;
import edelta.ui.outline.EdeltaOutlineTreeProvider.ModelObjectOutlineNode;
import edelta.ui.outline.EdeltaOutlineTreeProvider.ModelPropertyOutlineNode;
import edelta.ui.outline.EdeltaOutlineTreeProvider.ModelResourceOutlineNode;
import edelta.ui.testutils.EdeltaUiTestUtils;

/** Tests final in-memory model outline nodes in a real Edelta editor. @author Lorenzo Bettini */
@RunWith(XtextRunner.class)
@InjectWith(EdeltaUiInjectorProvider.class)
public class EdeltaModelPreviewOutlineTest extends CustomAbstractEditorTest {
	private static final String PROJECT = "edelta.ui.tests.project";
	private static final String FIRST = program("FirstChild");
	private static final String SECOND = program("SecondChild");
	private static final String TWO_PACKAGES = """
		metamodel "preview"
		metamodel "second"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		def helper() {}
		modifyEcore evolve epackage preview {
			ecoreref(Child).name = "RenamedChild"
		}
		modifyEcore other epackage second {
			ecoreref(Extra).name = "RenamedExtra"
		}
		""";
	private static final String NO_MODIFIED_PACKAGE = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" }
		modifyEcore evolve epackage preview {}
		""";
	private static final String DIRECT = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			ecoreref(Root.link).lowerBound = 1
		}
		""";
	private static final String RENAMED_FEATURE = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			ecoreref(Root.link).name = "primaryLink"
		}
		""";
	private static final String RESTORED_FEATURE_NAME = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			ecoreref(Child.name).name = "temporary"
			ecoreref(Child.temporary).name = "name"
			ecoreref(Root.link).lowerBound = 1
		}
		""";
	private static final String MULTIPLE_ATTRIBUTE = """
		import edelta.refactorings.lib.EdeltaRefactorings
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		use EdeltaRefactorings as extension refactorings
		modifyEcore evolve epackage preview {
			refactorings.changeToMultiple(ecoreref(Child.name))
		}
		""";
	private static final String NEW_FEATURE = """
		metamodel "preview"
		metamodel "ecore"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			ecoreref(Root).EStructuralFeatures += newEAttribute("extra", ecoreref(EString))
		}
		""";
	private static final String RESTORED_NAME = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			ecoreref(Child).name = "Temporary"
			ecoreref(Temporary).name = "Child"
		}
		""";
	private static final String SHARED_CHANGE = """
		import org.eclipse.emf.ecore.EReference
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		def changeBoth(EReference feature) {
			feature.lowerBound = 1
			feature.upperBound = 3
		}
		modifyEcore evolve epackage preview {
			changeBoth(ecoreref(Root.links))
		}
		""";
	private static final String CONFLICTING = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			ecoreref(Root.links).lowerBound = 1
			ecoreref(Root.links).upperBound = 3
		}
		""";
	private static final String MIGRATED = """
		import edelta.refactorings.lib.EdeltaRefactorings
		metamodel "preview"
		metamodel "ecore"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		use EdeltaRefactorings as extension refactorings
		modifyEcore evolve epackage preview {
			val name = ecoreref(Child.name)
			modelMigration[
				transformAttributeValueRule(isRelatedTo(name), [value |
					value.toString.toUpperCase
				])
			]
			modelMigration[
				transformAttributeValueRule(isRelatedTo(name), [value |
					value.toString + "!"
				])
			]
			refactorings.changeToSingle(ecoreref(Root.links))
		}
		""";
	private static final String STAGED = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			val name = ecoreref(Child.name)
			modelMigration[
				transformAttributeValueRule(isRelatedTo(name), [value |
					value.toString.toUpperCase
				])
			]
			modelMigration[
				transformAttributeValueRule(isRelatedTo(name), [value |
					value.toString + "!"
				])
			]
		}
		""";
	private static final String MIXED = """
		import java.util.concurrent.atomic.AtomicInteger
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			val name = ecoreref(Child.name)
			val visits = new AtomicInteger(0)
			modelMigration[
				transformAttributeValueRule(isRelatedTo(name), [value |
					value.toString.toUpperCase
				])
			]
			modelMigration[
				transformAttributeValueRule([attribute |
					isRelatedTo(attribute, name) && visits.getAndIncrement() == 0
				], [value | value.toString + "!"])
			]
		}
		""";
	private static final String NO_OP = STAGED
		.replace("value.toString.toUpperCase", "value.toString")
		.replace("value.toString + \"!\"", "value.toString");
	private static final String SELECTIVE = STAGED
		.replace("value.toString.toUpperCase",
			"if (value.toString == \"alpha\") value.toString.toUpperCase else value")
		.replace("value.toString + \"!\"",
			"if (value.toString == \"ALPHA\") value.toString + \"!\" else value");
	private static final String CHANGED_THEN_NO_OP = STAGED
		.replace("value.toString + \"!\"", "value.toString");
	private static final String REVERSAL = STAGED
		.replace("value.toString + \"!\"", "value.toString.toLowerCase");
	private static final String CHANGED_REFERENCE = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			val link = ecoreref(Root.link)
			modelMigration[
				copyRule(isRelatedTo(link), [feature, source, target | ])
			]
		}
		""";
	private static final String CROSS_RESOURCE_REFERENCE = CHANGED_REFERENCE
		.replace("\"model/EmptyId.xmi\"", "\"model/Cross.xmi\"");
	private static final String CHANGED_KNOWN_CROSS_RESOURCE_REFERENCE = """
		import org.eclipse.emf.ecore.EObject
		metamodel "preview"
		testmodels { "model/CrossSource.xmi" "model/CrossTargets.xmi" }
		modifyEcore evolve epackage preview {
			val link = ecoreref(Root.link)
			modelMigration[
				copyRule(isRelatedTo(link), [feature, source, target |
					val first = source.eGet(feature) as EObject
					if (first !== null)
						target.eSet(link, getMigrated(first.eContainer.eContents.get(1)))
				])
			]
		}
		""";
	private static final String ECORE_AND_VALUE = """
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		modifyEcore evolve epackage preview {
			val name = ecoreref(Child.name)
			modelMigration[
				transformAttributeValueRule(isRelatedTo(name), [value |
					value.toString.toUpperCase
				])
			]
			name.name = "label"
		}
		""";
	private static final String LIBRARY_MIGRATION = """
		import previewrefactorings.PreviewRefactorings
		metamodel "preview"
		testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
		use PreviewRefactorings as extension refactorings
		modifyEcore evolve epackage preview {
			refactorings.uppercase(ecoreref(Child.name))
		}
		""";
	private static IFile file;

	@Inject
	private OutlineNodeElementOpener opener;

	@Inject
	private PluginImageHelper imageHelper;

	@Inject
	private EdeltaModelOutlineStyling modelOutlineStyling;

	@Inject
	private EdeltaDerivedStateHelper derivedStateHelper;

	@Inject
	private ParseHelper<EdeltaProgram> parseHelper;

	private XtextEditor editor;
	private OutlinePage outline;

	/** Installs a small metamodel and model in the Eclipse workspace. */
	@BeforeClass
	public static void setupProject() throws Exception {
		EdeltaUiTestUtils.importJavaProject("../" + PROJECT);
		createFile(PROJECT + "/model/Preview.ecore", """
			<?xml version="1.0" encoding="UTF-8"?>
			<ecore:EPackage xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
			 xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore"
			 name="preview" nsURI="http://preview.example" nsPrefix="preview">
			 <eClassifiers xsi:type="ecore:EClass" name="Root">
			  <eStructuralFeatures xsi:type="ecore:EAttribute" name="id" iD="true"
			   eType="ecore:EDataType http://www.eclipse.org/emf/2002/Ecore#//EString"/>
			  <eStructuralFeatures xsi:type="ecore:EReference" name="children"
			   upperBound="-1" containment="true" eType="#//Child"/>
			  <eStructuralFeatures xsi:type="ecore:EReference" name="link" eType="#//Child"/>
			  <eStructuralFeatures xsi:type="ecore:EReference" name="links"
			   upperBound="-1" eType="#//Child"/>
			  <eStructuralFeatures xsi:type="ecore:EReference" name="empty"
			   containment="true" eType="#//Empty"/>
			 </eClassifiers>
			 <eClassifiers xsi:type="ecore:EClass" name="Child">
			  <eStructuralFeatures xsi:type="ecore:EAttribute" name="name"
			   eType="ecore:EDataType http://www.eclipse.org/emf/2002/Ecore#//EString"/>
			 </eClassifiers>
			 <eClassifiers xsi:type="ecore:EClass" name="Empty"/>
			</ecore:EPackage>
			""");
		createFile(PROJECT + "/model/Preview.xmi", """
			<?xml version="1.0" encoding="UTF-8"?>
			<preview:Root xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI" id="root1"
			 xmlns:preview="http://preview.example" link="//@children.0"
			 links="//@children.0 //@children.1">
			 <children name="alpha"/>
			 <children name="beta"/>
			 <children name=""/>
			 <empty/>
			</preview:Root>
			""");
		createFile(PROJECT + "/model/second.ecore", """
			<?xml version="1.0" encoding="UTF-8"?>
			<ecore:EPackage xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore"
			 name="second" nsURI="http://second.example" nsPrefix="second">
			 <eClassifiers xsi:type="ecore:EClass" name="Extra"
			  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"/>
			</ecore:EPackage>
			""");
		createFile(PROJECT + "/model/EmptyId.xmi", """
			<?xml version="1.0" encoding="UTF-8"?>
			<preview:Root xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:preview="http://preview.example" id=""/>
			""");
		createFile(PROJECT + "/model/Cross.xmi", """
			<?xml version="1.0" encoding="UTF-8"?>
			<preview:Root xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:preview="http://preview.example" id="cross1"
			 link="Preview.xmi#//@children.0"/>
			""");
		createFile(PROJECT + "/model/CrossSource.xmi", """
			<?xml version="1.0" encoding="UTF-8"?>
			<preview:Root xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:preview="http://preview.example" id="crossSource"
			 link="CrossTargets.xmi#//@children.0"/>
			""");
		createFile(PROJECT + "/model/CrossTargets.xmi", """
			<?xml version="1.0" encoding="UTF-8"?>
			<preview:Root xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:preview="http://preview.example" id="crossTargets">
			 <children name="alpha"/>
			 <children name="beta"/>
			</preview:Root>
			""");
		createFile(PROJECT + "/src/PreviewRefactorings.edelta", """
			import org.eclipse.emf.ecore.EAttribute
			package previewrefactorings
			metamodel "preview"
			def uppercase(EAttribute feature) {
				modelMigration[
					transformAttributeValueRule(isRelatedTo(feature), [value |
						value.toString.toUpperCase
					])
				]
			}
			""");
		file = createFile(PROJECT + "/src/PreviewOutline.edelta", FIRST);
		waitForBuild();
	}

	private static String program(String className) {
		return """
			metamodel "preview"
			testmodels { "model/Preview.xmi" "model/EmptyId.xmi" }
			modifyEcore evolve epackage preview {
				ecoreref(Child).name = "%s"
			}
			""".formatted(className);
	}

	@Override
	protected String getEditorId() {
		return EdeltaActivator.EDELTA_EDELTA;
	}

	@Override
	public void setUp() throws Exception {
		super.setUp();
		editor = openEditor(file);
		outline = editor.getAdapter(OutlinePage.class);
		then(outline).isNotNull();
		editor.setFocus();
		waitForEventProcessing();
	}

	@Test
	public void metamodelsAndModelsAreSiblingGroupsWithOriginalEcoreNodes() {
		var oldRoot = root();
		editor.getInternalSourceViewer().getDocument().set(TWO_PACKAGES);
		awaitReplacedRoot(oldRoot);
		var metamodels = awaitNode(MetamodelGroupOutlineNode.class, "Evolved metamodels");
		var models = awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
		var programNode = root().getChildren().getFirst();
		then(programNode.getChildren()).contains(metamodels, models);
		then(programNode.getChildren().indexOf(metamodels))
			.isLessThan(programNode.getChildren().indexOf(models));
		then(programNode.getChildren()).extracting(node -> node.getText().toString())
			.contains("helper() : Object", "evolve(EPackage) : void", "other(EPackage) : void");
		then(metamodels.getChildren()).extracting(node -> node.getText().toString())
			.containsExactly("preview", "second");
		var preview = child(metamodels, EcoreOutlineNode.class, "preview");
		var second = child(metamodels, EcoreOutlineNode.class, "second");
		var copies = editor.getDocument().readOnly(resource ->
			derivedStateHelper.getCopiedEPackagesMap(resource).values());
		then(copies).contains((EPackage) preview.readOnly(object -> object),
			(EPackage) second.readOnly(object -> object));
		then(preview.readOnly(object -> object).eResource()).isNotNull();
		then(second.readOnly(object -> object).eResource()).isNotNull();
		then(metamodels.getSignificantTextRegion().getOffset())
			.isLessThan(TWO_PACKAGES.indexOf("modifyEcore"));
		assertNavigation(metamodels, metamodels.getSignificantTextRegion().getOffset());
		var renamed = child(preview, EcoreOutlineNode.class, "RenamedChild");
		assertNavigation(renamed, TWO_PACKAGES.indexOf("name = \"RenamedChild\""));
		var row = child(renamed, EcorePropertyOutlineNode.class, "name = RenamedChild");
		assertStyled(row, true);
		assertNavigation(row, TWO_PACKAGES.indexOf("name = \"RenamedChild\""));
		then(outlineImage(preview)).isNotNull().isSameAs(outlineImage(second));
		then(models.getChildren()).extracting(node -> node.getText().toString())
			.containsExactly("Preview.xmi", "EmptyId.xmi");
		click(sectionAction("Evolved metamodels"));
		then(outline.getTreeViewer().getExpandedState(preview)).isTrue();
		then(outline.getTreeViewer().getExpandedState(second)).isTrue();
		editor.getInternalSourceViewer().setSelectedRange(
			TWO_PACKAGES.indexOf("ecoreref(Child).name"), 0);
		then(awaitSelected()).isEqualTo("RenamedChild");
	}

	@Test
	public void absentMetamodelsAndModelsDisableOnlyTheirOwnToggles() {
		var metamodelAction = sectionAction("Evolved metamodels").getAction();
		var modelAction = sectionAction("Evolved test models").getAction();
		var oldRoot = root();
		editor.getInternalSourceViewer().getDocument().set(NO_MODIFIED_PACKAGE);
		awaitReplacedRoot(oldRoot);
		awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
		waitForEventProcessing();
		then(findNode(root(), MetamodelGroupOutlineNode.class, "Evolved metamodels")).isNull();
		then(metamodelAction.isEnabled()).isFalse();
		then(metamodelAction.isChecked()).isFalse();
		then(modelAction.isEnabled()).isTrue();
		metamodelAction.setChecked(true);
		metamodelAction.run();
		then(metamodelAction.isChecked()).isFalse();
		oldRoot = root();
		editor.getInternalSourceViewer().getDocument().set(SECOND.replace(
			"testmodels { \"model/Preview.xmi\" \"model/EmptyId.xmi\" }", ""));
		awaitReplacedRoot(oldRoot);
		awaitNode(MetamodelGroupOutlineNode.class, "Evolved metamodels");
		waitForEventProcessing();
		then(findNode(root(), ModelGroupOutlineNode.class, "Evolved test models")).isNull();
		then(metamodelAction.isEnabled()).isTrue();
		then(modelAction.isEnabled()).isFalse();
		then(modelAction.isChecked()).isFalse();
		outline.getTreeViewer().setInput(null);
		modelAction.setChecked(true);
		modelAction.run();
		then(modelAction.isChecked()).isFalse();
	}

	@Test
	public void toolbarTogglesExpandIndependentlyAndTrackManualAndRefreshedState() {
		var metamodels = awaitNode(MetamodelGroupOutlineNode.class, "Evolved metamodels");
		var models = awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
		var viewer = outline.getTreeViewer();
		var metaItem = sectionAction("Evolved metamodels");
		var modelItem = sectionAction("Evolved test models");
		var metaAction = metaItem.getAction();
		var modelAction = modelItem.getAction();
		assertSectionToggleActions(metaItem, modelItem);
		var operation = root().getChildren().getFirst().getChildren().getFirst();
		var operationExpanded = viewer.getExpandedState(operation);
		var ecoreClass = expandMetamodelsAndAssert(metaItem, metamodels, models, viewer,
			operation, operationExpanded);
		var modelRoot = expandModelsAndAssert(modelItem, models, viewer, metaAction);
		toggleModelsAndAssert(modelItem, models, viewer, metaAction, modelRoot);
		collapseMetamodelsAndAssert(metaItem, metamodels, viewer, modelAction, modelRoot);
		assertManualExpansionTracking(metaItem, metamodels, ecoreClass, viewer, metaAction, modelAction);
		assertRefreshResetsMetamodelExpansion(metaItem, metamodels, viewer, metaAction, modelAction);
		notifyTreeChange(awaitNode(MetamodelGroupOutlineNode.class, "Evolved metamodels"), SWT.Collapse);
		closeEditors();
		waitForEventProcessing();
		metaAction.run();
		modelAction.run();
	}

	private void assertSectionToggleActions(ActionContributionItem metaItem, ActionContributionItem modelItem) {
		then(List.of(outline.getSite().getActionBars().getToolBarManager().getItems())
			.stream().filter(ActionContributionItem.class::isInstance).count())
			.isGreaterThanOrEqualTo(4);
		assertToggleAction(metaItem.getAction(), "metamodels", "EPackage.gif");
		assertToggleAction(modelItem.getAction(), "test models", "ModelFile.gif");
	}

	private void assertToggleAction(IAction action, String tooltipFragment, String image) {
		then(action.getStyle()).isEqualTo(IAction.AS_CHECK_BOX);
		then(action.getImageDescriptor()).isEqualTo(imageHelper.getImageDescriptor(image));
		then(action.getToolTipText()).contains(tooltipFragment);
		then(action.isChecked()).isFalse();
	}

	private IOutlineNode expandMetamodelsAndAssert(ActionContributionItem metaItem,
			IOutlineNode metamodels, IOutlineNode models, TreeViewer viewer,
			IOutlineNode operation, boolean operationExpanded) {
		click(metaItem);
		then(metaItem.getAction().isChecked()).isTrue();
		then(viewer.getExpandedState(metamodels)).isTrue();
		var ecoreClass = child(child(metamodels, EcoreOutlineNode.class, "preview"),
			EcoreOutlineNode.class, "FirstChild");
		then(viewer.getExpandedState(ecoreClass)).isTrue();
		then(sectionAction("Evolved test models").getAction().isChecked()).isFalse();
		then(viewer.getExpandedState(models)).isFalse();
		then(viewer.getExpandedState(operation)).isEqualTo(operationExpanded);
		return ecoreClass;
	}

	private IOutlineNode expandModelsAndAssert(ActionContributionItem modelItem,
			IOutlineNode models, TreeViewer viewer, IAction metaAction) {
		click(modelItem);
		then(modelItem.getAction().isChecked()).isTrue();
		var modelRoot = child(child(models, ModelResourceOutlineNode.class, "Preview.xmi"),
			ModelObjectOutlineNode.class, "Root #root1");
		then(viewer.getExpandedState(modelRoot)).isTrue();
		then(viewer.getExpandedState(child(models, ModelResourceOutlineNode.class,
			"EmptyId.xmi"))).isTrue();
		then(metaAction.isChecked()).isTrue();
		return modelRoot;
	}

	private void toggleModelsAndAssert(ActionContributionItem modelItem, IOutlineNode models,
			TreeViewer viewer, IAction metaAction, IOutlineNode modelRoot) {
		click(modelItem);
		then(modelItem.getAction().isChecked()).isFalse();
		then(viewer.getExpandedState(models)).isFalse();
		then(metaAction.isChecked()).isTrue();
		click(modelItem);
		then(modelItem.getAction().isChecked()).isTrue();
		then(viewer.getExpandedState(modelRoot)).isTrue();
	}

	private void collapseMetamodelsAndAssert(ActionContributionItem metaItem, IOutlineNode metamodels,
			TreeViewer viewer, IAction modelAction, IOutlineNode modelRoot) {
		click(metaItem);
		then(metaItem.getAction().isChecked()).isFalse();
		then(viewer.getExpandedState(metamodels)).isFalse();
		then(modelAction.isChecked()).isTrue();
		then(viewer.getExpandedState(modelRoot)).isTrue();
	}

	private void assertManualExpansionTracking(ActionContributionItem metaItem, IOutlineNode metamodels,
			IOutlineNode ecoreClass, TreeViewer viewer, IAction metaAction, IAction modelAction) {
		viewer.expandToLevel(metamodels, TreeViewer.ALL_LEVELS);
		notifyTreeChange(metamodels, SWT.Expand);
		waitForEventProcessing();
		then(metaAction.isChecked()).isTrue();
		viewer.collapseToLevel(ecoreClass, TreeViewer.ALL_LEVELS);
		notifyTreeChange(ecoreClass, SWT.Collapse);
		waitForEventProcessing();
		then(metaAction.isChecked()).isFalse();
		then(modelAction.isChecked()).isTrue();
		click(metaItem);
		then(metaAction.isChecked()).isTrue();
	}

	private void assertRefreshResetsMetamodelExpansion(ActionContributionItem metaItem,
			IOutlineNode metamodels, TreeViewer viewer, IAction metaAction,
			IAction modelAction) {
		var oldRoot = root();
		editor.getInternalSourceViewer().getDocument().set(SECOND);
		awaitReplacedRoot(oldRoot);
		var fresh = awaitNode(MetamodelGroupOutlineNode.class, "Evolved metamodels");
		then(fresh).isNotSameAs(metamodels);
		waitForEventProcessing();
		then(viewer.getExpandedState(fresh)).isTrue();
		then(metaAction.isChecked()).isFalse();
		click(metaItem);
		then(metaAction.isChecked()).isTrue();
		click(metaItem);
		then(viewer.getExpandedState(fresh)).isFalse();
		then(modelAction.isChecked()).isFalse();
	}

	private ActionContributionItem sectionAction(String text) {
		var items = outline.getSite().getActionBars().getToolBarManager().getItems();
		then(List.of(items).stream().filter(ActionContributionItem.class::isInstance)
			.map(ActionContributionItem.class::cast)
			.filter(item -> item.getAction().getText().equals(text)).count()).isEqualTo(1);
		return List.of(items).stream().filter(ActionContributionItem.class::isInstance)
			.map(ActionContributionItem.class::cast)
			.filter(item -> item.getAction().getText().equals(text)).findFirst().orElseThrow();
	}

	private void click(ActionContributionItem item) {
		var button = (ToolItem) item.getWidget();
		button.setSelection(!button.getSelection());
		button.notifyListeners(SWT.Selection, new Event());
		waitForEventProcessing();
		then(button.getSelection()).isEqualTo(item.getAction().isChecked());
	}

	private void notifyTreeChange(IOutlineNode node, int eventType) {
		var item = treeItem(outline.getTreeViewer().getTree().getItems(), node);
		then(item).isNotNull();
		var event = new Event();
		event.item = item;
		outline.getTreeViewer().getTree().notifyListeners(eventType, event);
	}

	private org.eclipse.swt.widgets.TreeItem treeItem(
			org.eclipse.swt.widgets.TreeItem[] items, IOutlineNode node) {
		for (var item : items) {
			if (item.getData() == node) return item;
			var child = treeItem(item.getItems(), node);
			if (child != null) return child;
		}
		return null;
	}

	@Test
	public void showsContainmentAndNavigatesToDeclaration() throws IOException {
		// Check the complete preview subtree, including resource order and every containment child.
		var group = awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
		then(outlineStringRepresentation(group)).isEqualTo("""
			Evolved test models
			  Preview.xmi
			    Root #root1
			      FirstChild alpha
			        name = "alpha"
			      FirstChild beta
			        name = "beta"
			      FirstChild
			        name = ""
			      Empty
			      id = "root1"
			      link [0..1] = FirstChild alpha (#//@children.0)
			      links [0..*] = [FirstChild alpha (#//@children.0), FirstChild beta (#//@children.1)]
			  EmptyId.xmi
			    Root
			      id = ""
			      link [0..1] = <unset>
			      links [0..*] = []
			""");

		// The linked Child appears once under Root; the non-containment link adds no node.
		var emptyId = child(group, ModelResourceOutlineNode.class, "EmptyId.xmi");
		child(emptyId, ModelObjectOutlineNode.class, "Root");
		var resource = child(group, ModelResourceOutlineNode.class, "Preview.xmi");
		var root = child(resource, ModelObjectOutlineNode.class, "Root #root1");
		then(root.getChildren()).hasSize(7);
		then(root.getChildren()).extracting(node -> node.getText().toString())
			.containsExactly("FirstChild alpha", "FirstChild beta", "FirstChild", "Empty",
				"id = \"root1\"", "link [0..1] = FirstChild alpha (#//@children.0)",
				"links [0..*] = [FirstChild alpha (#//@children.0), FirstChild beta (#//@children.1)]");
		var firstChild = (ModelObjectOutlineNode) root.getChildren().getFirst();
		EObject childObject = firstChild.readOnly(object -> object);
		EObject rootObject = root.readOnly(object -> object);
		then(rootObject).isSameAs(childObject.eContainer());
		then(root.getChildren().getFirst().getChildren()).hasSize(1);
		var link = child(root, ModelPropertyOutlineNode.class,
			"link [0..1] = FirstChild alpha (#//@children.0)");
		assertOutlineImages(group, emptyId, resource, root, link);

		// Only the renamed class uses the expression; unrelated rows use the path.
		assertNavigationAndUnload(resource, root, link, rootObject);
	}

	private void assertOutlineImages(ModelGroupOutlineNode group,
			ModelResourceOutlineNode emptyId, ModelResourceOutlineNode resource,
			ModelObjectOutlineNode root, ModelPropertyOutlineNode link) throws IOException {
		var attributeImage = assertEmfIcon("EAttribute.gif");
		var referenceImage = assertEmfIcon("EReference.gif");
		then(attributeImage).isNotSameAs(referenceImage);
		var attribute = child(root, ModelPropertyOutlineNode.class, "id = \"root1\"");
		then(outlineImage(attribute)).isSameAs(attributeImage);
		then(attribute.getChildren()).isEmpty();
		then(outlineImage(link)).isSameAs(referenceImage);
		then(outlineImage(child(root, ModelPropertyOutlineNode.class,
			"links [0..*] = [FirstChild alpha (#//@children.0), FirstChild beta (#//@children.1)]")))
			.isSameAs(referenceImage);
		then(link.getChildren()).isEmpty();
		then(child(root, ModelObjectOutlineNode.class, "Empty").getChildren()).isEmpty();
		then(outlineImage(group)).isSameAs(PlatformUI.getWorkbench().getSharedImages()
			.getImage(ISharedImages.IMG_OBJ_FOLDER))
			.isNotNull().satisfies(image -> then(image.isDisposed()).isFalse());
		then(EdeltaActivator.getInstance().getBundle().getEntry("icons/ModelFile.gif")).isNotNull();
		var modelImage = imageHelper.getImage("ModelFile.gif");
		then(modelImage).isNotNull().satisfies(image -> then(image.isDisposed()).isFalse());
		then(modelImage).isNotSameAs(PlatformUI.getWorkbench().getSharedImages()
			.getImage(ISharedImages.IMG_OBJ_FILE));
		then(outlineImage(resource)).isSameAs(modelImage);
		then(outlineImage(emptyId)).isSameAs(modelImage);
	}

	private void assertNavigationAndUnload(ModelResourceOutlineNode resource,
			ModelObjectOutlineNode root, ModelPropertyOutlineNode link, EObject rootObject) {
		assertNavigation(resource, FIRST.indexOf("\"model/Preview.xmi\""));
		assertNavigation(root, FIRST.indexOf("\"model/Preview.xmi\""));
		var renamed = root.getChildren().getFirst();
		assertNavigation(renamed, FIRST.indexOf("name = \"FirstChild\""));
		assertNavigation(renamed.getChildren().getFirst(), FIRST.indexOf("\"model/Preview.xmi\""));
		assertNavigation(link, FIRST.indexOf("\"model/Preview.xmi\""));
		EObject propertyOwner = link.readOnly(object -> object);
		then(propertyOwner).isSameAs(rootObject);
		propertyOwner.eResource().unload();
		EObject unloadedOwner = link.readOnly(object -> object);
		then(unloadedOwner).isNull();
	}

	@Test
	public void directlyChangedReferenceBoundNavigatesToUserExpression() {
		editor.getInternalSourceViewer().getDocument().set(DIRECT);
		var row = awaitNode(ModelPropertyOutlineNode.class,
			"link [1..1] = Child alpha (#//@children.0)");
		assertNavigation(row, DIRECT.indexOf("lowerBound = 1"));
		assertNavigation(row.getParent(), DIRECT.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void renamedFeatureNavigatesToUserExpression() {
		editor.getInternalSourceViewer().getDocument().set(RENAMED_FEATURE);
		var row = awaitNode(ModelPropertyOutlineNode.class,
			"primaryLink [0..1] = Child alpha (#//@children.0)");
		assertNavigation(row, RENAMED_FEATURE.indexOf("name = \"primaryLink\""));
	}

	@Test
	public void attributeScalarToListNavigatesToUserCall() {
		editor.getInternalSourceViewer().getDocument().set(MULTIPLE_ATTRIBUTE);
		var row = awaitNode(ModelPropertyOutlineNode.class, "name = [\"alpha\"]");
		assertStyled(row, true);
		assertNavigation(row, MULTIPLE_ATTRIBUTE.indexOf("changeToMultiple(ecoreref(Child.name))"));
		var metamodels = awaitNode(MetamodelGroupOutlineNode.class, "Evolved metamodels");
		var ecoreClass = child(child(metamodels, EcoreOutlineNode.class, "preview"),
			EcoreOutlineNode.class, "Child");
		var feature = ecoreClass.getChildren().stream()
			.filter(EcoreOutlineNode.class::isInstance)
			.filter(node -> node.getText().toString().startsWith("name :"))
			.findFirst().orElseThrow();
		var upperBound = child(feature, EcorePropertyOutlineNode.class, "upperBound = -1");
		assertStyled(upperBound, true);
		assertNavigation(upperBound, MULTIPLE_ATTRIBUTE.indexOf(
			"changeToMultiple(ecoreref(Child.name))"));
		then(feature.getParent().getParent()).isSameAs(metamodels.getChildren().getFirst());
	}

	@Test
	public void newlyAddedFeatureKeepsDeclarationFallback() {
		editor.getInternalSourceViewer().getDocument().set(NEW_FEATURE);
		var row = awaitNode(ModelPropertyOutlineNode.class, "extra = <unset>");
		assertNavigation(row, NEW_FEATURE.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void classRenamedBackToOriginalKeepsDeclarationFallback() {
		editor.getInternalSourceViewer().getDocument().set(RESTORED_NAME);
		var instance = awaitNode(ModelObjectOutlineNode.class, "Child alpha");
		assertNavigation(instance, RESTORED_NAME.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void oneCallChangingBothVisibleBoundsKeepsDeclarationFallback() {
		editor.getInternalSourceViewer().getDocument().set(SHARED_CHANGE);
		var row = awaitNode(ModelPropertyOutlineNode.class,
			"links [1..3] = [Child alpha (#//@children.0), Child beta (#//@children.1)]");
		assertNavigation(row, SHARED_CHANGE.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void separateRelevantChangesKeepDeclarationFallback() {
		editor.getInternalSourceViewer().getDocument().set(CONFLICTING);
		var row = awaitNode(ModelPropertyOutlineNode.class,
			"links [1..3] = [Child alpha (#//@children.0), Child beta (#//@children.1)]");
		assertNavigation(row, CONFLICTING.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void stagedMigrationAndLibraryMultiplicityRefreshPropertyRows() {
		var old = child(awaitNode(ModelGroupOutlineNode.class, "Evolved test models"),
			ModelResourceOutlineNode.class, "Preview.xmi");
		editor.getInternalSourceViewer().getDocument().set(MIGRATED);
		var migrated = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA!");
		then(migrated.getChildren()).extracting(node -> node.getText().toString())
			.containsExactly("name = \"ALPHA!\"");
		var root = (ModelObjectOutlineNode) migrated.getParent();
		then(root.getChildren()).extracting(node -> node.getText().toString())
			.contains("links [0..1] = Child ALPHA! (#//@children.0)");
		then(root.getChildren()).noneMatch(node -> node.getText().toString()
			.startsWith("links [0..*]"));
		EObject oldDeclaration = old.readOnly(object -> object);
		then(oldDeclaration).isNull();
		assertNavigation(migrated, MIGRATED.indexOf("\"model/Preview.xmi\""));
		assertMigrationNavigation(migrated.getChildren().getFirst(), MIGRATED, 1);
		assertNavigation(child(root, ModelPropertyOutlineNode.class,
			"links [0..1] = Child ALPHA! (#//@children.0)"),
			MIGRATED.indexOf("changeToSingle(ecoreref(Root.links))"));
	}

	@Test
	public void stagedAttributeRowsNavigateToSecondChangingMigration() {
		// Both visible values pass through uppercase and suffix; the editor
		// selection must land on the second invocation, not just any rule.
		editor.getInternalSourceViewer().getDocument().set(STAGED);
		var first = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA!");
		var second = awaitNode(ModelObjectOutlineNode.class, "Child BETA!");
		assertMigrationNavigation(child(first, ModelPropertyOutlineNode.class, "name = \"ALPHA!\""),
			STAGED, 1);
		assertMigrationNavigation(child(second, ModelPropertyOutlineNode.class, "name = \"BETA!\""),
			STAGED, 1);
	}

	@Test
	public void sameAttributeRowsNavigateToDifferentChangingMigrations() {
		// The two rows share Child.name, but only ALPHA receives suffix. This
		// catches a feature-level hint accidentally assigned to both rows.
		editor.getInternalSourceViewer().getDocument().set(MIXED);
		var first = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA!");
		var second = awaitNode(ModelObjectOutlineNode.class, "Child BETA");
		assertMigrationNavigation(child(first, ModelPropertyOutlineNode.class, "name = \"ALPHA!\""),
			MIXED, 1);
		assertMigrationNavigation(child(second, ModelPropertyOutlineNode.class, "name = \"BETA\""),
			MIXED, 0);
	}

	@Test
	public void noOpAndLaterEqualStageSelectOnlyProvenChanges() {
		editor.getInternalSourceViewer().getDocument().set(NO_OP);
		var unchanged = awaitNode(ModelObjectOutlineNode.class, "Child alpha");
		var unchangedRow = child(unchanged, ModelPropertyOutlineNode.class, "name = \"alpha\"");
		assertStyled(unchanged, false);
		assertStyled(unchangedRow, false);
		assertNavigation(unchangedRow, NO_OP, "\"model/Preview.xmi\"");

		editor.getInternalSourceViewer().getDocument().set(CHANGED_THEN_NO_OP);
		var changed = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA");
		var changedRow = child(changed, ModelPropertyOutlineNode.class, "name = \"ALPHA\"");
		assertStyled(changed, true);
		assertStyled(changedRow, true);
		assertMigrationNavigation(changedRow, CHANGED_THEN_NO_OP, 0);
	}

	@Test
	public void restoringOriginalValueLinksToRestoringStage() {
		editor.getInternalSourceViewer().getDocument().set(REVERSAL);
		var restored = awaitNode(ModelObjectOutlineNode.class, "Child alpha");
		var restoredRow = child(restored, ModelPropertyOutlineNode.class, "name = \"alpha\"");
		assertStyled(restored, true);
		assertStyled(restoredRow, true);
		assertMigrationNavigation(restoredRow, REVERSAL, 1);
	}

	@Test
	public void stylesOnlyChangedInstancesAndTheirOwnProperties() {
		editor.getInternalSourceViewer().getDocument().set(SELECTIVE);
		var first = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA!");
		var second = awaitNode(ModelObjectOutlineNode.class, "Child beta");
		var firstRow = child(first, ModelPropertyOutlineNode.class, "name = \"ALPHA!\"");
		var secondRow = child(second, ModelPropertyOutlineNode.class, "name = \"beta\"");
		var root = (ModelObjectOutlineNode) first.getParent();
		var group = awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
		var resource = (ModelResourceOutlineNode) root.getParent();

		assertStyled(first, true);
		assertStyled(firstRow, true);
		assertStyled(second, false);
		assertStyled(secondRow, false);
		assertStyled(root, false);
		assertStyled(group, false);
		assertStyled(resource, false);
		then(outlineImage(firstRow)).isSameAs(imageHelper.getImage("EAttribute.gif"));
		then(outlineImage(secondRow)).isSameAs(imageHelper.getImage("EAttribute.gif"));
		var reference = child(root, ModelPropertyOutlineNode.class,
			"link [0..1] = Child ALPHA! (#//@children.0)");
		then(outlineImage(reference)).isSameAs(imageHelper.getImage("EReference.gif"));
		assertMigrationNavigation(firstRow, SELECTIVE, 1);
		assertNavigation(secondRow, SELECTIVE.indexOf("\"model/Preview.xmi\""));
		assertNavigation(root, SELECTIVE.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void changedReferenceUsesMigrationExpressionAndUntouchedReferenceUsesDeclaration() {
		editor.getInternalSourceViewer().getDocument().set(CHANGED_REFERENCE);
		var root = awaitNode(ModelObjectOutlineNode.class, "Root #root1");
		var changedLink = child(root, ModelPropertyOutlineNode.class, "link [0..1] = <unset>");
		var untouchedLinks = child(root, ModelPropertyOutlineNode.class,
			"links [0..*] = [Child alpha (#//@children.0), Child beta (#//@children.1)]");
		assertStyled(root, true);
		assertStyled(changedLink, true);
		assertStyled(untouchedLinks, false);
		assertMigrationNavigation(changedLink, CHANGED_REFERENCE, 0);
		assertNavigation(untouchedLinks, CHANGED_REFERENCE, "\"model/Preview.xmi\"");
	}

	@Test
	public void unresolvedCrossResourceReferenceUsesDeclaration() {
		editor.getInternalSourceViewer().getDocument().set(CROSS_RESOURCE_REFERENCE);
		var root = awaitNode(ModelObjectOutlineNode.class, "Root #cross1");
		// The source endpoint is unresolved; neither its URI nor its display
		// text can establish exact copied-object correspondence.
		var link = child(root, ModelPropertyOutlineNode.class, "link [0..1] = <unset>");
		assertStyled(root, false);
		assertStyled(link, false);
		assertNavigation(link, CROSS_RESOURCE_REFERENCE, "\"model/Cross.xmi\"");
	}

	@Test
	public void changedKnownCrossResourceReferenceSelectsMigrationExpression() {
		editor.getInternalSourceViewer().getDocument().set(CHANGED_KNOWN_CROSS_RESOURCE_REFERENCE);
		var source = awaitNode(ModelObjectOutlineNode.class, "Root #crossSource");
		var targets = awaitNode(ModelObjectOutlineNode.class, "Root #crossTargets");
		var row = child(source, ModelPropertyOutlineNode.class,
			"link [0..1] = Child beta (CrossTargets.xmi#//@children.1)");
		var sourceObject = source.readOnly(object -> object);
		var secondTarget = ((ModelObjectOutlineNode) targets.getChildren().get(1))
			.readOnly(object -> object);
		then(sourceObject.eResource()).isNotSameAs(secondTarget.eResource());
		then(sourceObject.eGet(sourceObject.eClass().getEStructuralFeature("link")))
			.isSameAs(secondTarget);
		assertMigrationNavigation(row, CHANGED_KNOWN_CROSS_RESOURCE_REFERENCE, 0);
	}

	@Test
	public void visibleEcoreChangePrecedesInstanceValueChange() {
		editor.getInternalSourceViewer().getDocument().set(ECORE_AND_VALUE);
		var changed = awaitNode(ModelObjectOutlineNode.class, "Child");
		var row = child(changed, ModelPropertyOutlineNode.class, "label = \"ALPHA\"");
		assertStyled(changed, true);
		assertStyled(row, true);
		assertNavigation(row, ECORE_AND_VALUE, "name = \"label\"");
	}

	@Test
	public void libraryMigrationSelectsTheUserCall() {
		editor.getInternalSourceViewer().getDocument().set(LIBRARY_MIGRATION);
		var changed = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA");
		assertNavigation(child(changed, ModelPropertyOutlineNode.class, "name = \"ALPHA\""),
			LIBRARY_MIGRATION, "uppercase(ecoreref(Child.name))");
	}

	@Test
	public void editingAndRestoringProgramReplacesAttributeNavigationTokens() {
		// Replacing the editor text disposes the old preview. Restoring the program
		// must create a fresh token and must not revive the old outline row.
		editor.getInternalSourceViewer().getDocument().set(STAGED);
		var transformed = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA!");
		var oldRow = child(transformed, ModelPropertyOutlineNode.class, "name = \"ALPHA!\"");
		assertStyled(transformed, true);
		assertStyled(oldRow, true);
		assertNavigation(oldRow, STAGED.lastIndexOf("modelMigration["));
		editor.getInternalSourceViewer().getDocument().set(FIRST);
		var original = awaitNode(ModelObjectOutlineNode.class, "FirstChild alpha");
		var originalRow = child(original, ModelPropertyOutlineNode.class, "name = \"alpha\"");
		assertStyled(original, true);
		assertStyled(originalRow, false);
		assertNavigation(originalRow, FIRST.indexOf("\"model/Preview.xmi\""));
		EObject oldOwner = oldRow.readOnly(object -> object);
		then(oldOwner).isNull();
		editor.getInternalSourceViewer().getDocument().set(STAGED);
		var restored = awaitNode(ModelObjectOutlineNode.class, "Child ALPHA!");
		var restoredRow = child(restored, ModelPropertyOutlineNode.class, "name = \"ALPHA!\"");
		assertStyled(restored, true);
		assertStyled(restoredRow, true);
		assertNavigation(restoredRow, STAGED.lastIndexOf("modelMigration["));
	}

	@Test
	public void visibleMetamodelChangesStyleRowsEvenWhenNavigationIsAmbiguous() {
		editor.getInternalSourceViewer().getDocument().set(DIRECT);
		var changedBound = awaitNode(ModelObjectOutlineNode.class, "Root #root1");
		var link = child(changedBound, ModelPropertyOutlineNode.class,
			"link [1..1] = Child alpha (#//@children.0)");
		assertStyled(changedBound, true);
		assertStyled(link, true);
		assertNavigation(link, DIRECT.indexOf("lowerBound = 1"));

		editor.getInternalSourceViewer().getDocument().set(NEW_FEATURE);
		var extra = awaitNode(ModelPropertyOutlineNode.class, "extra = <unset>");
		var added = (ModelObjectOutlineNode) extra.getParent();
		assertStyled(added, true);
		assertStyled(extra, true);
		assertNavigation(extra, NEW_FEATURE.indexOf("\"model/Preview.xmi\""));

		editor.getInternalSourceViewer().getDocument().set(CONFLICTING);
		var links = awaitNode(ModelPropertyOutlineNode.class,
			"links [1..3] = [Child alpha (#//@children.0), Child beta (#//@children.1)]");
		var multiple = (ModelObjectOutlineNode) links.getParent();
		assertStyled(multiple, true);
		assertStyled(links, true);
		assertNavigation(links, CONFLICTING.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void restoredFeatureMetadataDoesNotProduceBoldRows() {
		editor.getInternalSourceViewer().getDocument().set(RESTORED_FEATURE_NAME);
		var link = awaitNode(ModelPropertyOutlineNode.class, "link [1..1] = Child alpha (#//@children.0)");
		var child = awaitNode(ModelObjectOutlineNode.class, "Child alpha");
		var name = child(child, ModelPropertyOutlineNode.class, "name = \"alpha\"");
		assertStyled(link, true);
		assertStyled(child, false);
		assertStyled(name, false);
		assertNavigation(name, RESTORED_FEATURE_NAME.indexOf("\"model/Preview.xmi\""));
	}

	@Test
	public void missingMappingsAndInitialEcoreValuesDoNotEstablishChanges() throws Exception {
		var program = parseHelper.parse("");
		var unmappedClass = EcoreFactory.eINSTANCE.createEClass();
		var unmappedAttribute = EcoreFactory.eINSTANCE.createEAttribute();
		unmappedAttribute.setName("value");
		unmappedClass.getEStructuralFeatures().add(unmappedAttribute);
		var parentClass = EcoreFactory.eINSTANCE.createEClass();
		var childrenReference = EcoreFactory.eINSTANCE.createEReference();
		childrenReference.setName("children");
		childrenReference.setContainment(true);
		childrenReference.setEType(unmappedClass);
		parentClass.getEStructuralFeatures().add(childrenReference);
		var containerReference = EcoreFactory.eINSTANCE.createEReference();
		containerReference.setName("parent");
		containerReference.setEType(parentClass);
		unmappedClass.getEStructuralFeatures().add(containerReference);
		var unmappedPackage = EcoreFactory.eINSTANCE.createEPackage();
		unmappedPackage.getEClassifiers().add(parentClass);
		unmappedPackage.getEClassifiers().add(unmappedClass);
		childrenReference.setEOpposite(containerReference);
		containerReference.setEOpposite(childrenReference);
		then(containerReference.isContainer()).isTrue();
		var owner = EcoreUtil.create(unmappedClass);

		then(modelOutlineStyling.propertyChange(program, owner, unmappedAttribute).changed()).isFalse();
		then(modelOutlineStyling.isChangedObject(program, owner, null)).isFalse();

		var originalClass = EcoreFactory.eINSTANCE.createEClass();
		var originalAttribute = EcoreFactory.eINSTANCE.createEAttribute();
		originalAttribute.setName("value");
		originalClass.getEStructuralFeatures().add(originalAttribute);
		var originalPackage = EcoreFactory.eINSTANCE.createEPackage();
		originalPackage.getEClassifiers().add(originalClass);
		var evolvedClass = EcoreFactory.eINSTANCE.createEClass();
		var evolvedAttribute = EcoreFactory.eINSTANCE.createEAttribute();
		evolvedAttribute.setName("value");
		evolvedClass.getEStructuralFeatures().add(evolvedAttribute);
		var evolvedPackage = EcoreFactory.eINSTANCE.createEPackage();
		evolvedPackage.getEClassifiers().add(evolvedClass);
		derivedStateHelper.getCopiedEPackagesMap(program.eResource()).setCopies(
			List.of(evolvedPackage), Map.of(
				originalPackage, evolvedPackage,
				originalClass, evolvedClass,
				originalAttribute, evolvedAttribute));
		derivedStateHelper.getModifiedFeatures(program.eResource()).recordInitial(
			evolvedAttribute, XbaseFactory.eINSTANCE.createXBlockExpression());
		var evolvedOwner = EcoreUtil.create(evolvedClass);
		then(modelOutlineStyling.propertyChange(program, evolvedOwner, evolvedAttribute).changed())
			.isFalse();
		evolvedAttribute.setUpperBound(-1);
		then(modelOutlineStyling.propertyChange(program, evolvedOwner, evolvedAttribute).changed())
			.isFalse();
		derivedStateHelper.getModifiedFeatures(program.eResource()).recordChange(
			evolvedAttribute, EcorePackage.Literals.ETYPED_ELEMENT__UPPER_BOUND,
			XbaseFactory.eINSTANCE.createXBlockExpression());
		then(evolvedAttribute.isMany()).isTrue();
		then(originalAttribute.isMany()).isFalse();
		then(derivedStateHelper.getCopiedEPackagesMap(program.eResource())
			.getOriginal(evolvedAttribute)).isSameAs(originalAttribute);
		then(derivedStateHelper.getModifiedFeatures(program.eResource())
			.get(evolvedAttribute, EcorePackage.Literals.ETYPED_ELEMENT__UPPER_BOUND))
			.isNotNull().satisfies(change -> then(change.initial()).isFalse());
		then(modelOutlineStyling.propertyChange(program, evolvedOwner, evolvedAttribute).changed())
			.isTrue();
		evolvedAttribute.setName("unrecorded");
		var mixed = modelOutlineStyling.propertyChange(program, evolvedOwner, evolvedAttribute);
		then(mixed.changed()).isTrue();
		then(mixed.ecoreExpression()).isNull();
		evolvedAttribute.setUpperBound(originalAttribute.getUpperBound());
		var restored = modelOutlineStyling.propertyChange(program, evolvedOwner, evolvedAttribute);
		then(restored.changed()).isFalse();
		then(restored.ecoreExpression()).isNull();
	}

	@Test
	public void editingProgramReplacesPreviewNodesAndPreservesEcoreLinking() {
		// Keep old nodes, then edit the metamodel so every Child instance changes its class label.
		var old = awaitNode(ModelObjectOutlineNode.class, "FirstChild alpha");
		var oldResource = (ModelResourceOutlineNode) old.getParent().getParent();
		var oldProperty = child(old, ModelPropertyOutlineNode.class, "name = \"alpha\"");
		var oldRoot = (ModelObjectOutlineNode) old.getParent();
		var oldReference = child(oldRoot, ModelPropertyOutlineNode.class,
			"link [0..1] = FirstChild alpha (#//@children.0)");
		var attributeImage = outlineImage(oldProperty);
		var referenceImage = outlineImage(oldReference);
		then(attributeImage).isNotNull();
		then(referenceImage).isNotNull().isNotSameAs(attributeImage);
		editor.getInternalSourceViewer().getDocument().set(SECOND);
		var fresh = awaitNode(ModelObjectOutlineNode.class, "SecondChild alpha");
		then(fresh).isNotSameAs(old);
		EObject freshObject = fresh.readOnly(object -> object);
		EObject oldObject = old.readOnly(object -> object);
		then(freshObject).isNotNull();
		then(oldObject).isNull();
		EObject oldDeclaration = oldResource.readOnly(object -> object);
		then(oldDeclaration).isNull();
		EObject oldPropertyOwner = oldProperty.readOnly(object -> object);
		then(oldPropertyOwner).isNull();
		then(findNode(root(), ModelObjectOutlineNode.class, "FirstChild alpha")).isNull();
		then(attributeImage.isDisposed()).isFalse();
		then(referenceImage.isDisposed()).isFalse();
		then(outlineImage(child(fresh, ModelPropertyOutlineNode.class, "name = \"alpha\"")))
			.isSameAs(attributeImage);
		var freshRoot = (ModelObjectOutlineNode) fresh.getParent();
		then(outlineImage(child(freshRoot, ModelPropertyOutlineNode.class,
			"link [0..1] = SecondChild alpha (#//@children.0)")))
			.isSameAs(referenceImage);

		// Fresh nodes use the new source expression; stale objects and rows are detached.
		assertNavigation(fresh, SECOND.indexOf("name = \"SecondChild\""));
		assertNavigation(child(fresh, ModelPropertyOutlineNode.class, "name = \"alpha\""),
			SECOND.indexOf("\"model/Preview.xmi\""));
		then(fresh.getSignificantTextRegion().getOffset())
			.isEqualTo(SECOND.indexOf("name = \"SecondChild\""));
		// Editor-to-Ecore linking still works.
		var ecore = awaitNode(EcoreOutlineNode.class, "SecondChild");
		then(ecore).isNotNull();
		editor.getInternalSourceViewer().setSelectedRange(SECOND.indexOf("ecoreref(Child).name"), 0);
		then(awaitSelected()).isEqualTo("SecondChild");
	}

	@Test
	public void finalErrorMarkerKeepsThePreviewInspectableAndClearsAfterRepair() throws Exception {
		var change = "ecoreref(Root.link).lowerBound = 1";
		var source = """
			metamodel "preview"
			testmodels { "model/EmptyId.xmi" "model/Preview.xmi" }
			modifyEcore evolve epackage preview {
				%s
				ecoreref(Root.links).name = "related"
			}
			""".formatted(change);
		var invalid = createFile(PROJECT + "/src/FinalValidation.edelta", source);
		try {
			waitForBuild();
			editor = openEditor(invalid);
			outline = editor.getAdapter(OutlinePage.class);
			waitForEventProcessing();
			var group = awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
			var model = child(group, ModelResourceOutlineNode.class, "EmptyId.xmi");
			var object = child(model, ModelObjectOutlineNode.class, "Root");
			var link = child(object, ModelPropertyOutlineNode.class, "link [1..1] = <unset>");
			assertPreviewStyle(object, true, true);
			assertPreviewStyle(link, true, true);
			var viewer = outline.getTreeViewer();
			viewer.reveal(link);
			var item = treeItem(viewer.getTree().getItems(), link);
			then(item).isNotNull();
			viewer.getTree().showItem(item);
			var bounds = item.getBounds();
			var cell = viewer.getCell(new Point(bounds.x + 1, bounds.y + bounds.height / 2));
			then(cell).isNotNull();
			then(cell.getElement()).isSameAs(link);
			then(cell.getStyleRanges()).containsExactly(
				((StyledString) link.getText()).getStyleRanges());
			assertPreviewStyle(child(object, ModelPropertyOutlineNode.class, "related [0..*] = []"),
				true, false);
			assertPreviewStyle(child(object, ModelPropertyOutlineNode.class, "id = \"\""),
				false, false);
			assertPreviewStyle(group, false, false);
			assertPreviewStyle(model, false, false);
			var valid = child(child(group, ModelResourceOutlineNode.class, "Preview.xmi"),
				ModelObjectOutlineNode.class, "Root #root1");
			assertPreviewStyle(valid, true, false);
			assertPreviewStyle(child(valid, ModelPropertyOutlineNode.class,
				"link [1..1] = Child alpha (#//@children.0)"), true, false);
			then(invalid.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_ZERO))
				.filteredOn(marker -> marker.getAttribute(IMarker.MESSAGE, "").contains("after final evolution"))
				.singleElement().satisfies(marker -> {
					then(marker.getAttribute(IMarker.SEVERITY, -1)).isEqualTo(IMarker.SEVERITY_ERROR);
					then(marker.getAttribute(IMarker.CHAR_START, -1)).isEqualTo(source.indexOf(change));
					then(marker.getAttribute(IMarker.CHAR_END, -1)).isEqualTo(source.indexOf(change) + change.length());
				});
			assertNavigation(link, source.indexOf("lowerBound = 1"));
			var oldRoot = root();
			var repaired = source.replace("lowerBound = 1", "lowerBound = 0");
			editor.getInternalSourceViewer().getDocument().set(repaired);
			editor.doSave(new NullProgressMonitor());
			waitForBuild();
			awaitReplacedRoot(oldRoot);
			then(invalid.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_ZERO))
				.noneMatch(marker -> marker.getAttribute(IMarker.MESSAGE, "").contains("after final evolution"));
			var rebuilt = awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
			var toggle = sectionAction("Evolved test models");
			if (!toggle.getAction().isChecked()) click(toggle);
			var fresh = child(child(rebuilt, ModelResourceOutlineNode.class, "EmptyId.xmi"),
				ModelObjectOutlineNode.class, "Root");
			then(fresh).isNotSameAs(object);
			assertPreviewStyle(fresh, true, false);
			var repairedLink = child(fresh, ModelPropertyOutlineNode.class, "link [0..1] = <unset>");
			assertPreviewStyle(repairedLink, false, false);
			assertNavigation(repairedLink, repaired, "\"model/EmptyId.xmi\"");
			var related = child(fresh, ModelPropertyOutlineNode.class, "related [0..*] = []");
			assertPreviewStyle(related, true, false);
			assertNavigation(related, repaired.indexOf("name = \"related\""));
		} finally {
			invalid.delete(true, new NullProgressMonitor());
		}
	}

	@Test
	public void onlyTheDirectlyInvalidChildAndPropertyUseTheErrorColor() throws Exception {
		var model = createFile(PROJECT + "/model/InvalidChild.xmi", """
			<preview:Root xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
			 xmlns:preview="http://preview.example" id="parent" link="//@children.0">
			 <children/>
			 <children name="sibling"/>
			</preview:Root>
			""");
		var source = """
			metamodel "preview"
			testmodels { "model/InvalidChild.xmi" }
			modifyEcore evolve epackage preview {
				ecoreref(Child.name).lowerBound = 1
			}
			""";
		try {
			replaceOutline(source);
			var parent = awaitNode(ModelObjectOutlineNode.class, "Root #parent");
			var invalid = child(parent, ModelObjectOutlineNode.class, "Child");
			assertPreviewStyle(invalid, false, true);
			var property = child(invalid, ModelPropertyOutlineNode.class, "name = <unset>");
			assertPreviewStyle(property, false, true);
			assertNavigation(property, source, "\"model/InvalidChild.xmi\"");
			assertPreviewStyle(parent, false, false);
			assertPreviewStyle(child(parent, ModelPropertyOutlineNode.class,
				"link [0..1] = Child (#//@children.0)"), false, false);
			var sibling = child(parent, ModelObjectOutlineNode.class, "Child sibling");
			assertPreviewStyle(sibling, false, false);
			assertPreviewStyle(child(sibling, ModelPropertyOutlineNode.class, "name = \"sibling\""),
				false, false);

			replaceOutline(source.replace("Child.name", "Root.empty"));
			var owner = awaitNode(ModelObjectOutlineNode.class, "Root #parent");
			assertPreviewStyle(owner, false, true);
			then(owner.getChildren()).noneMatch(node -> node.getText().toString().startsWith("empty"));
			for (var node : owner.getChildren()) assertPreviewStyle(node, false, false);
		} finally {
			model.delete(true, new NullProgressMonitor());
		}
	}

	@Test
	public void intermediateOnlyAndUnavailableValidationKeepOrdinaryForeground() {
		var source = """
			metamodel "preview"
			testmodels { "model/EmptyId.xmi" }
			modifyEcore evolve epackage preview {
				val link = ecoreref(Root.link)
				link.lowerBound = 1
				%s
			}
			""";
		replaceOutline(source.formatted("""
			modelMigration[copyRule([false], [feature, oldObj, newObj | {}])]
			link.lowerBound = 0
			"""));
		var repaired = awaitNode(ModelObjectOutlineNode.class, "Root");
		assertPreviewStyle(repaired, false, false);
		assertPreviewStyle(child(repaired, ModelPropertyOutlineNode.class, "link [0..1] = <unset>"),
			false, false);
		then(preview().getValidationIssues()).singleElement().satisfies(issue -> {
			then(issue.finalPhase()).isFalse();
			then(issue.finding()).isNotNull();
		});

		var unavailable = source.formatted("""
			org.eclipse.emf.ecore.util.EcoreUtil.setValidationDelegates(
				getEPackage("preview"), #["urn:preview:unsupported"])
			""");
		replaceOutline(unavailable);
		var object = awaitNode(ModelObjectOutlineNode.class, "Root");
		assertPreviewStyle(object, true, false);
		assertPreviewStyle(child(object, ModelPropertyOutlineNode.class, "link [1..1] = <unset>"),
			true, false);
		then(preview().getValidationIssues()).singleElement().satisfies(issue -> {
			then(issue.finalPhase()).isTrue();
			then(issue.unavailable()).isNotNull();
		});

		replaceOutline(unavailable.replace("testmodels { \"model/EmptyId.xmi\" }", ""));
		then(findNode(root(), ModelGroupOutlineNode.class, "Evolved test models")).isNull();
		then(sectionAction("Evolved test models").getAction().isEnabled()).isFalse();
	}

	private void replaceOutline(String source) {
		var oldRoot = root();
		editor.getInternalSourceViewer().getDocument().set(source);
		awaitReplacedRoot(oldRoot);
	}

	private EdeltaModelPreview preview() {
		return editor.getDocument().readOnly(derivedStateHelper::getModelPreview);
	}

	@Test
	public void removingProgramClearsPreviewSection() {
		// Clear the editor and wait for the outline to replace the old preview tree.
		awaitNode(ModelGroupOutlineNode.class, "Evolved test models");
		editor.getInternalSourceViewer().getDocument().set("");
		var display = outline.getTreeViewer().getControl().getDisplay();
		var timedOut = new AtomicBoolean();
		Runnable deadline = () -> timedOut.set(true);
		display.timerExec(5000, deadline);
		try {
			while (findNode(root(), ModelGroupOutlineNode.class, "Evolved test models") != null
					&& !timedOut.get()) {
				if (!display.readAndDispatch() && !timedOut.get()) display.sleep();
			}
			then(findNode(root(), ModelGroupOutlineNode.class,
				"Evolved test models")).isNull();
		} finally {
			display.timerExec(-1, deadline);
		}
	}

	private void assertNavigation(IOutlineNode node, int offset) {
		opener.open(node, editor.getInternalSourceViewer());
		then(editor.getInternalSourceViewer().getSelectedRange().x).isEqualTo(offset);
	}

	private void assertStyled(IOutlineNode node, boolean styled) {
		if (styled) {
			then(node.getText()).isInstanceOf(StyledString.class);
			then(((StyledString) node.getText()).getStyleRanges()).isNotEmpty();
		} else {
			then(node.getText()).isNotInstanceOf(StyledString.class);
		}
	}

	private void assertPreviewStyle(IOutlineNode node, boolean bold, boolean invalid) {
		var provider = (OutlineNodeLabelProvider) outline.getTreeViewer().getLabelProvider();
		var styled = provider.getStyledStringProvider().getStyledText(node);
		then(styled.getString()).isEqualTo(node.getText().toString());
		if (!bold && !invalid) {
			then(styled.getStyleRanges()).isEmpty();
			return;
		}
		var font = bold ? JFaceResources.getFontRegistry().getBold("Edelta") : null;
		var foreground = JFaceResources.getColorRegistry().get(JFacePreferences.ERROR_COLOR);
		then(foreground).isNotNull();
		then(styled.getStyleRanges()).singleElement().satisfies(range -> {
			then(range.start).isZero();
			then(range.length).isEqualTo(styled.length());
			then(range.font).isSameAs(font);
			then(range.foreground).isSameAs(invalid ? foreground : null);
		});
	}

	private void assertNavigation(IOutlineNode node, String source, String selectedText) {
		assertNavigation(node, source.indexOf(selectedText));
		then(editor.getInternalSourceViewer().getSelectedRange().y).isEqualTo(selectedText.length());
	}

	/** Checks the complete selected call, including its nested closure brackets. */
	private void assertMigrationNavigation(IOutlineNode node, String source, int occurrence) {
		var start = -1;
		for (var i = 0; i <= occurrence; i++)
			start = source.indexOf("modelMigration[", start + 1);
		var depth = 0;
		var end = start;
		for (; end < source.length(); end++) {
			if (source.charAt(end) == '[') depth++;
			if (source.charAt(end) == ']' && --depth == 0) break;
		}
		opener.open(node, editor.getInternalSourceViewer());
		var selected = editor.getInternalSourceViewer().getSelectedRange();
		then(selected.x).isEqualTo(start);
		then(selected.y).isEqualTo(end - start + 1);
	}

	/** Returns the image displayed by the outline for the given node. */
	private Image outlineImage(IOutlineNode node) {
		return ((ILabelProvider) outline.getTreeViewer().getLabelProvider()).getImage(node);
	}

	private org.eclipse.swt.graphics.Image assertEmfIcon(String name) throws IOException {
		var ownEntry = EdeltaActivator.getInstance().getBundle().getEntry("icons/" + name);
		var emfBundle = Platform.getBundle("org.eclipse.emf.ecore.edit");
		then(ownEntry).isNotNull();
		then(emfBundle).isNotNull();
		var emfEntry = emfBundle.getEntry("icons/full/obj16/" + name);
		then(emfEntry).isNotNull();
		try (var own = ownEntry.openStream(); var emf = emfEntry.openStream()) {
			then(own.readAllBytes()).isEqualTo(emf.readAllBytes());
		}
		var image = imageHelper.getImage(name);
		then(image).isNotNull().satisfies(value -> then(value.isDisposed()).isFalse());
		return image;
	}

	private IOutlineNode root() {
		return (IOutlineNode) outline.getTreeViewer().getInput();
	}

	private void awaitReplacedRoot(IOutlineNode oldRoot) {
		var display = outline.getTreeViewer().getControl().getDisplay();
		var timedOut = new AtomicBoolean();
		Runnable deadline = () -> timedOut.set(true);
		display.timerExec(5000, deadline);
		try {
			while (root() == oldRoot && !timedOut.get()) {
				if (!display.readAndDispatch() && !timedOut.get()) display.sleep();
			}
			then(root()).isNotSameAs(oldRoot);
		} finally {
			display.timerExec(-1, deadline);
		}
	}

	private String outlineStringRepresentation(IOutlineNode node) {
		var result = new StringBuilder();
		appendOutline(node, result, 0);
		return result.toString();
	}

	private void appendOutline(IOutlineNode node, StringBuilder result, int depth) {
		result.append("  ".repeat(depth)).append(node.getText()).append('\n');
		for (var child : node.getChildren()) {
			appendOutline(child, result, depth + 1);
		}
	}

	private <T extends IOutlineNode> T awaitNode(Class<T> type, String text) {
		var display = outline.getTreeViewer().getControl().getDisplay();
		var timedOut = new AtomicBoolean();
		Runnable deadline = () -> timedOut.set(true);
		display.timerExec(5000, deadline);
		try {
			T node;
			while ((node = findNode(root(), type, text)) == null && !timedOut.get()) {
				if (!display.readAndDispatch() && !timedOut.get()) display.sleep();
			}
			then(node).as("Outline node %s", text).isNotNull();
			return node;
		} finally {
			display.timerExec(-1, deadline);
		}
	}

	private String awaitSelected() {
		var display = outline.getTreeViewer().getControl().getDisplay();
		var timedOut = new AtomicBoolean();
		Runnable deadline = () -> timedOut.set(true);
		display.timerExec(5000, deadline);
		try {
			String label;
			while (!(label = selectedText()).equals("SecondChild") && !timedOut.get()) {
				if (!display.readAndDispatch() && !timedOut.get()) display.sleep();
			}
			return label;
		} finally {
			display.timerExec(-1, deadline);
		}
	}

	private String selectedText() {
		var selected = ((TreeSelection) outline.getTreeViewer().getSelection()).getFirstElement();
		return selected instanceof IOutlineNode node ? node.getText().toString() : "";
	}

	private <T extends IOutlineNode> T child(IOutlineNode parent, Class<T> type, String text) {
		return parent.getChildren().stream().filter(type::isInstance)
			.map(type::cast).filter(node -> text.equals(node.getText().toString()))
			.findFirst().orElseThrow();
	}

	private <T extends IOutlineNode> T findNode(IOutlineNode parent, Class<T> type,
			String text) {
		if (type.isInstance(parent) && text.equals(parent.getText().toString())) {
			return type.cast(parent);
		}
		for (var child : parent.getChildren()) {
			var match = findNode(child, type, text);
			if (match != null) return match;
		}
		return null;
	}
}
