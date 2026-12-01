package org.jetbrains.bazel.workspace.importer

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.projectRoots.JavaSdk
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

private val log = logger<JvmWrapperJdkHomeResolver>()

/**
 * Snowflake: `jvm_wrapper_runtime` (third_party/rules_java/toolchains/jvm_wrapper.bzl) defines a `java_runtime`
 * whose `java_home` holds only `bin/java`, `bin/javac` and `bin/jar` shell scripts that exec the real JDK.
 * IntelliJ rejects such a directory as a JDK home ("JDK not found on disk or corrupted"), so map it to the JDK the
 * wrapper points at.
 */
@ApiStatus.Internal
object JvmWrapperJdkHomeResolver {
  // A quoted or bare path ending in /bin/java, e.g. `real_java="external/remotejdk25_linux/bin/java"`.
  private val JAVA_BINARY_PATH = Regex("""(?<![^\s="'])([^\s"'=]+/bin/java)(?![^\s"';])""")
  private val JDK_VERSION_HINT = Regex("""jdk(\d+)""")

  /**
   * Returns [javaHome] if it is already a valid JDK home, otherwise the real JDK home found by:
   * 1. resolving symlinks,
   * 2. reading the literal (variable-free) `.../bin/java` paths out of the wrapper script, relative to the exec root,
   * 3. scanning `<execroot>/external` for a JDK repository matching the `jdkNN` version hint in the wrapper path.
   * Falls back to [javaHome] when nothing better is found.
   */
  fun resolve(javaHome: Path): Path =
    runCatching { resolveImpl(javaHome) }
      .onFailure { log.warn("Failed to resolve JDK home $javaHome", it) }
      .getOrDefault(javaHome)

  private fun resolveImpl(javaHome: Path): Path {
    if (isValidJdkHome(javaHome)) {
      return javaHome
    }
    runCatching { javaHome.toRealPath() }.getOrNull()
      ?.takeIf { it != javaHome && isValidJdkHome(it) }
      ?.let { return it }

    val execRoot = findExecRoot(javaHome) ?: return javaHome
    val resolved = resolveFromWrapperScript(javaHome, execRoot) ?: findJdkInExternalDir(execRoot, javaHome)
    if (resolved != null) {
      log.info("Resolved JVM wrapper java_home $javaHome to $resolved")
      return resolved
    }
    log.info("java_home $javaHome is not a valid JDK and could not be resolved through a JVM wrapper")
    return javaHome
  }

  private fun resolveFromWrapperScript(javaHome: Path, execRoot: Path): Path? {
    val script = javaHome.resolve("bin/java")
    if (!script.isRegularFile()) return null
    val content = runCatching { script.readText() }
      .onFailure { log.debug("Failed to read JVM wrapper script $script", it) }
      .getOrNull() ?: return null
    return JAVA_BINARY_PATH.findAll(content)
      .map { it.groupValues[1] }
      // skip runfiles branches such as "${JAVA_RUNFILES}/<repo>/bin/java"
      .filterNot { '$' in it || '{' in it }
      .distinct()
      .mapNotNull { javaBinary -> execRoot.resolve(javaBinary).parent?.parent }
      .firstOrNull { isValidJdkHome(it) }
  }

  private fun findJdkInExternalDir(execRoot: Path, wrapperHome: Path): Path? {
    val externalDir = execRoot.resolve("external")
    if (!externalDir.isDirectory()) return null
    val versionHint = JDK_VERSION_HINT.find(wrapperHome.name)?.groupValues?.get(1)
    val candidates = runCatching { externalDir.listDirectoryEntries() }.getOrDefault(emptyList())
      .filter { it.name.contains("jdk", ignoreCase = true) && it.isDirectory() }
      .sortedByDescending { versionHint != null && it.name.contains("jdk$versionHint") }
    return candidates.firstOrNull { isValidJdkHome(it) }
  }

  private fun findExecRoot(path: Path): Path? =
    generateSequence(path) { it.parent }
      .firstOrNull { it.parent?.fileName?.toString() == "execroot" }

  private fun isValidJdkHome(path: Path): Boolean = path.exists() && JavaSdk.getInstance().isValidSdkHome(path.normalize().toString())
}
