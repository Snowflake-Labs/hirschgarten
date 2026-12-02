# Context for Next Task

> **Maintenance tip**: Keep this file updated as you make progress: update the tip commit hash,
> move completed work into "Recently Completed", and revise "Pending". This file is the primary
> handoff document between sessions. Only write a "Next step" when something is actionable *after*
> a PR merges.

## Current State (as of 2026-12-02)

### Working Branch
`development-263`, based on JetBrains `263` @ `c3adcccde` (2026-11-30). PRs are filed against
`development-263`.

### How this branch was made
This branch was **not** produced by rebasing `development-261` commit by commit. Upstream moved 1,439
commits between the 261 fork point and `263`. It deleted the layers most fork commits patched:
`TargetUtils`, `TargetsCacheStorage`, `Serialization.kt`, `TargetPersistenceLayerSyncHook`,
`CollectProjectDetailsTask`, `PythonProjectSync`, and the old mapper's
module/library split. Vanilla 263 already works for us functionally, so only the **performance
optimizations** were carried over at first, each re-applied to the 263 design. A second pass (2026-12-02)
ported the functional fork features that are still needed (Snowjet hooks, testlib, Python fallback
module, run-config tweaks). See "Not ported" for what was left out.

### Fork commits on this branch
| Commit | What | Replaces 261 work |
|---|---|---|
| Fix open-source Bazel build | repin `maven_install.json` (stale upstream signature); `versions.bzl` → 263, `2026.3.3-sf0` | build fixes |
| Drop java_incremental_library shards | filter `shard`-tagged targets in `AspectBazelProjectMapper.mapTargets` and `PhasedBazelProjectMapper` | 89b3515cf, 94dc00e85, 93692ad79, 56c4d4533 |
| Honor target_shard_size | `getTargetShardSize` returns the user's value, and it is a hard limit per batch as on 261: `batchPackagesOfOneRepository` still packs whole packages, but splits a package larger than `target_shard_size` at that size (upstream's fixed 10000 `MAX_TARGET_SHARD_SIZE` is gone) | 7d117b03e |
| Prune SDK jars in pluginTests deps | two jars no longer in SDK 263.8311.4 | — |
| Inherit the project SDK | `InheritedSdkDependency` for modules on the default JDK; project SDK set after `addJdkIfNeeded`; `cleanUpInvalidJdks` no longer clears it | 9026aed27, d1183a25d, ea6ddf3c7 |
| Resolve JVM wrapper JDK home | `JvmWrapperJdkHomeResolver`, called from `JdkResolver.resolve()` | a4d018f77, 5912181d7, ea6ddf3c7 (symlink) |
| Import shared run configs | `ShConfigurationType` path rewrite, every `blaze-user-flag`, before-run tasks (`SnowflakeRunConfigurationXml`) | 7d68a88de, 7dcd7e84c |
| Select the temporary run config | `BaseRunnerAction` sets `selectedConfiguration` so Rerun uses it | ad0568353 |
| Single-target JVM test flags | `--test_output=streamed --strategy=TestRunner=standalone --cache_test_results=no` unless set (`SingleTargetJvmTestFlags.kt`); 263's default is `--test_output=all` | f9a378ceb |
| Testlib → owning test | `ExecutableTargetsIndexBuilder` lists the no-source test first for testlib sources (gutters); new files evaluated to a test macro join its testlib; testlib roots are test roots; "add dependency" falls back to the macro call (`TestlibTargets.kt`) | 50e3961b4, cd7884ad4, f67ccb41b |
| `non_bazel_python_directories` | new section (`SnowflakeProjectViewSectionProvider`) → `NonBazelPythonDirectoriesSyncConfig` → fallback modules `<project>.python.<dir>` in `NonBazelPythonModules.kt` | 4847bbe89, 542d72909, 3351284e5, 48a843b40 |
| Snowjet: `FullSyncResult` | published once per sync run after `finishSync` (`sync/status/FullSyncResultListener.kt`) | 6af1f56ba |
| Snowjet: submitter + `PartialSyncResult` | `AssignFileToModuleFileEventSubmitter.submit` → `ExternalCreate` events in `BazelFileEventProcessor`; forced query for submitted files; one `PartialSyncResult` per batch (`PartialSyncMetrics.kt`) | c6d38723c, 18baa6588, b08bada74 (3), 6af1f56ba |
| Snowjet: auto-sync submitted files | submitted files still in no module start one `ProjectSyncScope.Files(build = false)` sync per batch (`ExternalFileSync.kt`) | a53d329e8 (for submitted files only) |

### Superseded by upstream 263 (checked, nothing to port)
- **Binary serializer / disabled TargetUtils save** (3f545920a, 088b3ab26): 263 has no JSON target
  cache. Targets live in a Kryo snapshot (`sync/workspace/persistence/mvstore/`). It is stored in the
  background with a 1 s debounce, uses shared string and ref tables, and `save()` returns immediately
  when the snapshot is already stored. Residual risk: every partial resync re-encodes *all* targets into
  a new generation (`PersistentWorkspaceSnapshotService.storeImpl`). If that ever shows up, check the
  `` `WorkspaceSnapshot` store time `` log line first.
- **Partial-sync cache merge / xxh3 mismatch** (b08bada74): partial resync merges into the previous
  snapshot (`SyncWorkspaceUpdater`), and file paths are hashed in one place.
