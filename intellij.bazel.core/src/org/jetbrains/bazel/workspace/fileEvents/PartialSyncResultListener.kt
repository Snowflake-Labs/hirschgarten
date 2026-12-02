// Snowflake-owned file: sync metrics topic consumed by the Snowjet plugin.
package org.jetbrains.bazel.workspace.fileEvents

import com.intellij.util.messages.Topic

/**
 * Published once per batch of file events that [BazelFileEventProcessor] processes, after the workspace model
 * update or after the decision not to update it. A batch can join events from several VFS refreshes and from
 * [org.jetbrains.bazel.workspace.AssignFileToModuleFileEventSubmitter], so one user action is not one result.
 *
 * @property outcome one of the `OUTCOME_*` values of [PartialSyncMetricsHolder]. Consumers should treat it as an
 *   opaque label, new values can appear.
 * @property trigger `auto` for every result this plugin publishes. `manual` was the 261 "Add file to module" action,
 *   which 263 does not have.
 * @property opCounts the number of events per kind in the batch, for example `create`, `externalCreate`, `delete`.
 * @property batchSize the number of events in the batch.
 * @property totalMs wall time of the batch, including the wait for the processing job.
 * @property targetQueryMs time of the Bazel query for the files that the BUILD file evaluation did not resolve, or
 *   null when no query ran.
 * @property unsyncedTargetFetchMs always null on 263: file event processing no longer fetches targets that are not
 *   synced yet. For a submitted file in no module it starts a partial sync instead (outcome `partial_sync_triggered`)
 *   and does not wait for it; that sync publishes a [org.jetbrains.bazel.sync.status.FullSyncResult] with the
 *   `partial` scope and its duration. A VFS-created file of an unsynced target stays unassigned until the user runs
 *   "Sync Bazel changes".
 */
data class PartialSyncResult(
  val outcome: String,
  val trigger: String = "auto",
  val opCounts: Map<String, Int> = emptyMap(),
  val batchSize: Int = 0,
  val totalMs: Long? = null,
  val targetQueryMs: Long? = null,
  val unsyncedTargetFetchMs: Long? = null,
)

interface PartialSyncResultListener {
  fun onResult(result: PartialSyncResult)

  companion object {
    @JvmField
    val TOPIC: Topic<PartialSyncResultListener> = Topic(PartialSyncResultListener::class.java)
  }
}
