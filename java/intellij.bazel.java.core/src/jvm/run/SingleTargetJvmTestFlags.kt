package org.jetbrains.bazel.jvm.run

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bsp.protocol.TestParams

/**
 * Snowflake (ported from development-261, #10): a JVM test run through Bazel for a single target (gutter icon,
 * rerun) never reuses a cached result, streams its output and runs `TestRunner` standalone. A flag the user already
 * set in the run configuration wins.
 */
@ApiStatus.Internal
fun TestParams.withSingleTargetJvmTestFlags(): TestParams {
  if (targets.size != 1) return this
  val userFlags = additionalBazelParams
  fun isSet(vararg prefixes: String) = userFlags.any { flag -> prefixes.any { flag.startsWith(it) } }
  val defaults = buildList {
    if (!isSet("--test_output")) add("--test_output=streamed")
    if (!isSet("--strategy", "--test_strategy")) add("--strategy=TestRunner=standalone")
    if (!isSet("--cache_test_results", "--nocache_test_results")) add("--cache_test_results=no")
  }
  // Bazel lets the last occurrence of a flag win, so the defaults go before the user's flags
  return copy(additionalBazelParams = defaults + userFlags)
}
