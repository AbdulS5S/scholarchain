package scholarchain.spark

import org.apache.spark.sql.DataFrame
import org.apache.spark.sql.functions.*
import scholarchain.core.TimeWindow

/** Per-researcher collaboration breadth and team size for one window. Every component is a separate
  * column; there is no combined score.
  *
  *   - `publicationCount` P_r: distinct works authored in the window.
  *   - `totalCoauthorOccurrences` T_r: sum over those works of (team size - 1), where team size is
  *     the number of distinct canonical researchers on the work.
  *   - `averageCoauthorsPerPaper` A_r = T_r / P_r.
  *   - `maximumCoauthorsOnOnePaper` M_r and `maxTeamWorkIds` (sorted works attaining M_r).
  *   - `distinctCoauthorCount` C_r: degree in the window's coauthor edge table.
  *   - `weightedDegree` W_r: sum of `jointPublicationCount` over incident edges.
  *
  * Limitation: C_r and W_r come from Hadoop pair candidates, which are not emitted for giant teams
  * (`GiantTeamV1`), so for such works C_r can be smaller than T_r implies. Team size counts only
  * resolved canonical researchers: unresolved mentions (kept in `rejected`) are not counted, so
  * they lower T_r, A_r and M_r for every coauthor on that work.
  */
object ResearcherStats:
  def compute(
      authored: DataFrame,
      works: DataFrame,
      edges: DataFrame,
      window: TimeWindow
  ): DataFrame =
    val inWindow = authored
      .join(works.select("workId", "year"), Seq("workId"))
      .filter(col("year").between(window.startYear, window.endYear))
      .select("researcherId", "workId")
      .distinct()
    val teams = inWindow.groupBy("workId").agg(count(lit(1)).as("teamSize"))
    val perWork = inWindow
      .join(teams, Seq("workId"))
      .withColumn("coauthors", col("teamSize") - 1)
    val team = perWork
      .groupBy("researcherId")
      .agg(
        count(lit(1)).as("publicationCount"),
        sum("coauthors").as("totalCoauthorOccurrences"),
        max("coauthors").as("maximumCoauthorsOnOnePaper")
      )
    val maxWorks = perWork
      .join(team.select("researcherId", "maximumCoauthorsOnOnePaper"), Seq("researcherId"))
      .filter(col("coauthors") === col("maximumCoauthorsOnOnePaper"))
      .groupBy("researcherId")
      .agg(sort_array(collect_list("workId")).as("maxTeamWorkIds"))
    val incident = edges
      .select(col("researcherA").as("researcherId"), col("jointPublicationCount"))
      .unionByName(
        edges.select(col("researcherB").as("researcherId"), col("jointPublicationCount"))
      )
      .groupBy("researcherId")
      .agg(
        count(lit(1)).as("distinctCoauthorCount"),
        sum("jointPublicationCount").as("weightedDegree")
      )
    team
      .join(maxWorks, Seq("researcherId"))
      .join(incident, Seq("researcherId"), "left")
      .select(
        col("researcherId"),
        lit(window.startYear).as("windowStart"),
        lit(window.endYear).as("windowEnd"),
        col("publicationCount"),
        coalesce(col("distinctCoauthorCount"), lit(0L)).as("distinctCoauthorCount"),
        col("totalCoauthorOccurrences"),
        (col("totalCoauthorOccurrences") / col("publicationCount"))
          .as("averageCoauthorsPerPaper"),
        col("maximumCoauthorsOnOnePaper"),
        coalesce(col("weightedDegree"), lit(0L)).as("weightedDegree"),
        col("maxTeamWorkIds")
      )
