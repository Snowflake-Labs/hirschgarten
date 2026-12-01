package org.jetbrains.bazel.workspace.importer

import com.intellij.openapi.projectRoots.JavaSdk
import io.kotest.matchers.shouldBe
import org.jetbrains.bazel.test.framework.BazelTestApplication
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

@BazelTestApplication
internal class JvmWrapperJdkHomeResolverTest {
  @TempDir
  lateinit var outputBase: Path

  private lateinit var realJdk: Path
  private lateinit var execRoot: Path
  private lateinit var wrapperHome: Path

  @BeforeEach
  fun setUp() {
    realJdk = Path(System.getProperty("java.home"))
    assumeTrue(JavaSdk.getInstance().isValidSdkHome(realJdk.toString()), "test runtime is not a full JDK: $realJdk")
    execRoot = outputBase.resolve("execroot/_main")
    wrapperHome = execRoot.resolve("bazel-out/k8-fastbuild/bin/third_party/rules_java/toolchains/jdk25_jvm_wrapper_wrapper_script")
    wrapperHome.resolve("bin").createDirectories()
  }

  @Test
  fun `returns a valid JDK home unchanged`() {
    JvmWrapperJdkHomeResolver.resolve(realJdk) shouldBe realJdk
  }

  @Test
  fun `resolves the literal real_java path from the wrapper script`() {
    val remoteJdk = linkExternalJdk("rules_java++toolchains+remotejdk25_linux_aarch64")
    // decoy: a JDK the version hint would also pick, so only the script can select remoteJdk
    linkExternalJdk("rules_java++toolchains+remotejdk25_linux")
    writeWrapper(
      """
      #!/usr/bin/env bash
      # JavaBuilder launcher: sets -Xmx based on the build environment, then exec's
      # external/rules_java++toolchains+remotejdk25_linux_aarch64/bin/java (substituted at Bazel analysis time).
      if [[ -n "${'$'}{JAVA_RUNFILES:-}" ]]; then
        real_java="${'$'}{JAVA_RUNFILES}/rules_java++toolchains+remotejdk25_linux_aarch64/bin/java"
      else
        real_java="external/rules_java++toolchains+remotejdk25_linux_aarch64/bin/java"
      fi
      exec "${'$'}{real_java}" "${'$'}{jvm_args[@]}" "${'$'}@"
      """.trimIndent(),
    )

    JvmWrapperJdkHomeResolver.resolve(wrapperHome) shouldBe remoteJdk
  }

  @Test
  fun `ignores the javac pass-through and falls back to the version hint`() {
    linkExternalJdk("rules_java++toolchains+remotejdk17_linux")
    val jdk25 = linkExternalJdk("rules_java++toolchains+remotejdk25_linux")
    writeWrapper(
      """
      #!/bin/bash
      exec "${'$'}{JAVA_RUNFILES}/rules_java++toolchains+remotejdk25_linux/bin/javac" "${'$'}@"
      """.trimIndent(),
    )

    JvmWrapperJdkHomeResolver.resolve(wrapperHome) shouldBe jdk25
  }

  @Test
  fun `returns the input when nothing resolves`() {
    writeWrapper("#!/bin/bash\nexec \"${'$'}{real_java}\" \"${'$'}@\"\n")

    JvmWrapperJdkHomeResolver.resolve(wrapperHome) shouldBe wrapperHome
  }

  private fun linkExternalJdk(repoName: String): Path {
    val link = execRoot.resolve("external").createDirectories().resolve(repoName)
    Files.createSymbolicLink(link, realJdk)
    return link
  }

  private fun writeWrapper(content: String) {
    wrapperHome.resolve("bin/java").writeText(content)
  }
}
