package org.jetbrains.bazel.languages.projectview

import org.jetbrains.annotations.ApiStatus.Internal
import java.nio.file.Path

// Snowflake: project view sections owned by the Snowflake fork.
// The section definitions live in `SnowflakeProjectViewSectionProvider` (intellij.bazel.projectview).

/**
 * Directories with Python files that belong to no Bazel target. Each listed directory gets its own Python module, see
 * `NonBazelPythonModules` in the Python backend. Relative paths are resolved against the workspace root.
 */
@Internal
val NON_BAZEL_PYTHON_DIRECTORIES_KEY: ProjectViewSectionKey<List<Path>> =
  ProjectViewSectionKey("non_bazel_python_directories", emptyList())
val ProjectView.nonBazelPythonDirectories: List<Path>
  @Internal
  get() = getSection(NON_BAZEL_PYTHON_DIRECTORIES_KEY)
