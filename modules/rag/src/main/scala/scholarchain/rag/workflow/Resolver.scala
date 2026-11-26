package scholarchain.rag.workflow

import scholarchain.core.{InstitutionId, ResearcherId}
import scholarchain.storage.{ResearcherCandidate, ResearcherDirectory}

/** Identity-resolution policy (`resolver-policy.v2`). The directory returns every candidate whose
  * normalized name matches; this policy decides, and never picks one silently:
  *
  *   1. No candidate: `Unresolved` (abstain).
  *   2. Any chosen candidate (single or chosen by context) with a stored `matchConfidence` below
  *      [[MinMatchConfidence]]: `LowConfidence` (abstain). A single candidate otherwise: `Resolved`
  *      (a missing stored confidence is reported as unknown, never invented).
  *   3. Several candidates: each gets a context score, +1 when an affiliation equals the
  *      institution bound to this name (the plan's `institutionOf`, or the only name), and +1 when
  *      a top coauthor is another researcher already resolved in the same question, if coauthor
  *      context is allowed. `Resolved` only when the best score is at least [[ContextMargin]] above
  *      the runner-up; otherwise `Ambiguous` with every candidate returned (abstain). A context
  *      decision records its basis and the competing candidate ids, which the answer and the audit
  *      disclose.
  *   4. Coauthor context is never used for SHORTEST_PATH or DIRECT_COAUTHORS, where it would
  *      pre-decide the answer. `matchConfidence` is never used to choose between different people.
  */
object ResearcherResolver:
  val PolicyVersion: String = "resolver-policy.v2"
  val MinMatchConfidence: Double = 0.5
  val ContextMargin: Int = 1
  val CandidateLimit: Int = 10

  def institutionMatches(c: ResearcherCandidate, institution: String): Boolean =
    val id = InstitutionId.fromName(institution).value
    c.affiliations.exists(a =>
      a == id || ResearcherDirectory.normalize(a) == ResearcherDirectory.normalize(institution)
    )

  private def lowConf(c: ResearcherCandidate) = c.matchConfidence.exists(_ < MinMatchConfidence)

  def resolveOne(
      dir: ResearcherDirectory,
      name: String,
      institution: Option[String],
      context: List[ResearcherId]
  ): Either[String, ResolutionRecord] =
    val norm = ResearcherDirectory.normalize(name)
    def rec(
        st: ResolutionStatus,
        chosen: Option[ResearcherId],
        cs: List[ResearcherCandidate],
        why: String,
        basis: ResolutionBasis,
        competing: List[ResearcherId] = Nil
    ) =
      ResolutionRecord(name, st, chosen, cs, why, basis, competing)
    if norm.trim.isEmpty then
      Right(
        rec(
          ResolutionStatus.Unresolved,
          None,
          Nil,
          "name is empty after normalization",
          ResolutionBasis.NoCandidate
        )
      )
    else
      dir.candidates(norm, CandidateLimit).map {
        case Nil =>
          rec(
            ResolutionStatus.Unresolved,
            None,
            Nil,
            "no researcher matches this name",
            ResolutionBasis.NoCandidate
          )
        case List(c) if lowConf(c) =>
          rec(
            ResolutionStatus.LowConfidence,
            None,
            List(c),
            s"only candidate has stored match confidence below $MinMatchConfidence",
            ResolutionBasis.SingleCandidate
          )
        case List(c) =>
          val conf = c.matchConfidence.fold("not stored")(_.toString)
          rec(
            ResolutionStatus.Resolved,
            Some(c.researcherId),
            List(c),
            s"single candidate; match confidence $conf",
            ResolutionBasis.SingleCandidate
          )
        case cs =>
          def inst(c: ResearcherCandidate) = institution.exists(institutionMatches(c, _))
          def co(c: ResearcherCandidate) = c.topCoauthorIds.exists(context.contains)
          def score(c: ResearcherCandidate) = (if inst(c) then 1 else 0) + (if co(c) then 1 else 0)
          val ranked = cs.map(c => c -> score(c)).sortBy((c, s) => (-s, c.researcherId.value))
          val (best, bs) = ranked.head
          val second = ranked(1)._2
          val others = cs.map(_.researcherId).filterNot(_ == best.researcherId).sortBy(_.value)
          if bs > 0 && bs - second >= ContextMargin then
            val basis =
              if inst(best) && co(best) then ResolutionBasis.InstitutionAndCoauthor
              else if inst(best) then ResolutionBasis.Institution
              else ResolutionBasis.CoauthorContext
            if lowConf(best) then
              rec(
                ResolutionStatus.LowConfidence,
                None,
                cs,
                s"${cs.size} candidates; the one chosen by context has stored match confidence below $MinMatchConfidence",
                basis,
                others
              )
            else
              rec(
                ResolutionStatus.Resolved,
                Some(best.researcherId),
                cs,
                s"${cs.size} candidates share this name; chosen by $basis (score $bs vs $second)",
                basis,
                others
              )
          else
            rec(
              ResolutionStatus.Ambiguous,
              None,
              cs,
              s"${cs.size} candidates share this name and the question does not distinguish them",
              ResolutionBasis.NotDistinguished,
              cs.map(_.researcherId).sortBy(_.value)
            )
      }

  /** Resolves names in order. The institution applies only to `institutionOf` (or to the only
    * name). When `coauthorContext` is true, names resolved earlier become coauthor context and an
    * ambiguous name is retried once with the full context.
    */
  def resolve(
      dir: ResearcherDirectory,
      names: List[String],
      institution: Option[String],
      institutionOf: Option[String],
      coauthorContext: Boolean
  ): Either[String, List[ResolutionRecord]] =
    def instFor(n: String) =
      institution.filter(_ =>
        institutionOf.contains(n) || (institutionOf.isEmpty && names.size == 1)
      )
    def pass(ctx: List[ResearcherId]) =
      QueryPlan.traverse(names)(n => resolveOne(dir, n, instFor(n), ctx))
    pass(Nil).flatMap { first =>
      val ctx = first.flatMap(_.chosen)
      if coauthorContext && first.exists(_.status == ResolutionStatus.Ambiguous) && ctx.nonEmpty
      then pass(ctx)
      else Right(first)
    }
