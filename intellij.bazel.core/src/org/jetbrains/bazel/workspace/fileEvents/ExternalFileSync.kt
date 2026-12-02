// Snowflake-owned file: auto-sync for files that another plugin (Snowjet) submitted and that ended up in no module.
// The 263 equivalent of the 261 UnsyncedTargetUpdater (a53d329e8) for externally submitted files only.
package org.jetbrains.bazel.workspace.fileEvents

import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import kotlinx.coroutines.Job
import org.jetbrains.bazel.coroutines.BazelCoroutineService
import org.jetbrains.bazel.sync.ProjectSyncScope
import org.jetbrains.bazel.sync.ProjectSyncService
import org.jetbrains.bazel.sync.status.SyncStatusService
import org.jetbrains.bazel.target.ModuleTargetService
import org.jetbrains.bazel.target.targetStorage
import java.nio.file.Path

/**
 * Starts one partial sync for the submitted source files of this batch that are in no module after [processingJob],
 * for example a test class whose new target the generator has just added to a BUILD file.
 *
 * A file is in a module when one of the targets that the processing stored for it has a module. That covers files
 * the processing could not resolve (and marked dirty) and files resolved to a target that is not synced yet.
 *
 * The sync uses the same scope as "Sync Bazel changes": [ProjectSyncScope.Files] without a build, so the sync
 * finds the owning targets by itself and promotes the scope when needed. Nothing happens when the processing did not
 * complete, when no file was submitted, or when a sync is already running: that sync, or the dirty state, covers the
 * files. VFS events never start a sync.
 */
internal fun SnowflakeFileEventBatch.syncUnassignedExternalFiles(project: Project, processingJob: Job) {
  if (!hasExternalEvents || processingJob.isCancelled) return
  runCatching {
    val unassigned = externalEvents
      .filter { it.affectsSourceFile(project) }
      .mapNotNull { it.fileAdded }
      .distinct()
      .filterNot { it.isInAnyModule(project) }
    if (unassigned.isEmpty()) return

    if (SyncStatusService.getInstance(project).isSyncInProgress) {
      log.info("A sync is in progress, not syncing ${unassigned.size} submitted files that are in no module")
      return
    }

    log.info("Syncing ${unassigned.size} submitted files that are in no module: ${unassigned.take(3).joinToString()}")
    metrics.outcome = PartialSyncMetricsHolder.OUTCOME_PARTIAL_SYNC_TRIGGERED
    BazelCoroutineService.getInstance(project).start {
      project.service<ProjectSyncService>().sync(ProjectSyncScope.Files(files = unassigned, build = false))
    }
  }.getOrHandleException { log.error("Failed to sync the submitted files that are in no module", it) }
}

private fun Path.isInAnyModule(project: Project): Boolean {
  val moduleTargetService = project.service<ModuleTargetService>()
  return project.targetStorage.getTargetsForPath(this).any { label ->
    moduleTargetService.findModulesByLabel(label = label).isNotEmpty()
  }
}

private val log = logger<SnowflakeFileEventBatch>()
