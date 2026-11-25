package scholarchain.storage.aws

import scholarchain.storage.*
import software.amazon.awssdk.services.dynamodb.DynamoDbClient
import software.amazon.awssdk.services.dynamodb.model.{
  AttributeValue,
  ConditionalCheckFailedException,
  GetItemRequest,
  PutItemRequest,
  QueryRequest
}

import scala.jdk.CollectionConverters.*

/** DynamoDB adapter for [[KeyValueStore]] (access patterns: see [[Table]]). Every write is a single
  * conditional `PutItem` (`BatchWriteItem` has no condition support, so it is not used):
  * `NotExists` is `attribute_not_exists(PK)`, `VersionIs(v)` is `#ver = :expected` and requires
  * `item.version == v + 1`. `ConditionalCheckFailedException` maps to the same `Left` as the
  * in-memory store, except after a retried attempt: the earlier attempt may have succeeded with its
  * response lost, so the item is read back and the put succeeds when the stored item equals the
  * intended one. Table names are `<tablePrefix><table.tableName>` (prefix from configuration).
  * Reads are `GetItem` and `Query` (`PK = :pk AND begins_with(SK, :sk)`), both strongly consistent.
  */
final class DynamoKeyValueStore(
    client: DynamoDbClient,
    tablePrefix: String,
    retry: RetryPolicy = RetryPolicy.Default,
    sleep: Long => Unit = AwsCall.realSleep
) extends KeyValueStore:
  import DynamoKeyValueStore.*

  def physicalName(t: Table): String = tablePrefix + t.tableName

  def put(table: Table, item: Item, cond: Condition): Either[String, Unit] =
    if table.ttlAttr.isEmpty && item.attrs.contains("expiresAt") then
      Left(s"${table.tableName} has no TTL; expiresAt not allowed")
    else if item.attrs.keySet.exists(Reserved) then
      Left(s"attribute names ${Reserved.mkString(",")} are reserved")
    else if approxSize(table, item) > MaxItemBytes then
      Left(s"ITEM_TOO_LARGE ${item.pk}/${item.sk}: > $MaxItemBytes bytes")
    else
      val failed = Left(s"ConditionalCheckFailed ${table.tableName} ${item.pk}/${item.sk}")
      val (expr, values) = cond match
        case Condition.NotExists =>
          (s"attribute_not_exists(${table.pk})", Map.empty[String, AttributeValue])
        case Condition.VersionIs(v) =>
          ("#ver = :expected", Map(":expected" -> AttributeValue.fromN(v.toString)))
      val versionOk = cond match
        case Condition.VersionIs(v) => item.version == v + 1
        case Condition.NotExists => true
      if !versionOk then failed
      else
        val b = PutItemRequest
          .builder()
          .tableName(physicalName(table))
          .item(encode(table, item).asJava)
          .conditionExpression(expr)
        if values.nonEmpty then
          val _ = b
            .expressionAttributeNames(Map("#ver" -> VersionAttr).asJava)
            .expressionAttributeValues(values.asJava)
        val req = b.build()
        var attempts = 0
        AwsCall
          .run(retry, sleep) {
            attempts += 1
            try
              val _ = client.putItem(req)
              true
            catch case _: ConditionalCheckFailedException => false
          }
          .flatMap(ok =>
            if ok then Right(())
            else if attempts > 1 && get(table, item.pk, item.sk).contains(item) then Right(())
            else failed
          )

  def get(table: Table, pk: String, sk: String): Option[Item] =
    val req = GetItemRequest
      .builder()
      .tableName(physicalName(table))
      .key(Map(table.pk -> AttributeValue.fromS(pk), table.sk -> AttributeValue.fromS(sk)).asJava)
      .consistentRead(true)
      .build()
    AwsCall
      .run(retry, sleep)(client.getItem(req))
      .fold(
        e => throw new IllegalStateException(s"DynamoDB get failed ${table.tableName}: $e"),
        r =>
          if r.hasItem && !r.item.isEmpty then Some(decode(table, r.item.asScala.toMap)) else None
      )

  def query(table: Table, pk: String, skPrefix: String, limit: Int): Either[String, List[Item]] =
    val want = KeyValueStore.clamp(limit)
    val withSk = skPrefix.nonEmpty
    val values = Map(":pk" -> AttributeValue.fromS(pk)) ++
      (if withSk then Map(":sk" -> AttributeValue.fromS(skPrefix)) else Map.empty)
    val names = Map("#pk" -> table.pk) ++ (if withSk then Map("#sk" -> table.sk) else Map.empty)
    val expr = if withSk then "#pk = :pk AND begins_with(#sk, :sk)" else "#pk = :pk"
    @annotation.tailrec
    def loop(
        start: Option[java.util.Map[String, AttributeValue]],
        acc: Vector[Item],
        pages: Int
    ): Either[String, List[Item]] =
      val b = QueryRequest
        .builder()
        .tableName(physicalName(table))
        .keyConditionExpression(expr)
        .expressionAttributeNames(names.asJava)
        .expressionAttributeValues(values.asJava)
        .consistentRead(true)
        .scanIndexForward(true)
        .limit(Int.box(want - acc.size))
      start.foreach(b.exclusiveStartKey)
      AwsCall.run(retry, sleep)(client.query(b.build())) match
        case Left(e) => Left(s"DynamoDB query failed ${table.tableName}: $e")
        case Right(r) =>
          val next = acc ++ r.items.asScala.map(m => decode(table, m.asScala.toMap))
          val more = r.hasLastEvaluatedKey && !r.lastEvaluatedKey.isEmpty
          if more && next.size < want && pages < MaxQueryPages then
            loop(Some(r.lastEvaluatedKey), next, pages + 1)
          else Right(next.take(want).toList)
    loop(None, Vector.empty, 1)

object DynamoKeyValueStore:
  /** Upper bound on pages read by one query. */
  val MaxQueryPages: Int = 100
  val VersionAttr = "version"
  val Reserved: Set[String] = Set("PK", "SK", VersionAttr)

  /** DynamoDB maximum item size: 400 KB including attribute names. */
  val MaxItemBytes: Int = 400 * 1024

  def approxSize(t: Table, i: Item): Int =
    def b(s: String) = s.getBytes("UTF-8").length
    b(t.pk) + b(i.pk) + b(t.sk) + b(i.sk) + b(VersionAttr) + 21 +
      i.attrs.iterator.map((k, v) => b(k) + b(v)).sum

  /** TTL attributes must be Numbers (epoch seconds) for DynamoDB TTL; everything else is a String.
    */
  def encode(t: Table, i: Item): Map[String, AttributeValue] =
    i.attrs.map { (k, v) =>
      k -> (if t.ttlAttr.contains(k) then AttributeValue.fromN(v) else AttributeValue.fromS(v))
    } ++ Map(
      t.pk -> AttributeValue.fromS(i.pk),
      t.sk -> AttributeValue.fromS(i.sk),
      VersionAttr -> AttributeValue.fromN(i.version.toString)
    )

  def decode(t: Table, m: Map[String, AttributeValue]): Item =
    def str(a: AttributeValue) = Option(a.s).orElse(Option(a.n)).getOrElse("")
    Item(
      str(m(t.pk)),
      str(m(t.sk)),
      (m -- Seq(t.pk, t.sk, VersionAttr)).map((k, v) => k -> str(v)),
      m.get(VersionAttr).flatMap(a => Option(a.n)).flatMap(_.toLongOption).getOrElse(0L)
    )
