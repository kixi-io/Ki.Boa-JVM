# The `when` statement and expression

Boa's first syntax extension beyond Python: Kotlin's `when`, redesigned to
look and feel native to Python. Gated by the new `ki_syntax` capability, with
`when` as a *soft* keyword (the same mechanism CPython uses for `match`), so
plain-Python compatibility is fully preserved.

## Syntax

```python
# statement — first matching branch runs; no match and no else is a no-op
when command:
    'start': engine = True
    'stop', 'halt': engine = False
    is int: log = 'numeric op'
    else: pass

# expression — branch bodies are suites; the final expression is the value
status = when code:
    200: 'ok'
    301, 302: 'redirect'
    in range(400, 500): 'client error'
    is str: code
    else: 'unknown'

# subjectless — Kotlin's `when { }`, a cleaner elif chain
grade = when:
    score >= 90: 'A'
    score >= 80: 'B'
    else: 'F'
```

Branches are `matchers ':' suite` — inline simple statements or an indented
block, exactly like `if`. Matchers, comma-separated (any may hit):

| Matcher      | Meaning                                                        |
| ------------ | -------------------------------------------------------------- |
| `EXPR`       | `subject == EXPR` (subjectless: `EXPR` is a truthy condition)  |
| `in EXPR`    | `subject in EXPR` — so `in range(1, 11)` is Kotlin's `in 1..10`|
| `not in EXPR`| negation of the above                                          |
| `is EXPR`    | `isinstance(subject, EXPR)` if EXPR is a type; otherwise Python identity (so `is None` keeps its meaning) |
| `is not EXPR`| negation of the above                                          |

The subject is evaluated exactly once. Matchers are evaluated lazily in
order, so earlier branches shadow later ones (`is bool` before `is int`
matters, since `isinstance(True, int)` is `True`).

## Expression rules (checked at parse time)

- An `else` branch is required — Kotlin's exhaustiveness rule, adapted.
- Every branch body must end with an expression statement; its value is the
  result. Intermediate statements run normally but their values don't echo.
- A trailing nested `when` inside a branch is rewritten into a nested
  when-*expression*, so `when` composes with itself like Kotlin's.
- Works as the RHS of `=`, annotated (`x: str = when ...:`) and augmented
  (`x += when ...:`) assignment.

## Python compatibility

- `when` is a soft keyword: `when = 5`, `when + 1`, `when: int = 10` all
  parse as the ordinary identifier, in every mode.
- Under `# boa: python` (or `full -ki_syntax`) the construct is never
  recognized; `when x:` fails with `SyntaxError: invalid syntax`, exactly as
  CPython. Verified against live CPython.
- New capability: `BoaFeature.KI_SYNTAX` (`ki_syntax`), on in `full`.

## Implementation notes

- Soft-keyword detection is speculative, like CPython's `match`: `when` opens
  the construct only when followed by a subject expression (or nothing) and a
  line-ending `:`. Everything else falls through to ordinary parsing.
- New nodes: `WhenStmt`, `WhenExpr`, `WhenBranch`, `WhenMatcher`/`MatcherKind`.
- Branch selection is shared between the statement form (Interpreter) and the
  expression form (Evaluator, via an injected statement executor).
- The REPL and file chunker needed **zero changes** — `when ...:` rides the
  existing block machinery (`... ` continuation, blank line ends the block).

## Testing

- `WhenSpec` (24 tests): matcher semantics, expression rules and their error
  messages, soft-keyword behavior, capability gating, `break` through `when`
  in a loop, nesting, multi-statement branches.
- All four CPython cross-check batteries pass unchanged (zero regressions),
  and the python-mode rejection cases were verified against live CPython.

## Deferred (flagged)

- Guard clauses on branches (Kotlin 2.1's `else if`-style guards).
- `when` in arbitrary expression positions (function args, returns) — revisit
  when functions land.
- Exhaustiveness checking beyond the else-required rule (needs sealed types).
