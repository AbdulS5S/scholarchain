# Crossref license record
- License: Facts / public domain (CC0 for Crossref-generated data); abstracts excluded: publisher or author copyright.
- Source (Licensing section, fetched by the orchestrator 2026-11-23): https://www.crossref.org/documentation/retrieve-metadata/
  - "Almost all of the metadata we hold is reusable without restriction, with the exception of abstracts which are subject to publisher or author copyright."
  - "The majority of metadata is considered to be 'facts' which are not copyrightable and are thus in the public domain (CC0)."
  - Crossref-generated data is CC0; bibliographic metadata including references is "Facts, not subject to copyright".
- Bulk distribution: https://www.crossref.org/documentation/retrieve-metadata/bulk-downloads/ and https://www.crossref.org/services/metadata-retrieval/public-data-file/
  (Academic Torrents DOI https://doi.org/10.13003/nggf-vt1j; 2026 release notes https://doi.org/10.64000/7s70g-drz77).
- REST API: https://api.crossref.org/v1/works
- Usage rule: the `abstract` field must be dropped from every ingested record (subset_rule in the manifest).
- Samples here are synthetic, contain no Crossref content, and have no `abstract` field.
