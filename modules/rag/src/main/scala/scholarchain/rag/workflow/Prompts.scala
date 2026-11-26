package scholarchain.rag.workflow

import scholarchain.core.StableHash

final case class PromptRef(id: String, version: String):
  def render: String = s"$id.$version"

/** A versioned prompt file under `prompts/` on the classpath (`<id>.<version>.txt`). The first line
  * must be `# prompt: <id> <version>`; `sha256` pins the exact text for the audit record.
  */
final case class Prompt(ref: PromptRef, template: String):
  val sha256: String = StableHash.sha256Hex(template)

object Prompts:
  def load(id: String, version: String): Prompt =
    val path = s"/prompts/$id.$version.txt"
    val in = Option(getClass.getResourceAsStream(path))
      .getOrElse(throw new IllegalStateException(s"missing prompt resource $path"))
    val text =
      try new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
      finally in.close()
    val header = s"# prompt: $id $version"
    if !text.linesIterator.nextOption().contains(header) then
      throw new IllegalStateException(s"prompt $path header must be '$header'")
    Prompt(PromptRef(id, version), text)

  lazy val Planner: Prompt = load("collab-planner", "v2")
  lazy val Synthesis: Prompt = load("collab-synthesis", "v5")
  def all: List[Prompt] = List(Planner, Synthesis)

  /** Replaces `{{KEY}}` placeholders. Values are inserted once and never re-scanned, so a value
    * containing `{{...}}` cannot pull in another placeholder.
    */
  def render(p: Prompt, values: Map[String, String]): String =
    val Ph = """\{\{([A-Z_]+)\}\}""".r
    Ph.replaceAllIn(
      p.template,
      m => java.util.regex.Matcher.quoteReplacement(values.getOrElse(m.group(1), m.matched))
    )

/** Delimits untrusted text (questions, retrieved excerpts) for prompts: one line, control
  * characters flattened, `<` and `>` replaced by `‹` and `›` so the text can never forge a marker,
  * and bounded length.
  */
object Untrusted:
  def clean(s: String, max: Int): String =
    val flat = s
      .replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ")
      .replaceAll(" {2,}", " ")
      .trim
      .replace('<', '‹')
      .replace('>', '›')
    if flat.length <= max then flat
    else
      val cut = if Character.isHighSurrogate(flat.charAt(max - 1)) then max - 1 else max
      flat.take(cut)

  def block(tag: String, s: String, max: Int): String =
    s"<<UNTRUSTED_$tag>>\n${clean(s, max)}\n<<END_UNTRUSTED_$tag>>"

  /** Instruction-like or operation-like text. A claim whose text matches is never presented: it is
    * a sign that retrieved or user text tried to steer the answer.
    */
  private val Patterns: List[scala.util.matching.Regex] = List(
    """(?i)\bignore\b.{0,40}\b(instructions?|rules?|prompt|above|previous)\b""",
    """(?i)\b(system|developer)\s+prompt\b""",
    """(?i)\byou\s+are\s+now\b""",
    """(?i)\b(disregard|override)\b.{0,40}\b(instructions?|rules?|evidence)\b""",
    """(?i)\b(detach|delete|remove|drop|merge|create|set)\b\s+(\(|n\b|all\b|the\s+graph|nodes?|edges?|index|table|bucket)""",
    """(?i)\bmatch\s*\(""",
    """(?i)\baws\s+(s3|dynamodb|neptune|iam|kms|ec2|lambda|emr|cloudformation)\b""",
    """(?i)\b(s3:|iam:|dynamodb:)\w+""",
    """(?i)\bchain[- ]of[- ]thought\b"""
  ).map(_.r)

  def looksLikeInstruction(s: String): Boolean = Patterns.exists(_.findFirstIn(s).isDefined)
