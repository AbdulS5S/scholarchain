package scholarchain.spark

import org.apache.spark.sql.{DataFrame, Row, SparkSession}
import org.apache.spark.sql.types.*
import scala.jdk.CollectionConverters.*

/** Shared local SparkSession (`local[2]`, 4 shuffle partitions, UI off). Fixtures are tiny, so
  * collecting *test outputs* is fine; production code never collects graph tables.
  */
object LocalSpark:
  lazy val spark: SparkSession =
    val s = SparkSession
      .builder()
      .master("local[2]")
      .appName("scholarchain-spark-tests")
      .config("spark.sql.shuffle.partitions", "4")
      .config("spark.ui.enabled", "false")
      .config("spark.driver.host", "127.0.0.1")
      .getOrCreate()
    val dir = java.nio.file.Files.createTempDirectory("sc-spark-ckpt")
    s.sparkContext.setCheckpointDir(dir.toString)
    s.sparkContext.setLogLevel("WARN")
    s

abstract class SparkSuite extends munit.FunSuite:
  override val munitTimeout: scala.concurrent.duration.Duration =
    scala.concurrent.duration.Duration(10, "min")

  def spark: SparkSession = LocalSpark.spark

  def df(schema: StructType, rows: Seq[Seq[Any]]): DataFrame =
    spark.createDataFrame(rows.map(r => Row.fromSeq(r)).asJava, schema)

  def strings(names: String*): StructType =
    StructType(names.map(n => StructField(n, StringType, nullable = true)))

  def nodes(ids: String*): DataFrame = df(strings("id"), ids.map(Seq(_)))

  def edges(pairs: (String, String)*): DataFrame =
    df(strings("src", "dst"), pairs.map((a, b) => Seq(a, b)))

  /** id -> string column value. */
  def byId(d: DataFrame, valueCol: String): Map[String, String] =
    d.select("id", valueCol).collect().map(r => r.getString(0) -> String.valueOf(r.get(1))).toMap
