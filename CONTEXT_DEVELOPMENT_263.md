# Context for Next Task

> **Maintenance tip**: Keep this file updated as you make progress: update the tip commit hash,
> move completed work into "Recently Completed", and revise "Pending". This file is the primary
> handoff document between sessions. Only write a "Next step" when something is actionable *after*
> a PR merges.

## Current State (as of 2026-12-01)

### Working Branch
`development-263`, based on JetBrains `263` @ `c3adcccde` (2026-11-30). PRs are filed against
`development-263`.

### How this branch was made
This branch was **not** produced by rebasing `development-261` commit by commit. Upstream moved 1,439
commits between the 261 fork point and `263`. It deleted the layers most fork commits patched:
`TargetUtils`, `TargetsCacheStorage`, `Serialization.kt`, `TargetPersistenceLayerSyncHook`,
`CollectProjectDetailsTask`, `PythonProjectSync`, and the old mapper's
module/library split. Vanilla 263 already works for us functionally, so only the **performance
optimizations** were carried over, each re-applied to the 263 design. Functional fork features were
intentionally left out (see "Not ported" below).

### Fork commits on this branch
| Commit | What | Replaces 261 work |
|---|---|---|
| Fix open-source Bazel build | repin `maven_install.json` (stale upstream signature); `versions.bzl` → 263, `2026.3.3-sf1` | build fixes |
| Drop java_incremental_library shards | filter `shard`-tagged targets in `AspectBazelProjectMapper.mapTargets` and `PhasedBazelProjectMapper` | 89b3515cf, 94dc00e85, 93692ad79, 56c4d4533 |
| Honor target_shard_size | `getTargetShardSize` returns the user's value; upstream's `MAX_TARGET_SHARD_SIZE` stays for `batchPackagesOfOneRepository` | 7d117b03e |
| Prune SDK jars in pluginTests deps | two jars no longer in SDK 263.8311.4 | — |
| Inherit the project SDK | `InheritedSdkDependency` for modules on the default JDK; project SDK set after `addJdkIfNeeded`; `cleanUpInvalidJdks` no longer clears it | 9026aed27, d1183a25d, ea6ddf3c7 |
| Resolve JVM wrapper JDK home | `JvmWrapperJdkHomeResolver`, called from `JdkResolver.resolve()` | a4d018f77, 5912181d7, ea6ddf3c7 (symlink) |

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

### Not ported (functional fork features; vanilla 263 covers or we chose to drop)
Snowjet integration (`BazelFileEventSubmitter` EP, `ExternalCreate`, sync metrics topics),
`AddFileToModuleAction`/`ModuleAssignmentUtils`, testlib remapping and test-source marking,
the Python fallback module and `non_bazel_python_directories`, `ImportRunConfigurationsSyncHook`
extensions, the `BaseRunnerAction` rerun fix, JVM test `--nocache_test_results`, `DebugHelper`, and
nested `profiles_settings.xml` (#43). If Snowjet needs its EP on 263, it has to be re-designed against
`BazelFileEventProcessor`.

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
- `//pluginTests:pluginTests_test` does not compile against the open-source SDK upstream:
  `StarlarkLexerPropertyTest` lacks jetCheck, `GoUtil` and the `redcodes/Go*Test` files lack Go
  inspections, and `BazelCreateJavaClassActionAvailabilityOverrideTest` also fails. Move those files
  aside locally to run the rest. Select tests with
  `--test_env=JB_TEST_FILTER="<fq.Class>;<fq.Class>"`, not `--test_filter`.
- JUnit 5 skips `@Test` functions that return a value. Write `fun \`x\`(): Unit = timeoutRunBlocking { … }`.

### Repo Context
- Snowflake fork of the JetBrains Bazel IntelliJ plugin (`hirschgarten`): `github.com/Snowflake-Labs/hirschgarten`
- Upstream remote: `github.com/JetBrains/hirschgarten`, branch `263`
- Snowflake-owned files on this branch: `sync/workspace/mapper/JavaIncrementalLibraryShards.kt`,
  `java/intellij.bazel.java.sync/src/workspace/importer/JvmWrapperJdkHomeResolver.kt`. Edits to upstream
  files are marked with `Snowflake:` comments.
