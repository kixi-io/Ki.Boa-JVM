# Boa Strings — Design Decision & Performance Rationale

*Status: accepted (Aug 2026). Phase 1 scheduled. Companion to issue #2 of the
pre-KS critical review.*

## Decision

Boa strings keep Kotlin/Java `String` as **storage** and define all
user-visible semantics at the **code-point level**, matching Python 3
exactly. The BMP fast path is chosen per operation via a classification
scan; non-BMP strings pay surrogate-aware (O(n)) indexing.

Rejected alternative: adopting Kotlin's UTF-16 char semantics wholesale.
Python 3's `str` is code-point clean; it is Java's 1995-era UTF-16 `String`
that leaks surrogates — the exact cause of the review finding (`len` counted
code points while indexing/slicing/iteration/`reversed` counted chars, so
`len(s)` disagreed with `s`'s own index domain on astral text). Swift and
Rust moved *past* code points to graphemes/bytes and neither offers O(1)
indexing; char-indexed UTF-16 is the antiquated model, not Python's.
Kotlin semantics would also break the CPython 3.12.3 oracle: `len`,
slicing, and `reversed` would diverge on any emoji/CJK-extension text,
ending byte-exact cross-checks.

## Known drawbacks (accepted)

1. **Fast-path check isn't free without caching.** Boa uses raw
   `java.lang.String` with no wrapper to carry an "is BMP-only" flag, so
   phase 1 re-scans to classify per operation — O(n), branch-light,
   JIT-vectorizable, but one pass rather than zero.
2. **Non-BMP indexing is O(n) where Python's is O(1).** Random access in a
   loop over astral-heavy text goes quadratic. Acceptable for a scripting
   language; carried as a known asterisk on the performance goal (below).
3. **Wide touch surface, each point a divergence risk.** Indexing, slicing,
   iteration, `reversed`, `find`/`index`/`count`/`rfind` offsets,
   `strBounds`, pad widths (`zfill`/`center`/`ljust`/`rjust`) must convert
   consistently. Half-converted is worse than unconverted: the bug becomes
   "astral offsets silently off by one." The oracle corpus (emoji, CJK
   Ext-B, lone surrogates) lands in the same delivery as the code.
4. **Regex seam.** Java's regex engine reports *char* offsets. Any feature
   surfacing a match position converts at the boundary; the two index
   spaces never mix.
5. **Interop seam.** Host-side Kotlin offsets are char space; Boa
   user-visible indices are code-point space. One documented conversion
   rule in `Interop`.

## Performance impact on the beat-CPython goal

Costs one narrow workload class, invisible on most, and nowhere near the
current bottleneck.

**The honest loss.** The one place CPython structurally wins is random
indexing into non-ASCII text. PEP 393 gives CPython O(1) `s[i]` on
everything by picking a 1/2/4-byte representation at string creation.
Boa's scan-per-op makes `s[i]` O(n) on astral strings and pays an O(n)
classification pass even on clean ones. A char-indexing microbenchmark
looping over emoji-laden text goes quadratic where CPython stays linear.
Real but narrow — index-in-a-loop over astral text is a rare access
pattern in scripting code.

**Realistic workloads flip the picture.** Most string time goes to
`split`, `join`, `replace`, `find`, concatenation, comparison — O(n) in
both implementations regardless of representation. The JVM is a strong
ally there: `String.indexOf` and friends are JIT intrinsics with SIMD
paths, and compact strings store Latin-1 at one byte per char, so Boa's
method-level throughput can beat CPython's C loops outright. The BMP
classification scan (any char ≥ 0xD800) vectorizes to near memory
bandwidth; on short strings it is noise.

**Mitigation path, already visible, not blocking correctness.**
- *Phase 1 (now):* scan-per-op, code-point semantics everywhere, oracle
  corpus pinned.
- *Phase 2 (optimization work):* cache the classification — or move to a
  `BoaStr` wrapper carrying a BMP flag plus, for the rare astral string, a
  code-point index. That is PEP 393's trick applied lazily, only to
  strings that need it, and recovers O(1) indexing everywhere CPython has
  it. Cost: the wrapper refactor touches every `is String` dispatch site,
  the method tables, and `Interop`. Nothing in phase 1 paints us out of
  phase 2.

**Framing.** Boa today is a tree-walking interpreter competing with a
bytecode VM. The gap that decides "beat CPython" lives in dispatch
overhead, environment lookups, and call machinery — not string
representation. Pinning semantics now, with an oracle corpus protecting
them, is what makes the later speed work (bytecode, Kotlin/Native, the
native-algorithm bucket) safe to do aggressively. Correctness first.

## Phase 1 scope

All string index/iteration semantics converted to code points in one
milestone, delivered file-by-file under the standard working agreements,
with the astral oracle corpus landing alongside. Touch points: `Ops`
(getItem, slicing), `Py.iterator` / `reversed`, `Methods` string table
(offset-returning and width-taking methods, `strBounds`), and the corpus
in the cross-check suite. `len` is already correct (`codePointCount`).
