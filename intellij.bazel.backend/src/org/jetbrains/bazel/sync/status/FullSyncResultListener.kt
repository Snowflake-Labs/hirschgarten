// Snowflake-owned file: sync metrics topic consumed by the Snowjet plugin.
package org.jetbrains.bazel.sync.status

import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import org.jetbrains.bazel.sync.ProjectSyncCompletionResult
import org.jetbrains.bazel.sync.ProjectSyncOutcome
import org.jetbrains.bazel.sync.ProjectSyncScope
import org.jetbrains.bazel.sync.task.SyncPhase
import java.util.concurrent.CancellationException

/**
 * Published once per sync task run of [org.jetbrains.bazel.sync.task.ProjectSyncTask], right after
 * [SyncStatusService.finishSync]. A phased full sync runs two tasks and publishes twice: `first_phase`, then `full`.
 * A sync that never starts (already in progress, untrusted project) publishes nothing.
 *
 * Carries more than [SyncStatusListener], which only says whether the sync was cancelled.
 *
 * @property result `success`, `partial_success`, `failure` (the sync resolved nothing, or was aborted),
 *   `error` (the sync threw), or `cancelled`.
 * @property scope `first_phase` (the query phase of a phased full sync), `full` ([ProjectSyncScope.Full]),
 *   or `partial` ([ProjectSyncScope.Targets] and [ProjectSyncScope.Files]). It is the requested scope: a files
 *   sync that the sync promotes to a full sync is still `partial`.
 * @property buildProject whether the sync ran `bazel build`.
 * @property durationMs wall time of the sync task, from the start of the sync status to its end.
 */
data class FullSyncResult(
  val result: String,
  val scope: String,
  val buildProject: Boolean,
  val durationMs: Long,
)

interface FullSyncResultListener {
  fun onResult(result: FullSyncResult)

  companion object {
    @JvmField
    val TOPIC: Topic<FullSyncResultListener> = Topic(FullSyncResultListener::class.java)
  }
}

internal object FullSyncResultValues {
  const val SUCCESS: String = "success"
  const val PARTIAL_SUCCESS: String = "partial_success"
  const val FAILURE: String = "failure"
  const val ERROR: String = "error"
  const val CANCELLED: String = "cancelled"

  const val SCOPE_FIRST_PHASE: String = "first_phase"
  const val SCOPE_FULL: String = "full"
  const val SCOPE_PARTIAL: String = "partial"
}

/** Returns the `result` label, or null when the sync did not run and nothing should be published. */
internal fun ProjectSyncOutcome.toFullSyncResultLabel(): String? =
  when (completionResult) {
    ProjectSyncCompletionResult.SUCCESS -> FullSyncResultValues.SUCCESS
    ProjectSyncCompletionResult.PARTIAL_SUCCESS -> FullSyncResultValues.PARTIAL_SUCCESS
    // 261 reported a thrown exception as "error" and a clean run without targets as "failure"
    ProjectSyncCompletionResult.FAILURE ->
      if (failureCause != null && failureCause !is CancellationException) FullSyncResultValues.ERROR
      else FullSyncResultValues.FAILURE
    ProjectSyncCompletionResult.CANCELLED -> FullSyncResultValues.CANCELLED
    ProjectSyncCompletionResult.SKIPPED -> null
  }

/** The same split as the FUS sync phase in [org.jetbrains.bazel.fus.BazelSyncCollector]. */
internal fun fullSyncScopeLabel(scope: ProjectSyncScope, phase: SyncPhase): String =
  when {
    phase == SyncPhase.FIRST -> FullSyncResultValues.SCOPE_FIRST_PHASE
    scope is ProjectSyncScope.Full -> FullSyncResultValues.SCOPE_FULL
    else -> FullSyncResultValues.SCOPE_PARTIAL
  }

/** Publishes the result to [FullSyncResultListener.TOPIC]. A failing subscriber is logged and never fails the sync. */
internal fun publishFullSyncResult(
  project: Project,
  scope: ProjectSyncScope,
  phase: SyncPhase,
  buildProject: Boolean,
  outcome: ProjectSyncOutcome,
  syncStartNanos: Long,
) {
  runCatching {
    val result = outcome.toFullSyncResultLabel() ?: return
    val fullSyncResult = FullSyncResult(
      result = result,
      scope = fullSyncScopeLabel(scope, phase),
      buildProject = buildProject,
      durationMs = (System.nanoTime() - syncStartNanos) / 1_000_000,
    )
    if (project.isDisposed) return
    project.messageBus.syncPublisher(FullSyncResultListener.TOPIC).onResult(fullSyncResult)
  }.getOrHandleException { log.error("Failed to publish the full sync result", it) }
}

private val log = logger<FullSyncResultListener>()
