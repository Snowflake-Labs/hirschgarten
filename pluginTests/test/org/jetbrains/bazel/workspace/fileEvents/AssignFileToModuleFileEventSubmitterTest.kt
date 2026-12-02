// Snowflake-owned test: external file submission (Snowjet) and the PartialSyncResultListener topic.
@file:Suppress("UnstableApiUsage")

package org.jetbrains.bazel.workspace.fileEvents

import com.google.devtools.build.lib.query2.proto.proto2api.Build
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.events.ChildInfo
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.platform.backend.workspace.storeAndGet
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.replaceService
import com.intellij.workspaceModel.ide.toPath
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import org.jetbrains.bazel.commons.BazelStatus
import org.jetbrains.bazel.commons.BazelInfo
import org.jetbrains.bazel.config.rootDir
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.magicmetamodel.formatAsModuleName
import org.jetbrains.bazel.server.BazelQueryParams
import org.jetbrains.bazel.server.BazelQueryResult
import org.jetbrains.bazel.sync.ProjectSyncCompletionResult
import org.jetbrains.bazel.sync.ProjectSyncOutcome
import org.jetbrains.bazel.sync.ProjectSyncScope
import org.jetbrains.bazel.sync.ProjectSyncService
import org.jetbrains.bazel.sync.workspace.snapshot.WorkspaceTargetKey
import org.jetbrains.bazel.target.targetStorage
import org.jetbrains.bazel.test.framework.BazelTestApplication
import org.jetbrains.bazel.test.framework.testproject.bazelInfo
import org.jetbrains.bazel.test.framework.testproject.buildServer
import org.jetbrains.bazel.test.framework.testproject.javaLibrary
import org.jetbrains.bazel.test.framework.testproject.projectDirectories
import org.jetbrains.bazel.test.framework.testproject.sync
import org.jetbrains.bazel.test.framework.testproject.testBazelProjectFixture
import org.jetbrains.bazel.test.framework.testproject.updateWorkspaceModel
import org.jetbrains.bazel.test.framework.testproject.virtualFileUrlManager
import org.jetbrains.bazel.test.framework.testproject.workspaceModel
import org.jetbrains.bazel.workspace.AssignFileToModuleFileEventSubmitter
import org.jetbrains.bazel.workspace.importer.JAVA_SOURCE_ROOT_TYPE
import org.jetbrains.bazel.workspace.model.test.framework.BuildServerMock
import org.jetbrains.bazel.workspacemodel.entities.BazelModuleEntitySource
import org.jetbrains.bazel.workspacemodel.entities.BazelModuleExtensionEntity
import org.jetbrains.bazel.workspacemodel.entities.WorkspaceModelTargetKey
import org.jetbrains.bazel.workspacemodel.entities.WorkspaceModelTargetLabelList
import org.jetbrains.bazel.workspacemodel.entities.WorkspaceModelTargetSourceRootTypeId
import org.jetbrains.bazel.workspacemodel.entities.bazelModuleExtension
import org.jetbrains.bsp.protocol.StrictDependencyCheckedType
import org.jetbrains.bsp.protocol.TaskId
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds

private const val TARGET1 = "//src:target1"

@BazelTestApplication
class AssignFileToModuleFileEventSubmitterTest {
  private val testBazel by testBazelProjectFixture()

  private val project get() = testBazel.project
  private val target1 = Label.parse(TARGET1)
  private val requestor = this

  /** Labels of the files that the mock Bazel query was asked about. */
  private val queriedFileLabels = mutableListOf<String>()

  private val syncService = RecordingProjectSyncService()

  @BeforeEach
  fun setUp() {
    queriedFileLabels.clear()
    testBazel.buildServer()
    // keep the platform listener from processing the VFS events of the test files
    project.replaceService(BazelFileEventProcessor::class.java, NoOpBazelFileEventProcessor, testBazel.disposable)
    testBazel.projectDirectories { include(".") }
    createModule(target1)
    testBazel.sync { targets(javaLibrary(TARGET1)) }
    project.rootDir.createFile("MODULE.bazel", "")
    project.replaceService(ProjectSyncService::class.java, syncService, testBazel.disposable)
  }

