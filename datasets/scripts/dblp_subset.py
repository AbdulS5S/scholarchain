"""Deterministic dblp prefix subset. Owner: dataset-engineer.

Reads the DECOMPRESSED dblp XML release on stdin (bytes, ISO-8859-1) and writes to --out the
byte-exact prefix of the release up to and including the end tag of the N-th complete top-level
element of <dblp>, followed by "\n</dblp>\n". No reordering, no re-encoding, no random sampling
(seed n/a). Run with `python3 -I`. Input is untrusted data: it is only scanned, never executed.

Exit codes: 0 ok, 1 input ended before N records or unexpected top-level markup, 2 usage.
Prints one summary line: records=<n> bytes=<b> types=<tag:count,...>.
"""

import argparse
import re
import sys

CHUNK = 1 << 20
NAME = rb"[A-Za-z][A-Za-z0-9_-]*"
ATTRS = rb"(?:\s+[^\s=/>]+\s*=\s*(?:\"[^\"]*\"|'[^']*'))*"
START = re.compile(rb"<(" + NAME + rb")(" + ATTRS + rb")\s*(/?)>")
ROOT = b"<dblp>"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--records", type=int, required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--max-bytes", type=int, required=True)
    a = ap.parse_args()
    if a.records <= 0 or a.max_bytes <= 0:
        print("--records and --max-bytes must be positive", file=sys.stderr)
        return 2

    src = sys.stdin.buffer
    buf = bytearray()
    eof = False

    def fill() -> bool:
        nonlocal eof
        if eof:
            return False
        b = src.read(CHUNK)
        if not b:
            eof = True
            return False
        buf.extend(b)
        return True

    # Header: everything up to and including the root start tag, kept byte-exact.
    while (root_at := buf.find(ROOT)) < 0:
        if not fill() or len(buf) > CHUNK * 4:
            print("FAILED: <dblp> root start tag not found in the first bytes", file=sys.stderr)
            return 1
    pos = root_at + len(ROOT)
    counts: dict = {}
    n = 0
    while n < a.records:
        # Skip whitespace between top-level elements.
        while True:
            while pos < len(buf) and buf[pos] in b" \t\r\n":
                pos += 1
            if pos < len(buf):
                break
            if not fill():
                print(f"FAILED: input ended after {n} records", file=sys.stderr)
                return 1
        if buf.startswith(b"</dblp>", pos):
            print(f"FAILED: </dblp> reached after {n} records", file=sys.stderr)
            return 1
        m = START.match(buf, pos)
        while m is None and len(buf) - pos < 65536 and fill():
            m = START.match(buf, pos)
        if m is None:
            ctx = bytes(buf[pos : pos + 40])
            print(f"FAILED: unexpected top-level markup after {n} records: {ctx!r}", file=sys.stderr)
            return 1
        tag = m.group(1)
        if m.group(3) == b"/":
            end = m.end()
        else:
            close = b"</" + tag + b">"
            search_from = m.end()
            while (i := buf.find(close, search_from)) < 0:
                search_from = max(m.end(), len(buf) - len(close))
                if not fill():
                    print(f"FAILED: record {n + 1} <{tag.decode()}> has no end tag", file=sys.stderr)
                    return 1
            end = i + len(close)
        n += 1
        t = tag.decode("ascii")
        counts[t] = counts.get(t, 0) + 1
        pos = end
        if pos + 9 > a.max_bytes:
            print(f"FAILED: subset would exceed --max-bytes={a.max_bytes} at record {n}", file=sys.stderr)
            return 1

    data = bytes(buf[:pos]) + b"\n</dblp>\n"
    with open(a.out, "wb") as f:
        f.write(data)
    types = ",".join(f"{k}:{counts[k]}" for k in sorted(counts))
    print(f"records={n} bytes={len(data)} types={types}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
