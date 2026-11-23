# ORCID record schema note
Verified against: synthetic sample `datasets/samples/orcid/orcid-record-sample.xml` (abridged v3.0 shape).
- `record:record` with `common:orcid-identifier/{uri,path}`, `person:person/person:name/{given-names,family-name}`, `activities:activities-summary/activities:works/activities:group`.
- Work groups carry `common:external-ids/common:external-id` with `external-id-type` (e.g. doi) and `external-id-value`.
- IDs: ORCID iD (`common:path`). Linkage: DOI external ids.
- Full namespace set and every section of the real file: UNVERIFIED.
