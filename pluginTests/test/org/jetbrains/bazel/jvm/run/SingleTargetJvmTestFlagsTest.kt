package org.jetbrains.bazel.jvm.run

import io.kotest.matchers.shouldBe
import org.jetbrains.bazel.label.Label
import org.jetbrains.bsp.protocol.TaskGroupId
import org.jetbrains.bsp.protocol.TestParams
import org.junit.jupiter.api.Test

internal class SingleTargetJvmTestFlagsTest {
  @Test
  fun `adds the defaults before the user flags for a single target`() {
    val params = testParams(targets = listOf("//foo:FooTest"), flags = listOf("--config=ci"))

    params.withSingleTargetJvmTestFlags().additionalBazelParams shouldBe listOf(
      "--test_output=streamed",
      "--strategy=TestRunner=standalone",
      "--cache_test_results=no",
      "--config=ci",
    )
  }

  @Test
  fun `keeps flags the user already set`() {
    val flags = listOf("--test_output=errors", "--strategy=TestRunner=sandboxed", "--nocache_test_results")
    val params = testParams(targets = listOf("//foo:FooTest"), flags = flags)

    params.withSingleTargetJvmTestFlags().additionalBazelParams shouldBe flags
  }

  @Test
  fun `leaves multi-target runs unchanged`() {
    val params = testParams(targets = listOf("//foo:FooTest", "//foo:BarTest"), flags = listOf("--config=ci"))

    params.withSingleTargetJvmTestFlags() shouldBe params
  }

  private fun testParams(targets: List<String>, flags: List<String>) =
    TestParams(
      taskId = TaskGroupId.EMPTY.task("test"),
      targets = targets.map(Label::parse),
      additionalBazelParams = flags,
    )
}
