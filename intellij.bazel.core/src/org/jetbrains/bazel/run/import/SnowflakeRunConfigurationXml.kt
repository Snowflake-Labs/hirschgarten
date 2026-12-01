package org.jetbrains.bazel.run.import

import org.jdom.Element
import org.jetbrains.annotations.ApiStatus

/**
 * Snowflake: helpers for importing run configurations shared with Google's Bazel plugin
 * (see [ImportRunConfigurationsSyncHook]).
 */
@ApiStatus.Internal
object SnowflakeRunConfigurationXml {
  const val SHELL_SCRIPT_RUN_CONFIG_TYPE: String = "ShConfigurationType"
  const val GOOGLE_BAZEL_BEFORE_RUN_TASK_ID: String = "Blaze.BeforeRunTask"
  private val SHELL_SCRIPT_PATH_OPTIONS = setOf("SCRIPT_TEXT", "SCRIPT_PATH", "SCRIPT_OPTIONS", "SCRIPT_WORKING_DIRECTORY")

  /** Google's plugin writes one `blaze-user-flag` element per flag; join them all, not only the first. */
  fun blazeUserFlags(blazeSettings: Element, rewritePath: (String) -> String): String? =
    blazeSettings.getChildren("blaze-user-flag")
      .mapNotNull { it.text?.let(rewritePath) }
      .joinToString(" ")
      .ifEmpty { null }

  /** A copy of a shell script configuration with its path-like options rewritten. */
  fun rewriteShellScriptPaths(configuration: Element, rewritePath: (String) -> String): Element =
    configuration.clone().apply {
      getChildren("option")
        .filter { it.getAttributeValue("name") in SHELL_SCRIPT_PATH_OPTIONS }
        .forEach { option -> option.getAttributeValue("value")?.let { option.setAttribute("value", rewritePath(it)) } }
    }
}
