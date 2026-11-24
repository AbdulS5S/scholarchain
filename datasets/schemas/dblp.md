# dblp schema note
Verified against: synthetic sample `datasets/samples/dblp/dblp-sample.xml` only (real dump UNVERIFIED).
- Root `<dblp>`; record elements: `article`, `inproceedings`, `proceedings`, `book`, `incollection`, `phdthesis`, `mastersthesis`, `www` (person pages).
- Attributes: `key` (stable dblp record key), `mdate`.
- Children used: `author` (repeated, optional `orcid` attr), `title`, `year`, `journal`/`booktitle`, `volume`, `number`, `pages`, `ee` (often DOI URL), `url`, `crossref`.
- IDs: dblp key. Linkage: DOI from `ee`, ORCID from `author/@orcid`.
- Encoding: ISO-8859-1 with DTD entities; parser must load `dblp.dtd`.
- Sample revision 2 also exercises (synthetic; occurrence and frequency in the real dump UNVERIFIED): raw ISO-8859-1 characters in author names (no entity reference), `ee` with the `https://dx.doi.org/` prefix, a record without any `ee`, abbreviated journal name, and homonym-numbered `www` person pages ("Jordan Sample 0001"/"0002").
