package org.jetbrains.bazel.sync.workspace.snapshot

import com.intellij.configurationStore.SettingsSavingComponent
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.common.timeoutRunBlocking
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.jetbrains.bazel.commons.RuleType
import org.jetbrains.bazel.commons.TargetKind
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.sync.JavaLanguageClass
import org.jetbrains.bazel.sync.workspace.languages.jvm.JvmBuildTarget
import org.jetbrains.bazel.sync.workspace.persistence.WorkspaceSnapshotService
import org.jetbrains.bazel.target.targetStorage
import org.jetbrains.bazel.test.framework.BazelTestApplication
import org.jetbrains.bazel.test.framework.testproject.TestTargetBuilder
import org.jetbrains.bazel.test.framework.testproject.buildTarget
import org.jetbrains.bazel.test.framework.testproject.javaLibrary
import org.jetbrains.bazel.test.framework.testproject.sync
import org.jetbrains.bazel.test.framework.testproject.testBazelProjectFixture
import org.jetbrains.bazel.test.framework.testproject.workspaceRoot
import org.jetbrains.bsp.protocol.BuildTarget
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

private val JAVA_TEST = TargetKind(kind = "java_test", ruleType = RuleType.TEST, languageClasses = setOf(JavaLanguageClass.JAVA))

private fun javaTest(label: String, declare: TestTargetBuilder.() -> Unit = {}): BuildTarget =
  buildTarget(label, JAVA_TEST) {
    data(JvmBuildTarget())
    declare()
  }

/**
 * Snowflake: testlib sources must run through the no-source test target that owns the testlib.
 */
@BazelTestApplication
class TestlibTargetsTest {
  private val testBazel by testBazelProjectFixture(openAfterCreation = false, persistentSnapshots = true)
  private val project: Project get() = testBazel.project

  @Test
  fun `stripTestlibSuffix handles both suffixes`() {
    stripTestlibSuffix("FooTest.testlib") shouldBe "FooTest"
    stripTestlibSuffix("FooTest-test-lib") shouldBe "FooTest"
    stripTestlibSuffix("FooTest") shouldBe null
    stripTestlibSuffix(".testlib") shouldBe null
    Label.parse("//pkg:FooTest.testlib").hasTestlibSuffix() shouldBe true
    Label.parse("//pkg:FooTest").hasTestlibSuffix() shouldBe false
  }

  @Test
  fun `a no-source test owns its testlib`() {
    val owners = findTestlibOwners(
      listOf(
        javaTest("//a:FooTest"),
        javaLibrary("//a:FooTest.testlib") { srcs("a/FooTest.java") },
        javaTest("//b:BarTest"),
        javaLibrary("//b:BarTest-test-lib") { srcs("b/BarTest.java") },
      ),
    )
    owners shouldBe mapOf(
      Label.parse("//a:FooTest.testlib") to Label.parse("//a:FooTest"),
      Label.parse("//b:BarTest-test-lib") to Label.parse("//b:BarTest"),
    )
  }

  @Test
  fun `a test with its own sources or a non-test does not own a testlib`() {
    val owners = findTestlibOwners(
      listOf(
        javaTest("//a:FooTest") { srcs("a/FooTest.java") },
        javaLibrary("//a:FooTest.testlib") { srcs("a/Helper.java") },
        javaLibrary("//b:Bar"),
        javaLibrary("//b:Bar.testlib") { srcs("b/Bar.java") },
      ),
    )
    owners shouldBe emptyMap()
  }

  @Test
  fun `executable index maps a testlib to its owner without a dependency edge`() {
    val test = javaTest("//pkg:FooTest")
    val testlib = javaLibrary("//pkg:FooTest.testlib") { srcs("pkg/FooTest.java") }
    val index = index(listOf(test, testlib))
    index.executableTargetsFor(testlib.key.label).shouldContainExactly(test.key.label)
  }

  @Test
  fun `executable index puts the owner first among other dependents`() {
    val other = javaTest("//pkg:AllTests") { deps("//pkg:FooTest.testlib") }
    val test = javaTest("//pkg:FooTest") { deps("//pkg:FooTest.testlib") }
    val testlib = javaLibrary("//pkg:FooTest.testlib") { srcs("pkg/FooTest.java") }
    val index = index(listOf(other, test, testlib))
    index.executableTargetsFor(testlib.key.label).shouldContainExactly(test.key.label, other.key.label)
  }

  @Test
  fun `testlib source resolves to the owning test for run gutters`(): Unit = timeoutRunBlocking {
    val source = testBazel.workspaceRoot.resolve("pkg").createDirectories().resolve("FooTest.java")
    source.writeText("class FooTest {}")
    val test = javaTest("//pkg:FooTest")
    val testlib = javaLibrary("//pkg:FooTest.testlib") { srcs("pkg/FooTest.java") }
    testBazel.sync { targets(test, testlib) }
    val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(source).shouldNotBeNull()

    val targetStorage = project.targetStorage
    targetStorage.getTargetsForFile(file).shouldContainExactly(testlib.key.label)
    targetStorage.getExecutableTargetsForFile(file).shouldContainExactly(test.key.label)

    (project.service<WorkspaceSnapshotService>() as SettingsSavingComponent).save()

    targetStorage.getTargetsForFile(file).shouldContainExactly(testlib.key.label)
    targetStorage.getExecutableTargetsForFile(file).shouldContainExactly(test.key.label)
  }

  @Test
  fun `remapTestlibOwners replaces a no-source test with its testlib`(): Unit = timeoutRunBlocking {
    val test = javaTest("//pkg:FooTest")
    val testlib = javaLibrary("//pkg:FooTest-test-lib") { srcs("pkg/FooTest.java") }
    val testWithSources = javaTest("//pkg:BarTest") { srcs("pkg/BarTest.java") }
    val barTestlib = javaLibrary("//pkg:BarTest.testlib") { srcs("pkg/BarHelper.java") }
    val lib = javaLibrary("//pkg:lib")
    testBazel.sync { targets(test, testlib, testWithSources, barTestlib, lib) }

    val targetStorage = project.targetStorage
    targetStorage.remapTestlibOwners(listOf(test.key.label, testlib.key.label))
      .shouldContainExactly(testlib.key.label)
    targetStorage.remapTestlibOwners(listOf(testWithSources.key.label, lib.key.label))
      .shouldContainExactly(testWithSources.key.label, lib.key.label)
    targetStorage.remapTestlibOwners(listOf(Label.parse("//pkg:Unknown"))).shouldContainExactly(Label.parse("//pkg:Unknown"))
    targetStorage.remapTestlibOwners(emptyList()).shouldBeEmpty()
  }

  private fun index(targets: List<BuildTarget>): ExecutableTargetsIndex {
    val graph = WorkspaceTargetGraphBuilder.build(rootTargets = targets.map { it.key }.toSet(), targets = targets)
    return ExecutableTargetsIndexBuilder.build(targetGraph = graph, importDepth = -1, targets = targets)
  }
}
