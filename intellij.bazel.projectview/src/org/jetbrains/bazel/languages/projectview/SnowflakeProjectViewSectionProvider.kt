package org.jetbrains.bazel.languages.projectview

import org.jetbrains.bazel.languages.projectview.completion.DirectoriesCompletionProvider
import java.nio.file.Path

/**
 * Snowflake: project view sections owned by the Snowflake fork. Kept out of [DefaultProjectViewSectionProvider]
 * so that rebasing on upstream does not touch its section list.
 */
internal class SnowflakeProjectViewSectionProvider : ProjectViewSectionProvider {
  override val sections: List<ProjectViewSection<*>> =
    listOf(
      NonBazelPythonDirectoriesSection,
    )
}

private val NonBazelPythonDirectoriesSection: ProjectViewSection<List<Path>> = ProjectViewSection(
  key = NON_BAZEL_PYTHON_DIRECTORIES_KEY,
  type = ProjectViewSectionType.path(completionProvider = DirectoriesCompletionProvider()).list(),
  documentation = BazelProjectViewBundle.message("bazel.language.projectview.docs.non_bazel_python_directories"),
)
