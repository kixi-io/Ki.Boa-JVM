# Flow control

Adds Python-compatible flow control to Boa: `if`/`elif`/`else`, `while` and
`for` loops (both with `else` clauses), `break`/`continue`/`pass`, the `range`
type, indentation-based blocks, and multi-line input in the REPL and file
runner. Cross-validated against CPython 3.12 with zero mismatches.

## Language

- **Branching** — `if`/`elif`/`else` with block or inline suites
  (`if x: y = 1`). Nested compounds in inline suites are rejected, per Python.
- **Loops** — `while` and `for ... in` over `str`/`list`/`tuple`/`dict`
  (keys)/`set`/`range`, with `else` clauses that run only when the loop wasn't
  broken. `break`/`continue` are validated at parse time with CPython's
  messages (`'break' outside loop`, `'continue' not properly in loop`) —
  including inside a loop's `else` clause, which counts as outside the loop.
- **`range`** — a lazy arithmetic progression over arbitrary-precision ints:
  `len`, O(1) membership (equality-based, so `5.0 in range(10)` is `True`),
  indexing, slicing (yields a `range`, e.g. `range(10)[::-1]` →
  `range(9, -1, -1)`), CPython sequence equality (`range(0) == range(2, 2, 3)`)
  and a hash consistent with it. Constructor errors match CPython
  (`range() arg 3 must not be zero`, `'float' object cannot be interpreted as
  an integer`).
- **Indentation** — CPython-style layout: blank/comment lines are
  insignificant, tabs advance to the next multiple of 8, brackets and trailing
  backslashes join lines. `IndentationError` (a `SyntaxError` subclass) covers
  the three CPython kinds: expected an indented block / unexpected indent /
  unindent does not match any outer indentation level.
- **Interactive semantics** — chunks execute with CPython's `single`
  compilation semantics: expression statements echo their repr even inside
  loop and branch bodies (`for i in range(3): i` prints `0 1 2`), in true
  execution order relative to `print()`.
- **Annotations meet loops** — in full Boa mode, an annotated name used as a
  loop variable is re-checked on every iteration
  (`i: int` then `for i in ['a']: ...` raises the enforcement TypeError).

## Runtime & tooling

- `Lexer` is now line-structured, emitting `NEWLINE`/`INDENT`/`DEDENT`.
- `Parser` parses modules with compound statements and suites; `parseLine`
  remains as an alias of `parseModule`.
- `Interpreter.exec(src, echo)` streams echoes to a sink in execution order;
  the list-returning overload remains. `execProgram` and the file runner chunk
  source at top level, so `# boa:` pragmas still apply between top-level
  statements (pragmas inside blocks are inert comments).
- New `Input` object shared by the REPL, runner, and test harness:
  `Input.Buffer` reproduces the CPython REPL's completeness rules (brackets,
  backslashes, blocks end at a blank line — including inline compounds), and
  `Input.fileChunks` splits files while keeping `elif`/`else` and interior
  comments attached to their statement.
- REPL gains `... ` continuation prompts; Ctrl-C discards a partial block.

## Testing

- `flow_cases.txt` (~40 curated cases) and `flow_random_cases.txt`
  (120 seeded generated cases) in a new REPL battery format: cases separated by
  `#===` lines so blank lines can terminate blocks *within* a case, fed through
  `codeop`-driven interactive simulation on the CPython side and `Input.Buffer`
  on the Boa side. Zero mismatches against CPython 3.12.
- `harness/oracle.py` auto-detects both battery formats;
  `harness/gen_flow_cases.py` regenerates the seeded battery byte-identically.
- New `FlowControlSpec` pins else-clause semantics, loop-control validation,
  indentation diagnostics, range API corners, annotation enforcement in loops,
  and the `Input` machinery.
- Existing core and randomized batteries pass unchanged (zero regressions).

## Deferred (flagged)

- Tuple targets in `for` (`for a, b in pairs:`) — clear SyntaxError:
  "Boa does not yet support tuple targets in 'for' (planned)".
- `reversed()`, `enumerate()`, `zip()` builtins.
- CPython's `RuntimeError` on dict mutation during iteration.
- `len()` on astronomically large ranges returns the true value where CPython
  raises `OverflowError` (Boa is arbitrary-precision by design).
