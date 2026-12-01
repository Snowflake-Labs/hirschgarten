package org.jetbrains.bazel.sync.workspace.mapper

/**
 * Snowflake: `java_incremental_library` splits one library into an umbrella target (tagged `umbrella`)
 * plus N shard targets (tagged [SHARD_TAG]). Importing every shard as its own IntelliJ module bloats the
 * module list by hundreds of entries and leaves new files outside any source root.
 *
 * The umbrella exposes the full `srcs` and `deps` through IDE-only attributes, so dropping shards before they
 * enter the workspace snapshot is enough: the umbrella becomes a single module whose sources merge into a
 * directory source root, and dependency edges pointing at the dropped shards are discarded by the target graph.
 */
internal const val SHARD_TAG = "shard"

internal fun isJavaIncrementalLibraryShard(tags: Collection<String>): Boolean = SHARD_TAG in tags
