# Running SWTBot tests

Run these commands from the repository root with Java 25. SWTBot needs a
graphical display to interact with the Eclipse workbench. On Linux, Picto also
needs the native SWT browser runtime. On Ubuntu, install
`libwebkit2gtk-4.1-0`.

Use `local-swtbot-test` for routine development. It runs the suite in Tycho's
UI harness and saves time by skipping IDE product materialization and archiving.
Use `test-ide` for [packaged-product verification](#verify-the-packaged-product).

## Use your desktop session

Run this in a terminal on your desktop and leave the mouse and keyboard free
while SWTBot uses the workbench.

```sh
./mvnw -B -f edelta.parent/pom.xml verify -Plocal-swtbot-test \
  -pl :edelta.swtbot.tests -am \
  -Dtycho.localArtifacts=ignore -Djgit.dirtyWorkingTree=ignore
```

## Run without opening desktop windows on Linux

With `xvfb-run`, Openbox, `xprop`, and `dbus-run-session` available, run
the following from your terminal. Xvfb uses a private display and Openbox
manages the test windows inside it. The shell checks that the window manager
is ready before running Maven and stops it when Maven exits.

```sh
env -u WAYLAND_DISPLAY -u XDG_SESSION_TYPE GDK_BACKEND=x11 \
  xvfb-run -a -s '-screen 0 1920x1080x24' dbus-run-session -- bash -s <<'BASH'
set -eu
openbox &
wm_pid=$!
trap 'kill "$wm_pid" 2>/dev/null || true' EXIT

for attempt in {1..20}; do
  if xprop -root _NET_SUPPORTING_WM_CHECK | grep -q 'window id'; then
    ./mvnw -B -f edelta.parent/pom.xml verify -Plocal-swtbot-test \
      -pl :edelta.swtbot.tests -am \
      -Dtycho.localArtifacts=ignore -Djgit.dirtyWorkingTree=ignore
    exit
  fi
  kill -0 "$wm_pid"
  sleep 0.25
done

echo 'Openbox did not become ready on the Xvfb display.' >&2
exit 1
BASH
```

## Watch the tests in a Xephyr window on Linux

SWTBot runs on Xephyr without a window manager. Start
Xephyr in a terminal in your graphical session. Use a free display number
and keep this terminal running.

```sh
Xephyr :50 -screen 1600x1000 -nolisten tcp
```

In a second terminal at the repository root, run Maven on that display:

```sh
env -u WAYLAND_DISPLAY -u XDG_SESSION_TYPE DISPLAY=:50 GDK_BACKEND=x11 \
  dbus-run-session -- ./mvnw -B -f edelta.parent/pom.xml verify -Plocal-swtbot-test \
    -pl :edelta.swtbot.tests -am \
    -Dtycho.localArtifacts=ignore -Djgit.dirtyWorkingTree=ignore
```

When Maven finishes, press Ctrl+C in the first terminal to stop Xephyr.

### Add Openbox to Xephyr

If workbench windows have focus or activation problems in your environment,
start Xephyr as above, then use this command in the second terminal to start
Openbox before Maven:

```sh
env -u WAYLAND_DISPLAY -u XDG_SESSION_TYPE DISPLAY=:50 GDK_BACKEND=x11 \
  dbus-run-session -- bash -s <<'BASH'
set -eu
openbox &
wm_pid=$!
trap 'kill "$wm_pid" 2>/dev/null || true' EXIT

for attempt in {1..20}; do
  if xprop -root _NET_SUPPORTING_WM_CHECK | grep -q 'window id'; then
    ./mvnw -B -f edelta.parent/pom.xml verify -Plocal-swtbot-test \
      -pl :edelta.swtbot.tests -am \
      -Dtycho.localArtifacts=ignore -Djgit.dirtyWorkingTree=ignore
    exit
  fi
  kill -0 "$wm_pid"
  sleep 0.25
done

echo 'Openbox did not become ready on the Xephyr display.' >&2
exit 1
BASH
```

When Maven finishes, press Ctrl+C in the first terminal to stop Xephyr.

## Verify the packaged product

CI uses `test-ide` to build the product archives and run SWTBot against the
archive for the host platform in the same Maven reactor. Use this profile
locally to reproduce packaged-product failures from CI or to verify changes
that affect the shipped IDE. See [full integration and release verification](../DEVELOPMENT.md#full-integration-and-release-verification)
for the changes that call for this check.

After a platform upgrade, move the existing
`edelta.parent/edelta.swtbot.tests/target/` aside before the run so the test
installation starts with a fresh product.

```sh
./mvnw -B -f edelta.parent/pom.xml verify -Ptest-ide \
  -pl :edelta.swtbot.tests -am \
  -Dtycho.localArtifacts=ignore -Djgit.dirtyWorkingTree=ignore
```

To use Xvfb or Xephyr for this check, replace `-Plocal-swtbot-test` with
`-Ptest-ide` in the corresponding command above.

## Find the results

- JUnit reports: `edelta.parent/edelta.swtbot.tests/target/surefire-reports/`
- Eclipse workbench log: `edelta.parent/edelta.swtbot.tests/target/work/data/.metadata/.log`
- Failure screenshots: `edelta.parent/edelta.swtbot.tests/screenshots/`
