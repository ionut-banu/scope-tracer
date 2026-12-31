# Contributing to scope-tracer

Thanks for your interest in contributing. This document covers the workflow,
build commands, and coding conventions for the project.

## Prerequisites

| Tool  | Version                         |
| ----- | ------------------------------- |
| Java  | 27+ (with `--enable-preview`)   |
| Maven | 3.9+                            |

Both are enforced by `maven-enforcer-plugin`.

## Building and testing

Run the full build, tests, coverage, and style checks:

```bash
mvn -q verify
```

This compiles the Maven modules, runs the unit tests and the agent integration
tests (the last count is in `_docs/spec.md` §4), produces Jacoco coverage reports under
`scope-tracer-*/target/site/jacoco/`, and runs SpotBugs static analysis.

### Single-module commands

```bash
# Build/test a single module plus what it depends on
mvn -pl scope-tracer-analyzer -am -q verify

# Run a single test
mvn -pl scope-tracer-core -am -Dtest=TracedScopeTest#myMethod -Dsurefire.failIfNoSpecifiedTests=false test
```

> Never run `mvn -pl <module>` without `-am`. `-am` builds the sibling modules from
> the same reactor. Without it Maven takes them from `~/.m2`, which every checkout and
> worktree on the machine shares, so the tests pass or fail against someone else's
> bytecode. Always run the full `mvn -q verify` before you push, and after changes to
> `scope-tracer-core` or anything that spans modules.

### The gallery

`docs/gallery/` and `docs/example/order-processing-report.html` are generated reports, not
hand-written ones. **If you change what a report looks like (`RunPage`, `RunWords`, `CauseDiagram`,
`RunTimeline`, `OverviewPage`, `OverviewWords`, `ShapeDiagram`, `DurationHistogram`, `RunSelection`,
`HtmlRenderer`, `ScopeTables`, which writes the tables, or the styles and script beside them,
`ReportStyles`, `RunStyles` and `ReportScript`), a gallery scenario (`GalleryScenarios`,
`OrderProcessingDemo`, `ManyRunsDemo`) or the page text in `GalleryCatalog`, regenerate the
gallery and commit the result:**

```bash
# $JARS as in "Run a demo" under "Demos" in README.md
java --enable-preview -cp "$JARS" com.ionutbanu.scopetracer.demos.GalleryMain
```

After regenerating the gallery, run `.github/scripts/readme-image.sh` and commit the PNG and the
sidecar it writes (`docs/img/readme-report.png` and `.source`): the README's lead image is a
screenshot of `docs/gallery/reports/fail-fast.html`, and the sidecar holds two rows in
`sha256sum`'s format, the SHA-256 of the report it was shot from and of the PNG itself (hex is
compared in lower case). The script needs headless Chrome (`$CHROME`, or a Chrome or Chromium it
finds). CI runs `.github/scripts/readme-image.sh --check`, which needs no
Chrome and fails when the report changed and the image was not shot again, or when the PNG is
empty, truncated or edited.