- **Partial sync for new targets, batched RPCs, >5-file guard** (a53d329e8, 20e33fe44, d390b0847):
  `BazelFileEventProcessor` batches events every 250 ms and resolves owners by reading BUILD files
  in-process. The Bazel query on file events is off by default (registry key
  `bazel.query.on.file.events`); when on, it runs once per batch and can be cancelled. "Sync Bazel
  changes" runs a target-scoped partial sync. If we ever turn the query on, add a size guard at
  `invertedSourcesQuery`.
- **Right-click UI load** (72b9d3eb5): `CopyTargetIdAction.update()` runs off the UI thread and its
  lookup no longer blocks.
- **Most-common default JDK**: `JdkResolver` already picks the JDK by frequency and priority.
- **Partial-sync guard on `defaultJdkName`**: importers run on the merged full snapshot.

- **Nested `profiles_settings.xml`** (#43): 263 (371dc3a03) keeps the whole project store in the
  root `.idea` (or the project view's chosen directory) with no custom macros, so nested scheme
  files are read from there natively.

### Not ported
`AddFileToModuleAction`/`ModuleAssignmentUtils` (right-click "add file to module", including the
`manual` metrics trigger) and `DebugHelper`.

### Snowjet compatibility
- Same FQNs and properties as 261: `org.jetbrains.bazel.workspace.AssignFileToModuleFileEventSubmitter.submit`,
  `org.jetbrains.bazel.sync.status.FullSyncResultListener`/`FullSyncResult`,
  `org.jetbrains.bazel.workspace.fileEvents.PartialSyncResultListener`/`PartialSyncResult`.
- `FullSyncResultListener` lives in the `intellij.bazel.backend` content module and the others in
  `intellij.bazel.core`. If `<depends>org.jetbrains.bazel</depends>` does not expose them, Snowjet needs
  `<dependencies><module name="intellij.bazel.core"/><module name="intellij.bazel.backend"/></dependencies>`.
  Not verified.
- No longer produced: trigger `manual`, outcomes `query_ran_aspect` and `too_many_events`, and a
  non-null `unsyncedTargetFetchMs`. New outcomes: `sync_in_progress`, `cancelled`,
  `partial_sync_triggered`. A triggered sync reports its duration as a `FullSyncResult` with scope
  `partial`.
- `FullSyncResult.scope` is the *requested* scope: a Files sync promoted to full still says `partial`.

### JDK import: things to know
- 263 resolves **one** project JDK (`JdkResolver`): bootclasspath > runtime > toolchain, most frequent
  first. Both the module JDK name and the registered SDK come from that one path, so the 261
  alias-SDK workaround is gone.
- On Snowflake's toolchain the bootclasspath JDK (the real `remotejdk_NN`) normally wins, so the
  wrapper resolver is a fallback for when the runtime `java_home` (the `jvm_wrapper_runtime` script
  dir) is picked.
- The current `jvm_wrapper_template.sh` does `real_java="external/<jdk>/bin/java"` and then
  `exec "${real_java}"`. The 261 parser only matched literal `exec` lines, so on 261 it had been falling
  back to the `external/` scan.
- Inheritance is gated on `capabilities.supportSdkTable`; the LSP importer has no SDK table.
- `integrationTests/testData/workspaceModelApprovalData/*.json` still expect explicit `JavaSDK`
  dependencies. Those approval tests need real Bazel projects and were not run.

### Building and testing
- `bazel build //:plugin-bazel_zip` → `out/bazel-bin/plugin-bazel.zip`.
- The zip leaves out the `intellij.bazel.clion.*` modules, so `intellij.bazel.plugin/BUILD` strips them from
  `plugin.xml` (otherwise: "Fail to load plugin descriptor"). To smoke-test a zip, start the Bazel-downloaded
  IU SDK (`$(bazel info output_base)/external/+http_archive+intellij_ce_2026_3`) headless with
  `IDEA_JDK=<remotejdk25>` and the zip unpacked into `idea.plugins.path`, e.g. `bin/idea.sh format -allowDefaults <file>`,
  then look for `Loaded custom plugins: Bazel` in `idea.log`.
- `//pluginTests:pluginTests_test` does not compile against the open-source SDK upstream:
  `StarlarkLexerPropertyTest` lacks jetCheck, `GoUtil` and the `redcodes/Go*Test` files lack Go
  inspections, and `BazelCreateJavaClassActionAvailabilityOverrideTest` also fails. Move those files
  aside locally to run the rest. Select tests with
  `--test_env=JB_TEST_FILTER="<fq.Class>;<fq.Class>"`, not `--test_filter`.
- Tests that open an editor fail with "Fontconfig head is null" on hosts without fontconfig. Add
  `--test_env=LD_LIBRARY_PATH=<dir> --test_env=FONTCONFIG_FILE=<dir>/fonts.conf`, where `<dir>` (under
  `$HOME`; the sandbox hides `/tmp`) holds `libfontconfig`/`libfreetype` and their deps plus a
  `fonts.conf` pointing at a fonts dir. On the dev host: `/home/gguo/.cache/snowjet-fclib`, linking
  CLion's remote-dev `selfcontained/lib`.
- JUnit 5 skips `@Test` functions that return a value. Write `fun \`x\`(): Unit = timeoutRunBlocking { … }`.

### Repo Context
- Snowflake fork of the JetBrains Bazel IntelliJ plugin (`hirschgarten`): `github.com/Snowflake-Labs/hirschgarten`
- Upstream remote: `github.com/JetBrains/hirschgarten`, branch `263`
- Version: `INTELLIJ_BAZEL_VERSION` stays `<upstream>-sf0` until the first release to developers; bump the `sfN` suffix only from then on.
- Snowflake-owned files are named in the commit table above. Edits to upstream files are marked with
  `Snowflake:` comments.
