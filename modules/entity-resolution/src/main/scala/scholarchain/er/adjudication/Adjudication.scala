package scholarchain.er.adjudication

import scala.util.control.NonFatal
import scholarchain.core.{MatchFeature, StableHash}
import upickle.default.*

/** Immutable view of one side of a candidate given to the adjudicator. Copies of source values; the
  * adjudicator never sees or receives a handle to the source records.
  */
final case class RecordView(
    entityId: String,
    sourceDatasetId: String,
    sourceRecordId: String,
    name: String,
    year: Option[Int],
    venue: Option[String],
    affiliation: Option[String],
    coauthors: List[String],
    ids: List[String]
) derives ReadWriter

/** Immutable adjudication input (schema `er-adjudication-request-v1`). `allowedEvidenceIds` is the
  * complete, sorted set of identifiers a response may cite.
  */
final case class AdjudicationRequest(
    candidateId: String,
    kind: String,
    policyVersion: String,
    left: RecordView,
    right: RecordView,
    features: List[MatchFeature],
    score: Double,
    allowedEvidenceIds: List[String]
) derives ReadWriter:
  /** SHA-256 of the canonical JSON of this request. */
  def inputHash: String = StableHash.sha256Hex(write(this))

object AdjudicationRequest:
  def allowedIds(candidateId: String, left: RecordView, right: RecordView): List[String] =
    (List(candidateId) ++ List(left, right).flatMap(v => v.entityId :: v.sourceRecordId :: v.ids))
      .filter(_.nonEmpty)
      .distinct
      .sorted

/** Adjudication interface. Implementations receive the rendered prompt and the immutable request
  * and return the raw model text. They are never called in tests; tests use a deterministic fake.
  * The response is untrusted and is validated by [[AdjudicationResponse.parse]].
  */
trait Adjudicator:
  def modelVersion: String
  def adjudicate(prompt: String, request: AdjudicationRequest): String

/** Configuration. `maxCalls` bounds live adjudicator calls per batch (cache hits do not count). */
final case class AdjudicationConfig(
    enabled: Boolean,
    maxCalls: Int,
    modelVersion: String = AdjudicationConfig.DefaultModelVersion,
    promptVersion: String = Prompt.VersionV1
):
  def validate: Either[List[String], AdjudicationConfig] =
    val errs = List(
      Option.when(maxCalls < 0)("maxCalls must be >= 0"),
      Option.when(modelVersion.trim.isEmpty)("empty modelVersion"),
      Option.when(Prompt.load(promptVersion).isLeft)(s"unknown prompt version '$promptVersion'")
    ).flatten
    if errs.isEmpty then Right(this) else Left(errs)

object AdjudicationConfig:
  val DefaultModelVersion: String = "claude-opus-5-5"
  val Disabled: AdjudicationConfig = AdjudicationConfig(enabled = false, maxCalls = 0)

/** A validated response. */
final case class ParsedResponse(decision: String, rationale: String, evidenceIds: List[String])

/** Strict response schema: exactly `{"decision": "accept"|"reject"|"abstain", "rationale": string,
  * "evidence_ids": [string]}`. Every evidence ID must be in the request's allowed set; accept and
  * reject must cite at least one. Any violation is a reason code (treated as abstain).
  */
object AdjudicationResponse:
  val Fields: Set[String] = Set("decision", "rationale", "evidence_ids")
  val Decisions: Set[String] = Set("accept", "reject", "abstain")

  object Reasons:
    val MalformedJson = "adjudication-malformed-json"
    val NotObject = "adjudication-not-object"
    val ExtraField = "adjudication-extra-field"
    val MissingField = "adjudication-missing-field"
    val UnknownDecision = "adjudication-unknown-decision"
    val InvalidType = "adjudication-invalid-type"
    val UnknownEvidenceId = "adjudication-unknown-evidence-id"
    val NoEvidence = "adjudication-no-evidence"
    val Abstain = "adjudication-abstain"
    val Error = "adjudication-error"
    val BudgetExhausted = "adjudication-budget-exhausted"
    val Disabled = "adjudication-disabled"

  def parse(raw: String, allowed: Set[String]): Either[String, ParsedResponse] =
    val json =
      try Right(ujson.read(raw))
      catch case NonFatal(_) => Left(Reasons.MalformedJson)
    json.flatMap {
      case o: ujson.Obj =>
        val keys = o.value.keySet.toSet
        if (keys -- Fields).nonEmpty then Left(Reasons.ExtraField)
        else if (Fields -- keys).nonEmpty then Left(Reasons.MissingField)
        else
          (o("decision"), o("rationale"), o("evidence_ids")) match
            case (ujson.Str(d), ujson.Str(r), ujson.Arr(ev)) =>
              if !Decisions.contains(d) then Left(Reasons.UnknownDecision)
              else if !ev.forall(_.isInstanceOf[ujson.Str]) then Left(Reasons.InvalidType)
              else
                val ids = ev.toList.map(_.str)
                if !ids.forall(allowed.contains) then Left(Reasons.UnknownEvidenceId)
                else if d != "abstain" && ids.isEmpty then Left(Reasons.NoEvidence)
                else Right(ParsedResponse(d, r, ids))
            case (ujson.Str(d), _, _) if !Decisions.contains(d) => Left(Reasons.UnknownDecision)
            case _ => Left(Reasons.InvalidType)
      case _ => Left(Reasons.NotObject)
    }

/** Recorded adjudication outcome (schema `er-adjudication-v1`). `decision` is the effective
  * decision: an invalid response is recorded as `abstain` with its `reasonCode`.
  */
final case class AdjudicationRecordV1(
    schemaVersion: Int,
    cacheKey: String,
    inputHash: String,
    modelVersion: String,
    promptVersion: String,
    policyVersion: String,
    decision: String,
    rationale: String,
    evidenceIds: List[String],
    reasonCode: Option[String],
    fromCache: Boolean
) derives ReadWriter

/** Deterministic adjudication cache. No clock, no randomness; immutable. */
final case class AdjudicationCache(entries: Map[String, AdjudicationRecordV1]):
  def get(key: String): Option[AdjudicationRecordV1] = entries.get(key)
  def put(rec: AdjudicationRecordV1): AdjudicationCache =
    AdjudicationCache(entries.updated(rec.cacheKey, rec.copy(fromCache = false)))

object AdjudicationCache:
  val Empty: AdjudicationCache = AdjudicationCache(Map.empty)

  /** `StableHash.digest("er-adjudication-cache:v1", [inputHash, promptVersion, modelVersion,
    * policyVersion])`.
    */
  def key(
      inputHash: String,
      promptVersion: String,
      modelVersion: String,
      policyVersion: String
  ): String =
    StableHash.digest(
      "er-adjudication-cache:v1",
      Seq(inputHash, promptVersion, modelVersion, policyVersion)
    )

/** Versioned prompt templates stored under `src/main/resources/scholarchain/er/prompts/`. */
object Prompt:
  val VersionV1: String = "er-adjudication-prompt-v1"

  def load(version: String): Either[String, String] =
    if !version.matches("^er-adjudication-prompt-v\\d+$") then
      Left(s"bad prompt version '$version'")
    else
      Option(getClass.getResourceAsStream(s"/scholarchain/er/prompts/$version.txt")) match
        case None => Left(s"prompt resource not found for '$version'")
        case Some(in) =>
          try Right(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
          finally in.close()

  def render(template: String, request: AdjudicationRequest): String =
    template
      .replace("{{candidate_json}}", write(request, indent = 2))
      .replace("{{allowed_evidence_ids}}", request.allowedEvidenceIds.mkString("\n"))