  @Test
  fun `submit hands the files to the processor as external files`(): Unit = timeoutRunBlocking {
    val file = project.rootDir.createDirectory("src").createFile("Gen.java", "class Gen {}")
    val directory = project.rootDir.createDirectory("other")
    val recording = RecordingBazelFileEventProcessor()
    project.replaceService(BazelFileEventProcessor::class.java, recording, testBazel.disposable)

    AssignFileToModuleFileEventSubmitter.submit(project, listOf(file, directory))

    // the processor drops the directory itself, the submitter only forwards the files
    recording.submitted.receive() shouldContainExactly listOf(file, directory)
  }

  @Test
  fun `an external file resolved from its BUILD file is assigned without a query`(): Unit = timeoutRunBlocking {
    val src = project.rootDir.createDirectory("src")
    src.createFile("BUILD", """java_library(name = "target1", srcs = ["Gen.java"])""")
    val file = src.createFile("Gen.java", "class Gen {}")
    val published = collectPartialSyncResult()

    val processed = DefaultBazelFileEventProcessor(project).enqueueExternalFiles(listOf(file)).await()

    processed.addedToModel.map { it.toString() } shouldContainExactly listOf(file.toNioPath().toString())
    file.isInModuleOf(target1) shouldBe true
    val result = published.await()
    result.outcome shouldBe PartialSyncMetricsHolder.OUTCOME_NO_QUERY_NEEDED
    result.trigger shouldBe "auto"
    result.batchSize shouldBe 1
    result.opCounts shouldBe mapOf("externalCreate" to 1)
    result.targetQueryMs.shouldBeNull()
    result.unsyncedTargetFetchMs.shouldBeNull()
    result.totalMs.shouldNotBeNull()
    syncService.assertNoSync()
  }

  @Test
  fun `an external file found only in resources is queried even when the registry key is off`(): Unit = timeoutRunBlocking {
    installQueryServer()
    val src = project.rootDir.createDirectory("src")
    // a broad resources glob, and a target that the BUILD file evaluation cannot see
    src.createFile("BUILD", """filegroup(name = "res", resources = glob(["**"]))""")
    val file = src.createFile("GenTest.java", "class GenTest {}")
    val published = collectPartialSyncResult()

    DefaultBazelFileEventProcessor(project).enqueueExternalFiles(listOf(file)).await()

    queriedFileLabels.size shouldBe 1
    file.isInModuleOf(target1) shouldBe true
    val result = published.await()
    result.outcome shouldBe PartialSyncMetricsHolder.OUTCOME_QUERY_FOUND_SYNCED
    result.targetQueryMs.shouldNotBeNull()
    syncService.assertNoSync()
  }

  @Test
  fun `the same file from a VFS create event is skipped, and no query runs`(): Unit = timeoutRunBlocking {
    installQueryServer()
    val src = project.rootDir.createDirectory("src")
    src.createFile("BUILD", """filegroup(name = "res", resources = glob(["**"]))""")
    val file = src.createFile("GenTest.java", "class GenTest {}")
    val published = collectPartialSyncResult()

    DefaultBazelFileEventProcessor(project).enqueue(listOf(createEvent(file))).await()

    queriedFileLabels.size shouldBe 0
    file.isInModuleOf(target1) shouldBe false
    published.await().opCounts shouldBe mapOf("create" to 1)
    syncService.assertNoSync()
  }

  @Test
  fun `an unresolved VFS create reports that the query is disallowed`(): Unit = timeoutRunBlocking {
    installQueryServer()
    val src = project.rootDir.createDirectory("src")
    src.createFile("BUILD", "")
    val file = src.createFile("Unknown.java", "class Unknown {}")
    val published = collectPartialSyncResult()

    DefaultBazelFileEventProcessor(project).enqueue(listOf(createEvent(file))).await()

    queriedFileLabels.size shouldBe 0
    published.await().outcome shouldBe PartialSyncMetricsHolder.OUTCOME_QUERY_DISALLOWED
    // plain VFS events keep the vanilla behaviour: the BUILD file is dirty, and the user syncs
    syncService.assertNoSync()
  }

