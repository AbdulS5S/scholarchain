package scholarchain.er.features

import scholarchain.core.MatchFeature
import scholarchain.er.model.{EntityRecord, Kinds, NormalizedIds}
import scholarchain.er.normalize.{Names, Text}

/** A feature value in [0, 1], or `None` when an input is absent (explicit missing). */
final case class FeatureValue(name: String, value: Option[Double])

/** A named, documented, deterministic match feature. */
final case class FeatureDef(
    name: String,
    kind: String,
    description: String,
    compute: (Features.Ctx, Features.Ctx) => Option[Double]
)

/** Feature functions, version `er-features-v2`. Every value is rounded to 6 decimals. */
object Features:

  /** Text normalization the features are computed with. v1 used `er-normalize-v1`; v2 (Phase 11
    * repair 09) uses `er-normalize-v2` (core `normalizeTextV3`). Feature functions are otherwise
    * unchanged.
    */
  val NormalizeVersion: String = scholarchain.er.normalize.Text.Version
  val Version: String = "er-features-v2"

  /** Per-record precomputation shared by all features. */
  final case class Ctx(record: EntityRecord, ids: NormalizedIds, sourceReliability: Double)

  def round6(d: Double): Double = math.rint(d * 1e6) / 1e6

  // ---------------------------------------------------------------- similarity primitives

  /** Jaro-Winkler similarity (prefix scale 0.1, max prefix 4). Empty strings give 0. */
  def jaroWinkler(a: String, b: String): Double =
    if a.isEmpty || b.isEmpty then 0.0
    else if a == b then 1.0
    else
      val window = math.max(0, math.max(a.length, b.length) / 2 - 1)
      val aM = Array.fill(a.length)(false)
      val bM = Array.fill(b.length)(false)
      var matches = 0
      for i <- a.indices do
        val lo = math.max(0, i - window)
        val hi = math.min(b.length - 1, i + window)
        var j = lo
        var found = false
        while !found && j <= hi do
          if !bM(j) && a(i) == b(j) then
            aM(i) = true; bM(j) = true; matches += 1; found = true
          j += 1
      if matches == 0 then 0.0
      else
        val aS = a.indices.filter(aM).map(a(_))
        val bS = b.indices.filter(bM).map(b(_))
        val transpositions = aS.zip(bS).count((x, y) => x != y) / 2.0
        val m = matches.toDouble
        val jaro = (m / a.length + m / b.length + (m - transpositions) / m) / 3.0
        val prefix = a.zip(b).take(4).takeWhile((x, y) => x == y).size
        jaro + prefix * 0.1 * (1.0 - jaro)

  def jaccard[A](a: Set[A], b: Set[A]): Option[Double] =
    if a.isEmpty || b.isEmpty then None else Some((a & b).size.toDouble / (a | b).size)

  /** Sørensen-Dice coefficient over character bigrams (multiset). */
  def bigramDice(a: String, b: String): Double =
    def grams(s: String): Map[String, Int] =
      s.sliding(2).filter(_.length == 2).toList.groupBy(identity).view.mapValues(_.size).toMap
    if a.isEmpty || b.isEmpty then 0.0
    else if a == b then 1.0
    else
      val (ga, gb) = (grams(a), grams(b))
      val total = ga.values.sum + gb.values.sum
      if total == 0 then 0.0
      else 2.0 * ga.map((g, n) => math.min(n, gb.getOrElse(g, 0))).sum / total

  // ---------------------------------------------------------------- feature functions

  /** researcher_name_similarity: 0.7 * JW(family) + 0.3 * given agreement, where given agreement is
    * JW of the first given tokens when both are full names, else 1/0 on the first initial, and 0.5
    * when either side has no given name. Missing when either family name is empty.
    */
  def researcherNameSimilarity(a: Ctx, b: Ctx): Option[Double] =
    val (x, y) = (Names.parse(a.record.name), Names.parse(b.record.name))
    if x.family.isEmpty || y.family.isEmpty then None
    else
      val givenAgree = (x.givenNames.headOption, y.givenNames.headOption) match
        case (Some(g1), Some(g2)) if g1.length > 1 && g2.length > 1 => jaroWinkler(g1, g2)
        case (Some(g1), Some(g2)) => if g1.head == g2.head then 1.0 else 0.0
        case _ => 0.5
      Some(0.7 * jaroWinkler(x.family, y.family) + 0.3 * givenAgree)

  /** initials_compatibility: 0 when the initial sequences are not prefix-compatible or the first
    * full given names differ; 1 when both first given names are full and equal and initials are
    * compatible; 0.75 when compatible by initials only. Missing when either has no given name.
    */
  def initialsCompatibility(a: Ctx, b: Ctx): Option[Double] =
    val (x, y) = (Names.parse(a.record.name), Names.parse(b.record.name))
    if x.givenNames.isEmpty || y.givenNames.isEmpty then None
    else
      val (i, j) = (x.initials, y.initials)
      val prefixOk = i.startsWith(j) || j.startsWith(i)
      if !prefixOk then Some(0.0)
      else if x.hasFullGiven && y.hasFullGiven then
        Some(if x.givenNames.head == y.givenNames.head then 1.0 else 0.0)
      else Some(0.75)

  /** author_order: 1 - |rA - rB| where r = position / (teamSize - 1) (0 for a single author).
    * Missing when either position or team size is unknown.
    */
  def authorOrder(a: Ctx, b: Ctx): Option[Double] =
    def rel(r: EntityRecord): Option[Double] =
      for
        p <- r.position
        n <- r.teamSize
        if n >= 1 && p >= 0 && p < n
      yield if n == 1 then 0.0 else p.toDouble / (n - 1)
    for ra <- rel(a.record); rb <- rel(b.record) yield 1.0 - math.abs(ra - rb)

  /** coauthor_overlap (researcher) / author_overlap (work): Jaccard of coauthor keys (family name
    * plus first initial). Missing when either list is empty.
    */
  def nameListOverlap(a: Ctx, b: Ctx): Option[Double] =
    def keys(r: EntityRecord) = r.coauthors.map(Names.coauthorKey).filter(_.nonEmpty).toSet
    jaccard(keys(a.record), keys(b.record))

  private val AffiliationStop = Set(
    "university",
    "of",
    "the",
    "institute",
    "department",
    "dept",
    "and",
    "for",
    "school",
    "college",
    "center",
    "centre",
    "laboratory",
    "lab",
    "faculty"
  )

  /** affiliation_compatibility: token Jaccard of normalized affiliations without generic words (all
    * tokens when nothing else remains). Missing when either affiliation is absent.
    */
  def affiliationCompatibility(a: Ctx, b: Ctx): Option[Double] =
    def toks(r: EntityRecord): Set[String] =
      val all = r.affiliation.toList.flatMap(Text.tokens).toSet
      val specific = all -- AffiliationStop
      if specific.nonEmpty then specific else all
    jaccard(toks(a.record), toks(b.record))

  /** external_id_agreement: fraction of schemes present on both sides whose normalized values are
    * equal. Missing when no scheme is shared.
    */
  def externalIdAgreement(a: Ctx, b: Ctx): Option[Double] =
    val shared = a.ids.values.keySet & b.ids.values.keySet
    if shared.isEmpty then None
    else Some(shared.count(s => a.ids.values(s) == b.ids.values(s)).toDouble / shared.size)

  /** title_similarity: bigram Dice coefficient of the title keys (markup removed). Missing when
    * either title key is empty.
    */
  def titleSimilarity(a: Ctx, b: Ctx): Option[Double] =
    val (x, y) = (Text.titleKey(a.record.name), Text.titleKey(b.record.name))
    if x.isEmpty || y.isEmpty then None else Some(bigramDice(x, y))

  val MaxYearDistance: Int = 3

  /** year_distance: 1 - min(|yA - yB|, 3) / 3. Missing when either year is absent. */
  def yearDistance(a: Ctx, b: Ctx): Option[Double] =
    for ya <- a.record.year; yb <- b.record.year
    yield 1.0 - math.min(math.abs(ya - yb), MaxYearDistance).toDouble / MaxYearDistance

  /** venue_compatibility: 1 when venue keys are equal or one is the acronym of the other, else
    * token Jaccard. Missing when either venue is absent.
    */
  def venueCompatibility(a: Ctx, b: Ctx): Option[Double] =
    for
      va <- a.record.venue.map(Text.tokens).filter(_.nonEmpty)
      vb <- b.record.venue.map(Text.tokens).filter(_.nonEmpty)
    yield
      def acronym(t: List[String]) =
        t.filterNot(Set("of", "the", "on", "and", "for", "in")).map(_.head).mkString
      if va == vb || (vb.size == 1 && acronym(va) == vb.head) || (va.size == 1 && acronym(
          vb
        ) == va.head)
      then 1.0
      else jaccard(va.toSet, vb.toSet).getOrElse(0.0)

  /** citation_neighborhood_overlap: Jaccard of normalized referenced-work identifiers (DOI, then
    * OpenAlex, else the text key). Missing when either side has no reference list (optional input)
    * or an empty one.
    */
  def citationNeighborhoodOverlap(a: Ctx, b: Ctx): Option[Double] =
    def norm(r: String): String =
      scholarchain.er.normalize.Identifiers
        .doi(r)
        .map("doi:" + _)
        .orElse(scholarchain.er.normalize.Identifiers.openAlex(r).map("openalex:" + _))
        .getOrElse("text:" + Text.key(r))
    for
      ra <- a.record.references
      rb <- b.record.references
      v <- jaccard(ra.map(norm).toSet, rb.map(norm).toSet)
    yield v

  /** source_reliability: the lower of the two policy-defined per-dataset reliabilities. Always
    * present.
    */
  def sourceReliability(a: Ctx, b: Ctx): Option[Double] =
    Some(math.min(a.sourceReliability, b.sourceReliability))

  // ---------------------------------------------------------------- registries

  val ResearcherFeatures: List[FeatureDef] = List(
    FeatureDef(
      "researcher_name_similarity",
      Kinds.Researcher,
      "0.7*JW(family)+0.3*given agreement",
      researcherNameSimilarity
    ),
    FeatureDef(
      "initials_compatibility",
      Kinds.Researcher,
      "initial-sequence prefix compatibility",
      initialsCompatibility
    ),
    FeatureDef("author_order", Kinds.Researcher, "1-|relative position difference|", authorOrder),
    FeatureDef("coauthor_overlap", Kinds.Researcher, "Jaccard of coauthor keys", nameListOverlap),
    FeatureDef(
      "affiliation_compatibility",
      Kinds.Researcher,
      "Jaccard of specific affiliation tokens",
      affiliationCompatibility
    ),
    FeatureDef(
      "external_id_agreement",
      Kinds.Researcher,
      "share of shared ID schemes that agree (ORCID, OpenAlex, S2)",
      externalIdAgreement
    ),
    FeatureDef(
      "source_reliability",
      Kinds.Researcher,
      "min per-dataset reliability",
      sourceReliability
    )
  )

  val WorkFeatures: List[FeatureDef] = List(
    FeatureDef(
      "title_similarity",
      Kinds.Work,
      "bigram Dice of markup-free title keys",
      titleSimilarity
    ),
    FeatureDef("year_distance", Kinds.Work, "1-min(|dy|,3)/3", yearDistance),
    FeatureDef(
      "venue_compatibility",
      Kinds.Work,
      "equal/acronym=1 else token Jaccard",
      venueCompatibility
    ),
    FeatureDef("author_overlap", Kinds.Work, "Jaccard of author keys", nameListOverlap),
    FeatureDef(
      "external_id_agreement",
      Kinds.Work,
      "share of shared ID schemes that agree (DOI, arXiv, OpenAlex, S2, repo URL)",
      externalIdAgreement
    ),
    FeatureDef(
      "citation_neighborhood_overlap",
      Kinds.Work,
      "Jaccard of referenced works (optional)",
      citationNeighborhoodOverlap
    ),
    FeatureDef("source_reliability", Kinds.Work, "min per-dataset reliability", sourceReliability)
  )

  def forKind(kind: String): List[FeatureDef] =
    if kind == Kinds.Researcher then ResearcherFeatures else WorkFeatures

  /** Computes every feature for the kind in registry order (missing stays `None`). */
  def compute(kind: String, a: Ctx, b: Ctx): List[FeatureValue] =
    forKind(kind).map(d =>
      FeatureValue(d.name, d.compute(a, b).map(v => round6(math.max(0.0, math.min(1.0, v)))))
    )

  def present(values: List[FeatureValue]): List[MatchFeature] =
    values.collect { case FeatureValue(n, Some(v)) => MatchFeature(n, v) }

  def missing(values: List[FeatureValue]): List[String] =
    values.collect { case FeatureValue(n, None) => n }
