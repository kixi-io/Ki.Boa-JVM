#!/usr/bin/env python3
"""Runs cases.txt through CPython with REPL echo semantics.

Cases are separated by blank lines; lines within a case share a namespace.
Output format matches the Boa harness for diffing.
"""
import sys, io, contextlib

def run_case(idx, lines):
    print(f"=== case {idx} ===")
    ns = {}
    for line in lines:
        buf = io.StringIO()
        try:
            with contextlib.redirect_stdout(buf):
                code = compile(line, "<stdin>", "single")
                exec(code, ns)
            out = buf.getvalue()
            if out:
                sys.stdout.write(out)
        except BaseException as e:
            sys.stdout.write(buf.getvalue())
            kind = type(e).__name__
            if isinstance(e, SyntaxError):
                print(f"{kind}: <syntax>")   # detail wording varies; compare kind only
            elif isinstance(e, KeyError):
                print(f"{kind}: {e.args[0]!r}")
            else:
                print(f"{kind}: {e}")

def main(path):
    with open(path) as f:
        content = f.read()
    cases = [c.strip("\n") for c in content.split("\n\n") if c.strip()]
    for i, case in enumerate(cases):
        lines = [l for l in case.split("\n") if l.strip()]
        run_case(i, lines)

if __name__ == "__main__":
    main(sys.argv[1])
