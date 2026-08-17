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

---

## 3. Values & types

### 3.1 The type zoo

Boa's core value types are Python's, plus one:

| Type | Examples | Chapter |
|---|---|---|
| `NoneType` | `None` | here |
| `bool` | `True`, `False` | here |
| `int` | `42`, `2 ** 64` — arbitrary precision | 4 |
| `float` | `3.14`, `6.022e23` — IEEE double | 4 |
| `Dec` | `Dec('0.1')` — exact decimal *(Boa, `ki_types`)* | 4 |
| `str` | `'Calu_3'` — Unicode code points | 5 |
| `list`, `tuple`, `dict`, `set`, `range` | `[1, 2]`, `(1, 2)`, `{'k': 1}`, `{1, 2}`, `0..9` | 6 |

Every value is an object — `isinstance(3, object)` is `True` — and every
value knows its type:

```
>>> type(42)
<class 'int'>
>>> type(3.14) is float
True
```

The one non-Python entry is `Dec`, the exact-decimal type for the
measurements and quantities scientific code lives on. It gets its full
treatment with the other numbers in chapter 4; here it simply
participates in everything this chapter describes — truthiness,
equality, hashing — as a first-class number.

### 3.2 Truthiness

Every value is usable as a condition. The rule is Python's, exactly:
**empty and zero are false, everything else is true.** `None` is false;
so are `0`, `0.0`, `Dec('0')`, the empty string, and empty containers:

```
>>> (bool(0), bool(0.0), bool(''), bool([]), bool(None))
(False, False, False, False, False)
```

which is what makes the emptiness idiom read naturally:

```
>>> readings = []
>>> if not readings:
...     print("no data yet")
... 
no data yet
```

One curiosity inherited deliberately: `nan` is *truthy* — it is not
zero, and Python (hence Boa) treats it as true. More on `nan` in
chapter 4.

### 3.3 Equality is by value — and exact across numeric types

`==` compares values, deeply, across numeric types. A quantity is equal
to itself no matter which numeric type carries it:

```
>>> 1 == 1.0 == True
True
>>> [1] == [1.0]
True
```

`True` and `False` really are the numbers 1 and 0 wearing names — a
Python inheritance that surprises newcomers and gets used deliberately
by old hands (`sum(flags)` counts the true ones).

Cross-type numeric equality in Boa is **exact**, not
convert-and-compare. Boa never rounds an int through a float to test
equality, so equality answers stay honest even past the 2⁵³ boundary
where floats run out of integer precision:

```
>>> 2 ** 53 == 2.0 ** 53
True
>>> (2 ** 53 + 1) == 2.0 ** 53
False
```

CPython gives these same answers, computed the same careful way. And
the classic float lesson carries over unchanged — binary floats cannot
represent most decimal fractions:

```
>>> 0.1 + 0.2
0.30000000000000004
>>> 0.1 + 0.2 == 0.3
False
```

