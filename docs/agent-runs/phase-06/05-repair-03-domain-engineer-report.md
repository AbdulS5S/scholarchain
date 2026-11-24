# Phase 6 repair 03 (section A) — domain-engineer final report (verbatim)

STATUS: COMPLETE
OWNER: domain-engineer
WORK ORDER: Section A of /Users/abdulswork/Desktop/scholarchain/docs/agent-runs/phase-06/05-repair-03-work-order.md. This adds the core identifiers InstitutionId, VenueId and TopicId. The change only adds code; no existing contract changed.

FILES CREATED:
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/test/scala/scholarchain/core/LabelIdContractSuite.scala (5 tests: determinism and the documented derivation, name normalization, prefix separation across labels, preference for the authoritative ID with fallback when it is invalid, parse/JSON round-trip and rejection of malformed IDs)

FILES MODIFIED:
- /Users/abdulswork/Desktop/scholarchain/modules/core/src/main/scala/scholarchain/core/Ids.scala (three new opaque types added at the end of the file; the existing types are byte-identical)

PUBLIC API (package scholarchain.core). Every name-derived ID uses StableHash.digest (32 lowercase hex characters). The name input is pinned to StableHash.normalizeTextV2, which is frozen for scheme v1. Callers should reject blank names before deriving.

```
opaque type InstitutionId = String
object InstitutionId:
  def parse(s: String): Either[String, InstitutionId]
  def fromRor(raw: String): Either[String, InstitutionId]   // accepts "042nb2s44", "042NB2S44", "https://ror.org/042nb2s44"
  def fromName(name: String): InstitutionId
  def derive(ror: Option[String], name: String): InstitutionId   // valid ROR if present, else fromName
  extension (id: InstitutionId) def value: String
  given ReadWriter[InstitutionId]; given Ordering[InstitutionId]
```
Formats: `institution:ror:<0 + 6 Crockford base32 + 2 digits, lowercase>` | `institution:sc:v1:<digest("institution:v1", [normalizeTextV2(name)])>`

```
opaque type VenueId = String
object VenueId:
  def issnChecksumValid(digits8: String): Boolean
  def parse(s: String): Either[String, VenueId]
  def fromIssn(raw: String): Either[String, VenueId]   // accepts "NNNN-NNNC", "NNNNNNNC", optional "ISSN:" prefix; mod-11 checksum validated; X upper-cased
  def fromName(name: String): VenueId
  def derive(issn: Option[String], name: String): VenueId   // valid ISSN if present, else fromName
  extension (id: VenueId) def value: String
  given ReadWriter[VenueId]; given Ordering[VenueId]
```
Formats: `venue:issn:NNNN-NNNC` | `venue:sc:v1:<digest("venue:v1", [normalizeTextV2(name)])>`

```
opaque type TopicId = String
object TopicId:
  def parse(s: String): Either[String, TopicId]
  def fromSource(namespace: String, externalId: String): Either[String, TopicId]   // namespace [a-z][a-z0-9-]*, not "sc"; id has no whitespace, case kept
  def fromName(name: String): TopicId
  def derive(external: Option[(String, String)], name: String): TopicId   // valid external id if present, else fromName
  extension (id: TopicId) def value: String
  given ReadWriter[TopicId]; given Ordering[TopicId]
```
Formats: `topic:<namespace>:<externalId>` (e.g. `topic:openalex:T10001`) | `topic:sc:v1:<digest("topic:v1", [normalizeTextV2(name)])>`

The three prefixes are distinct (institution, venue, topic), so IDs from different labels cannot collide, and each label's parse rejects the other labels' IDs.

COMMANDS RUN:
1. `.claude/hooks/run-sbt-check.sh`: FAILED (exit 1). scalafmtCheck failed on the new test file, because I wrote it with a Bash heredoc, which skipped the format hook.
2. `sbt -batch core/scalafmtAll`: reformatted 1 file.
3. `.claude/hooks/run-sbt-check.sh`: FAILED (exit 1). One test failed because the fixture was wrong: ISSN 2049-363X actually has check digit 0. The code was correct. I replaced the fixture with 2434-561X, which really does take X.
4. `.claude/hooks/run-sbt-check.sh`: PASSED (exit 0).
The work order asked for one sbt check run. I needed three, for the reasons given in 1 and 3.

TEST RESULTS: Final run: "run-sbt-check: sbt check PASSED; result recorded at .claude/state/sbt-check-last". State record: `exit=0 status=PASSED seq=242 time=2026-11-24T12:35:13Z head=a3f281c source=run-sbt-check.sh`. LabelIdContractSuite: 0 failed, 5 total. The core test task reported "Passed: Total 68, Failed 0". The other projects reported Total 12, 70, 16, 57 and 33, all with Failed 0.
VALIDATION RESULTS: The test that fails before the change and passes after it is the new suite, which could not compile before these types existed. The existing golden-ID tests in StableIdContractSuite still pass, so the existing identifiers are unchanged.

ASSUMPTIONS:
- New identifiers use normalizeTextV2, which is now the current normalization, and it is pinned explicitly so later normalization changes cannot alter v1 IDs.
- The ROR check is format only (Crockford base32 shape plus two trailing digits). The ROR checksum is not verified.
- An invalid authoritative ID quietly falls back to the name hash. It is not raised as an error.

RISKS:
- No existing consumers are affected, since no module uses these types yet.
- spark-engineer will adopt them in section B (finding 11 and the Institution table). Venue and topic node IDs will change from spark's current local derivation to these formats.
- InstitutionId.derive does not check for blank names: a blank or punctuation-only name hashes to a single shared ID, so spark must filter such names first.

MANUAL ACTION REQUIRED: None. Nothing was committed or pushed.
BLOCKED-ON OWNER: None
BLOCKED-ON EVIDENCE: None
NEXT GATE: Code review of the core diff. Then section B (spark-engineer) can use the API above.
