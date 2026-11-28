package scholarchain.storage.aws

import scholarchain.storage.*
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.core.ResponseBytes
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model as s3

import scala.collection.mutable

/** `S3ObjectStore.readRaw` against a hand-written S3 fake: Spark output objects carry no provenance
  * metadata, so `get` cannot read them; `readRaw` can, within a byte bound. No network.
  */
class S3RawReadSuite extends munit.FunSuite:
  private def s3Err(status: Int, code: String): s3.S3Exception =
    s3.S3Exception
      .builder()
      .statusCode(status)
      .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build())
      .build()
      .asInstanceOf[s3.S3Exception]

  /** `replaced` is what `GetObject` serves (an object overwritten after `HeadObject`). `Range` is
    * honoured as S3 does (`bytes=<first>-<last>`, inclusive; 416 when `first` is past the end).
    */
  final class FakeS3(
      objects: Map[String, Array[Byte]],
      var transientHeads: Int = 0,
      replaced: Map[String, Array[Byte]] = Map.empty
  ) extends S3Client:
    val calls = mutable.ListBuffer.empty[String]
    val ranges = mutable.ListBuffer.empty[Option[String]]
    val served = mutable.ListBuffer.empty[Int]
    private val Range = "^bytes=(\\d+)-(\\d+)$".r
    def serviceName(): String = "s3"
    def close(): Unit = ()
    override def headObject(r: s3.HeadObjectRequest): s3.HeadObjectResponse =
      calls += s"head ${r.bucket}/${r.key}"
      if transientHeads > 0 then
        transientHeads -= 1
        throw s3Err(503, "SlowDown")
      objects.get(r.key) match
        case Some(b) => s3.HeadObjectResponse.builder().contentLength(b.length.toLong).build()
        case None => throw s3Err(404, "NotFound")
    override def getObjectAsBytes(r: s3.GetObjectRequest): ResponseBytes[s3.GetObjectResponse] =
      calls += s"get ${r.bucket}/${r.key}"
      ranges += Option(r.range)
      val all = replaced.getOrElse(r.key, objects(r.key))
      val body = Option(r.range) match
        case None => all
        case Some(Range(a, b)) =>
          if a.toLong >= all.length then throw s3Err(416, "InvalidRange")
          all.slice(a.toInt, math.min(b.toLong + 1, all.length.toLong).toInt)
        case Some(other) => throw s3Err(400, s"unsupported range $other")
      served += body.length
      ResponseBytes.fromByteArray(s3.GetObjectResponse.builder().build(), body)

  private val key = "graph/spark/v1/run=x/jsonl/nodes.jsonl"
  private val bytes = "{\"id\":\"a\"}\n".getBytes("UTF-8")

  test("readRaw reads an object without provenance metadata; get cannot"):
    val fake = FakeS3(Map(key -> bytes))
    val store = S3ObjectStore(fake, "curated", RetryPolicy(3, 1, 4), _ => ())
    assertEquals(store.readRaw(key, 1000).map(_.map(_.toList)), Right(Some(bytes.toList)))
    assertEquals(fake.calls.toList, List(s"head curated/$key", s"get curated/$key"))
    intercept[IllegalStateException](store.get(key))
    assertEquals(store.readRaw("missing", 1000), Right(None))

  test("readRaw refuses an object over the byte bound before fetching its body"):
    val fake = FakeS3(Map(key -> bytes))
    val store = S3ObjectStore(fake, "curated", RetryPolicy(3, 1, 4), _ => ())
    val r = store.readRaw(key, bytes.length.toLong - 1)
    assert(r.left.exists(_.startsWith(s"OBJECT_TOO_LARGE $key")), r.toString)
    assertEquals(fake.calls.toList, List(s"head curated/$key"))

  test("readRaw retries a transient 5xx with backoff, then gives up within the policy"):
    val slept = mutable.ListBuffer.empty[Long]
    val fake = FakeS3(Map(key -> bytes), transientHeads = 2)
    val store = S3ObjectStore(fake, "curated", RetryPolicy(3, 1, 4), slept += _)
    assertEquals(store.readRaw(key, 1000).map(_.map(_.length)), Right(Some(bytes.length)))
    assertEquals(slept.toList, List(1L, 2L))
    val giveUp =
      S3ObjectStore(FakeS3(Map(key -> bytes), 9), "curated", RetryPolicy(3, 1, 4), _ => ())
    assert(giveUp.readRaw(key, 1000).left.exists(_.contains("exhausted 3 attempts")))
    val files = ObjectStoreSparkFiles(store, "curated")
    assert(files.read(s"s3://curated/$key", 1000).isRight)

  test(
    "readRaw bounds GetObject with a byte range, so a replaced object cannot load past maxBytes"
  ):
    val big = Array.fill[Byte](10000)('x'.toByte)
    val fake = FakeS3(Map(key -> bytes), replaced = Map(key -> big))
    val store = S3ObjectStore(fake, "curated", RetryPolicy(3, 1, 4), _ => ())
    val r = store.readRaw(key, 100)
    assert(r.left.exists(_.startsWith(s"OBJECT_TOO_LARGE $key: 101 bytes > 100")), r.toString)
    assertEquals(fake.ranges.toList, List(Some("bytes=0-100")))
    assertEquals(fake.served.toList, List(101))

  test("readRaw reads an empty object (416 on the ranged read) and an object of exactly maxBytes"):
    val empty = FakeS3(Map(key -> Array.emptyByteArray))
    val s1 = S3ObjectStore(empty, "curated", RetryPolicy(3, 1, 4), _ => ())
    assertEquals(s1.readRaw(key, 100).map(_.map(_.length)), Right(Some(0)))
    val exact = FakeS3(Map(key -> bytes))
    val s2 = S3ObjectStore(exact, "curated", RetryPolicy(3, 1, 4), _ => ())
    assertEquals(
      s2.readRaw(key, bytes.length.toLong).map(_.map(_.toList)),
      Right(Some(bytes.toList))
    )
    assertEquals(exact.ranges.toList, List(Some(s"bytes=0-${bytes.length}")))
    assert(s2.readRaw(key, -1).isLeft)
