# BoaGuide Ledger

*The durable index for the Boa Language & Library Guide effort. This file
survives across all sessions and is the single source of truth for where
the guide stands. Kickoff documents are per-session and disposable once
their session ends; this ledger is not. Update it at the end of every
session, alongside producing the next kickoff.*

---

## The organization system

- **Chapters** are the unit of organization. **Sessions** are sub-units
  within a chapter, numbered from 1 inside each chapter.
- A chapter always starts at the beginning of a session. A session never
  spans chapters. A short final session inside a chapter is acceptable —
  the clean boundary is worth it.
- **Naming template:** `BoaGuide-ch<NN>-s<N>` with an optional `-addition`
  suffix (a topic like `-when`, or a document type like `-kickoff`).
  Chapter numbers are zero-padded to two digits so `docs/` sorts
  correctly. Examples: `BoaGuide-ch07-s1` (session ID / chat title),
  `BoaGuide-ch07-s1-kickoff.md` (that session's kickoff document).

## Legacy session mapping (frozen)

The first five sessions predate this system. Their kickoff files are
frozen under their original names as historical records; do not rename
or edit them.

There are exactly three legacy kickoff files. Sessions 1–2 (chapters
1–5) produced no surviving kickoffs of their own — their state was
absorbed into the session-3 kickoff.

| Legacy name | Covered | Kickoff file |
|---|---|---|
| Sessions 1–3 | Chapters 1–5 (sessions 1–2, absorbed) + session 3's runtime gap closure before ch. 6 (range.index/count, augmented assignment, comprehensions); test ledger 505 (504 passed, 1 pending) | `docs/BoaGuide-session3-kickoff.md` (frozen) |
| Session 4 | Chapter 6 in full (§6.1–6.8) — chat title "Boa guide chapter 6 continuation" | `docs/BoaGuide-session4-kickoff.md` (frozen) |
| Session 5 | Renamed → **ch07-s1** under the new system | `docs/BoaGuide-session5-kickoff.md` (frozen; superseded by `BoaGuide-ch07-s1-kickoff.md`) |

## Chapter status

Titles per the guide's own roadmap (§1.6). Status values:
**planned → outline approved → in progress → accepted → applied+pushed.**

| Ch. | Title | Sessions | Status |
|---|---|---|---|
| 1 | Welcome & first steps | legacy s1–s2 | applied+pushed |
| 2 | The Python compatibility promise | legacy s1–s2 | applied+pushed |
| 3 | Values & types | legacy s1–s2 | applied+pushed |
| 4 | Numbers | legacy s1–s2 | applied+pushed |
| 5 | Strings | legacy s1–s2 | applied+pushed |
| 6 | Collections | legacy s4 | applied+pushed (verified against `BoaGuide.md`, 2026-08-20) |
| 7 | Flow control (incl. `when`) | ch07-s1 (next) | planned — outline proposal is s1's first step |
| 8 | Functions | — | planned |
| 9 | Classes | — | planned |
| 10 | `say` | — | planned |
| 11 | Rules | — | planned |
| 12 | Builtins reference | — | planned (parking lot below) |
| 13 | Error taxonomy | — | planned |
| 14 | Embedding Boa in Kotlin | — | planned (Ki.Core KTS types as opaque host objects) |
| A | Documented deviations from CPython | — | planned (accretes as chapters land) |
| B | Features not yet implemented | — | planned (accretes as chapters land) |

After the guide: KS review/improvement cycle; exec-boundary crash safety
slotted at Daniel's call (highest-priority closure-doc item).

## Probe ledger (carried, non-blocking)

Live-REPL confirmations still wanted; prose stays shape-agnostic until
pasted.

- §6.3/§6.7 REPL rendering — **SOURCE-VERIFIED 2026-08-20** (REPL.kt
  `handleChunk` + BoaParser/Input completeness + `BoaError.render()`):
  the tuple-target `SyntaxError` prints after the blank line closing
  the block, rendered as `SyntaxError: ` + detail, on both REPL loops.
  Transcripts stand as written; a live paste remains the optional gold
  pin.
- §6.5 four derived set-algebra reprs (gene-set transcripts) — derived
  from BoaSet order semantics, not pinned.
- §6.6 `range(10)[::2]` → `range(0, 10, 2)` — high confidence, unpinned.
- §6.8 `iter`/`next` transcripts (drained iterator, `next(it, 'done')`)
  — source-verified, unpinned.
- Failure shapes unknown: starred targets (`a, *rest = xs`), generator
  expressions.

## Open threads (carried)

- Misplaced-`else`-after-`when` diagnostic — **check status during
  ch07-s1 before documenting `when`.**
- Generator expressions — named follow-up slice (suspended execution).
- Tuple targets (`for k, v in ...`, comprehension clauses, starred) —
  one coupled lift, shared deferral message.
- General augmented-symbol thread — non-collection fall-through reports
  the base symbol (`x //= 'a'` → `//`); Daniel's call.
- D-suffix `Dec` literals — design conversation before code.
- `chr` lone-surrogate repr divergence — chapter 5/12 thread.
- Chapter-12 parking lot (from §6.8): `any`/`all` (incl. short-circuit
  leaves-rest-unconsumed), `zip`/`enumerate`/`reversed`/`map`/`filter`
  details, constructor arity messages, `min`/`max` default-restriction
  message.
- Error rendering: since 2026-11-01 a file run (and LabNexus's Scripts
  app) prints CPython's traceback, with `File "x.boa", line N` frames and,
  for a syntax error, the line and a caret (`CHANGELOG.md`, "Tracebacks";
  `TracebackSpec`). The interactive REPL still prints the last line only,
  so chapters 1-6's transcripts stand. Chapter 13 material; the missing
  `^^^^` markers are an appendix A entry.
- Language added outside the guide sessions, needing guide coverage when
  its chapters come up (design notes are the source): units of measure
  and measures (phase A, `BoaUnits-design.md`; chapter 4 or its own);
  exceptions as classes, `try`/`raise`/`with`/`assert`, `import` and
  `math`, `super()`, `issubclass` (phase C, `BoaFoundations-design.md`;
  chapters 7, 9, 12, 13); Ki type bags, `.dna("ATG")` literals, members
  and `import ki.bio` (phase D, `BoaTypeBags-design.md`); `bytes`, files,
  `io`, `pathlib`, `os`, `ki.io` (phase E, `BoaIO-design.md`). Phase E's
  repr fix (non-printable characters escaped, `'\xa0'`, as CPython does)
  changes no transcript in chapters 1-6 (checked 2026-10-30). §6.8's `sum` could add one line: float totals
  are compensated as in CPython 3.12 (`sum([0.1] * 10)` is `1.0`).
- Strings as Python 3.12 reads them (2026-10-30): triple quotes, every
  prefix, adjacent literals joined, `\N{...}` and octal escapes, and
  f-strings per PEP 701 (any expression in a hole, nested specs, `!a`,
  `ascii()`). §5.2 and §5.6 updated with transcripts the
  `strings_cases.txt` corpus pins; the f-string boundary thread is closed.
- Carried unchanged: CLASS_SCOPE pins (shelved by choice); phase-2
  string caching; complex (pending test ready). `%`-formatting and
  `__class__` landed in Nov 2026 (`CHANGELOG.md`, "str methods and
  printf-style formatting" and "Classes in full").
- A class's own `__str__`, `__repr__` and `__format__` (2026-10-30,
  `BoaFoundations-design.md` 6; `dunders_cases.txt`): chapter 9 material.
  Since Nov 2026 the other special methods are consulted too (operators,
  containers, `__eq__`/`__hash__`, `__getattr__`, descriptors,
  metaclasses; `CHANGELOG.md`, "Special methods on your classes" and
  "Classes in full").
- `sys`, `time`, `datetime`, `random` and `statistics` (2026-11-01,
  `CHANGELOG.md`; corpora `sys_time_cases.txt`, `datetime_cases.txt`,
  `random_module_cases.txt`, `statistics_cases.txt`): chapter 12 or
  appendix material. The corpora hold lab-flavoured transcripts (sample
  timestamps, a seeded plate layout, replicate statistics) the guide can
  quote.
- The MVP push (2026-11-01, `CHANGELOG.md` "Nov 2026" sections, each with
  its corpus): type hints (`BoaTyping-design.md`; chapters 3, 8, 9),
  decorators, `del`, slice assignment, `:=`, generators, unpacking,
  positional-only parameters, and the standard library: itertools,
  functools, operator, copy, collections and collections.abc, typing,
  dataclasses, enum, abc, re, json, csv, math in full, the
  string/textwrap/difflib/shlex/fnmatch group, heapq, bisect, graphlib,
  decimal, fractions, pprint, logging, warnings, traceback, contextlib,
  types, hashlib, base64, uuid, os/os.path/glob/shutil/tempfile and
  importlib. Many of the pure-Python ones are CPython's own source under
  the PSF License (`src/main/resources/io/kixi/boa/lib/NOTICE.md`), which
  appendix A can cite: those modules behave as CPython's because they are
  CPython's. Chapter 12 and the appendices are where the guide covers
  them.
- Python's `match` statement (2026-11-01, `CHANGELOG.md`; corpus
  `match_cases.txt`, `MatchSpec`): chapter 7 material, beside the when
  structure. The corpus holds lab-flavoured transcripts (well specs,
  plate readings, a pipetting command parser) the guide can quote;
  quantity literal patterns (`case 0mL:`) are the Boa addition.

## Conventions locked

- Ground truth: the specs (transcripts) + CPython 3.12.3 as oracle. No
  behavioral claim from memory — spec-pinned, source-verified, or
  flagged with a probe.
- One section at a time; complete-file redeliveries of `BoaGuide.md`;
  Daniel's review between sections. Every delivery: action line first,
  semantic-marker grep check, verification notes, "Known limitations
  and open questions" list.
- Marker-grep applies to deliveries only — never to Daniel's project
  files. `TODO.md` in the project root is his futures list and stays.
- Examples in `>>>` transcript style, scientist-flavored. Multi-arg
  `print` is fair game (test_party.boa evidence).
- Terminology: "cross-check suite(s)"; "when structure".
- Usage-then-reference duplication across sections is accepted style.
- Each session ends by updating this ledger and producing the next
  session's kickoff.