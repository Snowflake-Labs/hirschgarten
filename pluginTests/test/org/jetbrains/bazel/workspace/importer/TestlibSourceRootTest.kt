package org.jetbrains.bazel.workspace.importer

import io.kotest.matchers.collections.shouldContainExactly
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.workspace.ProjectViewGlobSet
import org.jetbrains.bazel.workspace.model.test.framework.createTestBuildTarget
import org.jetbrains.bazel.workspace.model.test.framework.resolveTestLocation
import org.junit.jupiter.api.Test
import kotlin.io.path.Path

/**
 * Snowflake: sources of a `.testlib` / `-test-lib` library belong to a no-source test target, so they are test sources.
 */
class TestlibSourceRootTest {
  @Test
  fun `marks sources of a testlib library as test roots`() {
    listOf("//pkg:FooTest.testlib", "//pkg:FooTest-test-lib").forEach { label ->
      val target = createTestBuildTarget(id = Label.parse(label), sources = listOf(Path("/project/pkg/FooTest.java")))
      SourceRootBuilder.resolve(target, ProjectViewGlobSet.EMPTY, ::resolveTestLocation)
        .map { it.rootType } shouldContainExactly listOf(JAVA_TEST_SOURCE_ROOT_TYPE)
    }
  }

  @Test
  fun `keeps sources of a regular library as production roots`() {
    val target = createTestBuildTarget(id = Label.parse("//pkg:testlib_util"), sources = listOf(Path("/project/pkg/Util.java")))
    SourceRootBuilder.resolve(target, ProjectViewGlobSet.EMPTY, ::resolveTestLocation)
      .map { it.rootType } shouldContainExactly listOf(JAVA_SOURCE_ROOT_TYPE)
  }
}
