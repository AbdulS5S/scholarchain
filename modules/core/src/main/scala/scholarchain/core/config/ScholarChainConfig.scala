package scholarchain.core.config

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.collection.mutable.ListBuffer
import scala.util.Try

final case class AwsConfig(accountId: String, region: String)
final case class StorageConfig(
    rawBucket: String,
    curatedBucket: String,
    rawPrefix: String,
    curatedPrefix: String
)
final case class EndpointsConfig(neptune: String, openSearch: String, dynamoTable: String)

/** Entity-resolution settings. The threshold defaults in `scholarchain-reference.conf` (0.85 match,
  * 0.6 review) are UNCALIBRATED PLACEHOLDERS, not gold-set results. Calibrated values are owned by
  * `entity-resolution-engineer` and are supplied through explicit configuration.
  */
final case class EntityResolutionConfig(
    matchThreshold: Double,
    reviewThreshold: Double,
    policyVersion: String
)
final case class ModelsConfig(embeddingModelId: String, generationModelId: String)
final case class GraphConfig(windowStartYear: Int, windowEndYear: Int, windowSizeYears: Int)
final case class BridgeConfig(minDegree: Int, topK: Int, seed: Long)

/** Secrets are references only: an AWS Secrets Manager name under `scholarchain/` or the approved
  * local placeholder [[ConfigLoader.LocalPlaceholder]]. Never a secret value.
  */
final case class SecretsConfig(llmApiKeySecretName: String)

final case class ScholarChainConfig(
    configVersion: Int,
    aws: AwsConfig,
    storage: StorageConfig,
    endpoints: EndpointsConfig,
    entityResolution: EntityResolutionConfig,
    models: ModelsConfig,
    graph: GraphConfig,
    bridge: BridgeConfig,
    secrets: SecretsConfig
)

/** Loads [[ScholarChainConfig]].
  *
  * Precedence (highest first): environment variable `SCHOLARCHAIN_<UPPER_SNAKE(dotted key)>` (e.g.
  * `storage.rawBucket` -> `SCHOLARCHAIN_STORAGE_RAW_BUCKET`) > explicit file > the classpath
  * `scholarchain-reference.conf` defaults (named to avoid the Typesafe Config `reference.conf`
  * convention used by other libraries). The set of valid keys is exactly its keys; unknown keys in
  * the explicit file are errors. All errors are collected and returned together.
  */
