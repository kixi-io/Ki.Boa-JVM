# The Boa Language & Library Guide

Boa is a scripting language for scientists. If you know some Python, you
already know most of Boa: every valid Python 3 program is a valid Boa
program, and it means the same thing in both. Boa then adds a small set of
extensions — expressive output, powerful pattern dispatch, exact decimal
arithmetic, and enforceable type rules — each of which can be switched off
when you need your file to be plain Python again.

This guide is written to be read from the top by someone new to Boa, while
the later chapters and appendices cover every feature in full, including
the subtle ones. Examples appear throughout in REPL transcript form:

```
>>> 2 + 2
4
```

Lines beginning `>>>` are what you type; `... ` marks the continuation
prompt for multi-line input; everything else is what Boa prints back.
Behavior described in this guide matches CPython 3.12 wherever Python
defines the behavior — byte for byte, down to error messages — and each
place Boa deliberately differs is called out where it appears and collected
in Appendix A.

---

## 1. Welcome & first steps

### 1.1 What Boa is

Boa is the Python-syntax member of the **Ki language family**, alongside
KD (Ki Data, a document/configuration format) and KS (Ki Script). It is
the scripting language of the LabNexus platform, where it drives lab
automation, data cleanup, and analysis — but it runs anywhere the JVM
does, and embeds cleanly in Kotlin applications (chapter 14).

Two commitments define the language:

1. **Boa is a strict superset of Python 3.** Code written in the Python
   subset runs identically under Boa and CPython. This is not a loose
   "Python-like" promise: Boa's behavior is cross-checked against
   CPython 3.12 continuously, down to the exact text of error messages.
2. **The extensions are optional, per scope.** A pragma comment —
   ordinary `#` comment to Python, meaningful to Boa — selects which
   extensions are active. Under `# boa: python`, every extension is off
   and the file is simultaneously a valid CPython program. Chapter 2
   tells this story in full.

If you are a Python user, the practical summary is: bring your Python
knowledge as-is, then pick up `say` (chapter 10), `when` (chapter 7),
range literals like `0..150` (chapter 6), the `Dec` decimal type
(chapter 4), and rule-style annotations (chapter 11) as you find uses
for them.

### 1.2 Starting the REPL

Boa ships with a REPL — a read-eval-print loop, the interactive prompt
where you type a line and see its result immediately. From the project
root:

- **macOS / Linux:** `./boar.sh`
- **Windows:** `boar.bat`

Either script builds the REPL if needed and launches it. Run it from a
real terminal (Terminal.app, cmd.exe, Windows Terminal, or a shell in
your IDE's terminal *panel* — not an IDE Run panel, which lacks the
console features multi-line editing needs).

On launch you'll see the banner and prompt:

```
Boa 0.1.0 — Python-syntax scripting for the Ki universe
>>> 
```

(The version number will vary with your build.)

### 1.3 First steps at the prompt

Type an expression and Boa prints its value:

```
>>> 6.022e23 * 0.5
3.011e+23
>>> 2 ** 64
18446744073709551616
>>> 7 / 2
3.5
```

Three Python behaviors are visible already, and Boa matches all of them.
Integers have arbitrary precision — `2 ** 64` doesn't overflow, it just
gets bigger. Division with `/` always produces a float, even when the
result is whole:

```
>>> 4 / 2
2.0
```

And large or small floats render in scientific notation exactly where
Python's would.

Assignments are statements, not expressions, so they print nothing; the
name is simply bound, and evaluating it later shows the value:

```
>>> samples = 96
>>> replicates = 3
>>> samples * replicates
288
```

Strings echo in *repr* form — quoted, the way you would write them in
source:

```
>>> 'Calu_3'
'Calu_3'
>>> "it's " + "alive"
"it's alive"
```

One value never echoes: `None`. An expression whose value is `None`
prints nothing at all, which is why calling a function that returns
nothing looks silent. This is CPython's REPL behavior, and Boa follows
it exactly.

### 1.4 Multi-line input

A statement that opens a block — `for`, `if`, `while`, `def`, `class`,
and Boa's `when` — switches the REPL into multi-line mode. The prompt
changes to `... `, and the block ends when you enter a **blank line**:

```
>>> for dilution in [1, 10, 100]:
...     1 / dilution
... 
1.0
0.1
0.01
```

This is the same convention CPython's REPL uses, including one detail
that surprises people: it applies even to the *inline* one-liner forms.
`if ok: run()` on a single line still prompts `... ` until you press
Enter on a blank line — the REPL can't know you're done adding `elif`
and `else` clauses until you say so.

Two other things hold a line open. Unclosed brackets — `(`, `[`, `{` —
continue onto the next line, which is the natural way to enter a long
literal:

```
>>> masses = [18.015,
...           58.44,
...           180.16]
>>> sum(masses) / len(masses)
85.53833333333334
```

And a trailing backslash joins the next line, just as in Python:

```
>>> total = 1 + \
...         2
>>> total
3
```

Inside brackets and after a backslash there is no blank-line
requirement — the chunk is complete as soon as the brackets balance and
no continuation is pending.

### 1.5 Leaving the REPL

Type `exit` to leave the session.

### 1.6 Where to go next

Chapter 2 explains the Python compatibility promise precisely — what
the subset guarantee means, and how pragmas select capabilities per
file or per session. If you'd rather tour the language first, chapters
3 through 9 cover values, numbers, strings, collections, flow control,
functions, and classes, in an order that assumes Python familiarity but
never requires it. The Boa extensions get their own chapters: `say`
(10) and rules (11), with `when` inside flow control (7). Chapters 12
and 13 are references — every builtin, and the error taxonomy. Chapter
14 covers embedding Boa in a Kotlin application, and the appendices
pin down the documented deviations from CPython (A) and the features
not yet implemented (B).
