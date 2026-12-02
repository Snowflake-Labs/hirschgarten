// Snowflake-owned file: per-batch state that BazelFileEventProcessor carries for Snowflake features
// (external file submission and the PartialSyncResultListener metrics). Kept out of the upstream file to ease rebases.
package org.jetbrains.bazel.workspace.fileEvents

import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.Job
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import kotlin.coroutines.cancellation.CancellationException

/** The Snowflake state of one batch of file events. */
@ApiStatus.Internal
class SnowflakeFileEventBatch(events: List<SimplifiedFileEvent>) {
  /** Events of the files that [org.jetbrains.bazel.workspace.AssignFileToModuleFileEventSubmitter] submitted. */
  val externalEvents: List<SimplifiedFileEvent.ExternalCreate> = events.filterIsInstance<SimplifiedFileEvent.ExternalCreate>()

  /** Files that [org.jetbrains.bazel.workspace.AssignFileToModuleFileEventSubmitter] submitted. */
  val externalPaths: Set<Path> = externalEvents.mapNotNullTo(hashSetOf()) { it.fileAdded }

  val hasExternalEvents: Boolean get() = externalPaths.isNotEmpty()

  val metrics: PartialSyncMetricsHolder = PartialSyncMetricsHolder()

  /**
   * Whether the Bazel query may run for [path] when the BUILD file evaluation cannot resolve it.
   * An external file is always queried: the caller created it on purpose and wants it assigned.
   */
  fun isQueryAllowed(path: Path, queryAllowedByRegistry: Boolean): Boolean = queryAllowedByRegistry || path in externalPaths

  /**
   * Whether a file that the BUILD file evaluation found only in `resources` should still be resolved.
   * A generated source file matched only by a broad resources glob most likely belongs to a target
   * the evaluation cannot see, for example one that a macro declares.
   */
  fun resolveResourceOnlyMatch(path: Path): Boolean = path in externalPaths
}

@ApiStatus.Internal
class PartialSyncMetricsHolder {
  @Volatile
  var outcome: String = OUTCOME_UNKNOWN

  @Volatile
  var targetQueryMs: Long? = null

  @Volatile
  var resolutionRan: Boolean = false

  /** Measures [query] as the target query. */
  suspend fun <T> measureQuery(query: suspend () -> T): T {
    val startNanos = System.nanoTime()
    try {
      return query()
    }
    finally {
      targetQueryMs = (System.nanoTime() - startNanos) / 1_000_000
    }
  }

  /**
   * Records how the targets of the source files were resolved.
   *
   * @param unresolvedByEvaluation files that the BUILD file evaluation could not resolve
   * @param queried files for which the Bazel query ran, 0 if it did not run
   * @param queryFailed the query ran and returned no answer (a sync started, or Bazel failed)
   * @param unresolved files that are still unresolved at the end
   */
  fun recordResolution(unresolvedByEvaluation: Int, queried: Int, queryFailed: Boolean, unresolved: Int) {
    resolutionRan = true
    outcome = when {
      unresolvedByEvaluation == 0 -> OUTCOME_NO_QUERY_NEEDED
      queried == 0 -> OUTCOME_QUERY_DISALLOWED
      queryFailed -> OUTCOME_QUERY_UNAVAILABLE
      unresolved > 0 -> OUTCOME_QUERY_NO_TARGET
      else -> OUTCOME_QUERY_FOUND_SYNCED
    }
  }

  /** Called from the catch block of the processing job. */
  fun recordProcessingFailure(ex: Throwable) {
    outcome = if (ex is CancellationException) OUTCOME_CANCELLED else OUTCOME_ERROR
  }

  /** Called after the processing job completed, also when it was cancelled before it started. */
  fun recordJobCompletion(job: Job) {
    if (job.isCancelled && outcome != OUTCOME_ERROR) {
      outcome = OUTCOME_CANCELLED
    }
    else if (!job.isCancelled && outcome == OUTCOME_UNKNOWN && !resolutionRan) {
      // only configuration files, directories or indexable files changed
      outcome = OUTCOME_NO_OP
    }
  }

