package scholarchain.storage

/** Read-only secret port. `fetch` returns the current string value of a named secret. Values are
  * never logged, echoed in errors, or included in `toString`; errors name the secret (a name is not
  * a secret) and the failure class only. `services` adapts this to its own secret port.
  */
trait SecretReader:
  def fetch(name: String): Either[String, String]

object SecretNames:
  /** Same shape as the core and services configuration contracts: `scholarchain/<...>`. */
  val Pattern: scala.util.matching.Regex = "^scholarchain/[A-Za-z0-9/_+=.@-]{1,500}$".r

  def validate(name: String): Either[String, String] =
    if Pattern.matches(name) then Right(name)
    else Left("secret name must match ^scholarchain/[A-Za-z0-9/_+=.@-]{1,500}$")
