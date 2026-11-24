package scholarchain.core

import upickle.default.*
import Fixtures.*

class StageRecordsContractSuite extends munit.FunSuite:

  test("MentionId.derive follows mention:<workId>#<position>") {
    val w = ok(WorkId.fromSource("dblp", "conf/x/Y20"))
    assertEquals(MentionId.derive(w, 3), "mention:work:dblp:conf/x/Y20#3")
  }

  test("RejectRecordV1 round-trips with a stable wire shape") {
    val r = RejectRecordV1(
      HadoopFormats.V1,
      HadoopFormats.RejectFormat,
      "malformed_xml",
      "detail",
      "fictional-dataset",
      "rec-0001",
      "<x",
      prov
    )
    val json = write(r)
    assertEquals(read[RejectRecordV1](json), r)
    assert(json.startsWith("""{"schemaVersion":1,"rejectFormat":"hadoop-reject-v1","""), json)
  }
