package com.intellij.bazel.python.backend

import com.intellij.bazel.python.backend.sync.NonBazelPythonDirectoriesSyncConfig
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SdkDependency
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.entities.SourceRootTypeId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.PythonSdkUtil
import org.jetbrains.bazel.commons.getLocalRepositories
import org.jetbrains.bazel.sync.workspace.importer.WorkspaceImporterContext
import org.jetbrains.bazel.sync.workspace.snapshot.WorkspaceSnapshot
import org.jetbrains.bazel.sync.workspace.snapshot.commonSyncConfig
import org.jetbrains.bsp.protocol.BuildTarget
import org.jetbrains.bsp.protocol.OutputLocation
import java.nio.file.Path

// Snowflake: fallback Python modules for the `non_bazel_python_directories` project view section.
// Port of the 261 `PythonProjectSync.createFallbackPythonModuleIfNeeded` (fork commits 4847bbe89, 542d72909, 3351284e5, 48a843b40).

private const val PYTHON_SOURCE_ROOT_TYPE = "python-source"

private val LOG = logger<NonBazelPythonModules>()

internal object NonBazelPythonModules {
  /**
   * Adds one module per directory listed under `non_bazel_python_directories:`, so that Python files that belong to no
   * Bazel target (e.g. standalone scripts) get a Python SDK and are not red.
   *
   * Each module is named `<project name>.python.<directory name>`, has the directory as its content root and as a
   * `python-source` root, and depends on `<module source>` and the Python SDK. The SDK is the one of the Bazel
   * Python interpreter used for the target modules ([defaultInterpreter]); without one, the first Python SDK
   * configured in the IDE is used, preferring Python 3. Without any Python SDK no module is added.
   *
   * A directory is skipped when it contains a source of a Bazel Python target ([pythonTargets]), so the files are
   * not claimed by two modules.
   */
  fun addModules(
    context: WorkspaceImporterContext,
    snapshot: WorkspaceSnapshot,
    builder: MutableEntityStorage,
    vfuManager: VirtualFileUrlManager,
    entitySource: EntitySource,
    pythonTargets: Collection<BuildTarget>,
    defaultInterpreter: OutputLocation?,
  ) {
    val directories = snapshot.syncConfigs.filterIsInstance<NonBazelPythonDirectoriesSyncConfig>()
      .firstOrNull()
      ?.directories
      .orEmpty()
    if (directories.isEmpty()) return

    val localRepositories = snapshot.repoMapping.getLocalRepositories()
    val sdkName = defaultInterpreter
                    ?.let { context.outputResolver.resolve(it, localRepositories) }
                    ?.let { chooseSdkName(it, context.project.name) }
                  ?: findConfiguredPythonSdkName(context.project)
    if (sdkName == null) {
      LOG.warn("No Python SDK found, skipping non_bazel_python_directories modules")
      return
    }

    val projectRoot = snapshot.commonSyncConfig.projectRootDir
    val targetSources = pythonTargets.asSequence()
      .flatMap { it.sources.getOutputLocations() }
      .mapNotNull { context.outputResolver.resolve(it, localRepositories)?.normalize() }
      .toList()

    for (directory in directories) {
      val absolutePath = projectRoot.resolve(directory).normalize()
      if (targetSources.any { it.startsWith(absolutePath) || absolutePath.startsWith(it) }) {
        LOG.info("Skipping non-Bazel Python directory '$absolutePath': already covered by a Bazel target")
        continue
      }
      val moduleName = moduleName(context.project.name, absolutePath)
      if (builder.resolve(ModuleId(moduleName)) != null) {
        LOG.warn("Skipping non-Bazel Python directory '$absolutePath': module '$moduleName' already exists")
        continue
      }
      builder.addModule(moduleName, absolutePath, sdkName, entitySource, vfuManager)
      LOG.info("Created non-Bazel Python module '$moduleName' for '$absolutePath' with SDK '$sdkName'")
    }
  }

  fun moduleName(projectName: String, directory: Path): String {
    val folderName = directory.fileName?.toString() ?: directory.toString()
    return "$projectName.python.$folderName"
  }

  private fun MutableEntityStorage.addModule(
    moduleName: String,
    directory: Path,
    sdkName: String,
    entitySource: EntitySource,
    vfuManager: VirtualFileUrlManager,
  ) {
    val url = directory.toVirtualFileUrl(vfuManager)
    val sourceRootEntity = SourceRootEntity(
      url = url,
      rootTypeId = SourceRootTypeId(PYTHON_SOURCE_ROOT_TYPE),
      entitySource = entitySource,
    )
    val contentRoot = ContentRootEntity(
      url = url,
      excludedPatterns = emptyList(),
      entitySource = entitySource,
    ) {
      this.excludedUrls = emptyList()
      this.sourceRoots = listOf(sourceRootEntity)
    }
    // As on 261, the module keeps the default (Java) module type: IntelliJ honours the Python source root and SDK.
    // ModuleSourceDependency is the "<module source>" entry that makes the content root count as module sources.
    addEntity(
      ModuleEntity(
        name = moduleName,
        dependencies = listOf(ModuleSourceDependency, SdkDependency(SdkId(sdkName, PyNames.PYTHON_SDK_ID_NAME))),
        entitySource = entitySource,
      ) {
        this.contentRoots = listOf(contentRoot)
      },
    )
  }

  private fun findConfiguredPythonSdkName(project: Project): String? {
    val sdks = PythonSdkUtil.getAllSdks(project)
    val sdk = sdks.firstOrNull { sdk ->
      sdk.versionString?.let { LanguageLevel.getLanguageLevelFromVersionStringStaticSafe(it) }?.isPy3K == true
    } ?: sdks.firstOrNull()
    return sdk?.name
  }
}
