package scholarchain.rag.workflow

import scholarchain.core
import scholarchain.core.{EvidenceFact, EvidenceType, VerificationStatus}
import CollabFixtures.*

/** Phase 11 repair 04, F1: rag adopts core's evidence contract (scheme v2 ids, core mapping). */
class Repair11Suite extends munit.FunSuite:

  private lazy val ans =
    Env().ask("List the coauthors of \"Alice Qubit\" and explain their research")
  private def bundle = ans.bundle.get

  test("F1: graph ids are core deriveGraph ids over the evidence content"):
    val e = bundle.graph.head
    val expected = core.EvidenceId.deriveGraph(
      e.kind.toString,
      e.key,
      e.window,
      e.subjects,
      e.facts.map(f => EvidenceFact(f.subjectId, f.name, f.value, f.runId))
    )
    assertEquals(e.id, expected)
    assert(bundle.graph.forall(_.id.isGraph))
    assert(bundle.graph.forall(g => !g.id.isSemantic))

  test("F1: semantic ids are core deriveSemantic ids over the item store fields"):
    assert(bundle.semantic.nonEmpty)
    bundle.semantic.foreach { s =>
      val i = s.item
      assertEquals(
        s.id,
        core.EvidenceId.deriveSemantic(i.index, i.vectorKey, i.textSha256, i.modelVersion)
      )
      assert(s.id.isSemantic)
    }

  test("F1: every rag id round-trips through core parse; old ev: ids are rejected"):
    bundle.ids.foreach(id => assertEquals(core.EvidenceId.parse(id.value), Right(id)))
    assert(core.EvidenceId.parse("ev:g:" + "0" * 32).isLeft)
    assert(core.EvidenceId.parse("ev:s:" + "0" * 32).isLeft)

  test("F1: answer-claims.v5 accepts only v2 graph or semantic ids"):
    assertEquals(AnswerClaims.SchemaVersion, "answer-claims.v5")
    assert(AnswerClaims.wellFormedId(bundle.graph.head.id.value))
    assert(AnswerClaims.wellFormedId(bundle.semantic.head.id.value))
    assert(!AnswerClaims.wellFormedId("ev:g:" + "0" * 32))
    val v1 = core.EvidenceId.derive(EvidenceType.SourceRecord, "w", "dblp", "r", "x").value
    assert(!AnswerClaims.wellFormedId(v1))
    val in = getClass.getResourceAsStream(s"/schemas/${AnswerClaims.SchemaVersion}.json")
    val js =
      try ujson.read(new String(in.readAllBytes(), "UTF-8"))
      finally in.close()
    val pat =
      js("properties")("claims")("items")("properties")("evidenceIds")("items")("pattern").str
    assert(
      pat.r.matches(bundle.graph.head.id.value) && pat.r.matches(bundle.semantic.head.id.value)
    )
    assert(!pat.r.matches("ev:g:" + "0" * 32) && !pat.r.matches(v1))

  test("F1: a claim citing an old ev:g: id is rejected by the strict parser"):
    val old = ujson.write(
      ujson.Obj(
        "schema" -> AnswerClaims.SchemaVersion,
        "claims" -> ujson.Arr(
          ujson.Obj(
            "kind" -> "IDENTITY",
            "text" -> ujson.Null,
            "subjects" -> ujson.Arr(alice.id.value),
            "attribute" -> "display_name",
            "value" -> "Alice Qubit",
            "window" -> ujson.Null,
            "evidenceIds" -> ujson.Arr("ev:g:" + "0" * 32)
          )
        ),
        "uncertainty" -> ujson.Arr()
      )
    )
    assert(AnswerClaims.fromJson(old).isLeft)

  test("F1: synthesis prompt v5 names the core id prefixes, not the old scheme"):
    assertEquals(Prompts.Synthesis.ref.render, "collab-synthesis.v5")
    assert(Prompts.Synthesis.template.contains("evidence:sc:v2:graph:"))
    assert(!Prompts.Synthesis.template.contains("ev:g:"))

  test("F1: the rag bundle maps to core's EvidenceBundle with the same ids"):
    val cb = CoreEvidence.bundle(bundle, "plan-1")
    assertEquals(cb.items.map(_.evidenceId), bundle.ids)
    assert(
      cb.items.filter(_.evidenceType == EvidenceType.SemanticContext).forall(_.confidence == 0.0)
    )
    assertEquals(cb.items.count(_.evidenceType == EvidenceType.GraphFact), bundle.graph.size)
    assertEquals(cb.paths.flatMap(_.evidenceIds), bundle.graph.map(_.id))
    assertEquals(CoreEvidence.bundle(bundle, "plan-1"), cb)
    // round-trips through core's serialization contract
    assertEquals(upickle.default.read[core.EvidenceBundle](upickle.default.write(cb)), cb)

  test("F1: core claims are never more confident than their evidence"):
    val all = ans.kept ++ ans.removed
    assert(all.nonEmpty)
    all.foreach { v =>
      val c = CoreEvidence.claim(v, bundle)
      assert(c.evidenceIds.forall(bundle.exists), c.toString)
      if v.status != ClaimStatus.Verified then
        assert(c.status != VerificationStatus.Verified && c.confidence < 1.0, c.toString)
    }
    val bogus = ans.kept.head.copy(
      status = ClaimStatus.Unsupported,
      shownIds = List("ev:g:" + "0" * 32)
    )
    val c = CoreEvidence.claim(bogus, bundle)
    assertEquals((c.status, c.confidence, c.evidenceIds), (VerificationStatus.Unverified, 0.0, Nil))

  test("R4: core provenance carries each fact's real source ids and own run, never store names"):
    val b = bundle
    val graphProv = b.graph.flatMap(CoreEvidence.provenance(b, _))
    assert(graphProv.nonEmpty)
    graphProv.foreach { p =>
      assert(!Set("GraphStore", "MetricStore").contains(p.sourceDatasetId), p.toString)
      assert(p.sourceDatasetId.nonEmpty && p.sourceRecordId.nonEmpty, p.toString)
      assert(!p.sourceRecordId.contains("+"), p.toString)
    }
    // every fact's own run appears, and no run is invented from the bundle unless marked
    val factRuns = b.graph.flatMap(_.facts.flatMap(_.runId.split('+'))).filter(_.nonEmpty).toSet
    graphProv.foreach { p =>
      if p.stage == CoreEvidence.Stage then assert(factRuns.contains(p.runId.value), p.toString)
      else assertEquals((p.stage, p.runId), (CoreEvidence.UnresolvedRunStage, b.runId))
    }
    // a <dataset>/<record> source ref maps to its own dataset and record
    val parsed = b.graph
      .flatMap(_.facts.flatMap(_.sourceRefs))
      .filterNot(_.contains('#'))
      .flatMap(r => scholarchain.storage.SourceRef.parse(r).toOption.toList)
    parsed.foreach(r =>
      assert(
        graphProv.exists(p =>
          p.sourceDatasetId == r.sourceDatasetId && p.sourceRecordId == r.sourceRecordId
        ),
        r.toString
      )
    )
    // semantic items: the vector store has no source dataset, so it is marked, never the index
    b.semantic.foreach { e =>
      CoreEvidence.provenance(b, e).foreach { p =>
        assertEquals(p.sourceDatasetId, CoreEvidence.Unresolved)
        assertNotEquals(p.sourceDatasetId, e.item.index)
      }
    }
    // the core bundle lists every per-ref provenance
    val cb = CoreEvidence.bundle(b, "plan-1")
    assert(graphProv.forall(cb.provenance.contains))

  test("R4: a membership fact with no source ref is marked unresolved, not given empty ids"):
    val b = bundle
    val run = b.runId
    val facts = scholarchain.rag.semantic.GraphFact.fromMembership(
      scholarchain.storage.Membership(
        core.ResearcherId.parse("researcher:sc:v1:" + "a" * 32).toOption.get,
        "c1",
        Some(3),
        None
      ),
      "component",
      run
    )
    val e = b.graph.head.copy(facts = facts)
    val ps = CoreEvidence.provenance(b, e)
    assertEquals(
      ps,
      List(
        core.Provenance(
          CoreEvidence.Unresolved,
          CoreEvidence.Unresolved,
          CoreEvidence.Stage,
          EvidenceBundle.Version,
          run
        )
      )
    )
    assertEquals(CoreEvidence.item(b, e).provenance, ps.head)
