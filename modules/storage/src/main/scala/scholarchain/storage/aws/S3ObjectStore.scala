package scholarchain.storage.aws

import scholarchain.core.RunId
import scholarchain.storage.*
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.*
import upickle.default.{macroRW, read, write, ReadWriter}

import scala.jdk.CollectionConverters.*

/** S3 adapter for [[ObjectStore]]. Writes are `PutObject` with `If-None-Match: *` (never overwrite)
  * and an explicit `ChecksumSHA256`; provenance travels as user metadata. A 412 means the key
  * exists: the stored `content-sha256` decides `Unchanged` or `Conflict`.
  */
final class S3ObjectStore(
    client: S3Client,
    bucket: String,
    retry: RetryPolicy = RetryPolicy.Default,
    sleep: Long => Unit = AwsCall.realSleep
) extends ObjectStore
    with RawObjectReader:
  import S3ObjectStore.*

  def putIfAbsent(meta: ObjectMeta, bytes: Array[Byte]): Either[String, PutOutcome] =
    val sha = ContentHash.of(bytes)
    if sha != meta.contentSha256 then Left(s"content hash mismatch for ${meta.key}")
    else
      for
        md <- userMetadata(meta)
        b64 <- ContentHash.base64OfHex(sha)
        req = PutObjectRequest
          .builder()
          .bucket(bucket)
          .key(meta.key)
          .ifNoneMatch("*")
          .checksumSHA256(b64)
          .metadata(md.asJava)
          .build()
        written <- AwsCall.run(retry, sleep) {
          try
            val _ = client.putObject(req, RequestBody.fromBytes(bytes))
            true
          catch case e: S3Exception if e.statusCode == 412 => false
        }
        outcome <-
          if written then Right(PutOutcome.Written)
          else
            head(meta.key).flatMap {
              case Some(m) if m.contentSha256 == sha => Right(PutOutcome.Unchanged)
              case Some(m) => Right(PutOutcome.Conflict(m.contentSha256))
              case None => Left(s"412 on ${meta.key} but object not found")
            }
      yield outcome

  private def head(key: String): Either[String, Option[ObjectMeta]] =
    AwsCall
      .run(retry, sleep) {
        try Some(client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()))
        catch case e: S3Exception if e.statusCode == 404 => None
      }
      .flatMap {
        case None => Right(None)
        case Some(h) => fromUserMetadata(key, h.metadata.asScala.toMap).map(Some(_))
      }

  def get(key: String): Option[(ObjectMeta, Array[Byte])] =
    val r = for
      m <- head(key)
      bytes <- m match
        case None => Right(None)
        case Some(_) =>
          AwsCall.run(retry, sleep)(
            Some(
              client
                .getObjectAsBytes(GetObjectRequest.builder().bucket(bucket).key(key).build())
                .asByteArray()
            )
          )
    yield m.zip(bytes)
    r.fold(e => throw new IllegalStateException(s"S3 get failed for $key: $e"), identity)

  /** `HeadObject` (404 is `None`; a `Content-Length` above `maxBytes` is refused before the body is
    * fetched), then a ranged `GetObject` (`Range: bytes=0-<maxBytes>`), so an object replaced
    * between the two calls never transfers more than `maxBytes + 1` bytes; a body longer than
    * `maxBytes` is refused. A 416 on the ranged read means the object is empty. Both are reads, so
    * 408 is retried too. No provenance metadata is required: this reads Spark output files, which
    * carry none.
    */
  def readRaw(key: String, maxBytes: Long): Either[String, Option[Array[Byte]]] =
    if maxBytes < 0 then Left(s"readRaw $key: negative byte bound $maxBytes")
    else readBounded(key, maxBytes)

  private def readBounded(key: String, maxBytes: Long): Either[String, Option[Array[Byte]]] =
    val headed = AwsCall.run(retry, sleep, AwsCall.idempotentRetryable) {
      try Some(client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()))
      catch case e: S3Exception if e.statusCode == 404 => None
    }
    headed.left.map(e => s"S3 head failed for $key: $e").flatMap {
      case None => Right(None)
      case Some(h) =>
        Option(h.contentLength).map(_.longValue) match
          case Some(n) if n > maxBytes => Left(s"OBJECT_TOO_LARGE $key: $n bytes > $maxBytes")
          case _ =>
            AwsCall
              .run(retry, sleep, AwsCall.idempotentRetryable) {
                val req = GetObjectRequest
                  .builder()
                  .bucket(bucket)
                  .key(key)
                  .range(s"bytes=0-$maxBytes")
                  .build()
                try client.getObjectAsBytes(req).asByteArray()
                catch case e: S3Exception if e.statusCode == 416 => Array.emptyByteArray
              }
              .left
              .map(e => s"S3 get failed for $key: $e")
              .flatMap(b =>
                if b.length.toLong > maxBytes then
                  Left(s"OBJECT_TOO_LARGE $key: ${b.length} bytes > $maxBytes")
                else Right(Some(b))
              )
    }

  def list(prefix: String): List[String] =
    @annotation.tailrec
    def loop(token: Option[String], acc: Vector[String]): Vector[String] =
      val b = ListObjectsV2Request.builder().bucket(bucket).prefix(prefix)
      token.foreach(b.continuationToken)
      val page = AwsCall
        .run(retry, sleep)(client.listObjectsV2(b.build()))
        .fold(e => throw new IllegalStateException(s"S3 list failed for $prefix: $e"), identity)
      val next = acc ++ page.contents.asScala.map(_.key)
      Option(page.nextContinuationToken) match
        case Some(t) if Boolean.box(true) == page.isTruncated => loop(Some(t), next)
        case _ => next
    loop(None, Vector.empty).sorted.toList

object S3ObjectStore:
  given ReadWriter[SourceRef] = macroRW

  val RunIdKey = "scholarchain-run-id"
  val ShaKey = "scholarchain-content-sha256"
  val SourceRefsKey = "scholarchain-source-refs"

  /** S3 user-defined metadata is limited to 2 KB (keys + values, UTF-8). */
  val MaxUserMetadataBytes: Int = 2048

  def userMetadata(meta: ObjectMeta): Either[String, Map[String, String]] =
    val md = Map(
      RunIdKey -> meta.runId.value,
      ShaKey -> meta.contentSha256,
      SourceRefsKey -> write(meta.sourceRefs)
    )
    val size = md.iterator.map((k, v) => k.length + v.getBytes("UTF-8").length).sum
    if size > MaxUserMetadataBytes then
      Left(
        s"METADATA_TOO_LARGE ${meta.key}: $size bytes > $MaxUserMetadataBytes; " +
          "put source refs in a sidecar manifest object"
      )
    else Right(md)

  def fromUserMetadata(key: String, md: Map[String, String]): Either[String, ObjectMeta] =
    val lower = md.map((k, v) => k.toLowerCase -> v)
    for
      run <- lower.get(RunIdKey).toRight(s"$key: missing $RunIdKey").flatMap(RunId.parse)
      sha <- lower.get(ShaKey).toRight(s"$key: missing $ShaKey")
      refs <- scala.util
        .Try(read[List[SourceRef]](lower.getOrElse(SourceRefsKey, "[]")))
        .toEither
        .left
        .map(_ => s"$key: malformed $SourceRefsKey")
    yield ObjectMeta(key, sha, run, refs)
