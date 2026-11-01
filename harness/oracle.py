#!/usr/bin/env python3
"""Runs cases.txt through CPython with REPL echo semantics.

Cases are separated by blank lines; lines within a case share a namespace.
Output format matches the Boa harness for diffing.
"""
import sys, io, contextlib, codeop

def run_repl_case(idx, lines):
    """REPL format: lines fed like an interactive session (codeop completeness,
    'single' compilation). Cases are separated by '#===' lines, so blank lines
    can terminate blocks *within* a case, exactly as at the real REPL."""
    print(f"=== case {idx} ===")
    ns = {}
    buf = []
    # One compiler per case: like CPython's interactive console, it keeps a
    # `from __future__ import ...` in force for the inputs after it.
    compiler = codeop.CommandCompiler()
    for line in list(lines) + [""]:          # trailing blank flushes an open block
        if not buf and not line.strip():
            continue
        buf.append(line)
        src = "\n".join(buf)
        try:
            code = compiler(src, "<stdin>", "single")
        except BaseException as e:
            buf = []
            kind = type(e).__name__
            print(f"{kind}: <syntax>")
            continue
        if code is None:
            continue                          # incomplete — keep reading
        buf = []
        out = io.StringIO()
        try:
            with contextlib.redirect_stdout(out):
                exec(code, ns)
            sys.stdout.write(out.getvalue())
        except BaseException as e:
            sys.stdout.write(out.getvalue())
            kind = type(e).__name__
            if isinstance(e, SyntaxError):
                print(f"{kind}: <syntax>")
            elif isinstance(e, KeyError):
                print(f"{kind}: {e.args[0]!r}")
            elif str(e) == "":
                print(kind)                      # CPython's traceback: `ValueError`, no colon
            else:
                print(f"{kind}: {e}")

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
            elif str(e) == "":
                print(kind)                      # CPython's traceback: `ValueError`, no colon
            else:
                print(f"{kind}: {e}")

def main(path, fresh_dirs=False):
    with open(path) as f:
        content = f.read()
    if "\n#===" in content or content.startswith("#==="):
        # REPL format: '#===' separators; blank lines are significant.
        cases = [c.strip("\n") for c in content.split("#===") if c.strip()]
        for i, case in enumerate(cases):
            if fresh_dirs:
                # Each case runs in its own empty directory (file I/O suites);
                # the Boa side gives each interpreter one too.
                import os, tempfile
                os.chdir(tempfile.mkdtemp(prefix="oracle-case-"))
            run_repl_case(i, case.split("\n"))
    else:
        # Legacy format: blank-line separators; one statement per line.
        cases = [c.strip("\n") for c in content.split("\n\n") if c.strip()]
        for i, case in enumerate(cases):
            lines = [l for l in case.split("\n") if l.strip()]
            run_case(i, lines)

if __name__ == "__main__":
    main(sys.argv[1], fresh_dirs="--fresh-dirs" in sys.argv[2:])