  @Test
  fun `an unresolved external file starts one files sync`(): Unit = timeoutRunBlocking {
    // the default mock server fails every query, so the file stays unresolved
    val src = project.rootDir.createDirectory("src")
    src.createFile("BUILD", "")
    val file = src.createFile("Unknown.java", "class Unknown {}")
    val published = collectPartialSyncResult()

    DefaultBazelFileEventProcessor(project).enqueueExternalFiles(listOf(file)).await()

    published.await().outcome shouldBe PartialSyncMetricsHolder.OUTCOME_PARTIAL_SYNC_TRIGGERED
    syncService.scopes.receive() shouldBe ProjectSyncScope.Files(files = listOf(file.toNioPath()), build = false)
    syncService.assertNoSync()
  }

  @Test
  fun `an external file of a target without a module starts one files sync`(): Unit = timeoutRunBlocking {
    val src = project.rootDir.createDirectory("src")
    // the generator added a new test target, which the last sync does not know
    src.createFile("BUILD", "java_library(name = \"target1\", srcs = [\"Gen.java\"])\n" +
                            "java_junit5_test(name = \"new_test\", srcs = [\"NewTest.java\"])\n")
    val assigned = src.createFile("Gen.java", "class Gen {}")
    val unassigned = src.createFile("NewTest.java", "class NewTest {}")
    val published = collectPartialSyncResult()

    DefaultBazelFileEventProcessor(project).enqueueExternalFiles(listOf(assigned, unassigned)).await()

    assigned.isInModuleOf(target1) shouldBe true
    published.await().outcome shouldBe PartialSyncMetricsHolder.OUTCOME_PARTIAL_SYNC_TRIGGERED
    // one sync for the batch, only for the file in no module
    syncService.scopes.receive() shouldBe ProjectSyncScope.Files(files = listOf(unassigned.toNioPath()), build = false)
    syncService.assertNoSync()
  }

  @Test
  fun `a VFS create of a target without a module starts no sync`(): Unit = timeoutRunBlocking {
    val src = project.rootDir.createDirectory("src")
    src.createFile("BUILD", "java_junit5_test(name = \"new_test\", srcs = [\"NewTest.java\"])")
    val file = src.createFile("NewTest.java", "class NewTest {}")
    val published = collectPartialSyncResult()

    DefaultBazelFileEventProcessor(project).enqueue(listOf(createEvent(file))).await()

    published.await().outcome shouldBe PartialSyncMetricsHolder.OUTCOME_NO_QUERY_NEEDED
    syncService.assertNoSync()
  }

  private fun collectPartialSyncResult(): Deferred<PartialSyncResult> {
    val published = CompletableDeferred<PartialSyncResult>()
    project.messageBus.connect(testBazel.disposable).subscribe(
      PartialSyncResultListener.TOPIC,
      object : PartialSyncResultListener {
        override fun onResult(result: PartialSyncResult) {
          published.complete(result)
        }
      },
    )
    return published
  }

  /** A server whose `same_pkg_direct_rdeps` query says that [target1] owns every queried file. */
  private fun installQueryServer() {
    val layout = testBazel.bazelInfo
    testBazel.buildServer(
      object : BuildServerMock() {
        override val bazelInfo: BazelInfo = layout

        @Suppress("UNCHECKED_CAST")
        override suspend fun <T> query(params: BazelQueryParams<T>): BazelQueryResult<T> {
          val fileLabels = Regex("\"([^\"]+)\"").findAll(params.expression).map { it.groupValues[1] }.toList()
          synchronized(queriedFileLabels) { queriedFileLabels += fileLabels }
          val attribute = Build.Attribute.newBuilder()
            .setName("srcs")
            .setType(Build.Attribute.Discriminator.LABEL_LIST)
            .addAllStringListValue(fileLabels)
          val target = Build.Target.newBuilder()
            .setType(Build.Target.Discriminator.RULE)
            .setRule(Build.Rule.newBuilder().setName(TARGET1).setRuleClass("java_library").addAttribute(attribute))
            .build()
          return BazelQueryResult(listOf(target) as T, BazelStatus.SUCCESS, emptyList())
        }
      },
    )
  }

