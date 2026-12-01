package org.jetbrains.bazel.sync.workspace.snapshot

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.bazel.commons.RuleType
import org.jetbrains.bazel.label.Label
import org.jetbrains.bazel.label.ResolvedLabel
import org.jetbrains.bazel.label.SingleTarget
import org.jetbrains.bazel.target.TargetStorage
import org.jetbrains.bazel.target.getBuildTarget
import org.jetbrains.bazel.target.getTargetInfo
import org.jetbrains.bsp.protocol.BuildTarget
import org.jetbrains.bsp.protocol.id

/*
 * Snowflake: our test macros generate a test target `//pkg:FooTest` with no sources, plus a library
 * `//pkg:FooTest.testlib` (or `//pkg:FooTest-test-lib`) that holds the test sources. The IDE must treat the
 * library sources as test sources that run through the owning test target.
 */

@ApiStatus.Internal
val TESTLIB_SUFFIXES: List<String> = listOf(".testlib", "-test-lib")

/** Returns the owner target name for a testlib target name, or `null` if [targetName] has no testlib suffix. */
@ApiStatus.Internal
fun stripTestlibSuffix(targetName: String): String? =
  TESTLIB_SUFFIXES.firstOrNull { targetName.length > it.length && targetName.endsWith(it) }
    ?.let { targetName.removeSuffix(it) }

@ApiStatus.Internal
fun Label.hasTestlibSuffix(): Boolean = stripTestlibSuffix(targetName) != null

/** Candidate testlib labels of a test target, in [TESTLIB_SUFFIXES] order. */
private fun Label.testlibCandidates(): List<Label> {
  if (this !is ResolvedLabel) return emptyList()
  return TESTLIB_SUFFIXES.map { suffix -> copy(target = SingleTarget(targetName + suffix)) }
}

private fun BuildTarget.isSourcelessTest(): Boolean = kind.ruleType == RuleType.TEST && sources.isEmpty()

/** Maps each testlib target to the no-source test target that owns it. */
@ApiStatus.Internal
fun findTestlibOwners(targets: Collection<BuildTarget>): Map<Label, Label> {
  val labels = targets.mapTo(HashSet(targets.size)) { it.id }
  val testlibToOwner = HashMap<Label, Label>()
  for (target in targets) {
    if (!target.isSourcelessTest()) continue
    val testlib = target.id.testlibCandidates().firstOrNull { it in labels } ?: continue
    testlibToOwner[testlib] = target.id
  }
  return testlibToOwner
}

/**
 * Puts the owning test target first among the executable targets of each testlib, so that run gutters in testlib
 * sources offer the test target even when the test does not depend on its testlib in the target graph.
 */
@ApiStatus.Internal
fun withTestlibOwners(executableTargets: Map<Label, List<Label>>, targets: Collection<BuildTarget>): Map<Label, List<Label>> {
  val testlibToOwner = findTestlibOwners(targets)
  if (testlibToOwner.isEmpty()) return executableTargets
  val result = HashMap(executableTargets)
  for ((testlib, owner) in testlibToOwner) {
    result[testlib] = listOf(owner) + executableTargets[testlib].orEmpty().filter { it != owner }
  }
  return result
}

/**
 * Replaces each no-source test target in [labels] with its testlib. A new file evaluated against the BUILD file
 * resolves to the macro name (the test target), but the testlib owns the sources and the module.
 */
@ApiStatus.Internal
fun TargetStorage.remapTestlibOwners(labels: Collection<Label>): List<Label> =
  labels.map { label ->
    if (getTargetInfo(label)?.kind?.ruleType != RuleType.TEST) return@map label
    val testlib = label.testlibCandidates().firstOrNull { getTargetInfo(it) != null } ?: return@map label
    if (getBuildTarget(label)?.isSourcelessTest() == true) testlib else label
  }.distinct()
