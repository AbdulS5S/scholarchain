package scholarchain.rag.workflow

import scholarchain.core.EvidenceId
import scholarchain.storage.ResearcherDirectory

enum ClaimStatus(val wire: String):
  case Verified extends ClaimStatus("VERIFIED")
  case PartiallySupported extends ClaimStatus("PARTIALLY_SUPPORTED")
  case Unsupported extends ClaimStatus("UNSUPPORTED")
  case Conflicting extends ClaimStatus("CONFLICTING")

/** `rendered` is the only text shown for a claim, always built by rag: the deterministic rendering
  * of typed kinds from evidence facts, the fixed TITLE template, or the DESCRIPTIVE rendering of
  * the cited semantic items' store fields. `shownIds` are the cited ids that exist in the bundle
  * (the only ids printed); `missingIds` counts cited ids that do not exist. Empty for removed
  * claims.
  */
final case class VerifiedClaim(
    claim: AnswerClaim,
    status: ClaimStatus,
    reason: String,
    rendered: String,
    shownIds: List[String] = Nil,
    missingIds: Int = 0
)

/** Claim verification (`claim-verification.v4`). The model's prose is never presented as verified:
  * typed claims are judged on their structured fields only and their text is rendered by [[Render]]
  * from the matched evidence. Rules, in order:
  *
  *   1. Cited ids must parse and exist. None exist: UNSUPPORTED. Some missing: at best
  *      PARTIALLY_SUPPORTED.
  *   2. Typed kinds (IDENTITY, COUNT, TEAM_SIZE, PATH_HOP, COMMUNITY, BRIDGE, TIME_WINDOW) need
  *      cited graph evidence of a compatible kind that covers every subject. PATH_HOP names exactly
  *      the two endpoints of the cited edge or hop (from the evidence facts). IDENTITY needs a
  *      researcher the resolver resolved. A value without an attribute is UNSUPPORTED.
  *   3. The attribute must belong to the kind's family and exist as a fact of the matched evidence;
  *      a stated value must equal that fact (else CONFLICTING); a stated window must equal the
  *      evidence window (else CONFLICTING; window-less evidence gives PARTIALLY_SUPPORTED and the
  *      window is not shown). Rendered numbers come only from the matched evidence facts.
  *   4. TITLE: the value equals a title from a fixed title field of one cited semantic item whose
  *      captured work id is in its entity ids, those entity ids cover every subject, and the title
  *      is not instruction-like; rendered as `Representative paper for <subjects>: "<title>"`.
  *      Never material for a graph question.
  *   5. DESCRIPTIVE: never VERIFIED and never material; its text is ignored. It must cite semantic
  *      items whose entity ids cover its subjects and is rendered from those items' store fields.
  *   6. Only cited ids that exist are ever printed; malformed ids are rejected at parse time.
  */
