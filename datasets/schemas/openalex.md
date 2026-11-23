# OpenAlex works schema note
Verified against: synthetic sample `datasets/samples/openalex/openalex-works-sample.jsonl` only.
- One JSON object per line. Fields used: `id` (https://openalex.org/W...), `doi`, `title`, `display_name`, `publication_year`, `publication_date`, `type`, `authorships[].author.{id,display_name,orcid}`, `authorships[].author_position`, `referenced_works[]`, `cited_by_count`.
- `_synthetic` exists only in our samples, never in the source.
- Linkage: DOI (to dblp `ee`), ORCID (to ORCID records), `referenced_works` (citation edges).