object ConfigLoader:
  val SupportedConfigVersions: Set[Int] = Set(1)
  val LocalPlaceholder: String = "local-placeholder-not-a-secret"
  val EnvPrefix: String = "SCHOLARCHAIN_"
  val ReferenceResource: String = "scholarchain-reference.conf"

  private val SecretName = "^scholarchain/[A-Za-z0-9/_+=.@-]{1,500}$".r
  private val Bucket = "^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$".r
  private val Account = "^[0-9]{12}$".r

  def envKey(key: String): String =
    EnvPrefix + key.flatMap {
      case '.' => "_"
      case c if c.isUpper => "_" + c
      case c => c.toUpper.toString
    }

  def readReference(): Either[List[String], String] =
    Option(getClass.getClassLoader.getResourceAsStream(ReferenceResource)) match
      case None => Left(List(s"$ReferenceResource not found on classpath"))
      case Some(in) =>
        try Right(new String(in.readAllBytes(), StandardCharsets.UTF_8))
        finally in.close()

  /** Loads from the classpath [[ReferenceResource]], an optional explicit file, and `env`. */
  def load(
      env: Map[String, String],
      explicitFile: Option[Path]
  ): Either[List[String], ScholarChainConfig] =
    val fileText: Either[List[String], Option[String]] = explicitFile match
      case None => Right(None)
      case Some(p) =>
        Try(Files.readString(p, StandardCharsets.UTF_8)).toEither.left
          .map(e => List(s"cannot read config file $p: ${e.getMessage}"))
          .map(Some(_))
    for
      ref <- readReference()
      file <- fileText
      cfg <- loadFromText(env, ref, file)
    yield cfg

  def loadFromText(
      env: Map[String, String],
      referenceText: String,
      explicitText: Option[String]
  ): Either[List[String], ScholarChainConfig] =
    val ref = ConfParser.parse(referenceText, ReferenceResource)
    val file = explicitText.fold[Either[List[String], Map[String, String]]](Right(Map.empty))(t =>
      ConfParser.parse(t, "explicit-file")
    )
    (ref, file) match
      case (Right(r), Right(f)) =>
        val unknown =
          (f.keySet -- r.keySet).toList.sorted.map(k => s"explicit-file: unknown key '$k'")
        val fromEnv = r.keySet.flatMap(k => env.get(envKey(k)).map(k -> _)).toMap
        val merged = r ++ f ++ fromEnv
        val (cfg, errors) = build(merged)
        val all = unknown ++ errors ++ (if errors.isEmpty then semantic(cfg) else Nil)
        if all.isEmpty then Right(cfg) else Left(all)
      case _ => Left(ref.left.getOrElse(Nil) ++ file.left.getOrElse(Nil))

  private final class Reader(values: Map[String, String]):
    val errors: ListBuffer[String] = ListBuffer.empty
    private def raw(k: String): Option[String] =
      values.get(k) match
        case Some(v) if v.trim.nonEmpty => Some(v.trim)
        case Some(_) => errors += s"$k: must not be empty"; None
        case None => errors += s"$k: missing"; None
    private def typed[A](k: String, kind: String, f: String => Option[A], dflt: A): A =
      raw(k) match
        case None => dflt
        case Some(v) =>
          f(v).getOrElse {
            errors += s"$k: expected $kind, got '$v'"
            dflt
          }
    def str(k: String): String = raw(k).getOrElse("")
    def int(k: String): Int = typed(k, "integer", _.toIntOption, 0)
    def long(k: String): Long = typed(k, "integer", _.toLongOption, 0L)
    def double(k: String): Double = typed(k, "number", _.toDoubleOption, 0.0)

  private def build(m: Map[String, String]): (ScholarChainConfig, List[String]) =
    val r = new Reader(m)
    val cfg = ScholarChainConfig(
      configVersion = r.int("configVersion"),
      aws = AwsConfig(r.str("aws.accountId"), r.str("aws.region")),
      storage = StorageConfig(
        r.str("storage.rawBucket"),
        r.str("storage.curatedBucket"),
        r.str("storage.rawPrefix"),
        r.str("storage.curatedPrefix")
      ),
      endpoints = EndpointsConfig(
        r.str("endpoints.neptune"),
        r.str("endpoints.openSearch"),
        r.str("endpoints.dynamoTable")
      ),
      entityResolution = EntityResolutionConfig(
        r.double("entityResolution.matchThreshold"),
        r.double("entityResolution.reviewThreshold"),
        r.str("entityResolution.policyVersion")
      ),
      models = ModelsConfig(r.str("models.embeddingModelId"), r.str("models.generationModelId")),
      graph = GraphConfig(
        r.int("graph.windowStartYear"),
        r.int("graph.windowEndYear"),
        r.int("graph.windowSizeYears")
      ),
      bridge = BridgeConfig(r.int("bridge.minDegree"), r.int("bridge.topK"), r.long("bridge.seed")),
      secrets = SecretsConfig(r.str("secrets.llmApiKeySecretName"))
    )
    (cfg, r.errors.toList)

  private def semantic(c: ScholarChainConfig): List[String] =
    def unit(k: String, d: Double) =
      if d.isNaN || d < 0 || d > 1 then List(s"$k: must be within [0,1], got $d") else Nil
    def bucket(k: String, b: String) =
      if Bucket.matches(b) then Nil else List(s"$k: invalid S3 bucket name '$b'")
    def endpoint(k: String, e: String) =
      if e.startsWith("http://") || e.startsWith("https://") then Nil
      else List(s"$k: endpoint must start with http:// or https://")
    val er = c.entityResolution
    List(
      if SupportedConfigVersions.contains(c.configVersion) then Nil
      else
        List(
          s"configVersion: unsupported ${c.configVersion} (supported: ${SupportedConfigVersions.toList.sorted.mkString(",")})"
        )
      ,
      if Account.matches(c.aws.accountId) then Nil else List("aws.accountId: must be 12 digits"),
      bucket("storage.rawBucket", c.storage.rawBucket),
      bucket("storage.curatedBucket", c.storage.curatedBucket),
      endpoint("endpoints.neptune", c.endpoints.neptune),
      endpoint("endpoints.openSearch", c.endpoints.openSearch),
      unit("entityResolution.matchThreshold", er.matchThreshold),
      unit("entityResolution.reviewThreshold", er.reviewThreshold),
      if er.reviewThreshold <= er.matchThreshold then Nil
      else List("entityResolution.reviewThreshold must be <= matchThreshold"),
      if c.graph.windowStartYear <= c.graph.windowEndYear then Nil
      else List("graph: windowStartYear > windowEndYear"),
      if c.graph.windowSizeYears > 0 then Nil else List("graph.windowSizeYears must be > 0"),
      if c.bridge.minDegree >= 0 then Nil else List("bridge.minDegree must be >= 0"),
      if c.bridge.topK > 0 then Nil else List("bridge.topK must be > 0"),
      if c.secrets.llmApiKeySecretName == LocalPlaceholder ||
        SecretName.matches(c.secrets.llmApiKeySecretName)
      then Nil
      else
        List(
          "secrets.llmApiKeySecretName: must be a Secrets Manager name under 'scholarchain/' or the local placeholder"
        )
    ).flatten
