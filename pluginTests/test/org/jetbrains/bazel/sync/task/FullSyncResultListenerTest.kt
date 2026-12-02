// Snowflake-owned test for the FullSyncResultListener topic consumed by Snowjet.
package org.jetbrains.bazel.sync.task

import com.intellij.testFramework.junit5.RegistryKey
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.sync.ProjectSyncScope
import org.jetbrains.bazel.sync.status.FullSyncResult
import org.jetbrains.bazel.sync.status.FullSyncResultListener
import org.jetbrains.bazel.test.framework.BazelTestApplication
import org.jetbrains.bazel.test.framework.assertLastSyncSucceeded
import org.jetbrains.bazel.test.framework.testproject.aspectSyncServer
import org.jetbrains.bazel.test.framework.testproject.countLoggedErrors
import org.jetbrains.bazel.test.framework.testproject.failingBuildServer
import org.jetbrains.bazel.test.framework.testproject.runProjectSync
import org.jetbrains.bazel.test.framework.testproject.targetIdeInfo
import org.jetbrains.bazel.test.framework.testproject.testBazelProjectFixture
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

@BazelTestApplication
// TODO(IJPL-261996): workaround, remove this key when the split Build view releases its editors
@RegistryKey(key = "build.toolwindow.split", value = "false")
class FullSyncResultListenerTest {
  private val testBazel by testBazelProjectFixture()

  private fun collectResults(): List<FullSyncResult> {
    val results = CopyOnWriteArrayList<FullSyncResult>()
    testBazel.project.messageBus.connect(testBazel.disposable).subscribe(
      FullSyncResultListener.TOPIC,
      object : FullSyncResultListener {
        override fun onResult(result: FullSyncResult) {
          results += result
        }
      },
    )
    return results
  }

  @Test
  fun `a successful full sync publishes one success result`() {
    testBazel.aspectSyncServer(targetIdeInfo("//app:java", "java_library"))
    val results = collectResults()

    testBazel.runProjectSync(ProjectSyncScope.Full(build = true, phased = false))

    results shouldHaveSize 1
    val result = results.single()
    result.result shouldBe "success"
    result.scope shouldBe "full"
    result.buildProject shouldBe true
    (result.durationMs >= 0) shouldBe true
  }

  @Test
  fun `a targets sync publishes the partial scope`() {
    testBazel.aspectSyncServer(targetIdeInfo("//app:java", "java_library"))
    testBazel.runProjectSync()
    val results = collectResults()

    testBazel.runProjectSync(ProjectSyncScope.Targets(patterns = listOf(Label.parse("//app:java")), build = false))

    results.map { it.scope } shouldBe listOf("partial")
    results.single().buildProject shouldBe false
  }

  @Test
  fun `a sync that throws publishes an error result`() {
    testBazel.failingBuildServer(IllegalStateException(SYNC_FAILURE))
    val results = collectResults()

    countLoggedErrors(SYNC_FAILURE) { testBazel.runProjectSync() }

    results.map { it.result } shouldBe listOf("error")
  }

  @Test
  fun `a throwing subscriber is logged and does not break the sync`() {
    testBazel.aspectSyncServer()
    testBazel.project.messageBus.connect(testBazel.disposable).subscribe(
      FullSyncResultListener.TOPIC,
      object : FullSyncResultListener {
        override fun onResult(result: FullSyncResult): Unit = throw IllegalStateException(SUBSCRIBER_FAILURE)
      },
    )

    val loggedErrors = countLoggedErrors(SUBSCRIBER_FAILURE) { testBazel.runProjectSync() }

    (loggedErrors >= 1) shouldBe true
    assertLastSyncSucceeded(testBazel.project)
  }
}

private const val SYNC_FAILURE = "the sync fails for the full sync result test"

private const val SUBSCRIBER_FAILURE = "the full sync result subscriber fails"