(That last line is `Dec`'s reason for existing — chapter 4.)

`!=` is the negation of `==`, with the one famous exception: `nan`
compares unequal to everything, *itself included* (chapter 4).

### 3.4 Identity: `is`

`is` asks a different question than `==`: not "are these equal in
value" but "are these the *same object*". Two lists built separately
are equal but not identical:

```
>>> a = [1, 2]
>>> b = [1, 2]
>>> a == b
True
>>> a is b
False
>>> a is a
True
```

The distinction matters because lists are mutable — appending through
`a` changes what `b` sees only if they are the same object (chapter 6
returns to aliasing).

Use `is` for exactly the things guaranteed to be singletons: `None`
above all —

```
>>> x = None
>>> x is None
True
```

— and `True`/`False`. For numbers and strings, always use `==`:
whether two equal numbers happen to be one object is an implementation
detail in CPython and in Boa alike, and code must never depend on it.

### 3.5 Hashing, and the dict-key collapse

Hashes follow equality: values that compare equal hash equal, across
numeric types —

```
>>> hash(1) == hash(1.0) == hash(True)
True
```

— and `hash(Dec('1'))` joins the same club. The consequence is that a
dict has **one slot per value**, not per type. Keys that compare equal
are the same key, and the key keeps its first-inserted form while the
value updates:

```
>>> d = {1: 'int'}
>>> d[1.0] = 'float'
>>> d
{1: 'float'}
>>> d[True] = 'bool'
>>> d
{1: 'bool'}
```

Three assignments, one entry. The same collapse governs set membership:
`{1, 1.0, True}` is a one-element set.

Mutable containers — `list`, `dict`, `set` — are unhashable and cannot
be keys, with Python's exact refusal:

```
>>> {[1, 2]: 'x'}
TypeError: unhashable type: 'list'
```

Tuples of hashable elements hash fine, which is why a tuple is the
natural composite key (`results[(plate, well)]`).

One deviation to know, documented in Appendix A: Boa's hash *values*
are internally consistent but numerically different from CPython's —
correctly so, since CPython's are platform-dependent and randomized
per process for strings. Code that stores hash values across runs is
broken in both languages; code that uses dicts and sets normally never
notices.

### 3.6 Reading reprs

The REPL echoes values in *repr* form — the form you could paste back
in as source. `str()` is the human-facing rendering; for everything but
strings they coincide. Strings are where they differ:

```
>>> name = "it's"
>>> name
"it's"
>>> print(name)
it's
```

Note the quote choice: repr prefers single quotes and switches to
double quotes when the string contains a single quote — CPython's
algorithm, reproduced exactly. `None` echoes as nothing at the REPL
(§1.3) but reprs as `None` when it appears inside a container:

```
>>> [None, True, 2.0]
[None, True, 2.0]
```

---

## 4. Numbers

### 4.1 Three numeric types

Boa has Python's two numeric types plus one of its own:

- **`int`** — arbitrary precision. There is no overflow, no word size,
  no "long"; an int is as big as its digits. `2 ** 200` is just a
  61-digit number.
- **`float`** — an IEEE-754 double, same as Python, Java, and nearly
  everything else. Fast, and exactly as approximate as doubles always
  are.
- **`Dec`** — exact decimal arithmetic (Boa, under `ki_types`; §4.6).

`bool` participates as a number everywhere — `True` is 1 and `False`
is 0 in any arithmetic position, as chapter 3 showed.

### 4.2 The operators, and the two division stories

The operator set is Python's:

| Operator | Meaning | Result type |
|---|---|---|
| `+` `-` `*` | add, subtract, multiply | int if both int, else float |
| `/` | true division | **always float** |
| `//` | floor division | int if both int, else float |
| `%` | modulo | follows `//` |
| `**` | exponentiation | see §4.3 |
| unary `-` `+` | negate, identity | operand's type |
| `~` | bitwise not | int only |

Two behaviors deserve their own paragraphs because they differ from C,
Java, Kotlin, and spreadsheet intuition — in exactly the way Python
differs.

**`/` always yields a float.** Even when the answer is whole:

```
>>> 7 / 2
3.5
>>> 4 / 2
2.0
```

Want integer division? That's what `//` is for.

**`//` and `%` floor toward negative infinity.** Java and C truncate
toward zero; Python floors, and the remainder therefore takes the
**sign of the divisor**:

```
>>> 7 // 2
3
>>> -7 // 2
-4
>>> -7 % 3
2
>>> 7 % -3
-2
```

`-7 // 2` is −4, not −3: the floor of −3.5. This is the behavior that
makes `%` useful for wraparound arithmetic — `(angle % 360)` is always
in `0..359` for any sign of angle — and Boa reproduces it exactly,
floats included:

```
>>> 7.5 % 2
1.5
>>> -7.5 % 2
0.5
```

### 4.3 Exponentiation

`**` is right-associative — `2 ** 3 ** 2` is `2 ** 9`, not `8 ** 2`:

```
>>> 2 ** 3 ** 2
512
```

A negative integer exponent produces a float, matching Python:

```
>>> 2 ** -1
0.5
>>> 9 ** 0.5
3.0
```

One case Python handles and Boa (so far) does not: a negative base with
a fractional exponent, e.g. `(-2.0) ** 0.5`. Python returns a complex
number; Boa has no `complex` type yet (Appendix B) and raises
`NotImplementedError: negative number cannot be raised to a fractional
power (complex not supported)` — loudly, rather than approximately.

### 4.4 Division by zero, and the edges of float

Dividing by zero raises `ZeroDivisionError`, with CPython's exact
message per operation — `division by zero` for int `/`, `float
division by zero`, `integer division or modulo by zero` for `//`, and
so on:

```
>>> 1 / 0
ZeroDivisionError: division by zero
```

Where int meets float, precision has edges, and Boa walks them the way
CPython does. `int / int` is **correctly rounded**: the quotient is
computed exactly and rounded once to the nearest double, so it stays
right even when the operands themselves are far too large to be floats:

```
>>> 10 ** 400 / 10 ** 399
10.0
```

Both operands are astronomically past float range, yet the quotient is
exact — no `inf`, no `nan`. And when the *quotient* genuinely exceeds
float range, Boa raises rather than approximates:

```
>>> 10 ** 400 / 2
OverflowError: integer division result too large for a float
```

The same honesty applies wherever an oversized int meets a float in
*mixed* arithmetic: the int is converted to a float first, and an int
beyond double range raises at the conversion rather than silently
becoming `inf`:

```
>>> 10 ** 400 + 0.0
OverflowError: int too large to convert to float
```

The check is on the conversion, not the result: a float result that
overflows *after* a successful conversion stays IEEE `inf` (`1e308 *
10` is `inf`), and comparisons never convert at all — `10 ** 400 >
1.5` is `True`, computed exactly.

### 4.5 `nan` and `inf`, briefly

Floats include the IEEE specials, constructed the Python way — from
strings, through `float()`:

```
>>> nan = float('nan')
>>> inf = float('inf')
```

`inf` behaves like an infinity in comparisons and arithmetic — greater
than every finite number, ints of any size included:

```
>>> inf > 10 ** 400
True
```

`nan` ("not a number") is the result that poisons everything it
touches. Two rules to carry: `nan` compares **unequal to everything,
itself included** — so `x == x` being false is the classic nan test —

```
>>> nan == nan
False
>>> x = nan
>>> x != x
True
```

— and, as §3.2 noted, `nan` is *truthy*: `bool(nan)` is `True`. All of
this is Python behavior, preserved deliberately. In data work, `nan`
most often arrives inside imported datasets; chapter 12's builtins
reference covers the tools for meeting it.

### 4.6 `Dec` — exact decimal arithmetic

The float lesson from §3.3 (`0.1 + 0.2 != 0.3`) has a classical
consequence in lab code: quantities that are exact in decimal —
concentrations, dilution factors, currency, anything a pipette or an
invoice can express — accumulate binary noise when carried in floats.
`Dec` is Boa's answer, modeled on Python's `decimal.Decimal`:

```
>>> Dec('0.1') + Dec('0.2')
Dec('0.3')
>>> Dec('0.1') + Dec('0.2') == Dec('0.3')
True
```

Construct a `Dec` from a **string**, not a float — `Dec('0.1')` means
exactly one tenth, while the float `0.1` was already contaminated
before `Dec` could see it. Results carry decimal *scale*, so trailing
zeros are significant-figure honest:

```
>>> Dec('0.10') + Dec('0.20')
Dec('0.30')
```

Division that cannot terminate is rounded to **28 significant digits**
(half-even), the same default context as Python's `decimal`:

```
>>> Dec('1') / Dec('3')
Dec('0.3333333333333333333333333333')
```

**Mixing rules.** `Dec` mixes freely with `int` (and `bool`) — the
integer is exact, so nothing is lost:

```
>>> Dec('2') + 1
Dec('3')
```

But `Dec` with `float` is a `TypeError`, exactly as `decimal.Decimal`
refuses — silently absorbing a float's binary noise would defeat the
type's purpose:

```
>>> Dec('1') + 0.5
TypeError: unsupported operand type(s) for +: 'Dec' and 'float'
```

If you mean it, convert explicitly and own the rounding: `Dec(str(x))`.

**Two semantic differences from int arithmetic**, both inherited from
`decimal.Decimal`, both about `//` and `%`: for `Dec`, floor division
**truncates toward zero** and the remainder takes the **sign of the
dividend** — the opposite conventions from §4.2's int rules:

```
>>> -7 // 3
-3
>>> Dec('-7') // Dec('3')
Dec('-2')
>>> -7 % 3
2
>>> Dec('-7') % Dec('3')
Dec('-1')
```

Python's `decimal` module makes the same choice, so code ported between
the two keeps its meaning.

**`**` takes integer exponents only** — `Dec('2') ** 10` works
(exactly), a fractional exponent raises `NotImplementedError: Dec **
requires an int exponent`.

Under `# boa: python`, the name `Dec` does not exist (§2.2) — a
constrained file that needs exact decimals is asking for
`decimal.Decimal`, which arrives when imports do (Appendix B).

---

## 5. Strings

### 5.1 A string is a sequence of code points

Python 3 made a clean decision about text: a `str` is a sequence of
Unicode **code points** — whole characters, not bytes, not UTF-16
halves. Boa reproduces that decision exactly, and it matters the moment
your data contains anything beyond the Latin keyboard: gene names with
Greek letters, micro signs in units, emoji in imported annotations, CJK
text. One length, one index domain, and slicing that never shears a
character in half:

```
>>> t = 'a😀b😀c'
>>> len(t)
5
>>> t[1]
'😀'
>>> t[-2]
'😀'
>>> t[::-1]
'c😀b😀a'
>>> list(t)
['a', '😀', 'b']
```

(That last transcript uses `t = 'a😀b'`.) Many languages on the JVM get
this wrong — Java's `String` would call `len(t)` 7 and hand you half an
emoji at index 1. Boa's semantics are CPython's, verified character for
character on exactly the text that breaks char-based logic. If you
never leave ASCII, none of this costs you anything; if you don't, none
of it surprises you.

### 5.2 Writing string literals

Single and double quotes are interchangeable; pick whichever avoids
escaping:

```
>>> "it's alive"
"it's alive"
```

Escapes are Python's — `\n` newline, `\t` tab, `\\` backslash, `\'`
and `\"` quotes. Triple-quoted strings span lines:

```
>>> notes = """line1
... line2"""
>>> print(notes)
line1
line2
```

**Raw strings** turn escapes off — the letter `r` before the quote
means backslashes are just backslashes, which is what regular
expressions and Windows paths want:

```
>>> print(r'C:\new\table')
C:\new\table
```

Without the `r`, that string would contain a newline and a tab. Raw
strings appear throughout chapter 7's `matches` patterns: `r"\d+"`
means backslash-d-plus, verbatim.

### 5.3 Indexing, slicing, and the operators

Indexing is zero-based; negative indices count from the end; slices
take `[start:stop:step]` with any part omitted, `stop` exclusive:

```
>>> s = 'ATCG'
>>> s[0]
'A'
>>> s[-1]
'G'
>>> s[1:3]
'TC'
>>> s[::-1]
'GCTA'
```

Out-of-range indexing raises `IndexError: string index out of range`;
slices, as in Python, clamp silently. `+` concatenates (strings only —
`'a' + 1` is CPython's exact `TypeError: can only concatenate str (not
"int") to str`), `*` repeats, and `in` tests substrings:

```
>>> 'AB' + 'CD'
'ABCD'
>>> 'ab' * 3
'ababab'
>>> 'GG' in 'ATGGC'
True
```

Strings compare lexicographically by **code point** — the same order
`sorted` uses — which matches CPython even on the exotic edge where
Java's native char ordering disagrees.

### 5.4 `ord` and `chr`

`ord` gives a character's code point; `chr` goes back. They round-trip
the full Unicode range:

```
>>> ord('a')
97
>>> ord('😀')
128512
>>> chr(0x1F600)
'😀'
```

Both police their arguments with CPython's exact messages —
`ord('ab')` is `TypeError: ord() expected a character, but string of
length 2 found`, and `chr(0x110000)` is `ValueError: chr() arg not in
range(0x110000)`.

### 5.5 The string methods

Twenty methods today, in six natural groups. All offsets taken and
returned are code-point offsets; all width arguments count code points.

**Case:** `upper()`, `lower()`, `capitalize()`, `title()`

```
>>> 'influenza'.upper()
'INFLUENZA'
>>> 'boa lang'.title()
'Boa Lang'
```

`capitalize` and `title` use proper *titlecase* per code point
(CPython 3.8+ behavior), which differs from uppercase for a handful of
composed characters.

**Trim:** `strip([chars])`, `lstrip([chars])`, `rstrip([chars])` —
whitespace by default, or every character in `chars` as a set:

```
>>> '  12.5 mM  '.strip()
'12.5 mM'
```

**Split & join:** `split([sep[, maxsplit]])`, `splitlines()`,
`sep.join(iterable)`:

```
>>> 'sample_A7_rep2'.split('_')
['sample', 'A7', 'rep2']
>>> '_'.join(['plate1', 'A7'])
'plate1_A7'
```

No-argument `split()` splits on whitespace runs — the data-cleanup
workhorse.

**Search:** `find(sub[, start[, end]])` (−1 when absent), `index(...)`
(same, but raises `ValueError: substring not found`), `count(...)`,
`replace(old, new[, count])`:

```
>>> 'mississippi'.count('ss')
2
>>> 'mississippi'.find('zz')
-1
>>> 'a-b'.replace('-', '_')
'a_b'
```

**Affix tests:** `startswith(prefix[, start[, end]])`,
`endswith(suffix[, ...])` — both accept a tuple of candidates:

```
>>> 'x.kd'.endswith(('.kd', '.ks'))
True
```

**Predicates & padding:** `isdigit()`, `isalpha()`, `isspace()`, and
`zfill(width)`:

```
>>> '7'.zfill(3)
'007'
```

Notably absent, on purpose and loudly (`AttributeError`, not wrong
answers): `format` and `encode` — Appendix B has the full
not-yet-implemented list. Methods arrive in verified batches rather
than approximately.

### 5.6 f-strings

An f-string interpolates expressions into text — the `f` prefix plus
`{...}` holes:

```
>>> conc = 12.5
>>> f"final concentration: {conc} mM"
'final concentration: 12.5 mM'
```

Each hole holds an expression, rendered with `str()` — so strings
interpolate unquoted (`f"name: {'flu'}"` is `'name: flu'`). A colon
inside the hole introduces a **format spec**, and the everyday numeric
ones work:

```
>>> f"pi is {3.14159:.2f}"
'pi is 3.14'
```

Conversion flags and the debug form work as well: `f"{'x'!r}"` is
`"'x'"` (repr instead of str), `f"{12:>6}"` right-aligns to width 6
(`'    12'`), and `f"{conc=}"` renders `'conc=12.5'` — the
self-labeling form made for quick inspection. Any form beyond these
that raises `SyntaxError: invalid syntax` marks the implementation's
current boundary — the flagged f-string deepening (Appendix B).

### 5.7 Where the full Unicode story lives

The design record for Boa's string semantics — why code points, what it
costs, and the performance plan — is `BoaStrings-design.md` in the
repository. The user-facing summary: indexing, length, iteration,
search offsets, comparison, casing, and padding widths all agree with
CPython on all text, verified against an oracle corpus built from
exactly the characters that break lesser implementations.