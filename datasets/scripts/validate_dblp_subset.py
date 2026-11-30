"""Validates a dblp XML file (subset or sample) for the shape modules/hadoop expects.
Owner: dataset-engineer. Run with `python3 -I validate_dblp_subset.py FILE`. Input is untrusted data.

Checks, without loading any DTD or external entity:
- XML declaration encoding ISO-8859-1, root element <dblp>;
- every named entity reference is an XML builtin or one of the 96 HTML 4 Latin-1 names that the
  Hadoop parser (Parsers.resolveEntities) resolves; any other name is reported and fails;
- after replacing those names with character references (as the parser does), the document is
  well-formed (expat, DTD processing off);
- every top-level element has a non-empty key attribute.
Prints: wellformed=true root=dblp records=<n> types=<tag:count,...> entities=<distinct names>
parser_unsupported_types=<tags not in the parser's record tags>.
"""

import re
import sys
import xml.parsers.expat

LATIN1 = (
    "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn "
    "sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave "
    "Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml "
    "ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN "
    "szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute "
    "icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml "
    "yacute thorn yuml"
).split()
assert len(LATIN1) == 96
REF = {n: "&#%d;" % (160 + i) for i, n in enumerate(LATIN1)}
BUILTIN = {"amp", "lt", "gt", "quot", "apos"}
PARSER_TAGS = {"article", "inproceedings", "proceedings", "book", "incollection",
               "phdthesis", "mastersthesis", "www"}
ENT = re.compile(r"&([A-Za-z][A-Za-z0-9]*);")


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: validate_dblp_subset.py FILE", file=sys.stderr)
        return 2
    raw = open(sys.argv[1], "rb").read()
    if not raw.startswith(b'<?xml version="1.0" encoding="ISO-8859-1"?>'):
        print("FAILED: XML declaration is not ISO-8859-1", file=sys.stderr)
        return 1
    text = raw.decode("iso-8859-1")
    names = {m.group(1) for m in ENT.finditer(text)}
    unknown = sorted(n for n in names if n not in BUILTIN and n not in REF)
    if unknown:
        print("FAILED: entities the Hadoop parser does not resolve: " + ",".join(unknown), file=sys.stderr)
        return 1
    text = ENT.sub(lambda m: REF.get(m.group(1), m.group(0)), text)
    text = re.sub(r"<!DOCTYPE[^>\[]*>", "", text, count=1)

    depth = 0
    counts = {}
    root = []
    missing_key = []

    def start(name, attrs):
        nonlocal depth
        if depth == 0:
            root.append(name)
        elif depth == 1:
            counts[name] = counts.get(name, 0) + 1
            if not attrs.get("key", "").strip():
                missing_key.append(name)
        depth += 1

    def end(name):
        nonlocal depth
        depth -= 1

    p = xml.parsers.expat.ParserCreate()
    p.StartElementHandler = start
    p.EndElementHandler = end
    try:
        p.Parse(text.encode("utf-8").replace(b'encoding="ISO-8859-1"', b'encoding="UTF-8"', 1), True)
    except xml.parsers.expat.ExpatError as e:
        print(f"FAILED: not well-formed: {e}", file=sys.stderr)
        return 1
    if root != ["dblp"]:
        print(f"FAILED: root element is {root}", file=sys.stderr)
        return 1
    if missing_key:
        print(f"FAILED: {len(missing_key)} top-level elements without key", file=sys.stderr)
        return 1
    n = sum(counts.values())
    types = ",".join(f"{k}:{counts[k]}" for k in sorted(counts))
    unsupported = ",".join(sorted(set(counts) - PARSER_TAGS)) or "none"
    ents = ",".join(sorted(names - BUILTIN)) or "none"
    print(f"wellformed=true root=dblp records={n} types={types} entities={len(names - BUILTIN)}:{ents} "
          f"parser_unsupported_types={unsupported}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
