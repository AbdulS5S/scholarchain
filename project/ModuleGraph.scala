import sbt._

// The module DAG from CLAUDE.md ("Module boundaries"), as data. The build-level
// check `checkModuleGraph` (part of `sbt check`) fails if the wired project
// dependencies differ from this map, if a test-only project leaks into a
// production configuration, or if anything depends on `services`.
object ModuleGraph {

  // project id -> the project ids it may depend on (production, compile).
  val allowed: Map[String, Set[String]] = Map(
    "core" -> Set.empty,
    "hadoop" -> Set("core"),
    "entityResolution" -> Set("core"),
    "sparkAnalytics" -> Set("core", "entityResolution"),
    "storage" -> Set("core"),
    "rag" -> Set("core", "storage"),
    "services" -> Set("core", "storage", "rag"),
    // `datasets` (datasets/tests) holds dataset validation tests only.
    "datasets" -> Set.empty
  )

  // Projects that may depend on any production module, in test scope only.
  val testOnly: Set[String] = Set("tests")

  // The aggregate root may only aggregate; it has no classpath dependencies.
  val root = "root"

  /** Returns the list of violations; empty means the graph is as stated. */
  def violations(wired: Map[String, Seq[(String, Option[String])]]): Seq[String] = {
    val known = allowed.keySet ++ testOnly + root
    val unknown =
      (wired.keySet -- known).toSeq.sorted.map(p => s"project '$p' is not in ModuleGraph.allowed")
    val missing =
      (known -- wired.keySet).toSeq.sorted.map(p =>
        s"project '$p' is in ModuleGraph but not in the build"
      )

    val perProject = wired.toSeq.sortBy(_._1).flatMap { case (p, deps) =>
      val targets = deps.map(_._1).toSet
      // Test-only projects may reach services in test scope (checked below).
      val intoServices =
        if (targets.contains("services") && !testOnly.contains(p))
          Seq(s"'$p' depends on 'services'; no production project may")
        else Nil
      val intoTestOnly =
        (targets intersect testOnly).toSeq.sorted
          .map(t => s"'$p' depends on test-only project '$t'")
      val shape =
        if (p == root) {
          if (deps.nonEmpty)
            Seq(s"root must not have classpath dependencies: ${targets.mkString(", ")}")
          else Nil
        } else if (testOnly.contains(p)) {
          deps.flatMap { case (t, conf) =>
            val mappings =
              conf.getOrElse("compile->compile").split(';').map(_.trim).filter(_.nonEmpty)
            val bad = mappings.filterNot(_.startsWith("test->"))
            if (bad.nonEmpty)
              Seq(s"'$p' -> '$t' uses non-test configuration '${conf.getOrElse("compile")}'")
            else Nil
          }
        } else {
          allowed.get(p).toSeq.flatMap { ok =>
            val extra =
              (targets -- ok).toSeq.sorted.map(t => s"'$p' -> '$t' is not allowed by CLAUDE.md")
            val absent = (ok -- targets).toSeq.sorted
              .map(t => s"'$p' -> '$t' is required by CLAUDE.md but not wired")
            extra ++ absent
          }
        }
      intoServices ++ intoTestOnly ++ shape
    }
    unknown ++ missing ++ perProject
  }
}