CI runs the same command with `--check` after `mvn -q verify`, and fails the pull request when a
committed report no longer matches what the renderer and the JDK produce (it ignores times,
durations, thread names, JDK frames and the order of a run's steps, which differ from run to run).
It does not compare what is drawn, the diagrams, the clock and the chart of durations, or any digit,
so after a change to `CauseDiagram`, `RunTimeline`, `ShapeDiagram` or `DurationHistogram` nothing but you notices that the gallery is out of date. `mvn -q verify` itself runs
`GalleryTest`, which times nothing and checks the committed page, the snippets and the file sizes.

### JDK early-access build

`.github/workflows/jdk-ea.yml` runs the full build once a week on the newest Temurin JDK 28
early-access build, so a JDK change that breaks the agent's matchers shows up long before
JDK 28 is released. It uses the `jdk-ea` profile, which builds for the running JDK without
`--enable-preview` (on 28 `StructuredTaskScope` is final). To run it locally, point
`JAVA_HOME` at an EA build from [jdk.java.net/28](https://jdk.java.net/28/) or Adoptium's
`temurin28-binaries`:

```bash
JAVA_HOME=/path/to/jdk-28 mvn -B -Pjdk-ea verify
```

The profile refuses any JDK older than 28. On JDK 27 build without it.

The same workflow has a job that runs the stress profile on that build, to catch a change in how
the new JDK's JFR or virtual-thread scheduler behaves under load. The stress module needs the
agent fat-jar installed first:

```bash
JAVA_HOME=/path/to/jdk-28 mvn -q -DskipTests -Pjdk-ea install && JAVA_HOME=/path/to/jdk-28 mvn -q -Pjdk-ea -Pstress verify
```

The EA job is not a required check and never blocks a pull request. A red EA run is the
maintainer's to triage: GitHub mails the failure of a scheduled run to whoever last edited its
`cron` line, and the run's summary names the EA build. GitHub also disables scheduled workflows
in a public repository after 60 days without activity; re-enable it from the Actions tab if
that happens.

### The IntelliJ plugin

`scope-tracer-plugin/` is a separate Gradle build, outside the Maven reactor. It targets
IntelliJ IDEA 2026.3 and later, which runs on JBR 25. Gradle runs on JDK 21; both Gradle
modules compile with `--release 25` on a JDK 27 toolchain, which Gradle finds among the
installed JDKs (it does not download one). Build the jars it bundles first:

```bash
mvn -q -DskipTests package
cd scope-tracer-plugin && JAVA_HOME=/path/to/jdk-21 ./gradlew build
./gradlew verifyPlugin   # Plugin Verifier against 2026.3 and the newest 263+ build
./gradlew buildPlugin    # the installable zip
```

`TimelineClickBrowserTest` (in `:model`, so part of `build`) loads committed gallery reports and the example report in headless Chrome and checks what the injected `TaskClick.script` sends for clicks and for Enter on a box (#235). `OpenRunBrowserTest` does the same for the script that opens a run from "What to Look At" (#445). Both find Chrome through `$CHROME`, or `google-chrome` / `chromium` on the `PATH`; without one they are skipped on your machine, and they fail when the `CI` environment variable is set (GitHub's `ubuntu-latest` has Chrome). They read the reports in place, so regenerating one reruns them.

The installable zip is `scope-tracer-plugin/build/distributions/scope-tracer-plugin-<version>.zip`, made by `buildPlugin`; `build` does not rebuild it. To try a change by hand, run `buildPlugin` and install that zip (Settings, Plugins, Install Plugin from Disk). The file name carries the version, so zips from older versions stay in `build/distributions/` and `*.zip` matches all of them. To be sure the zip is fresh, run `./gradlew clean buildPlugin` (or delete `build/distributions/*.zip` first), or take the one with the newest modification time.

`build` and `buildPlugin` also run `checkClassFileVersions`, which fails when a plugin class is newer than the lowest supported IDE's JBR can load (`pluginMaxClassJava` in `gradle.properties`).

The Plugin Verifier also runs on every pull request that touches `scope-tracer-plugin/` (the "Plugin Verifier" workflow, `plugin-verifier.yml`), on pushes to `main` and weekly. It is advisory, not a required check. Its second IDE is the newest 263+ build, EAP included, resolved when the job runs, so a run can turn red with no commit of ours: read the compatibility problem it names, and if it is a new EAP, it is a finding about the plugin, not about your change. A run that fails in the Gradle step with a network or HTTP error is a download failure: re-run the job, do not debug it (there is no retry loop).

Two `verifyPlugin` runs on one machine (two worktrees) share `~/.pluginVerifier`, and one can crash with `DirectoryNotEmptyException` or `NoSuchFileException` while the other downloads or extracts plugins. Run one at a time; after such a crash, `rm -rf ~/.pluginVerifier/extracted-plugins` (and `~/.pluginVerifier/loaded-plugins` if it keeps failing) and run again.

### Formatting

The project uses Spotless with google-java-format and sortPom; the
google-java-format version is `google.java.format.version` in the
parent `pom.xml`. CI fails on style violations.

```bash
# Auto-fix formatting across the Maven modules
mvn spotless:apply

# Single module (does not touch sibling poms)
mvn -pl scope-tracer-core -am spotless:apply

# The IntelliJ plugin's Java sources (mvn spotless:apply does not reach them)
cd scope-tracer-plugin && ./gradlew spotlessApply
```

The plugin is a separate Gradle build, so `mvn spotless:apply` does not
format it. Its build runs Spotless with the same google-java-format
version, read from the parent POM, and `./gradlew build` fails on a
violation.

## Coding conventions

- **No Lombok.** Use records, sealed types, and pattern matching.
- **Public APIs in `core` require Javadoc with a usage example.**
- **Tests:** JUnit 5 + AssertJ. Use Awaitility for time-based waits.
- **Never use `Thread.sleep` outside the demos module.**
- **Logging:** SLF4J only — except in `scope-tracer-agent`, which uses the
  internal `AgentLog` class. The agent runs on the bootstrap classloader;
  bundling an SLF4J binding there would collide with the host application's
  logging. CLI entry points (`AnalyzerMain`) may use `System.out`/`System.err`
  for human-facing output. No `System.out.println` anywhere else outside demos.
- **No deprecated thread APIs** (`Thread.stop`, `Thread.suspend`, etc.).
- **New dependencies go in the parent `<dependencyManagement>` first**;
  modules declare `<groupId>/<artifactId>` without `<version>`.
- **Never disable or `@Disabled` a failing test** to make the build green.
  Fix the root cause.

### JFR events

If you add a new JFR event:

1. Add the event class under `scope-tracer-core/src/main/java/com/ionutbanu/scopetracer/core/events/`,
   extending `jdk.jfr.Event` and implementing the sealed `TracedScopeEvent`
   interface.
2. Update [docs/jfr-events.md](docs/jfr-events.md) — add a row to the
   "Event catalog" table, and if a new field is introduced, add a row to the
   "Common fields" table as well.
3. Extend the analyzer's `JfrParser` exhaustive switch over event types.

## Pull request workflow

1. Fork the repository and create a feature branch from `main`.
2. Make your changes. Keep commits focused and self-contained.
3. Run `mvn -q verify` locally and ensure it is green.
4. Run `mvn spotless:apply` to auto-fix formatting before committing (and
   `./gradlew spotlessApply` in `scope-tracer-plugin/` for a plugin change).
5. Open a PR against `main`. CI must pass: build, tests, Spotless, Jacoco, and
   SpotBugs.
6. Add an entry to [CHANGELOG.md](CHANGELOG.md) under `## [Unreleased]`.

For non-trivial changes that touch more than one module, please open an issue
first to discuss the approach.

## Releasing

Releases are published to Maven Central by the `.github/workflows/release.yml`
workflow, triggered when a `v*.*.*` tag is pushed. The same tag publishes the IntelliJ plugin:
its signed zip goes on the GitHub Release and, once switched on, to the JetBrains Marketplace.

### Prerequisites (one-time, maintainer only)

Full step-by-step instructions are in [docs/maven-central-setup.md](docs/maven-central-setup.md).
Summary of what must be in place before the first release:

- `com.ionutbanu` namespace verified on the [Sonatype Central Portal](https://central.sonatype.com/) via DNS TXT on `ionutbanu.com`.
- GPG signing key generated; public key published to `keys.openpgp.org`.
- Four repository secrets configured under Settings → Secrets and variables → Actions:
  `CENTRAL_USERNAME`, `CENTRAL_TOKEN`, `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE`.

For the IntelliJ plugin, full instructions are in
[docs/jetbrains-marketplace-setup.md](docs/jetbrains-marketplace-setup.md):

- A JetBrains Account with the Marketplace Developer Agreement accepted and a vendor profile.
- Four more repository secrets: `JETBRAINS_CERTIFICATE_CHAIN`, `JETBRAINS_PRIVATE_KEY` and
  `JETBRAINS_PRIVATE_KEY_PASSWORD` (a self-signed signing key and certificate, the first two
  Base64-encoded), and `JETBRAINS_MARKETPLACE_TOKEN` (a Marketplace personal access token).
  Without the three signing secrets every release's `publish-plugin` job fails, naming them;
  Maven Central and the GitHub Release are already done by then.
- After the first, manual Marketplace upload (#198), the repository variable (not a secret)
  `PLUGIN_MARKETPLACE_PUBLISH` set to `true`. Until then each release attaches the signed zip
  to the GitHub Release and skips the Marketplace upload with a notice.

### Cutting a release

In the commands, `X.Y.Z` is the release version and `X.Y+1.0-SNAPSHOT` the next development
version (for example 0.3.0 and 0.4.0-SNAPSHOT).

```bash
# 1. Bump from SNAPSHOT to release version on a branch off main
VERSION=X.Y.Z
git checkout -b release/$VERSION
mvn versions:set -DnewVersion=$VERSION -DgenerateBackupPoms=false
# (this also sets the IntelliJ plugin's version: it is read from the parent POM, so there is
#  nothing to bump in scope-tracer-plugin/)

# 2. Update the four things that go stale (see below), then check them
.github/scripts/check-release-docs.sh $VERSION
mvn -q verify
git commit -am "release: $VERSION"

# 3. Tag and push (the tag triggers the release workflow: Maven Central, the GitHub Release,
#    then the signed plugin zip on that release and, when PLUGIN_MARKETPLACE_PUBLISH is true,
#    on the JetBrains Marketplace. The Marketplace reviews each version before users see it,
#    normally within two business days, so the plugin update reaches users a few days later.)
git tag v$VERSION
git push origin release/$VERSION v$VERSION

# 4. Open the release PR and merge it with "Create a merge commit", not rebase or squash:
#    both rewrite the commit, and the tag must point at a commit on main
#    (check afterwards: git merge-base --is-ancestor vX.Y.Z origin/main)
#    Merge only after the GitHub Release exists: merging publishes the landing page, whose
#    download links point at that release and 404 until it does

# 4b. After the GitHub Release exists, run the tagged README's quick start in an empty directory
#     and open trial.html: the tagged README is the one people read, and its X.Y.Z URLs only
#     resolve once the release is published. Copy the first block of the quick start
#     (https://github.com/ionut-banu/scope-tracer/blob/vX.Y.Z/README.md) into a new directory
#     outside any git tree and run it as written.

# 5. Bump to next SNAPSHOT on main
git checkout main && git pull
mvn versions:set -DnewVersion=X.Y+1.0-SNAPSHOT -DgenerateBackupPoms=false
git commit -am "chore: bump to X.Y+1.0-SNAPSHOT"
git push
```

Step 2 is what keeps a release from shipping stale text. Before the release commit:

1. Set the `<version>` in the README's quick-start dependency snippet, and any jar name
   (`scope-tracer-core-X.Y.Z.jar`) or `releases/download/vX.Y.Z` URL, to the release version.
   Do the same in `docs/index.html`: its jar names and `releases/download/vX.Y.Z` download
   URLs are literal versions, never a shell variable.
2. Set the version in `jbang-catalog.json` (the analyzer's `releases/download/vX.Y.Z` URL and
   jar name) and in `scope-tracer-demos/jbang/ScopeTracerDemo.java` (its
   `//DEPS com.ionutbanu:scope-tracer-agent:X.Y.Z:agent` line) to the release version. Both are
   literal versions, never a placeholder, `RELEASE` or a bare `group:artifact`: JBang reads
   them from `main`, so they change only in the release commit.
3. Update the "Released:" lines in `_docs/spec.md` §5 (the release and its date, and what
   `main` is now).
4. Rename `[Unreleased]` in `CHANGELOG.md` to `[X.Y.Z]` with today's date, and regenerate its
   `### Dependencies` list from the last tag, for example
   `git diff vPREVIOUS..HEAD -U0 -- pom.xml '*/pom.xml' .github/workflows scope-tracer-plugin/gradle.properties scope-tracer-plugin/build.gradle.kts scope-tracer-plugin/model/build.gradle.kts`
   (`vPREVIOUS` is the previous release tag). List each dependency or plugin whose
   version differs as "old → new", final values only. The release workflow builds the GitHub
   Release body from this section, so a dependency missing here is missing from the release notes.

`.github/scripts/check-release-docs.sh` checks the first three and the CHANGELOG heading and
link of the fourth. It reads `README.md`, `CONTRIBUTING.md`, `docs/*.md`, `docs/index.html`,
`jbang-catalog.json` and `scope-tracer-demos/jbang/ScopeTracerDemo.java` (all but `docs/*.md`
are required) and fails on:

- any scope-tracer `<version>`, jar name, `group:artifact:version` coordinate or
  `releases/download/vX.Y.Z` URL that is not the release version;
- in the two JBang files, a scope-tracer coordinate with no literal `X.Y.Z`, any
  `releases/latest` URL, a catalog that names no pinned scope-tracer artifact itself, and a demo
  source without its `//DEPS com.ionutbanu:scope-tracer-agent:X.Y.Z:agent` line;
- a README with no dependency snippet, a landing page that names no `releases/download/vX.Y.Z`
  URL (HTML comments are ignored for both: a snippet or URL a reader cannot see does not count;
  a stale version inside a comment still fails), a README quick start block (the first bash
  fence under `## Quick start`) or a landing page trial block (the first `<pre>`) without the
  agent's `-javaagent:scope-tracer-agent-X.Y.Z-agent.jar=record` command, and two blocks that
  are not equal once the page's entities are decoded;
- a missing `## [X.Y.Z] - date` heading or `[X.Y.Z]:` link in `CHANGELOG.md`, and a spec §5
  `Released:` line that does not list `X.Y.Z (`.

It prints every problem as a GitHub annotation, then exits 1. It does not read `pom.xml` (the
source of truth), the CHANGELOG bodies, `_docs/decisions.md`, test fixtures or any `*.java`
other than the JBang demo source, and it does not check the README's JDK prose or the §4 test
counts. The version is `X.Y.Z` only: a tag with a qualifier such as `v0.4.0-rc1` matches the
`v*.*.*` trigger, but the script exits 2 on it and the release stops. There has never been one;
supporting it is a later decision. `.github/scripts/check-release-docs-test.sh` is its self-test
and runs in CI.

The workflow's `check` job validates that the tag matches the pom version, runs
`check-release-docs.sh` against the tag's docs, then builds the tag's Central bundle with
`mvn -P release deploy -DskipUpload=true` (no credentials, no signing key) and runs
`.github/scripts/check-release-bundle.sh` on it. That script fails when the bundle holds any
artifact but the parent POM, core, analyzer and agent, lacks one of them, or lacks a pom, jar,
sources jar, javadoc jar, `-agent` jar (agent) or `-executable` jar (analyzer) of one; the demos and the
stress tests opt out with `skipPublishing`. `.github/scripts/check-release-bundle-test.sh` is its
self-test and runs in CI. The `publish` job needs it, so nothing reaches
Central when either fails. `publish` then runs the full `mvn -P release deploy`, waits for
Central to confirm publication, then creates
a draft GitHub Release using the matching CHANGELOG section as the body. GitHub Releases are
immutable once published, so the release stays a draft until the last job, `publish-release`,
publishes it, after `publish-plugin` has attached the signed plugin zip (#330).

The `check` job also builds the tag's IntelliJ plugin, with no secret: Temurin 21 (for Gradle)
and 27, then `./gradlew buildPlugin verifyPluginStructure verifyPlugin` in the tag's
`scope-tracer-plugin/` (the Plugin Verifier against the IDEs `pluginVerification` names), then
`.github/scripts/check-plugin-zip.sh` from the dispatched ref on the zip. That script fails
unless the zip's `plugin.xml` has the plugin's id, the tag's version, the `since-build` of the
tag's `gradle.properties`, non-empty change notes and `META-INF/pluginIcon.svg`, the zip holds
exactly one agent jar, named for the version and matching `agent/agent-jar-name.txt`, and its
`analyzer/analyzer.jar` is the same version; it refuses a SNAPSHOT version.
`.github/scripts/check-plugin-zip-test.sh` is its self-test and runs in CI. A tag **predates
plugin releases** when its tree has no `.github/scripts/check-plugin-zip.sh` (v0.6.0 and
earlier, whose plugin is version 0.1.0): `check` skips the plugin steps for it with a notice
instead of failing.

After `publish`, the `publish-plugin` job rebuilds the zip from the tag, signs it with
`signPlugin`, runs `verifyPluginSignature` and `check-plugin-zip.sh` on the signed zip, and
attaches it to the draft GitHub Release. Before building it runs
`.github/scripts/check-plugin-secrets.sh` (self-test `check-plugin-secrets-test.sh`, in CI),
which sees only whether each secret is set: it fails naming any missing signing secret, so no
unsigned zip is ever attached or uploaded, and it decides whether `publishPlugin` uploads the
signed zip to the Marketplace (only when `PLUGIN_MARKETPLACE_PUBLISH` is `true`, and then a
missing `JETBRAINS_MARKETPLACE_TOKEN` fails the job). A red `publish-plugin` leaves Maven
Central as it is and `publish-release` still publishes the GitHub Release, without the plugin
zip, which an immutable release can no longer take (as in v0.7.0); fix the cause and cut the
next patch release.

To run the checks on a real runner without publishing, dispatch the `Release` workflow from
`main` with `tag` set to `v0.3.0` (or any existing tag) and `check_only` ticked, or:

```bash
gh workflow run release.yml --ref main -f tag=v0.3.0 -f check_only=true
```

The `check` job runs `main`'s script against that tag's docs (and builds and checks the tag's
plugin, unless the tag predates plugin releases) and `publish` and `publish-plugin` are
skipped. A tag push always publishes. A tag older than this check can fail on its own stale docs; that is the
check working.

### Verifying a release locally

Before pushing the tag, dry-run the release profile end-to-end:

```bash
export MAVEN_GPG_PASSPHRASE='...'
mvn -P release verify
# Expect: sources jar, javadoc jar, and .asc signatures under each module's target/
```

To see the Central bundle without a credential, do it on a throwaway copy of the tree with a
non-SNAPSHOT version (a SNAPSHOT stages nothing), and a scratch local repository, because the
release profile installs into it:

```bash
mvn versions:set -DnewVersion=X.Y.Z -DgenerateBackupPoms=false   # in the copy, never committed
mvn -B -P release deploy -DskipTests -DskipITs -Dgpg.skip=true -DskipUpload=true \
  -Dmaven.repo.local=/tmp/scratch-m2
.github/scripts/check-release-bundle.sh target/central-publishing/central-bundle.zip
```

The plugin zip can be checked the same way, in that copy, without a key (signing is the
`publish-plugin` job's, on CI only; never ship a zip built on your machine):

```bash
mvn -q -DskipTests package -Dmaven.repo.local=/tmp/scratch-m2
(cd scope-tracer-plugin && ./gradlew buildPlugin verifyPluginStructure verifyPlugin)
.github/scripts/check-plugin-zip.sh scope-tracer-plugin/build/distributions/scope-tracer-plugin-X.Y.Z.zip X.Y.Z
```

To do a real staging publish without the auto-release flag, temporarily set
`<autoPublish>false</autoPublish>` in the parent pom's release profile, run
`mvn -P release deploy`, then approve in the Central Portal UI.

## License

This project is licensed under the [Apache License 2.0](LICENSE). By contributing,
you agree that your contributions will be licensed under the same terms (per
Apache 2.0 Section 5, contributions are inbound = outbound).
