# Live model previews

When an Edelta program declares `testmodels`, the editor can show the models
after the program's metamodel changes and model-migration callbacks have run.
The preview is kept in memory; it does not save changes to the input XMI files
or generate Java.
Migration source models are [read-only at every stage](model-migration.md).
Source writes produce a validation error and prevent a successful preview.

## Declaring inputs

Place one optional `testmodels` block after the metamodel declarations:

```edelta
metamodel "PersonList"

testmodels {
    "models"
    "othermodels/My.xmi"
}

modifyEcore evolve epackage PersonList {
    // Metamodel changes and model migrations
}
```

Paths are resolved relative to the filesystem location of the Eclipse project
containing the Edelta file, not relative to the process working directory.
Paths must be project-relative; absolute paths and paths whose normalized
location escapes the project root are rejected. A quoted path can name an XMI
model file with any extension (or no extension), or a directory. `.xmi` is not
required: files are selected based on their XML/XMI content and imported
namespace URIs, not their filename extension. Directories are searched
recursively in lexical path order. Lightweight content inspection skips
unrelated non-XML and malformed files; recognizable malformed XMI and malformed
`.xmi` files are reported. Overlapping directory and file entries select a
file once, attributed to the first declared path that found it.

Only XMI resources whose namespaces match EPackages imported by the program
(including packages declared by `migrate`) are loaded. Both model-element roots
and `xmi:XMI` document roots containing model elements are supported. Matching
uses namespace URIs, not package names or filenames. Unrelated files are
ignored without an error. An empty XMI file has no model namespace and is
ignored in the same way. A file mixing imported and unknown model namespaces
is unsupported and reports an input error. Invalid, missing, unreadable,
malformed, or un-loadable explicitly declared inputs are reported on their
quoted path. A preview with an input failure is not published.

Resources selected together share a resource set, so references between
selected XMI files can resolve. Migration follows the usual EMF copying and
resolution behavior. The validation described below only checks the
selected graph. Relative `xsi:schemaLocation` values in XMI are supported when
their Ecore locations are available relative to the model file or the imported
package is already available.

## Viewing the result

The outline places modified EPackages under **Evolved metamodels** and the
preview resources under the sibling **Evolved test models** section. Ordinary
Edelta operations remain at the program level. Each section appears only when
it has content. EPackages retain their existing classes, features, property
rows, styling, and source links. Selecting the metamodel section itself goes
to the current program; selecting a nested Ecore node can still go to the
expression responsible for its change.

The outline toolbar has two independent check buttons with EPackage and model
file icons. Checking one expands its entire section, including nested children;
unchecking it collapses that section while leaving its heading visible. A
button is checked only when its section is fully expanded, including after
manual expansion or an editor refresh. A button is disabled when its section
is absent. Full expansion may take time for a large model.

The outline adds an **Evolved test models** section containing one in-memory
resource for each selected input. All roots remain in their original order.
The tree shows the final containment hierarchy and model-property rows.
Attributes and non-containment references appear as values; reference values
are not expanded as children.

Bold labels identify directly evidenced changes. The workbench's error color
marks final EMF errors whose exact model object is known. When the error also
identifies a feature, the outline colors that object's corresponding property
row if it is displayed. Object-only errors and errors on containment or
container features color just the directly affected object. A label can be
both bold and red.

The color does not propagate to ancestors, other instances, or referenced
objects. Intermediate findings and final warnings do not add red styling.
An error without a trustworthy object identity still appears in the editor.
A label without red can also mean validation was unavailable or the error
could not be located in the outline.

Selecting the section goes to the `testmodels` block; selecting a resource
goes to the quoted path that selected it.
An object with a renamed EClass can instead go to the expression responsible
for that rename. A property row can go to an expression responsible for a
visible change to its Ecore feature: its name, a reference's displayed bounds,
or an attribute's scalar/list shape.

A property row can also navigate to the last migration expression that
**changed that exact object's value for that exact feature**. The preview
compares each completed user migration stage with its read-only source after
references and post-copy work are finished. An equal value does not replace
an earlier changing expression: `hello → HELLO → HELLO` links to the first
change, while `hello → HELLO → hello` links to the restoring change. Different
instances of the same feature can lead to different expressions. An unchanged
property with no earlier change has no migration link.

A visible Ecore change takes priority over a value change when both have
trustworthy expressions. Moving a feature between classes without changing
its value does not itself establish a value migration. For non-containment
references, comparison uses only exact copied-object and EClass correspondence;
a copied reference to the same object is equal, and a reference to a different
known object is changed. Ambiguous or missing object/feature mappings, proxies,
unsupported reference shapes, and unordered collections produce no inferred
migration link. Containment relationships are represented by the tree and are
not compared as property values.

Expression links must have a clear source location in the current Edelta file.
A library refactoring links to the user's call when that call is identifiable.
When neither an applicable Ecore expression nor an exact value-changing
expression is trustworthy, selection uses the declaring `testmodels` path.
This also applies to unchanged properties, unknown correspondence, and objects
from a discarded preview. The outline does not open or edit the original XMI
file, keep a full change history, or synchronize editor selection back to
model objects.

The programmatic preview exposes one provenance lookup:
`EdeltaModelPreview.getMigrationExpression(EObject, EStructuralFeature)`.
It returns the last proven value-changing expression for a final preview
object/feature pair, or `null` when none is available. The preview owns these
tokens only until its derived state is discarded.

The outline shows the final state after all applicable migration callbacks.
If a migration or final copy fails, the preview reports an error on the
relevant transformation and withholds the partial result.

## Model validation

After a migration rule completes, the preview checks the current test models
against standard EMF constraints such as required features and multiplicity.
This runs after reference copying and any `postCopy` repair. Findings appear
as warnings on the enclosing `modelMigration` expression or library call,
with the enclosing operation or declaring input as a fallback. These warnings
describe the completed stage and stay visible if a later rule repairs the model.

The preview checks the final evolved models once more after the final copy and
source-model check succeed. This includes automatic migration without a
`modelMigration` block. Final EMF errors appear as editor errors and final EMF
warnings appear as warnings. Both leave the final model inspectable in the
outline. A persistent violation can appear in both phases because each message
describes a different point in the migration.

Final findings identify the input file and use an active source expression when
the preview has evidence about the affected property. A relevant bound change
takes precedence over a recorded migration that removed the required value.
When the evidence only locates an enclosing operation, the finding points there.
Otherwise it points to the declaring input. These locations describe relevant
edits and the messages describe the observed model state.

Validation supports ordinary dynamic EMF models with unambiguous attached
resources and references entirely within the selected graph, including links
between selected files. Proxies, external targets, ambiguous resources,
custom validators, and unsupported settings cause a phase-specific
validation-skipped warning. A recoverable validator failure also skips that
phase. The check inspects the full graph before running EMF validation and
leaves proxy references and external resources untouched.

Each completed stage and the final check add a graph inspection and an EMF
validation traversal. Cancellation is checked during inspection and around
each root. The final validation pass uses the interpreter's timeout setting.
A check already running on a large root can delay cancellation or timeout
reporting until EMF returns. Cancelled or timed-out final validation discards
its findings and the pending preview.

Preview requires at least one `modifyEcore` operation. Programs containing
only `migrate` declarations do not currently produce a model preview. Changes
to external XMI files do not trigger a workbench-wide preview refresh; edit or
reinstall the Edelta derived state to recompute it.
