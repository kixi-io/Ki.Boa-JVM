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

---

## 2. The Python compatibility promise

### 2.1 The guarantee, precisely

Boa's compatibility promise has two directions.

**Python code is Boa code.** Any Python 3 program — within the feature
set Boa has implemented so far; the gaps are inventoried in Appendix B —
parses and runs under Boa. You never rewrite Python to bring it in.

**Constrained Boa is Python code.** A file that begins with the pragma
comment `# boa: python` runs *identically* under Boa and under
CPython 3.12: same outputs, same errors, byte for byte. The pragma is an
ordinary `#` comment to CPython, so the same file is simultaneously a
valid program in both languages — no preprocessing, no translation step.
Save this as `check.boa` (or `check.py`; the contents don't care):

```
# boa: python
total = 0
total += 2 ** 10
print(total)
```

Then `boar.sh check.boa` and `python3 check.boa` both print exactly
`1024`. That is the interop contract, and it is tested continuously:
Boa's cross-check suites run thousands of programs against CPython 3.12
and require byte-identical results, error messages included.

Between those two directions sits everyday Boa — the default mode, with
all extensions on. The rest of this chapter explains what the extensions
are as *switches*, and how the pragma flips them.

### 2.2 The four capabilities

Every Boa extension belongs to one of four named capabilities. Each can
be turned on or off independently, per file or per REPL session.

**`ki_types`** — the Ki value types are available as builtin names.
Today that means `Dec`, the exact-decimal type (chapter 4). With the
capability off, the names simply don't exist:

```
>>> # boa: python
>>> Dec('0.1')
NameError: name 'Dec' is not defined
```

**`type_enforcement`** — variable annotations become contracts. In
plain Python, `x: int = 5` evaluates the annotation and forgets it; with
enforcement on, the annotation binds a constraint checked on every later
assignment to `x`:

```
>>> wells: int = 96
>>> wells = 'full'
TypeError: can't assign value of type 'str' to variable 'wells: int'
```

With the capability off, Boa does exactly what CPython does — the
annotation is evaluated and discarded, and `wells = 'full'` is fine.
Chapter 11 covers enforcement in full, including rule-style annotations
like `age: int in 0..150`.

**`ki_syntax`** — the syntax extensions beyond Python: the `when`
structure (chapter 7), the `say` statement (chapter 10), the range
literals `..` and `..<` (chapter 6), and the constraint suffix in
rule-style annotations (chapter 11). These are built on *soft* keywords,
like Python's own `match` — `when` and `say` remain legal variable
names in every mode. With the capability off, the constructs are simply
never recognized, and code using them fails with the same
`SyntaxError: invalid syntax` CPython would give.

**`class_scope`** — methods may read their class's own attributes by
bare name, as if the class body were an enclosing scope. This one
deserves care, because it is the only capability that changes the
*meaning* of valid Python rather than adding to it. CPython deliberately
excludes the class body from the closure chain of the functions defined
inside it:

```
limit = 100

class Gauge:
    limit = 10
    def check(self, v):
        return v < limit
```

Under CPython, `check` compares against the *global* `limit`, 100 —
which surprises nearly everyone, because the class attribute of the same
name sits right there. Under Boa's default mode, `check` sees the class
attribute, 10 — which is almost always what was meant. The price of the
friendlier answer is divergence on this pattern, and that is exactly why
the capability exists as a switch: under `# boa: python`, name
resolution inside methods is CPython's, and the subset guarantee holds.

### 2.3 The pragma

A pragma is a comment of the form:

```
# boa: <spec>
```

where `<spec>` is one of:

| Pragma | Meaning |
|---|---|
| `# boa: python` | Strict Python subset — every capability off |
| `# boa: full` | Everything on (the default) |
| `# boa: ki_types` | Only the listed capabilities (comma- or space-separated) |
| `# boa: full -type_enforcement` | Full, minus the listed capabilities |

Whitespace is flexible — `#boa:full` works — and unknown names are
rejected loudly rather than ignored, so a typo can't silently leave you
in the wrong mode:

```
>>> # boa: warp_drive
SyntaxError: unknown Boa capability mode or feature 'warp_drive'
```

A pragma takes effect from where it appears, at the top level of a file
or session — typically line 1 of a file, governing everything below it.
Later pragmas switch again: capabilities apply *from that point on*, so
a file can, for instance, run a pure-Python section under
`# boa: python` and restore `# boa: full` afterward.

### 2.4 The default, and switching mid-session

With no pragma at all, everything is on — plain `boar.sh` starts in
full Boa. At the REPL, the `:mode` command shows the current setting:

```
>>> :mode
# boa: full
```

And because a pragma is just an input line, you can switch a live
session back and forth:

```
>>> # boa: python
>>> Dec('1')
NameError: name 'Dec' is not defined
>>> # boa: full
>>> Dec('1') + 1
Dec('2')
```

The subset mode is not a sandbox or a compatibility shim — it is the
same interpreter with the extensions unrecognized, which is what makes
the guarantee checkable: the same session, the same code, and behavior
that CPython's own REPL would produce.

One subtlety of subset-mode annotations is worth seeing once, because
it demonstrates how literal the CPython matching is. In the subset,
`x: int = 5` evaluates the annotation and discards it — and a *bare*
annotation doesn't even bind the name:

```
>>> # boa: python
>>> y: str
>>> y
NameError: name 'y' is not defined
>>> y = 42
>>> y
42
```

No binding, no constraint recorded, `y` freely becomes an int later —
exactly CPython's module-level behavior, oddity included.

### 2.5 What "matches CPython" means

Wherever this guide says Boa matches Python, the claim is specific:
**CPython 3.12, byte for byte**, verified by cross-check suites that run
the same code under both and compare complete outputs — values, reprs,
and the exact text of error messages. When Boa raises
`TypeError: unsupported operand type(s) for /: 'str' and 'int'`, that
string is CPython's, character for character, down to reproducing
CPython's own quirks where they exist.

The claim is scoped in two honest ways. First, features Boa has not yet
implemented (Appendix B) are outside it — they fail loudly rather than
approximately. Second, a small number of deliberate deviations exist,
each documented where it arises in this guide and collected in
Appendix A. The rule of thumb: if Boa's behavior differs from
CPython 3.12 and it isn't in Appendix A, it's a bug — report it.

You can even hear the difference in register. Boa's own messages — from
its extensions, like type enforcement — use contractions: *can't
assign*, *doesn't satisfy*. Messages with a CPython counterpart never
do, because CPython doesn't and byte-exact means byte-exact. The
contraction tells you Boa itself is talking rather than relaying Python.