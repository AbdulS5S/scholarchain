package scholarchain.tests

/** Marker suite proving the `tests` project runs real tests under `sbt check`.
  *
  * Needs no AWS, emulator, or network. Checks that the test classpath loads the uPickle and MUnit
  * runtimes and that a uPickle round trip is stable.
  */
class BuildMarkerSuite extends munit.FunSuite:

  test("test classpath loads the uPickle and MUnit runtimes") {
    val loader = getClass.getClassLoader
    assert(Class.forName("upickle.default$", false, loader) != null)
    assert(Class.forName("munit.FunSuite", false, loader) != null)
  }

  test("uPickle round trip of a small value is stable and deterministic") {
    val value: Map[String, Seq[Int]] = Map("a" -> Seq(1, 2, 3), "ü\"<x>" -> Seq.empty)
    val json1 = upickle.default.write(value)
    val json2 = upickle.default.write(value)
    assertEquals(json1, json2)
    assertEquals(upickle.default.read[Map[String, Seq[Int]]](json1), value)
    assertEquals(upickle.default.write(Seq(1, 2, 3)), "[1,2,3]")
  }
