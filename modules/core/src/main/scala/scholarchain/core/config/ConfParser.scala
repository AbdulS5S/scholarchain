package scholarchain.core.config

/** Parser for a deliberately restricted HOCON subset (no HOCON library is on the classpath).
  *
  * Supported: one `key = value` per line; dotted keys (`a.b.c`, segments `[A-Za-z][A-Za-z0-9]*`);
  * full-line comments starting with `#` or `//`; trailing `#` comments after a value; double-quoted
  * strings with escapes `\"`, `\\`, `\n`, `\t`; unquoted scalars (ints, doubles, booleans, bare
  * words). A later duplicate key overrides an earlier one.
  *
  * Not supported (rejected with an error): objects `{}`, arrays `[]`, `:` separators, substitutions
  * `${...}`, includes, multi-line strings, `+=`.
  */
object ConfParser:
  private val Key = "^[A-Za-z][A-Za-z0-9]*(\\.[A-Za-z][A-Za-z0-9]*)*$".r

  def parse(text: String, origin: String): Either[List[String], Map[String, String]] =
    val results =
      text.linesIterator.zipWithIndex.map((raw, i) => (parseLine(raw.trim), i + 1)).toList
    val errors = results.collect { case (Left(e), n) => s"$origin:$n: $e" }
    if errors.nonEmpty then Left(errors)
    else Right(results.collect { case (Right(Some(kv)), _) => kv }.toMap)

  private def parseLine(line: String): Either[String, Option[(String, String)]] =
    if line.isEmpty || line.startsWith("#") || line.startsWith("//") then Right(None)
    else
      val eq = line.indexOf('=')
      if eq <= 0 then Left("expected `key = value`")
      else
        val key = line.substring(0, eq).trim
        val rest = line.substring(eq + 1).trim
        if !Key.matches(key) then Left(s"invalid key '$key'")
        else parseValue(rest).map(v => Some(key -> v))

  private def parseValue(rest: String): Either[String, String] =
    if rest.startsWith("\"") then
      val sb = new StringBuilder
      var i = 1
      var closed = -1
      var err: Option[String] = None
      while closed < 0 && err.isEmpty && i < rest.length do
        rest.charAt(i) match
          case '"' => closed = i
          case '\\' if i + 1 < rest.length =>
            rest.charAt(i + 1) match
              case '"' => sb.append('"')
              case '\\' => sb.append('\\')
              case 'n' => sb.append('\n')
              case 't' => sb.append('\t')
              case c => err = Some(s"unsupported escape '\\$c'")
            i += 1
          case c => sb.append(c)
        i += 1
      if err.nonEmpty then Left(err.getOrElse(""))
      else if closed < 0 then Left("unterminated quoted string")
      else
        val tail = rest.substring(closed + 1).trim
        if tail.isEmpty || tail.startsWith("#") || tail.startsWith("//") then Right(sb.toString)
        else Left(s"unexpected text after quoted value: '$tail'")
    else
      val hash = rest.indexOf('#')
      val v = (if hash >= 0 then rest.substring(0, hash) else rest).trim
      if v.isEmpty then Left("missing value")
      else if v.exists(c => "{}[]\"$".contains(c)) then Left(s"unsupported HOCON syntax in '$v'")
      else Right(v)
