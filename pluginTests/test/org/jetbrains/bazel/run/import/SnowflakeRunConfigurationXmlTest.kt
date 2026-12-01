package org.jetbrains.bazel.run.import

import com.intellij.openapi.util.JDOMUtil
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

internal class SnowflakeRunConfigurationXmlTest {
  private val rewrite: (String) -> String = { it.replace("\$PROJECT_DIR$/..", "/repo") }

  @Test
  fun `joins every blaze-user-flag`() {
    val blazeSettings = JDOMUtil.load(
      """
      <blaze-settings handler-id="BlazeCommandGenericRunConfigurationHandlerProvider" blaze-command="test">
        <blaze-target>//foo:FooTest</blaze-target>
        <blaze-user-flag>--config=ci</blaze-user-flag>
        <blaze-user-flag>--test_env=ROOT=${'$'}PROJECT_DIR${'$'}/..</blaze-user-flag>
      </blaze-settings>
      """.trimIndent(),
    )

    SnowflakeRunConfigurationXml.blazeUserFlags(blazeSettings, rewrite) shouldBe "--config=ci --test_env=ROOT=/repo"
  }

  @Test
  fun `no blaze-user-flag gives null`() {
    SnowflakeRunConfigurationXml.blazeUserFlags(JDOMUtil.load("<blaze-settings/>"), rewrite) shouldBe null
  }

  @Test
  fun `rewrites only the path options of a shell script configuration`() {
    val configuration = JDOMUtil.load(
      """
      <configuration name="setup" type="ShConfigurationType">
        <option name="SCRIPT_PATH" value="${'$'}PROJECT_DIR${'$'}/../tools/setup.sh" />
        <option name="SCRIPT_WORKING_DIRECTORY" value="${'$'}PROJECT_DIR${'$'}/.." />
        <option name="INTERPRETER_PATH" value="${'$'}PROJECT_DIR${'$'}/../bin/bash" />
      </configuration>
      """.trimIndent(),
    )

    val rewritten = SnowflakeRunConfigurationXml.rewriteShellScriptPaths(configuration, rewrite)

    rewritten.getChildren("option").associate { it.getAttributeValue("name") to it.getAttributeValue("value") } shouldBe mapOf(
      "SCRIPT_PATH" to "/repo/tools/setup.sh",
      "SCRIPT_WORKING_DIRECTORY" to "/repo",
      "INTERPRETER_PATH" to "\$PROJECT_DIR$/../bin/bash",
    )
    // the source element is left untouched
    configuration.getChildren("option").first().getAttributeValue("value") shouldBe "\$PROJECT_DIR$/../tools/setup.sh"
  }
}
