package scholarchain.er

import scholarchain.core.*
import scholarchain.er.adjudication.*
import scholarchain.er.features.Features
import scholarchain.er.model.{EntityRecord, Kinds}
import scholarchain.er.policy.Policies
import scholarchain.er.resolve.*

/** SYNTHETIC test fixtures. Not gold data. */
object TestFixtures:
  val runId: RunId =
    RunManifest(SchemaVersions.V1, "er-test", "cfg", List("synthetic-snapshot"), 7L).runId

  def prov(ds: String, rec: String): Provenance = Provenance(ds, rec, "test", "v1", runId)

  def researcher(
      id: String,
      name: String,
      ds: String = "crossref",
      coauthors: List[String] = Nil,
      affiliation: Option[String] = None,
      position: Option[Int] = None,
      teamSize: Option[Int] = None,
      ids: Map[String, String] = Map.empty
  ): EntityRecord =
    EntityRecord(
      Kinds.Researcher,
      id,
      "",
      name,
      None,
      None,
      affiliation,
      position,
      teamSize,
      coauthors,
      ids,
      None,
      prov(ds, s"rec-$id")
    )

  def work(
      id: String,
      title: String,
      ds: String = "crossref",
      year: Option[Int] = None,
      venue: Option[String] = None,
      authors: List[String] = Nil,
      ids: Map[String, String] = Map.empty,
      refs: Option[List[String]] = None
  ): EntityRecord =
    EntityRecord(
      Kinds.Work,
      id,
      id,
      title,
      year,
      venue,
      None,
      None,
      None,
      authors,
      ids,
      refs,
      prov(ds, s"rec-$id")
    )

  def ctx(r: EntityRecord): Features.Ctx =
    Features.Ctx(
      r,
      EntityRecord.normalizedIds(r),
      Policies.forKind(r.kind).reliabilityOf(r.provenance.sourceDatasetId)
    )

  def input(l: EntityRecord, r: EntityRecord): ResolutionInput =
    ResolutionInput(
      MatchCandidateV1(
        SchemaVersions.V1,
        s"cand-${l.entityId}-${r.entityId}",
        l.kind,
        l.entityId,
        r.entityId,
        List("test-block"),
        Nil,
        "upstream-v1",
        List(l.provenance, r.provenance)
      ),
      l,
      r
    )

  def config(adj: AdjudicationConfig = AdjudicationConfig.Disabled): ResolveConfig =
    ResolveConfig(runId, Policies.ResearcherV1, Policies.WorkV1, adj)

  def resolve(
      inputs: List[ResolutionInput],
      adj: AdjudicationConfig = AdjudicationConfig.Disabled,
      adjudicator: Option[Adjudicator] = None,
      cache: AdjudicationCache = AdjudicationCache.Empty
  ): BatchResult =
    Resolver
      .resolveAll(inputs, config(adj), adjudicator, cache)
      .fold(e => sys.error(e.mkString), identity)

  /** Researcher pair whose score falls inside the researcher adjudication band [0.60, 0.80]. */
  def inBandPair(suffix: String): ResolutionInput =
    input(
      researcher(
        s"l$suffix",
        "Jane Smith",
        affiliation = Some("Alpha Labs"),
        position = Some(0),
        teamSize = Some(2)
      ),
      researcher(
        s"r$suffix",
        "J. Smith",
        "openalex",
        affiliation = Some("Beta Works"),
        position = Some(0),
        teamSize = Some(2)
      )
    )

  /** Deterministic fake adjudicator; never calls a model. */
  final class FakeAdjudicator(respond: AdjudicationRequest => String) extends Adjudicator:
    var calls: List[String] = Nil
    val modelVersion: String = "fake-model"
    def adjudicate(prompt: String, request: AdjudicationRequest): String =
      calls = calls :+ request.candidateId
      respond(request)

  def accepting(req: AdjudicationRequest): String =
    ujson.write(
      ujson.Obj(
        "decision" -> "accept",
        "rationale" -> "synthetic",
        "evidence_ids" -> ujson.Arr(req.left.entityId)
      )
    )
