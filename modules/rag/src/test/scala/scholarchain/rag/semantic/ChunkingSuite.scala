package scholarchain.rag.semantic

import scholarchain.core.*
import SemanticFixtures.*

class ChunkingSuite extends munit.FunSuite:
  private val policy = ChunkPolicy(maxTokens = 4, overlapTokens = 1, maxTokenChars = 5)
  private val w = alice.works.head
  private def text(n: Int) = (1 to n).map(i => s"t$i").mkString(" ")
  private def permitted(t: String) =
    LongText(w, t, TextPermission.Permitted("CC-BY-4.0"), alice.topics)

  test("window boundaries: overlap, last window ends at the last token, exact fits") {
    assertEquals(Chunking.windows(0, policy), Nil)
    assertEquals(Chunking.windows(3, policy), List((0, 3)))
    assertEquals(Chunking.windows(4, policy), List((0, 4)))
    assertEquals(Chunking.windows(5, policy), List((0, 4), (3, 5)))
    assertEquals(Chunking.windows(10, policy), List((0, 4), (3, 7), (6, 10)))
    assertEquals(Chunking.windows(11, policy), List((0, 4), (3, 7), (6, 10), (9, 11)))
  }

  test("chunk bodies overlap by the policy and keep every token in order") {
    val docs = Chunking.chunk(permitted(text(10)), ctx, policy).toOption.get
    val bodies = docs.map(_.text.split('\n').last)
    assertEquals(bodies, List("t1 t2 t3 t4", "t4 t5 t6 t7", "t7 t8 t9 t10"))
    assertEquals(docs.head.text.split('\n').head, "Paper abstract chunk [chunk-policy.v1] 1/3")
    assert(docs.forall(_.docType == Chunking.DocType))
    assert(docs.forall(d => ChunkId.parse(d.key).isRight))
    assertEquals(docs.map(_.key).distinct.size, 3)
  }

  test("long tokens are hard-split on code points; whitespace and control characters collapse") {
    val toks = Chunking.tokens("ab\n\tcdefghijkl  \u0000 m😀😀😀😀😀😀", policy)
    assertEquals(toks.take(4), Vector("ab", "cdefg", "hijkl", "m😀😀😀😀"))
    assertEquals(toks.last, "😀😀")
  }

  test("permission gate: not permitted and unknown are rejected with reason codes, never chunked") {
    val no = LongText(w, text(10), TextPermission.NotPermitted("publisher copyright"), Nil)
    val unk = LongText(w, text(10), TextPermission.Unknown, Nil)
    assertEquals(
      Chunking.chunk(no, ctx, policy).left.map(_.reasonCode),
      Left(Chunking.NotPermittedCode)
    )
    assertEquals(
      Chunking.chunk(unk, ctx, policy).left.map(_.reasonCode),
      Left(Chunking.LicenseUnknownCode)
    )
    assertEquals(
      Chunking.chunk(permitted("  \n "), ctx, policy).left.map(_.reasonCode),
      Left(Chunking.EmptyTextCode)
    )
    val many = Chunking.chunk(permitted(text(1000)), ctx, policy.copy(maxChunksPerText = 3))
    assertEquals(many.left.map(_.reasonCode), Left(Chunking.TooManyChunksCode))
    val all = Chunking.chunkAll(List(no, permitted(text(5)), unk), ctx, policy)
    assertEquals(all.documents.size, 2)
    assertEquals(
      all.rejected.map(_.reasonCode).sorted,
      List(Chunking.LicenseUnknownCode, Chunking.NotPermittedCode)
    )
    assert(all.rejected.forall(_.key == w.workId.value))
  }

  test("chunk keys are stable and include policy version, ordinal, and text") {
    val a = Chunking.chunk(permitted(text(10)), ctx, policy).toOption.get
    val b = Chunking.chunk(permitted(text(10)), ctx, policy).toOption.get
    assertEquals(a, b)
    val v2 = Chunking
      .chunk(permitted(text(10)), ctx, policy.copy(version = "chunk-policy.v2"))
      .toOption
      .get
    assert(a.map(_.key).intersect(v2.map(_.key)).isEmpty)
    val edited = Chunking.chunk(permitted(text(9) + " chg"), ctx, policy).toOption.get
    assertEquals(a.take(2).map(_.key), edited.take(2).map(_.key))
    assertNotEquals(a.last.key, edited.last.key)
  }
