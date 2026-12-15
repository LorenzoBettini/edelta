package edelta.lib.tests;

import static edelta.lib.tests.StageValidationProbe.copyRule;
import static edelta.lib.tests.StageValidationProbe.root;
import static edelta.lib.tests.StageValidationProbe.roots;
import static edelta.lib.tests.StageValidationProbe.violations;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ExtensibleURIConverterImpl;
import org.eclipse.emf.ecore.util.EObjectValidator;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.util.InternalEList;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Distinguishes demand loads made by validation from loads made by the copier.
 *
 * @author Lorenzo Bettini
 */
class StageValidationProxyTest {
	@TempDir Path directory;

	@Test
	void proxyResolutionCanDemandLoadAndChangeTheStageTarget() throws Exception {
		var external = externalUri();
		var missing = URI.createFileURI(directory.resolve("missing.xmi").toString());
		probeTargetProxy(external, false, false);
		probeTargetProxy(external, true, true);
		probeTargetProxy(missing, true, false);
	}

	@Test
	void sourceProxyCanResolveDuringCopyBeforeAnyValidation() throws Exception {
		var uri = externalUri();
		var reads = new ArrayList<URI>();
		var fixture = new StageMigrationFixture(false, setup -> {
			var sourceSet = setup.first.eResource().getResourceSet();
			sourceSet.getPackageRegistry().put(setup.epackage.getNsURI(), setup.epackage);
			sourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap()
				.put("xmi", new XMIResourceFactoryImpl());
			recordReads(sourceSet, reads);
			var proxy = (InternalEObject) EcoreUtil.create(setup.node);
			proxy.eSetProxyURI(uri.appendFragment("/"));
			setup.first.eSet(setup.link, proxy);
		});
		try (var migrator = fixture.migrator) {
			assertThat(reads).isEmpty();
			copyRule(migrator, () -> {
				assertThat(reads).containsExactly(uri);
				var copied = fixture.stages.getFirst().objects().get(fixture.first);
				assertThat(copied.eGet(fixture.evolvedLink(), false)).isNull();
				assertThat(fixture.first.eCrossReferences()).singleElement()
					.satisfies(target -> assertThat(target.eResource().getURI()).isEqualTo(uri));
			});
			assertThat(reads).containsExactly(uri);
			assertThat(fixture.completed).hasSize(1);
		}
	}

	private void probeTargetProxy(URI uri, boolean validate, boolean resolves) {
		var fixture = new StageMigrationFixture();
		var link = fixture.evolvedLink();
		var reads = new ArrayList<URI>();
		var events = new ArrayList<Integer>();
		var proxy = (InternalEObject) EcoreUtil.create(link.getEReferenceType());
		proxy.eSetProxyURI(uri.appendFragment("/"));
		fixture.onCompletion = stage -> {
			var target = root(stage);
			var set = target.eResource().getResourceSet();
			var resourcesBefore = List.copyOf(set.getResources());
			assertThat(target.eGet(link, false)).isSameAs(proxy);
			var nonResolving = ((InternalEList<?>) target.eCrossReferences()).basicIterator();
			assertThat(nonResolving.next()).isSameAs(proxy);
			assertThat(reads).isEmpty();
			assertThat(events).isEmpty();
			if (validate) {
				var leaves = violations(roots(stage.targets(), true));
				assertThat(reads).containsOnly(uri).isNotEmpty();
				assertThat(set.getResources()).anyMatch(resource -> resource.getURI().equals(uri));
				if (resolves) {
					assertThat(leaves).isEmpty();
					assertThat((InternalEObject) target.eGet(link, false)).isNotSameAs(proxy);
					assertThat(events).contains(Notification.RESOLVE);
				} else {
					assertThat(leaves).singleElement().satisfies(leaf -> {
						assertThat(leaf.getCode())
							.isEqualTo(EObjectValidator.EOBJECT__EVERY_PROXY_RESOLVES);
						assertThat(leaf.getData()).isEqualTo(List.of(target, link, proxy));
					});
					assertThat(target.eGet(link, false)).isSameAs(proxy);
					assertThat(events).isEmpty();
				}
			} else {
				assertThat(set.getResources()).containsExactlyElementsOf(resourcesBefore);
			}
			assertThat(stage.targets()).noneMatch(resource -> resource.getURI().equals(uri));
		};
		try (var migrator = fixture.migrator) {
			copyRule(migrator, () -> {
				var target = fixture.stages.getFirst().objects().get(fixture.first);
				var set = target.eResource().getResourceSet();
				var pkg = target.eClass().getEPackage();
				set.getPackageRegistry().put(pkg.getNsURI(), pkg);
				recordReads(set, reads);
				target.eSet(link, proxy);
				target.eAdapters().add(new AdapterImpl() {
					@Override public void notifyChanged(Notification notification) {
						events.add(notification.getEventType());
					}
				});
			});
			assertThat(reads).containsOnly(uri).isNotEmpty();
			migrator.copyModels();
			var finalRoot = fixture.stages.getLast().targets().getFirst().getContents().getFirst();
			assertThat(finalRoot.eGet(link, false)).isNull();
		}
		assertThat(fixture.first.eGet(fixture.link, false)).isSameAs(fixture.second);
	}

	private URI externalUri() throws IOException {
		var path = directory.resolve("external.xmi");
		Files.writeString(path,
			"<probe:Node xmlns:probe='urn:edelta:stage-probe' value='unselected'/>");
		return URI.createFileURI(path.toString());
	}

	private void recordReads(ResourceSet set, List<URI> reads) {
		set.setURIConverter(new ExtensibleURIConverterImpl() {
			@Override public InputStream createInputStream(URI input, Map<?, ?> options)
					throws IOException {
				reads.add(input);
				return super.createInputStream(input, options);
			}
		});
	}
}
