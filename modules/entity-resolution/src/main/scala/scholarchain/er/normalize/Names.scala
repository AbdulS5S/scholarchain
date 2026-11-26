package scholarchain.er.normalize

/** A parsed personal name. `givenNames` holds normalized given-name tokens (an initial is a single
  * letter token), `family` the normalized family name (may contain spaces, e.g. "van der berg").
  */
final case class PersonName(givenNames: List[String], family: String):
  def initials: List[Char] = givenNames.flatMap(_.headOption)
  def hasFullGiven: Boolean = givenNames.headOption.exists(_.length > 1)
  def full: String = (givenNames :+ family).filter(_.nonEmpty).mkString(" ")

/** Personal-name normalization (part of `er-normalize-v2`).
  *
  * Rules: markup removal and [[Text.key]] on each part; "Last, First" order is detected by a single
  * comma and swapped; dblp homonym suffixes (a trailing all-digit token such as `0001`) are
  * dropped; otherwise the last token is the family name, and lower-case particles directly before
  * it (`van`, `von`, `de`, `der`, `den`, `del`, `della`, `di`, `da`, `du`, `le`, `la`, `ten`,
  * `ter`) join the family name. Initials: dotted or hyphenated initials (`J.-P.`) and hyphenated
  * given names (`Jean-Pierre`) both become one token per part, so their initials agree.
  */
object Names:
  private val Particles =
    Set(
      "van",
      "von",
      "de",
      "der",
      "den",
      "del",
      "della",
      "di",
      "da",
      "du",
      "le",
      "la",
      "ten",
      "ter"
    )

  def parse(raw: String): PersonName =
    val cleaned = Text.stripMarkup(raw)
    cleaned.split(",", -1).toList match
      case fam :: gvn :: Nil if Text.key(fam).nonEmpty && Text.key(gvn).nonEmpty =>
        // Trailing particles of the given part ("Beethoven, Ludwig van") belong to the family name.
        val g = dropSuffix(Text.tokens(gvn))
        val trailing = g.reverse.takeWhile(Particles.contains).reverse
        val givenPart = if trailing.size == g.size then g else g.dropRight(trailing.size)
        val familyPart = if trailing.size == g.size then Nil else trailing
        PersonName(givenPart, (familyPart ++ dropSuffix(Text.tokens(fam))).mkString(" "))
      case _ =>
        val toks = dropSuffix(Text.tokens(cleaned))
        toks match
          case Nil => PersonName(Nil, "")
          case one :: Nil => PersonName(Nil, one)
          case _ =>
            val family = toks.last
            val before = toks.init
            val particles = before.reverse.takeWhile(Particles.contains).reverse
            val gvn = before.dropRight(particles.size)
            if gvn.isEmpty then PersonName(before, family)
            else PersonName(gvn, (particles :+ family).mkString(" "))

  private def dropSuffix(toks: List[String]): List[String] =
    if toks.size > 1 && toks.last.forall(_.isDigit) then toks.init else toks

  /** Coauthor comparison key: family name plus first initial (`smith j`). */
  def coauthorKey(raw: String): String =
    val p = parse(raw)
    (p.family + p.initials.headOption.fold("")(c => s" $c")).trim
