package org.jetbrains.bazel.python.sync

import com.esotericsoftware.kryo.kryo5.io.Input
import com.esotericsoftware.kryo.kryo5.io.Output
import com.intellij.bazel.python.backend.sync.NonBazelPythonDirectoriesSyncConfig
import com.intellij.bazel.python.backend.sync.PythonLanguagePlugin
import com.intellij.testFramework.common.timeoutRunBlocking
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jetbrains.bazel.languages.projectview.NON_BAZEL_PYTHON_DIRECTORIES_KEY
import org.jetbrains.bazel.languages.projectview.ProjectView
import org.jetbrains.bazel.languages.projectview.ProjectViewSection
import org.jetbrains.bazel.languages.projectview.checker.ProjectViewProblem
import org.jetbrains.bazel.languages.projectview.nonBazelPythonDirectories
import org.jetbrains.bazel.sync.workspace.persistence.WorkspaceTypeContributor
import org.jetbrains.bazel.sync.workspace.persistence.mvstore.SnapshotKryo
import org.jetbrains.bazel.sync.workspace.persistence.mvstore.SnapshotTypeUniverse
import org.jetbrains.bazel.sync.workspace.persistence.mvstore.use
import org.jetbrains.bazel.test.framework.BazelTestApplication
import org.jetbrains.bazel.test.framework.testproject.parseProjectView
import org.jetbrains.bazel.test.framework.testproject.testBazelProjectFixture
import org.jetbrains.bazel.test.framework.testproject.writeFile
import org.junit.jupiter.api.Test
import java.nio.file.Path

/**
 * Snowflake: the `non_bazel_python_directories` project view section and its sync config.
 * The fallback modules themselves are tested in [PythonProjectSyncTest].
 */
@BazelTestApplication
class NonBazelPythonDirectoriesTest {
  private val testBazel by testBazelProjectFixture()

  @Test
  fun `section is registered`() {
    ProjectViewSection.findByName("non_bazel_python_directories").shouldNotBeNull().key shouldBe NON_BAZEL_PYTHON_DIRECTORIES_KEY
  }

  @Test
  fun `section is parsed as a list of paths`() {
    val problems = mutableListOf<ProjectViewProblem>()
    val projectView = parse(
      """
      directories:
        .
      non_bazel_python_directories:
        scripts
        tools/python
        /abs/dir
      """.trimIndent(),
      onEachProblem = { problems += it },
    )

    projectView.nonBazelPythonDirectories shouldBe listOf(Path.of("scripts"), Path.of("tools/python"), Path.of("/abs/dir"))
    problems.shouldBeEmpty()
  }

  @Test
  fun `section defaults to an empty list`() {
    parse("directories:\n  .\n").nonBazelPythonDirectories shouldBe emptyList()
  }

  @Test
  fun `python language plugin passes the section to the importer`(): Unit = timeoutRunBlocking {
    val projectView = ProjectView(mapOf(NON_BAZEL_PYTHON_DIRECTORIES_KEY to listOf(Path.of("scripts"))), emptyList())

    val configs = PythonLanguagePlugin().createSyncConfigs(testBazel.project, projectView)

    configs shouldContain NonBazelPythonDirectoriesSyncConfig(listOf(Path.of("scripts")))
  }

  @Test
  fun `sync config survives the workspace snapshot serialization`() {
    val universe = SnapshotTypeUniverse.build(WorkspaceTypeContributor.EP_NAME.extensionList.flatMap { it.contribute(testBazel.project) })
    val config = NonBazelPythonDirectoriesSyncConfig(listOf(Path.of("scripts"), Path.of("/abs/dir")))

    val copy = SnapshotKryo(universe).pool.use { kryo ->
      val output = Output(64 * 1024, -1)
      kryo.writeClassAndObject(output, config)
      kryo.readClassAndObject(Input(output.toBytes()))
    }

    copy shouldBe config
  }

  private fun parse(content: String, onEachProblem: ((ProjectViewProblem) -> Unit)? = null): ProjectView =
    testBazel.parseProjectView(testBazel.writeFile(".bazelproject", content).toNioPath(), onEachProblem)
}
