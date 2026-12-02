// Snowflake-owned file: public entry point for the Snowjet plugin.
package org.jetbrains.bazel.workspace

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.Deferred
import org.jetbrains.bazel.config.isBazelProject
import org.jetbrains.bazel.coroutines.BazelCoroutineService
import org.jetbrains.bazel.workspace.fileEvents.BazelFileEventProcessor
import org.jetbrains.bazel.workspace.fileEvents.BazelFileEventProcessorResult

/**
 * Lets another plugin hand over source files that it created, so that the Bazel plugin assigns them to their modules.
 *
 * The files go through the same [BazelFileEventProcessor] queue and processing as VFS create events, with two
 * differences that make sure a generated file gets resolved:
 * - when the BUILD file evaluation cannot resolve the owning target, the plugin runs a Bazel query even when the
 *   registry key `bazel.query.on.file.events` is off;
 * - a file that the evaluation finds only in a `resources` attribute is resolved like an unknown file, instead of
 *   being skipped.
 *
 * When a submitted source file is still in no module after the processing, for example because its target is new,
 * the plugin starts one files-scoped partial sync for those files, as "Sync Bazel changes" does, unless a sync is
 * already running. Directories, invalid files and files outside the project are ignored.
 */
class AssignFileToModuleFileEventSubmitter {
  /** Enqueues [files] and returns at once. Safe to call from any thread, including the EDT. */
  fun submitFiles(project: Project, files: Collection<VirtualFile>) {
    if (files.isEmpty() || project.isDisposed || !project.isBazelProject) return
    val fileList = files.toList()
    BazelCoroutineService.getInstance(project).start {
      enqueue(project, fileList)
    }
  }

  companion object {
    @JvmStatic
    fun submit(project: Project, files: Collection<VirtualFile>) {
      AssignFileToModuleFileEventSubmitter().submitFiles(project, files)
    }

    /** Enqueues [files] and returns the processing result. For callers that want to wait, and for tests. */
    suspend fun enqueue(project: Project, files: Collection<VirtualFile>): Deferred<BazelFileEventProcessorResult> =
      BazelFileEventProcessor.getInstance(project).enqueueExternalFiles(files.toList())
  }
}