  companion object {
    /** Default; a code path forgot to set the outcome. */
    const val OUTCOME_UNKNOWN: String = "unknown"

    /** The batch had no source file that needed its targets resolved. */
    const val OUTCOME_NO_OP: String = "no_op"

    /** The BUILD file evaluation resolved every source file, no Bazel query was needed. */
    const val OUTCOME_NO_QUERY_NEEDED: String = "no_query_needed"

    /** The Bazel query resolved every file that the evaluation could not. */
    const val OUTCOME_QUERY_FOUND_SYNCED: String = "query_found_synced"

    /** The Bazel query ran, and some files still have no target. */
    const val OUTCOME_QUERY_NO_TARGET: String = "query_no_target"

    /** Some files were unresolved, and the registry key `bazel.query.on.file.events` forbids the query. */
    const val OUTCOME_QUERY_DISALLOWED: String = "query_disallowed"

    /** The Bazel query could not run: a sync is in progress, or Bazel failed. */
    const val OUTCOME_QUERY_UNAVAILABLE: String = "query_unavailable"

    /** The batch was dropped, because a sync is in progress. The sync picks up the files. */
    const val OUTCOME_SYNC_IN_PROGRESS: String = "sync_in_progress"

    /**
     * Some submitted files ended up in no module, so a files-scoped partial sync was started for them, like
     * "Sync Bazel changes" does. It replaces the resolution outcome. The sync reports its own [org.jetbrains.bazel.sync.status.FullSyncResult]
     * with the `partial` scope.
     */
    const val OUTCOME_PARTIAL_SYNC_TRIGGERED: String = "partial_sync_triggered"

    /** The processing was cancelled, usually because a sync started. */
    const val OUTCOME_CANCELLED: String = "cancelled"

    const val OUTCOME_ERROR: String = "error"
  }
}

/**
 * Runs [body] for one batch of [events] and publishes one [PartialSyncResult] when it ends, whatever the end.
 * A failing subscriber is logged and never breaks the processing.
 */
internal suspend fun withPartialSyncMetrics(
  project: Project,
  events: List<SimplifiedFileEvent>,
  body: suspend (SnowflakeFileEventBatch) -> Unit,
) {
  val batch = SnowflakeFileEventBatch(events)
  val startNanos = System.nanoTime()
  try {
    body(batch)
  }
  catch (ex: Throwable) {
    batch.metrics.recordProcessingFailure(ex)
    throw ex
  }
  finally {
    publishPartialSyncResult(project, batch.metrics, events, startNanos)
  }
}

internal fun publishPartialSyncResult(
  project: Project,
  metrics: PartialSyncMetricsHolder,
  events: List<SimplifiedFileEvent>,
  startNanos: Long,
) {
  runCatching {
    val result = PartialSyncResult(
      outcome = metrics.outcome,
      trigger = TRIGGER_AUTO,
      opCounts = events.groupingBy { it.toOpName() }.eachCount(),
      batchSize = events.size,
      totalMs = (System.nanoTime() - startNanos) / 1_000_000,
      targetQueryMs = metrics.targetQueryMs,
      unsyncedTargetFetchMs = null,
    )
    if (project.isDisposed) return
    project.messageBus.syncPublisher(PartialSyncResultListener.TOPIC).onResult(result)
  }.getOrHandleException { log.error("Failed to publish the partial sync result", it) }
}

private const val TRIGGER_AUTO = "auto"

private fun SimplifiedFileEvent.toOpName(): String =
  when (this) {
    is SimplifiedFileEvent.Create -> "create"
    is SimplifiedFileEvent.ExternalCreate -> "externalCreate"
    is SimplifiedFileEvent.CreateDirectory -> "createDirectory"
    is SimplifiedFileEvent.Copy -> "copy"
    is SimplifiedFileEvent.ContentChange -> "contentChange"
    is SimplifiedFileEvent.Move -> "move"
    is SimplifiedFileEvent.Rename -> "rename"
    is SimplifiedFileEvent.Delete -> "delete"
  }

private val log = logger<PartialSyncResultListener>()
