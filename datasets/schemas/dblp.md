# dblp schema note
Verified against: synthetic sample `datasets/samples/dblp/dblp-sample.xml` only (real dump UNVERIFIED).
- Root `<dblp>`; record elements: `article`, `inproceedings`, `proceedings`, `book`, `incollection`, `phdthesis`, `mastersthesis`, `www` (person pages).
- Attributes: `key` (stable dblp record key), `mdate`.
- Children used: `author` (repeated, optional `orcid` attr), `title`, `year`, `journal`/`booktitle`, `volume`, `number`, `pages`, `ee` (often DOI URL), `url`, `crossref`.
- IDs: dblp key. Linkage: DOI from `ee`, ORCID from `author/@orcid`.
- Encoding: ISO-8859-1 with DTD entities; parser must load `dblp.dtd`.