object ClaimVerifier:
  val Version: String = "claim-verification.v4"
  import ClaimStatus.*
  import ClaimKind as CK
  import GraphEvidenceKind as GK

  private val compatible: Map[ClaimKind, Set[GraphEvidenceKind]] = Map(
    CK.Identity -> Set(GK.Identity),
    CK.Count -> Set(
      GK.MetricRecord,
      GK.MetricRank,
      GK.CoauthorList,
      GK.PathSummary,
      GK.CommunityMembers,
      GK.CoauthorEdge,
      GK.Component,
      GK.Community
    ),
    CK.TeamSize -> Set(GK.MetricRecord, GK.MetricRank),
    CK.Bridge -> Set(GK.MetricRecord, GK.MetricRank),
    CK.TimeWindowClaim -> Set(GK.MetricRecord, GK.MetricRank),
    CK.PathHop -> Set(GK.PathHop, GK.CoauthorEdge, GK.CrossCommunityEdge),
    CK.Community -> Set(GK.Community, GK.Component, GK.CommunityMembers, GK.CrossCommunityEdge)
  )

  private def family(k: ClaimKind, attr: String): Boolean =
    val a = MetricFamilies.base(attr)
    k match
      case CK.Count => MetricFamilies.Count.contains(a)
      case CK.TeamSize => MetricFamilies.Team.contains(a)
      case CK.Bridge => MetricFamilies.Bridge.contains(a)
      case CK.TimeWindowClaim =>
        MetricFamilies.Count.contains(a) || MetricFamilies.Team.contains(a) || MetricFamilies.Bridge
          .contains(a)
      case CK.PathHop => MetricFamilies.Edge.contains(a)
      case CK.Community => MetricFamilies.Group.contains(a)
      case CK.Identity => MetricFamilies.Identity.contains(a)
      case _ => true

  /** Number screen (utility; no answer path shows model prose any more): any `\p{N}` code point in
    * the raw text, any digit code point after NFKC, an English number word, or a lowercase Roman
    * numeral of two or more letters.
    */
  def hasNumber(text: String): Boolean =
    val n = Screens.normalize(text)
    RawNumber.findFirstIn(text).isDefined || n.codePoints().anyMatch(Character.isDigit(_)) ||
    NumberWords.findFirstIn(n).isDefined || Roman
      .findFirstIn(n.toLowerCase(java.util.Locale.ROOT))
      .isDefined
  private val RawNumber = """\p{N}""".r
  private val Roman =
    """\b(?=[ivxlcdm]{2,}\b)m{0,4}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})\b""".r
  private val NumberWords =
    ("""(?iu)\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|""" +
      """fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|""" +
      """seventy|eighty|ninety|hundreds?|thousands?|millions?|billions?|dozens?|once|twice|""" +
      """thrice|single|double|triple|first|second|third|several|many|numerous|dozen)\b""").r

  def verify(c: AnswerClaim, b: EvidenceBundle): VerifiedClaim =
    def out(s: ClaimStatus, r: String) = VerifiedClaim(c, s, r, "")
    val parsed = c.evidenceIds.map(s => s -> EvidenceId.parse(s).toOption.filter(b.exists))
    val existing = parsed.flatMap(_._2)
    val someMissing = parsed.exists(_._2.isEmpty)
    def soften(r0: VerifiedClaim): VerifiedClaim =
      val r = r0.copy(shownIds = existing.map(_.value), missingIds = parsed.count(_._2.isEmpty))
      if r.status == Verified && someMissing then
        r.copy(
          status = PartiallySupported,
          reason = r.reason + "; some cited evidence ids do not exist"
        )
      else r
    if c.evidenceIds.isEmpty then out(Unsupported, "claim cites no evidence")
    else if existing.isEmpty then out(Unsupported, "no cited evidence id exists in the bundle")
    else
      val graph = existing.flatMap(b.graphEvidence)
      val semantic = existing.flatMap(b.semanticEvidence)
      soften(c.kind match
        case CK.Descriptive => descriptive(c, semantic)
        case CK.Title => title(c, semantic)
        case k if graph.isEmpty =>
          out(Unsupported, s"semantic context cannot support a ${k.wire} claim")
        case k => structural(c, k, graph, b))

  /** DESCRIPTIVE: never VERIFIED and never material. The model's text is ignored
    * (answer-claims.v5). Rendered from the cited semantic items' store fields only (index, doc
    * type, entity ids, similarity, source pointer, evidence id), never excerpt prose. The cited
    * items' entity ids must cover every subject; without cited semantic items it is UNSUPPORTED.
    */
  private def descriptive(c: AnswerClaim, semantic: List[SemanticEvidence]) =
    def out(st: ClaimStatus, r: String, shown: String = "") = VerifiedClaim(c, st, r, shown)
    val covered = semantic.flatMap(_.item.entityIds).toSet
    if semantic.isEmpty then out(Unsupported, "descriptive claim cites no semantic context")
    else if c.subjects.isEmpty || !c.subjects.forall(covered.contains) then
      out(Unsupported, "cited semantic items do not cover the claim subjects")
    else
      out(
        PartiallySupported,
        "descriptive context, not verified against the graph",
        semantic.map(Render.semanticItem).mkString(" | ")
      )

  /** TITLE: rendered as `Representative paper for <subjects>: "<title>"`. The value must equal
    * (both sides normalized the same way) a title parsed from a fixed title field of one cited item
    * ([[Screens.titles]]) whose work id is in that item's entity ids, the item's entity ids must
    * cover every subject, and the title must not be instruction-like. The model's text is ignored.
    */
  private def title(c: AnswerClaim, semantic: List[SemanticEvidence]) =
    def out(st: ClaimStatus, r: String, shown: String = "") = VerifiedClaim(c, st, r, shown)
    val v = c.value.map(Screens.normalize).getOrElse("")
    if c.subjects.isEmpty then out(Unsupported, "title claim names no subject")
    else if v.isEmpty then out(Unsupported, "title claim states no title")
    else if Untrusted.looksLikeInstruction(v) then out(Unsupported, "title is instruction-like")
    else
      semantic.find(s =>
        Screens.titles(s.item).contains(v) && c.subjects.forall(s.item.entityIds.contains)
      ) match
        case Some(s) =>
          out(
            Verified,
            "title equals a fixed title field of cited source text covering every subject",
            s"Representative paper for ${c.subjects.mkString(", ")}: \"$v\" [${Render.semanticItem(s)}]"
          )
        case None =>
          out(
            Unsupported,
            "title is not a fixed title field of cited source text for these subjects"
          )

  /** Endpoint pair of edge-like evidence, from its facts (never from the claim). */
  private def endpoints(e: GraphEvidence): Option[Set[String]] = e.kind match
    case GK.PathHop | GK.CrossCommunityEdge =>
      for
        f <- e.factsNamed("from_id").headOption
        t <- e.factsNamed("to_id").headOption
      yield Set(f.value, t.value)
    case GK.CoauthorEdge => Option.when(e.subjects.size == 2)(e.subjects.toSet)
    case _ => None

  private def structural(
      c: AnswerClaim,
      k: ClaimKind,
      graph: List[GraphEvidence],
      b: EvidenceBundle
  ) =
    def out(s: ClaimStatus, r: String, shown: String = "") = VerifiedClaim(c, s, r, shown)
    val kinds = compatible.getOrElse(k, Set.empty)
    val covering =
      if k == CK.PathHop then
        graph.filter(e => kinds.contains(e.kind) && endpoints(e).contains(c.subjects.toSet))
      else graph.filter(e => kinds.contains(e.kind) && c.subjects.forall(e.subjects.contains))
    if c.subjects.isEmpty then out(Unsupported, "claim names no subject")
    else if k == CK.PathHop && (c.subjects.distinct.size != 2) then
      out(Unsupported, "a PATH_HOP claim names exactly the two endpoints of its edge")
    else if c.attribute.isEmpty && c.value.isDefined then
      out(Unsupported, "a value without an attribute")
    else if k == CK.Identity && !c.subjects.forall(s => b.resolvedIds.exists(_.value == s)) then
      out(Unsupported, "identity is not resolved in this bundle")
    else if covering.isEmpty then
      out(Unsupported, "cited evidence does not cover the claim subjects and kind")
    else
      c.attribute match
        case None if k == CK.PathHop =>
          out(Verified, "edge between the two endpoints exists", Render.typed(covering.head, None))
        case None => out(Unsupported, s"${k.wire} claim names no attribute")
        case Some(a) if !family(k, a) =>
          out(Unsupported, s"attribute $a is not a ${k.wire} measure")
        case Some(a) =>
          val matching = covering.flatMap(e =>
            e.factsNamed(a)
              .filter(f => c.subjects.contains(f.subjectId) || f.subjectId == e.key)
              .map(e -> _)
          )
          if matching.isEmpty then out(Unsupported, s"no stored fact $a for the claim subjects")
          else
            val valued = c.value.fold(matching)(v =>
              matching.filter((_, f) =>
                if a == "display_name" then sameName(v, f.value) else Num.same(v, f.value)
              )
            )
            if valued.isEmpty then out(Conflicting, s"stated $a differs from the stored value")
            else
              (c.window, k) match
                case (None, CK.TimeWindowClaim) =>
                  out(Unsupported, "time-window claim states no window")
                case (None, _) =>
                  val (e, f) = valued.head
                  out(Verified, "matches stored fact", Render.typed(e, Some(f)))
                case (Some(w), _) =>
                  valued.find(_._1.window.contains(w)) match
                    case Some((e, f)) =>
                      out(Verified, "matches stored fact and window", Render.typed(e, Some(f)))
                    case None if valued.forall(_._1.window.isEmpty) =>
                      val (e, f) = valued.head
                      out(
                        PartiallySupported,
                        "evidence is not window-scoped; the stated window is not shown",
                        Render.typed(e, Some(f))
                      )
                    case None => out(Conflicting, "stated window differs from the evidence window")

  private def sameName(a: String, b: String) =
    ResearcherDirectory.normalize(a) == ResearcherDirectory.normalize(b)

  def verifyAll(cs: List[AnswerClaim], b: EvidenceBundle): List[VerifiedClaim] =
    cs.map(verify(_, b))