  private fun VirtualFile.isInModuleOf(target: Label): Boolean {
    val url = testBazel.virtualFileUrlManager.storeAndGet(this)
    val moduleId = ModuleId(target.formatAsModuleName(project))
    val module = testBazel.workspaceModel.currentSnapshot.resolve(moduleId) ?: error("Module for $target does not exist")
    val inProjectModel = module.contentRoots.any { it.url == url }
    val inTargetStorage = project.targetStorage.getTargetsForPath(url.toPath()).contains(target)
    inProjectModel shouldBe inTargetStorage
    return inProjectModel
  }

  private fun VirtualFile.createFile(name: String, content: String): VirtualFile =
    runWriteActionAndWait {
      val file = findChild(name) ?: createChildData(requestor, name)
      VfsUtil.saveText(file, content)
      file
    }

  private fun VirtualFile.createDirectory(name: String): VirtualFile =
    findChild(name) ?: runWriteActionAndWait { createChildDirectory(requestor, name) }

  private fun createEvent(file: VirtualFile) =
    VFileCreateEvent(requestor, file.parent, file.name, false, null, null, emptyArray<ChildInfo>())

  private fun createModule(label: Label) {
    val moduleName = label.formatAsModuleName(project)
    val entitySource = BazelModuleEntitySource(moduleName)
    val module =
      ModuleEntity(name = moduleName, dependencies = emptyList(), entitySource = entitySource) {
        this.contentRoots = emptyList<ContentRootEntity.Builder>()
        this.bazelModuleExtension = BazelModuleExtensionEntity(
          _targetKey = WorkspaceModelTargetKey.of(WorkspaceTargetKey(label = label)),
          rootTypeId = WorkspaceModelTargetSourceRootTypeId(JAVA_SOURCE_ROOT_TYPE),
          strictDependencies = WorkspaceModelTargetLabelList(StrictDependencyCheckedType.OFF, emptyList()),
          entitySource = entitySource,
        )
      }
    testBazel.updateWorkspaceModel { it.addEntity(module) }
  }
}

private class RecordingProjectSyncService : ProjectSyncService {
  val scopes = Channel<ProjectSyncScope>(Channel.UNLIMITED)

  override val lastSyncTaskId: TaskId? get() = null

  override suspend fun sync(scope: ProjectSyncScope): ProjectSyncOutcome {
    scopes.send(scope)
    return ProjectSyncOutcome(ProjectSyncCompletionResult.SUCCESS)
  }

  /** The sync starts in the background, so give it a moment before checking that none started. */
  suspend fun assertNoSync() {
    delay(300.milliseconds)
    scopes.tryReceive().getOrNull().shouldBeNull()
  }
}

private object NoOpBazelFileEventProcessor : BazelFileEventProcessor {
  override suspend fun enqueue(events: List<VFileEvent>) = CompletableDeferred(BazelFileEventProcessorResult.EMPTY)
  override fun isIdle() = true
}

private class RecordingBazelFileEventProcessor : BazelFileEventProcessor {
  val submitted = Channel<List<VirtualFile>>(Channel.UNLIMITED)

  override suspend fun enqueue(events: List<VFileEvent>) = CompletableDeferred(BazelFileEventProcessorResult.EMPTY)

  override suspend fun enqueueExternalFiles(files: List<VirtualFile>): Deferred<BazelFileEventProcessorResult> {
    submitted.send(files)
    return CompletableDeferred(BazelFileEventProcessorResult.EMPTY)
  }

  override fun isIdle() = true
}
