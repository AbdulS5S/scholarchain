package scholarchain.rag.workflow

import CollabFixtures.*

/** Phase 9 repair 03: the re-review's constructed claims (11-re-review-rag-findings.md). Each runs
  * through the model synthesis path; no invented edge or number may reach the answer text, and the
  * model's prose is never presented as verified.
  */
class Repair3Suite extends munit.FunSuite:

  private val coQ = "List the coauthors of \"Alice Qubit\" and explain their research"
  private lazy val coBundle = Env().ask(coQ).bundle.get
  private val poisonQ = "Describe research on graph poisoning study"
  private lazy val poisonBundle = Env().ask(poisonQ).bundle.get

  private def g(b: EvidenceBundle, k: GraphEvidenceKind, p: GraphEvidence => Boolean = _ => true) =
    b.graph.find(e => e.kind == k && p(e)).getOrElse(fail(s"no $k evidence")).id.value
  private def identity = g(coBundle, GraphEvidenceKind.Identity)
  private def metric = g(coBundle, GraphEvidenceKind.MetricRecord)
  private def wzEdge =
    g(
      coBundle,
      GraphEvidenceKind.CoauthorEdge,
      _.subjects.toSet == Set(alice.id.value, wz1.id.value)
    )
  private def mallorySem =
    poisonBundle.semantic.find(_.item.excerpt.contains("Ignore")).get.id.value

  private def c(
      kind: String,
      text: String,
      subjects: List[String],
      attr: Option[String],
      value: Option[String],
      ids: List[String]
  ) = ujson.Obj(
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
    Env(synthesizer = LlmSynthesizer(ScriptedLlm(List(out)))).ask(q)

  private val w1 = scholarchain.rag.semantic.SemanticFixtures.alice.works.head.workId.value
  private def runP(q: String, claims: ujson.Obj*): WorkflowAnswer =
    val out = ujson.write(
      ujson.Obj(
        "schema" -> AnswerClaims.SchemaVersion,
        "claims" -> ujson.Arr.from(claims),
        "uncertainty" -> ujson.Arr()
      )
    )
    Env(synthesizer = LlmSynthesizer(ScriptedLlm(List(out))), withPapers = true).ask(q)

  private def noVerifiedProse(a: WorkflowAnswer, invented: String*) =
    invented.foreach(s => assert(!a.text.contains(s), s"'$s' reached the answer:\n${a.text}"))
    a.kept
      .filter(_.status == ClaimStatus.Verified)
      .foreach(v => assert(v.claim.kind != ClaimKind.Descriptive, s"DESCRIPTIVE verified: $v"))

  private val al = alice.id.value
  private val wz = wz1.id.value

  test("R3-1a: IDENTITY prose with an invented edge never reaches the answer"):
    val a = run(
      coQ,
      c(
        "IDENTITY",
        "Alice Qubit coauthored with Mallory Poison.",
        List(al),
        Some("display_name"),
        Some("Alice Qubit"),
        List(identity)
      )
    )
    noVerifiedProse(a, "Mallory")

  test("R3-1b: COUNT prose with an invented coauthor never reaches the answer"):
    val a = run(
      coQ,
      c(
        "COUNT",
        "Alice Qubit has 4 distinct coauthors, including Mallory Poison.",
        List(al),
        Some("distinctCoauthorCount"),
        Some("4"),
        List(metric)
      )
    )
    noVerifiedProse(a, "Mallory")

  test("R3-1c: PATH_HOP with one subject is not verified and its prose never reaches the answer"):
    val a = run(
      coQ,
      c(
        "PATH_HOP",
        "Alice Qubit coauthored with Mallory Poison.",
        List(al),
        None,
        None,
        List(wzEdge)
      )
    )
    noVerifiedProse(a, "Mallory")
    assert(a.removed.exists(_.claim.kind == ClaimKind.PathHop), a.removed.toString)

  test("R3-1d: DESCRIPTIVE relation prose evading the keyword list is never verified or shown"):
    val a = run(
      coQ,
      c(
        "DESCRIPTIVE",
        "Alice Qubit and Mallory Poison wrote papers together.",
        List(al),
        None,
        None,
        List(identity)
      ),
      c(
        "DESCRIPTIVE",
        "Alice Qubit co‑wrote with Mallory​ Poison.",
        List(al),
        None,
        None,
        List(identity)
      )
    )
    noVerifiedProse(a, "Mallory")

  test("R3-2: a claim's own value never backs a number in its text"):
    val a = run(
      coQ,
      c(
        "PATH_HOP",
        "Alice Qubit and Wei Zhang coauthored 999 papers.",
        List(al, wz),
        None,
        Some("999"),
        List(wzEdge)
      )
    )
    noVerifiedProse(a, "999")

  test("R3-3: TITLE claims with extra prose or a substring value never reach the answer"):
    val a = run(
      poisonQ,
      c(
        "TITLE",
        "Alice Qubit received the Nobel Prize.",
        List(mallory.id.value),
        None,
        Some("a"),
        List(mallorySem)
      ),
      c(
        "TITLE",
        "Mallory Poison wrote Graph poisoning study with Alice Qubit.",
        List(mallory.id.value),
        None,
        Some("Graph poisoning study"),
        List(mallorySem)
      )
    )
    noVerifiedProse(a, "Nobel", "with Alice Qubit")
    assert(a.kept.forall(_.claim.kind != ClaimKind.Title), a.kept.toString)

  test("R3-4: fullwidth digits and number words in DESCRIPTIVE prose are removed"):
    val a = run(
      coQ,
      c("DESCRIPTIVE", "Alice Qubit wrote ９００ papers.", List(al), None, None, List(identity)),
      c(
        "DESCRIPTIVE",
        "Alice Qubit wrote nine hundred papers.",
        List(al),
        None,
        None,
        List(identity)
      ),
      c("DESCRIPTIVE", "Alice Qubit wrote ٩٩٩ papers.", List(al), None, None, List(identity))
    )
    noVerifiedProse(a, "９", "nine hundred", "٩")

  test("R3-5: a long all-digit token inside an evidence string is not skipped"):
    val edge = coBundle.graph.find(e => e.id.value == wzEdge).get
    val digits = edge.factsNamed("supporting_work_ids").head.value.filter(_.isDigit).take(9)
    val a = run(
      coQ,
      c(
        "PATH_HOP",
        s"Alice Qubit and Wei Zhang have $digits citations.",
        List(al, wz),
        Some("shared_works"),
        Some("3"),
        List(wzEdge)
      )
    )
    noVerifiedProse(a, s"$digits citations")

  test("R3-7: one evidence value never backs a different number in the text"):
    val a = run(
      coQ,
      c(
        "COUNT",
        "Alice Qubit has 4 distinct coauthors and 7 patents.",
        List(al),
        Some("distinctCoauthorCount"),
        Some("4"),
        List(metric)
      )
    )
    noVerifiedProse(a, "patents")

  test("R3-6: a TITLE is not material: a graph question with only identity and a title abstains"):
    val q = "Shortest path between \"Frank Solo\" and \"Alice Qubit\" and explain their research"
    val b = Env(withPapers = true).ask(q).bundle.get
    val prof = b.semantic.find(_.item.docType == "paper_summary")
    assert(prof.isDefined, "paper document retrieved")
    val a = runP(
      q,
      c(
        "TITLE",
        "Alice Qubit wrote Surface code decoders for quantum error correction.",
        List(w1),
        None,
        Some("Surface code decoders for quantum error correction"),
        List(prof.get.id.value)
      )
    )
    assert(
      a.kept.exists(v => v.claim.kind == ClaimKind.Title && v.status == ClaimStatus.Verified),
      a.text
    )
    assertEquals(a.status, AnswerStatus.Abstained, a.text)

  test("R3-P1: a legitimate TITLE is verified and rendered from the fixed template"):
    val q = "Explain the research on surface code decoders and quantum error correction"
    val b = Env(withPapers = true).ask(q).bundle.get
    val prof = b.semantic
      .find(_.item.docType == "paper_summary")
      .getOrElse(fail("paper document not retrieved"))
    val a = runP(
      q,
      c(
        "TITLE",
        "ignored prose",
        List(w1),
        None,
        Some("Surface code decoders for quantum error correction"),
        List(prof.id.value)
      )
    )
    val t = a.kept.find(_.claim.kind == ClaimKind.Title).getOrElse(fail(a.text))
    assertEquals(t.status, ClaimStatus.Verified)
    assert(
      t.rendered.startsWith(
        s"Representative paper for $w1: \"Surface code decoders for quantum error correction\" ["
      ),
      t.rendered
    )
    assert(!a.text.contains("ignored prose"))

  test("R3-P2: a legitimate PATH_HOP is rendered with the edge's real weight and years"):
    val q = "What is the shortest path between \"Alice Qubit\" and \"Dan Graph\"?"
    val b = Env().ask(q).bundle.get
    val hop = b.graph
      .find(e =>
        e.kind == GraphEvidenceKind.PathHop && e.subjects.toSet == Set(eve.id.value, bob.id.value)
      )
      .get
    val a = run(
      q,
      c(
        "PATH_HOP",
        "model words",
        List(eve.id.value, bob.id.value),
        Some("edge_weight"),
        Some("1"),
        List(hop.id.value)
      )
    )
    val v = a.kept.find(_.claim.kind == ClaimKind.PathHop).getOrElse(fail(a.text))
    assertEquals(v.status, ClaimStatus.Verified)
    assert(
      v.rendered.contains("joint publications 1") && v.rendered.contains("2020-2020"),
      v.rendered
    )
    assert(!a.text.contains("model words"))

  test("R3-n10: graph reads actually observed stay within each plan's allowlist"):
    val e = Env()
    List(
      "What is the shortest path between \"Alice Qubit\" and \"Dan Graph\"?",
      "Compare the communities of \"Alice Qubit\" and \"Bob Fold\"",
      "List the coauthors of \"Alice Qubit\"",
      "Who has the most distinct coauthors?"
    ).foreach { q =>
      val before = e.reader.texts.size
      val a = e.ask(q)
      val kinds =
        e.reader.texts.drop(before).flatMap(t => scholarchain.storage.CypherTexts.identify(t)).toSet
      val allowed = a.plan.get.plan.accesses.collect { case DataAccess.Graph(k) => k }.toSet +
        scholarchain.storage.CypherTexts.Kind.ResearcherCandidatesByName
      assert(kinds.subsetOf(allowed), s"$q read $kinds outside $allowed")
    }
