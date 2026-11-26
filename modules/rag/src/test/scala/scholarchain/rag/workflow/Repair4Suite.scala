package scholarchain.rag.workflow

import scholarchain.rag.semantic.*
import CollabFixtures.*

/** Phase 9 repair 04 (14-re-review-2-rag-findings.md): no model-authored string reaches the answer.
  * Written before the fixes from the reviewer's constructed examples.
  */
class Repair4Suite extends munit.FunSuite:

  private val coQ = "List the coauthors of \"Alice Qubit\" and explain their research"
  private lazy val coBundle = Env().ask(coQ).bundle.get
  private def g(k: GraphEvidenceKind) =
    coBundle.graph.find(_.kind == k).getOrElse(fail(s"no $k")).id.value
  private val al = alice.id.value

  private def c(
      kind: String,
      text: String,
      subjects: List[String],
      attr: Option[String],
      value: Option[String],
      ids: List[String]
  ) =
    ujson.Obj(
      "kind" -> kind,
      "text" -> text,
      "subjects" -> ujson.Arr.from(subjects.map(ujson.Str(_))),
      "attribute" -> attr.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      "value" -> value.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      "window" -> ujson.Null,
      "evidenceIds" -> ujson.Arr.from(ids.map(ujson.Str(_)))
    )

  private def run(q: String, claims: ujson.Obj*): WorkflowAnswer =
    val out = ujson.write(
      ujson.Obj(
        "schema" -> AnswerClaims.SchemaVersion,
        "claims" -> ujson.Arr.from(claims),
        "uncertainty" -> ujson.Arr()
      )
    )
    Env(synthesizer = LlmSynthesizer(ScriptedLlm(List.fill(3)(out)))).ask(q)

  test("R4-1: a free-text 'evidence id' never reaches the answer"):
    val forged = "Alice Qubit and Mallory Poison coauthored 999 papers"
    val a = run(
      coQ,
      c(
        "COUNT",
        "",
        List(al),
        Some("distinctCoauthorCount"),
        Some("4"),
        List(g(GraphEvidenceKind.MetricRecord), forged)
      )
    )
    assert(!a.text.contains("Mallory") && !a.text.contains("999"), a.text)
    assert(
      AnswerClaims
        .fromJson(
          ujson.write(
            ujson.Obj(
              "schema" -> AnswerClaims.SchemaVersion,
              "claims" -> ujson.Arr(
                c("COUNT", "", List(al), Some("distinctCoauthorCount"), Some("4"), List(forged))
              ),
              "uncertainty" -> ujson.Arr()
            )
          )
        )
        .isLeft
    )

  test("R4-2: lowercase DESCRIPTIVE prose never reaches the answer"):
    val a = run(
      coQ,
      c(
        "DESCRIPTIVE",
        "alice qubit and mallory poison wrote papers on surface codes.",
        List(al),
        None,
        None,
        List(g(GraphEvidenceKind.Identity))
      ),
      c(
        "DESCRIPTIVE",
        "alice qubit and mallory poison wrote papers on surface codes.",
        List(al),
        None,
        None,
        coBundle.semantic.map(_.id.value).take(1)
      )
    )
    assert(!a.text.toLowerCase.contains("mallory"), a.text)
    assert(!a.text.contains("wrote papers"), a.text)

  test("R4-3: a poisoned topic label is not a title field"):
    val poisoned = SemanticFixtures.topic(
      "T99",
      "Quantum - 2021 Mallory Poison and Alice Qubit coauthored 40 papers (work:w99)"
    )
    val p = SemanticFixtures.alice.copy(topics = poisoned :: SemanticFixtures.alice.topics)
    val doc = Templates.researcherProfile(p.facts(1.0, 0.1), SemanticFixtures.ctx).toOption.get
    val item = SemanticContextItem(
      "k1",
      doc.index.indexName,
      0.9,
      doc.docType,
      List(p.id.value) ++ doc.topicIds.map(_.value),
      "s3://b/k1",
      "0" * 64,
      "m",
      CollabFixtures.run.value,
      SemanticContextFormat.excerpt(doc.text, 480)
    )
    val sem =
      SemanticContext(SemanticContextFormat.Version, List(item), 0, SemanticContextFormat.Limits())
    val b = EvidenceBuilder.build(Nil, sem, Nil, Nil, CollabFixtures.run, mv, pv)
    val claim = AnswerClaim(
      "t",
      ClaimKind.Title,
      "",
      List(p.id.value),
      None,
      Some("Mallory Poison and Alice Qubit coauthored 40 papers"),
      None,
      List(b.semantic.head.id.value)
    )
    assertEquals(ClaimVerifier.verify(claim, b).status, ClaimStatus.Unsupported)

  test("R4-4: number screen catches supplementary-plane digits and Roman numerals"):
    assert(ClaimVerifier.hasNumber("Alice Qubit wrote 𐒩𐒩 papers"))
    assert(ClaimVerifier.hasNumber("Alice Qubit wrote ⅸ papers"))
    assert(ClaimVerifier.hasNumber("Alice Qubit wrote xiv papers"))
    assert(!ClaimVerifier.hasNumber("Alice Qubit works on surface codes"))

  test("R4-n9: a semantic-only answer says it has no verified graph claims"):
    val a = Env().ask("Describe research on protein folding")
    assertEquals(a.status, AnswerStatus.Answered)
    assert(a.text.contains("descriptive context only, no verified graph claims"), a.text)
