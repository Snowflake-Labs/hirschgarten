package com.intellij.bazel.python.backend.sync

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.languages.projectview.ProjectView
import org.jetbrains.bazel.languages.projectview.nonBazelPythonDirectories
import org.jetbrains.bazel.sync.workspace.snapshot.WorkspaceSyncConfig
import java.nio.file.Path

/**
 * Snowflake: carries the `non_bazel_python_directories` project view section to the Python workspace importer,
 * which creates one fallback module per directory (see `NonBazelPythonModules`).
 *
 * @property directories the directories as written in the project view, relative ones are resolved against the project root
 */
@ApiStatus.Internal
data class NonBazelPythonDirectoriesSyncConfig(
  val directories: List<Path>,
) : WorkspaceSyncConfig {
  companion object {
    fun fromProjectView(projectView: ProjectView): NonBazelPythonDirectoriesSyncConfig =
      NonBazelPythonDirectoriesSyncConfig(directories = projectView.nonBazelPythonDirectories)
  }
}
