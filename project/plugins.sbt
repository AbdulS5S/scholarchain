// Build plugins. Ledger rule: the third argument of each addSbtPlugin line is
// a pinned version value owned by dependency-updater; which plugins exist and
// every other line are owned by build-engineer.

// Formatting: scalafmtAll, scalafmtCheckAll, scalafmtSbt, scalafmtSbtCheck.
addSbtPlugin("org.scalameta" % "sbt-scalafmt" % "2.6.2")

// Fat jars for the hadoop and sparkAnalytics jobs (packageJobs).
addSbtPlugin("com.eed3si9n" % "sbt-assembly" % "2.5.0")

// Services container image (dockerLocal, Docker/publishLocal only).
addSbtPlugin("com.github.sbt" % "sbt-native-packager" % "1.13.0")

// dependencyTree, dependencyBrowseTree (bundled with sbt, no version).
addDependencyTreePlugin