/** Text screens for the only model prose that is ever shown (DESCRIPTIVE, labelled unverified). */
object Screens:
  /** NFKC, format characters (zero-width and similar) removed, one line. */
  def normalize(s: String): String =
    Untrusted.clean(
      java.text.Normalizer
        .normalize(s, java.text.Normalizer.Form.NFKC)
        .replaceAll("\\p{Cf}", ""),
      600
    )

  private val PaperTitle =
    """^Representative paper \[[^\]]*\] Title: (.+?) Work: (work:\S+) Year: """.r

  /** Titles from the one fixed title field only, normalized like claim values: the `Title:` field
    * at its fixed position of a representative-paper (`paper_summary`) document. No other document
    * type and no other field is parsed. The captured work id must be one of the item's entity ids.
    */
  def titles(item: scholarchain.rag.semantic.SemanticContextItem): List[String] =
    val fromPaper =
      if item.docType != "paper_summary" then Nil
      else PaperTitle.findFirstMatchIn(item.excerpt).map(m => (m.group(1), m.group(2))).toList
    fromPaper.collect {
      case (t, w) if item.entityIds.contains(w) => normalize(t)
    }

object Render:
  /** One semantic item from its store fields only (no excerpt prose). */
  def semanticItem(s: SemanticEvidence): String =
    val i = s.item
    def cl(x: String) = Untrusted.clean(x, 160)
    s"${cl(i.index)} ${cl(i.docType)}; entities ${i.entityIds.map(cl).mkString(", ")}; " +
      s"similarity ${Num.render(i.score)}; source ${cl(i.s3Ref)} (${s.id.value})"

  import GraphEvidenceKind as GK
  private def w(e: GraphEvidence) = e.window.fold("")(x => s" in ${x.startYear}-${x.endYear}")
  private def f(e: GraphEvidence, n: String) = e.factsNamed(n).headOption.map(_.value)
  private def volume(m: String) =
    if m == "weightedDegree" then " (collaboration volume W_r, not the single strongest pair)"
    else ""

  def typed(
      e: GraphEvidence,
      fact: Option[scholarchain.rag.semantic.GraphFact]
  ): String =
    val name = fact.map(_.name).getOrElse("")
    val sid = fact.map(_.subjectId).getOrElse(e.key)
    e.kind match
      case GK.MetricRank =>
        val m = MetricFamilies.base(name)
        s"Rank ${f(e, m + "_rank").getOrElse("?")} by $m${volume(m)}${w(e)}: $sid with $m = ${f(e, m).getOrElse("?")}."
      case GK.MetricRecord =>
        s"$sid has $name${volume(name)} = ${fact.map(_.value).getOrElse("?")}${w(e)}."
      case GK.Identity =>
        if name == "display_name" || name.isEmpty then
          s"Researcher $sid is ${f(e, "display_name").getOrElse("?")}."
        else s"Researcher $sid: $name = ${fact.map(_.value).getOrElse("?")}."
      case GK.CoauthorList =>
        if name == "limit_reached" then
          s"The coauthor list for ${e.subjects.mkString(", ")} reached its limit: ${fact.map(_.value).getOrElse("?")}."
        else
          s"${f(e, "returned_coauthor_count").getOrElse("?")} direct coauthor edges were returned for ${e.subjects.mkString(", ")}${w(e)}."
      case GK.PathSummary =>
        s"The shortest coauthorship path between ${e.subjects.mkString(" and ")} has ${f(e, "path_length_hops").getOrElse("?")} hops${w(e)}."
      case GK.PathHop =>
        s"Path hop between ${f(e, "from_id").getOrElse("?")} and ${f(e, "to_id").getOrElse("?")}: joint publications " +
          s"${f(e, "edge_weight").getOrElse("?")}, collaboration years ${f(e, "first_year").getOrElse("?")}-${f(e, "last_year").getOrElse("?")}, " +
          s"supporting works ${f(e, "supporting_work_ids").getOrElse("")} (edge ${e.key})${w(e)}."
      case GK.CoauthorEdge =>
        s"${e.subjects.mkString(" and ")} coauthored ${f(e, "shared_works").getOrElse("?")} shared works${w(e)} (edge ${e.key})."
      case GK.Component =>
        s"${e.key} is in connected component ${f(e, "component_id").getOrElse("?")}" + f(
          e,
          "component_size"
        ).fold(".")(s => s" of size $s.")
      case GK.Community =>
        if name == "coreness" then s"${e.key} has coreness ${fact.map(_.value).getOrElse("?")}."
        else
          s"${e.key} is in community ${f(e, "community_id").getOrElse("?")}" + f(
            e,
            "community_size"
          ).fold(".")(s => s" of size $s.")
      case GK.CommunityMembers =>
        if name == "member_id" then
          s"${fact.map(_.value).getOrElse("?")} is a returned member of community ${e.key}."
        else
          s"${f(e, "returned_member_count").getOrElse("?")} members of community ${e.key} were returned."
      case GK.CrossCommunityEdge =>
        s"Cross-community edge between ${f(e, "from_id").getOrElse("?")} and ${f(e, "to_id").getOrElse("?")} into community " +
          s"${f(e, "other_community_id").getOrElse("?")}, joint publications ${f(e, "edge_weight").getOrElse("?")}${w(e)}."
