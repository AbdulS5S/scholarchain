package scholarchain.services

import scholarchain.core.{EvidenceId, TimeWindow}
import scholarchain.rag.workflow.*

/** JSON response contracts. Evidence ids, evidence facts, claim renderings, and provenance are
  * copied exactly as rag produced them; nothing is recomputed here.
  */
object Wire:
  val AnswerSchema = "query-response.v1"
  val JobSchema = "job.v1"
  val EvidenceSchema = "evidence.v1"
  val ExplainSchema = "explain.v1"

  private def window(w: Option[TimeWindow]): ujson.Value =
    w.fold[ujson.Value](ujson.Null)(x =>
      ujson.Obj("startYear" -> x.startYear, "endYear" -> x.endYear)
    )
  private def num(o: Option[Double]): ujson.Value = o.fold[ujson.Value](ujson.Null)(ujson.Num(_))

  def errorBody(e: ApiError): ujson.Obj =
    ujson.Obj(
      "error" -> ujson.Obj("code" -> e.code.wire, "message" -> e.message, "details" -> e.details)
    )

  def answer(queryId: String, a: WorkflowAnswer): ujson.Obj =
    val b = a.bundle
    ujson.Obj(
      "schema" -> AnswerSchema,
      "queryId" -> queryId,
      "status" -> a.status.toString.toUpperCase,
      "answer" -> a.text,
      "claims" -> a.kept.map(v =>
        ujson.Obj(
          "id" -> v.claim.id,
          "kind" -> v.claim.kind.wire,
          "status" -> v.status.wire,
          "text" -> v.rendered,
          "evidenceIds" -> v.shownIds,
          "missingEvidenceIds" -> v.missingIds,
          "reason" -> v.reason
        )
      ),
      "removedClaims" -> a.removed.map(v =>
        ujson.Obj(
          "id" -> v.claim.id,
          "kind" -> v.claim.kind.wire,
          "status" -> v.status.wire,
          "reason" -> v.reason
        )
      ),
      "uncertainty" -> a.uncertainty,
      "notes" -> a.notes,
      "abstainReasons" -> a.abstainReasons,
      "evidenceIds" -> b.toList.flatMap(_.ids.map(_.value)),
      "evidence" -> (b.toList
        .flatMap(_.graph)
        .map(e =>
          ujson.Obj(
            "evidenceId" -> e.id.value,
            "type" -> "graph",
            "kind" -> e.kind.toString,
            "key" -> e.key,
            "subjects" -> e.subjects,
            "window" -> window(e.window),
            "href" -> s"/v1/evidence/${e.id.value}"
          )
        ) ++ b.toList
        .flatMap(_.semantic)
        .map(e =>
          ujson.Obj(
            "evidenceId" -> e.id.value,
            "type" -> "semantic",
            "kind" -> e.item.docType,
            "key" -> e.item.vectorKey,
            "subjects" -> e.item.entityIds,
            "window" -> ujson.Null,
            "href" -> s"/v1/evidence/${e.id.value}"
          )
        )),
      "provenance" -> ujson.Obj(
        "runId" -> Json.opt(b.map(_.runId.value)),
        "metricVersion" -> Json.opt(b.map(_.metricVersion)),
        "policyVersion" -> Json.opt(b.map(_.policyVersion)),
        "evidenceBundle" -> EvidenceBundle.Version,
        "missingEvidence" -> b.toList.flatMap(_.missing),
        "omittedGraphEvidence" -> b.fold(0)(_.omittedGraph),
        "answerSha256" -> a.answerSha256,
        "audit" -> ujson.Obj(
          "schema" -> Audit.SchemaVersion,
          "outcome" -> a.audit.fold(_ => "NOT_WRITTEN", _.toString.toUpperCase)
        )
      ),
      "links" -> ujson.Obj("explain" -> s"/v1/explain/$queryId")
    )

  private def jobLinks(j: Job): ujson.Obj =
    ujson.Obj(
      "self" -> s"/v1/jobs/${j.jobId}",
      "result" -> s"/v1/jobs/${j.jobId}/result",
      "explain" -> s"/v1/explain/${j.queryId}"
    )

  def jobAccepted(j: Job): ujson.Obj =
    ujson.Obj(
      "schema" -> JobSchema,
      "jobId" -> j.jobId,
      "queryId" -> j.queryId,
      "state" -> j.state.wire,
      "links" -> jobLinks(j)
    )

  def job(j: Job): ujson.Obj =
    ujson.Obj(
      "schema" -> JobSchema,
      "jobId" -> j.jobId,
      "queryId" -> j.queryId,
      "state" -> j.state.wire,
      "stage" -> j.stage,
      "createdAt" -> Iso.at(j.createdAtMs),
      "startedAt" -> Json.opt(j.startedAtMs.map(Iso.at)),
      "finishedAt" -> Json.opt(j.finishedAtMs.map(Iso.at)),
      "error" -> j.error.fold[ujson.Value](ujson.Null)(e => errorBody(e)("error")),
      "resultLink" -> Json.opt(
        Option.when(j.state == JobState.Succeeded)(s"/v1/jobs/${j.jobId}/result")
      ),
      "links" -> jobLinks(j)
    )

  private def compact(s: String, n: Int): String = if s.length <= n then s else s.take(n) + "..."

  def evidence(id: EvidenceId, e: EvidenceEntry): Option[ujson.Obj] =
    val b = e.bundle
    val prov = ujson.Obj(
      "queryId" -> e.queryId,
      "runId" -> b.runId.value,
      "metricVersion" -> b.metricVersion,
      "policyVersion" -> b.policyVersion,
      "evidenceBundle" -> EvidenceBundle.Version
    )
    b.graphEvidence(id)
      .map { g =>
        val refs = g.facts.flatMap(_.sourceRefs).distinct
        ujson.Obj(
          "schema" -> EvidenceSchema,
          "evidenceId" -> g.id.value,
          "type" -> "graph",
          "kind" -> g.kind.toString,
          "provenance" -> prov,
          "sourceRecords" -> g.facts.map(f =>
            ujson.Obj(
              "subjectId" -> f.subjectId,
              "name" -> f.name,
              "value" -> f.value,
              "source" -> f.source.toString,
              "sourceRefs" -> f.sourceRefs,
              "runId" -> f.runId
            )
          ),
          "sourceUri" -> Json.opt(refs.headOption),
          "sourceUris" -> refs,
          "graphPath" -> ujson
            .Obj("key" -> g.key, "nodes" -> g.subjects, "window" -> window(g.window)),
          "textPointer" -> ujson.Null,
          "content" -> compact(
            g.facts.take(12).map(f => s"${f.subjectId} ${f.name} = ${f.value}").mkString("; "),
            1000
          )
        )
      }
      .orElse(b.semanticEvidence(id).map { s =>
        val it = s.item
        ujson.Obj(
          "schema" -> EvidenceSchema,
          "evidenceId" -> s.id.value,
          "type" -> "semantic",
          "kind" -> it.docType,
          "provenance" -> ujson.Obj.from(
            prov.value ++ Seq[(String, ujson.Value)](
              "modelVersion" -> ujson.Str(it.modelVersion),
              "itemRunId" -> ujson.Str(it.runId)
            )
          ),
          "sourceRecords" -> ujson.Arr(
            ujson.Obj(
              "index" -> it.index,
              "vectorKey" -> it.vectorKey,
              "entityIds" -> it.entityIds,
              "score" -> it.score
            )
          ),
          "sourceUri" -> it.s3Ref,
          "sourceUris" -> ujson.Arr(it.s3Ref),
          "graphPath" -> ujson.Null,
          "textPointer" -> ujson.Obj("s3Ref" -> it.s3Ref, "textSha256" -> it.textSha256),
          "content" -> compact(it.excerpt, 280)
        )
      })

  /** Explain record: plan, executed stages, prompt and model versions, evidence ids, score
    * components, counters, and verification, taken from the rag audit payload and answer. It never
    * holds model reasoning (the workflow keeps none) or raw model output.
    */
  def explain(r: QueryRecord): ujson.Obj =
    val a = r.answer
    val au = r.audit
    val b = a.bundle
    val all = a.kept ++ a.removed
    def stage(name: String, ran: Boolean) = ujson.Obj("stage" -> name, "executed" -> ran)
    ujson.Obj(
      "schema" -> ExplainSchema,
      "queryId" -> r.queryId,
      "status" -> a.status.toString.toUpperCase,
      "plan" -> a.plan.fold[ujson.Value](ujson.Null)(p => QueryPlan.toJson(p.plan)),
      "planner" -> au("planner"),
      "stagesExecuted" -> ujson.Arr(
        stage("plan", a.plan.isDefined),
        stage("resolve", b.exists(_.resolutions.nonEmpty)),
        stage("retrieve", b.isDefined),
        stage("semantic_context", b.exists(_.semantic.nonEmpty)),
        stage("evidence", b.isDefined),
        stage("synthesis", a.draft.isDefined),
        stage("verification", a.draft.isDefined),
        stage("audit", a.audit.isRight)
      ),
      "promptVersions" -> au("prompts"),
      "modelVersions" -> au("models"),
      "schemaVersions" -> au("schemas"),
      "evidenceIds" -> au("evidenceIds"),
      "scoreComponents" -> ujson.Obj(
        "resolutions" -> b.toList
          .flatMap(_.resolutions)
          .map(res =>
            ujson.Obj(
              "status" -> res.status.toString,
              "basis" -> res.basis.toString,
              "chosen" -> Json.opt(res.chosen.map(_.value)),
              "candidates" -> res.candidates.size,
              "chosenMatchConfidence" -> num(
                res.chosen
                  .flatMap(c => res.candidates.find(_.researcherId == c))
                  .flatMap(_.matchConfidence)
              )
            )
          ),
        "claims" -> all.map(v =>
          ujson.Obj(
            "id" -> v.claim.id,
            "kind" -> v.claim.kind.wire,
            "status" -> v.status.wire,
            "reason" -> v.reason,
            "citedEvidence" -> v.claim.evidenceIds.size,
            "shownEvidence" -> v.shownIds.size,
            "missingEvidence" -> v.missingIds
          )
        )
      ),
      "counters" -> ujson.Obj(
        "latencyMs" -> au("latencyMs"),
        "tokens" -> au("tokens"),
        "plannerAttempts" -> a.plan.fold(0)(_.attempts),
        "synthesisAttempts" -> a.draft.fold(0)(_.attempts),
        "graphEvidence" -> b.fold(0)(_.graph.size),
        "semanticEvidence" -> b.fold(0)(_.semantic.size),
        "omittedGraphEvidence" -> b.fold(0)(_.omittedGraph),
        "missingEvidence" -> b.fold(0)(_.missing.size),
        "claimsKept" -> a.kept.size,
        "claimsRemoved" -> a.removed.size
      ),
      "verification" -> ujson.Obj(
        "version" -> ClaimVerifier.Version,
        "counts" -> au("verification"),
        "claims" -> au("claims")
      ),
      "abstainReasons" -> au("abstainReasons"),
      "audit" -> ujson.Obj(
        "schema" -> Audit.SchemaVersion,
        "outcome" -> a.audit.fold(_ => "NOT_WRITTEN", _.toString.toUpperCase),
        "answerSha256" -> a.answerSha256
      )
    )
