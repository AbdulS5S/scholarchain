# dblp schema note
Verified against: synthetic sample `datasets/samples/dblp/dblp-sample.xml` only (real dump UNVERIFIED).
- Root `<dblp>`; record elements: `article`, `inproceedings`, `proceedings`, `book`, `incollection`, `phdthesis`, `mastersthesis`, `www` (person pages).
- Attributes: `key` (stable dblp record key), `mdate`.
- Children used: `author` (repeated, optional `orcid` attr), `title`, `year`, `journal`/`booktitle`, `volume`, `number`, `pages`, `ee` (often DOI URL), `url`, `crossref`.
- IDs: dblp key. Linkage: DOI from `ee`, ORCID from `author/@orcid`.
- Encoding: ISO-8859-1 with DTD entities; parser must load `dblp.dtd`.
- Sample revision 2 also exercises (synthetic; occurrence and frequency in the real dump UNVERIFIED): raw ISO-8859-1 characters in author names (no entity reference), `ee` with the `https://dx.doi.org/` prefix, a record without any `ee`, abbreviated journal name, and homonym-numbered `www` person pages ("Jordan Sample 0001"/"0002").

## Real release 2026-11-01 (verified 2026-11-30 against the first 100000 top-level elements only)
- Header: `<?xml version="1.0" encoding="ISO-8859-1"?>`, `<!DOCTYPE dblp SYSTEM "dblp-2023-06-28.dtd">`, then `<dblp>`. The DOCTYPE names a dated DTD file, not `dblp.dtd`.
- DTD `dblp-2023-06-28.dtd` declares root content `(article|inproceedings|proceedings|book|incollection|phdthesis|mastersthesis|www|person|data)*`. `person` and `data` are not in the Hadoop parser's record tags.
- `data` elements (research data, e.g. Zenodo) seen: children `author` (with `orcid`), `title`, `publisher`, `year`, `month`, `ee` (with `type="oa"`), `stream`, `rel` (attributes `type`, `uri`, `label`, `sort`); attribute `publtype="version"` on some.
- Records are often concatenated with no separator (`</incollection><incollection ...>`); a record does not always start at a line start.
- Entities: the subset uses 50 distinct named entities, all HTML 4 Latin-1 names (resolved without the DTD by the Hadoop parser); no others. The 100000-element subset validates with `xmllint --valid` against the DTD (exit 0, no messages).
- Order: the release is ordered in blocks (reference/encyclopedia `incollection`, then books, data, conference proceedings, ...). The first 100000 elements contain no `www` and no `person` elements and only 3 `article` elements. Later blocks UNVERIFIED.
- Correction to the note above: the parser does not load `dblp.dtd`; it resolves the Latin-1 entity names itself (modules/hadoop Parsers.resolveEntities).
