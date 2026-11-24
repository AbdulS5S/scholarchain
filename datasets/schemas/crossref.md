# Crossref works schema note
Verified against: synthetic sample `datasets/samples/crossref/crossref-works-sample.jsonl` only. Field layout of the real 2026 public data file is UNVERIFIED (not downloaded).
- Sample format: one REST API works message per line: `status`, `message-type` ("work"), `message-version`, `message`.
- `message` fields used: `DOI` (bare, e.g. 10.5555/...), `type`, `title[]`, `author[].{given,family,sequence,ORCID,authenticated-orcid}`, `container-title[]`, `issued.date-parts` ([[year, month, day]]), `reference-count`, `reference[].{key,DOI,doi-asserted-by}`, `is-referenced-by-count`, `URL`.
- `abstract` may exist in the source; it is copyrighted and dropped by the subset rule. Absent from samples.
- `_synthetic` exists only in our samples, never in the source.
- Whether public-data-file lines carry the envelope or only the `message` object is UNVERIFIED.
- Metadata is supplied by members; completeness varies (any field may be missing).
- Linkage: DOI (to dblp `ee` and OpenAlex `doi`), ORCID, `reference[].DOI` (citation edges).
- Sample revision 2 also exercises (synthetic; real-source frequency UNVERIFIED): inline JATS-like markup in `title` (`<i>...</i>`), an upper-case DOI suffix, an initial-only `given`, and `affiliation[].name`.
