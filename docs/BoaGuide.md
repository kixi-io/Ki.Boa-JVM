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
`match`, and Boa's `when` — switches the REPL into multi-line mode. The
prompt changes to `... `, and the block ends when you enter a **blank
line**:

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

Under `# boa: python`, the name `Dec` does not exist (§2.2). A
constrained file that needs exact decimals uses `decimal.Decimal`, which
Boa runs from CPython's own pure-Python module, so it behaves (and rounds,
under its context's precision) exactly as CPython's does.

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

Python's other prefixes work as they do there: `u'...'` is an ordinary
string (the prefix survives for old code), `b'...'` is `bytes`, and
they combine where Python allows (`rb`, `br`, `rf`, `fr`), in either
case. Escapes include a character by its Unicode name and octal codes:

```
>>> '\N{DEGREE SIGN}C', '\101'
('°C', 'A')
```

String literals written next to each other are one string, joined when
the code is read. That is the usual way to write a long string over
several lines, inside brackets:

```
>>> ('long '
...  'string')
'long string'
```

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

All of Python 3.12's string methods, in seven natural groups. All
offsets taken and returned are code-point offsets; all width arguments
count code points.

**Case:** `upper()`, `lower()`, `capitalize()`, `title()`, `swapcase()`,
`casefold()`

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
whitespace by default, or every character in `chars` as a set; also
`removeprefix(prefix)` and `removesuffix(suffix)`:

```
>>> '  12.5 mM  '.strip()
'12.5 mM'
>>> 'raw_A7'.removeprefix('raw_')
'A7'
```

**Split & join:** `split(sep=None, maxsplit=-1)`, `rsplit(...)`,
`splitlines(keepends=False)`, `partition(sep)`, `rpartition(sep)`,
`sep.join(iterable)`:

```
>>> 'sample_A7_rep2'.split('_')
['sample', 'A7', 'rep2']
>>> '_'.join(['plate1', 'A7'])
'plate1_A7'
>>> 'plate1.csv'.rpartition('.')
('plate1', '.', 'csv')
```

No-argument `split()` splits on whitespace runs — the data-cleanup
workhorse.

**Search:** `find(sub[, start[, end]])` (−1 when absent), `index(...)`
(same, but raises `ValueError: substring not found`), `rfind(...)` and
`rindex(...)` from the right, `count(...)`, `replace(old, new[, count])`,
`translate(table)` with a table from `str.maketrans(...)`:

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

**Predicates & padding:** `isalpha()`, `isalnum()`, `isdecimal()`,
`isdigit()`, `isnumeric()`, `isspace()`, `isascii()`, `isprintable()`,
`isidentifier()`, `islower()`, `isupper()`, `istitle()`, and
`center(width[, fill])`, `ljust(...)`, `rjust(...)`, `zfill(width)`,
`expandtabs(tabsize=8)`:

```
>>> '7'.zfill(3)
'007'
>>> 'A7'.center(6, '.')
'..A7..'
```

**Formatting & encoding:** `format(*args, **kwargs)`,
`format_map(mapping)`, printf-style `%`, and `encode(...)`. A field's
spec is the same mini-language as f-strings (§5.6):

```
>>> '{:>8.2f} mM'.format(12.5)
'   12.50 mM'
>>> '%s: %.1f mM' % ('A7', 12.5)
'A7: 12.5 mM'
```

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
`"'x'"` (repr instead of str; `!a` is `ascii()`), `f"{12:>6}"`
right-aligns to width 6 (`'    12'`), and `f"{conc=}"` renders
`'conc=12.5'`, the self-labeling form made for quick inspection.

A hole holds any expression, as in Python 3.12: the f-string's own
quotes, backslashes, other f-strings, and holes inside a format spec:

```
>>> d = {"k": "v"}
>>> f"{d["k"]}"
'v'
>>> w = 10
>>> f"{3.14159:>{w}.2f}"
'      3.14'
>>> f"{'\n'.join(['a', 'b'])}"
'a\nb'
```

In a triple-quoted f-string a hole may span lines and carry `#`
comments.

### 5.7 Where the full Unicode story lives

The design record for Boa's string semantics — why code points, what it
costs, and the performance plan — is `BoaStrings-design.md` in the
repository. The user-facing summary: indexing, length, iteration,
search offsets, comparison, casing, and padding widths all agree with
CPython on all text, verified against an oracle corpus built from
exactly the characters that break lesser implementations.
---

## 6. Collections

### 6.1 The collection zoo

Most scientific scripts are, at heart, data plumbing: readings arrive,
get grouped, filtered, keyed, counted, and summarized. Boa's tools for
that work are Python's five container types, reproduced exactly — one
transcript introduces the whole cast:

```
>>> wells = ['A1', 'A2', 'B1']            # list  — ordered, editable
>>> coord = (3, 7)                        # tuple — fixed once built
>>> conc = {'A1': 0.42, 'A2': 0.38}       # dict  — keys mapped to values
>>> flagged = {'A2', 'B1'}                # set   — membership, no duplicates
>>> rows = range(8)                       # range — numbers produced on demand
```

Each gets its own section in this chapter; the map, with the two
properties that organize everything else:

| Type | Literal | Mutable | Hashable | Section |
|---|---|---|---|---|
| `list` | `[10, 20, 30]` | yes | no | §6.2 |
| `tuple` | `(10, 20)` — and `(10,)` for one element | no | if every element is | §6.3 |
| `dict` | `{'A1': 0.42}` | yes | no | §6.4 |
| `set` | `{2, 3, 5}` | yes | no | §6.5 |
| `range` | `range(8)` — or `0..7`, `0..<8` | no | yes | §6.6 |

**Mutable or not** is the deepest split in the table. A list, dict, or
set is a workspace: it changes in place, and every name bound to it sees
the change — the aliasing consequence §3.4 previewed, which §6.2 makes
concrete. A tuple or range, once built, is a fact:

```
>>> coord = (3, 7)
>>> coord[0] = 5
TypeError: 'tuple' object does not support item assignment
```

**Hashable follows immutable**, and it decides what may serve as a dict
key or a set element. Chapter 3 told the hashing story in full (§3.5);
the consequence here is the table's fourth column. A mutable container
cannot be a key — its contents could change after filing, leaving it
findable under a hash it no longer has — while a tuple of hashable
elements is the natural composite key:

```
>>> {[1, 2]: 'pair'}
TypeError: unhashable type: 'list'
>>> {(1, 2): 'pair'}
{(1, 2): 'pair'}
```

Two spelling traps are worth defusing on day one, because the literal
syntaxes collide. Empty braces are an empty **dict**, not an empty set —
dicts had `{}` first, historically — and the empty set is therefore
written, and echoed, as `set()`:

```
>>> type({})
<class 'dict'>
>>> set()
set()
```

And a one-element tuple needs its comma — `(10,)` — because `(10)` is
just a parenthesized number. §6.3 returns to both the comma and the
places parentheses can be dropped entirely.

Order is the last organizing thread. Lists and tuples are ordered by
position — that is their job. Dicts remember **insertion order**, as
Python has guaranteed since 3.7. Boa's sets also iterate in insertion
order — a deliberate, documented refinement of CPython's hash-dependent
order (§6.5, Appendix A) — and a range is ordered by its own arithmetic.

The rest of the chapter walks the table in order — lists (§6.2), tuples
and unpacking (§6.3), dicts and their views (§6.4), sets and their
algebra (§6.5), then `range` and Boa's range literals `..` and `..<`
(§6.6). After the types come the two cross-cutting stories:
**comprehensions**, the expression form that builds a list, set, or dict
from any iterable in one line (§6.7), and the machinery every collection
shares — `in`, comparison, iteration, and the constructor and measuring
builtins (§6.8).

### 6.2 Lists

The list is the workhorse: an ordered, editable sequence of anything —
numbers, strings, other lists, a mix. In lab code it is the natural
shape of "the readings, in the order they arrived":

```
>>> readings = [0.42, 0.11, 0.38]
>>> plates = [['A1', 'A2'], ['B1', 'B2']]
```

**Indexing and slicing** follow exactly the rules strings set out in
§5.3 — zero-based, negative from the end, `[start:stop:step]` with
`stop` exclusive — with one addition lists earn by being mutable:
item assignment.

```
>>> readings[0]
0.42
>>> readings[-1]
0.38
>>> readings[1] = 0.12
>>> readings
[0.42, 0.12, 0.38]
>>> readings[9] = 0.5
IndexError: list assignment index out of range
```

Reading a slice produces a **new list** (the original is untouched);
*assigning* to a slice replaces that part of the list in place, growing
or shrinking it, as in Python:

```
>>> readings[1:]
[0.12, 0.38]
>>> readings[0:2] = [1, 2, 3]
>>> readings
[1, 2, 3, 0.38]
```

#### The eleven methods

Grouped the way you reach for them. One rule up front, because it bites
every newcomer once: **the mutating methods return `None`**, not the
list — they change the list in place, and that is the whole result.
`cleaned = data.sort()` binds `None` to `cleaned`; the sorted data is
in `data`.

```
>>> result = readings.sort()
>>> print(result)
None
```

**Grow:** `append(x)`, `extend(iterable)`, `insert(i, x)`.

`append` adds one element; `extend` walks an iterable and adds each of
its elements. The difference matters exactly when the argument is
itself a collection:

```
>>> runs = [1, 2]
>>> runs.append([3, 4])
>>> runs
[1, 2, [3, 4]]
>>> runs = [1, 2]
>>> runs.extend([3, 4])
>>> runs
[1, 2, 3, 4]
```

`insert(i, x)` places `x` before position `i`, and — a Python kindness
— clamps rather than complains when `i` is out of range:

```
>>> runs.insert(0, 0)       # at the front
>>> runs.insert(99, 5)      # past the end: same as append
>>> runs
[0, 1, 2, 3, 4, 5]
```

**Shrink:** `pop([i])`, `remove(x)`, `clear()`.

`pop` removes *by position* — the last element by default, which is
what makes a list a stack — and returns what it removed. Its two
failure modes have their own messages:

```
>>> steps = ['wash', 'stain', 'image']
>>> steps.pop()
'image'
>>> steps.pop(0)
'wash'
>>> steps
['stain']
>>> steps.pop(5)
IndexError: pop index out of range
>>> [].pop()
IndexError: pop from empty list
```

`remove` removes *by value* — the first element equal (`==`) to its
argument:

```
>>> vals = [1, 2, 1]
>>> vals.remove(1)
>>> vals
[2, 1]
>>> vals.remove(7)
ValueError: list.remove(x): x not in list
```

`clear()` empties the list in place, and the `del` statement removes
by position or by slice:

```
>>> del vals[0]
>>> vals
[1]
```

**Search:** `index(x[, start[, stop]])`, `count(x)`.

`index` returns the position of the first match, searching the
optional `[start, stop)` window; a miss raises with the value's repr.
`count` tallies matches. Both compare with `==` — including the
cross-type numeric equality of §3.3:

```
>>> bases = ['A', 'T', 'C', 'G', 'C']
>>> bases.index('C')
2
>>> bases.index('C', 3)
4
>>> bases.index('X')
ValueError: 'X' is not in list
>>> bases.count('C')
2
>>> [1, 1.0, True, 2].count(1)
3
```

**Arrange:** `sort(*, key=None, reverse=False)`, `reverse()`.

`reverse()` flips the list in place. `sort()` deserves its own
subsection below.

**Duplicate:** `copy()` — a new list with the *same elements*. The
copy is shallow: the two lists are independent, but they share any
mutable elements inside:

```
>>> a = [1, [2, 3]]
>>> b = a.copy()
>>> b.append(4)         # the copy is its own list...
>>> a
[1, [2, 3]]
>>> b[1].append(99)     # ...but shares its elements
>>> a
[1, [2, 3, 99]]
```

#### `sort` in depth

`sort` reorders the list in place, and three properties define it —
the same three that define CPython's sort, because it is a faithful
reimplementation.

**It is stable.** Elements that compare equal keep their original
relative order. That sounds technical until the first time it saves an
analysis: sort your samples by score, and same-score samples stay in
collection order —

```
>>> pairs = [('A1', 2), ('B1', 1), ('A2', 2), ('B2', 1)]
>>> pairs.sort(key=lambda p: p[1])
>>> pairs
[('B1', 1), ('B2', 1), ('A1', 2), ('A2', 2)]
```

— `B1` before `B2`, `A1` before `A2`, exactly as they started. Stable
sorts also compose: sort by a secondary key first, then by the primary,
and ties on the primary preserve the secondary order.

**It compares with `<` only.** No comparator functions, no fallback to
other operators — and therefore no sorting of lists whose elements
can't be `<`-compared with each other, with the comparison's own error:

```
>>> [3, 'two'].sort()
TypeError: '<' not supported between instances of 'str' and 'int'
```

**`key=` and `reverse=` are its only knobs**, and they are
keyword-only, policed with CPython's exact refusals:

```
>>> pairs.sort(True)
TypeError: sort() takes no positional arguments
>>> pairs.sort(order='asc')
TypeError: 'order' is an invalid keyword argument for sort()
```

`key=` takes a one-argument function, called once per element; the
list is sorted by what the function returns, as the `pairs` transcript
above showed. `reverse=True` reverses the sense of the comparison —
implemented by swapping the operands of `<`, not by reversing the
result, which is exactly what keeps equal elements in original order
even when reversed (CPython's choice, reproduced deliberately):

```
>>> readings = [0.42, 0.11, 0.38]
>>> readings.sort(reverse=True)
>>> readings
[0.42, 0.38, 0.11]
```

The `sorted(...)` builtin — same engine, returns a new list, accepts
any iterable — waits with the other cross-collection builtins in §6.8.

#### Aliasing, `+=`, and the two plus signs

Chapter 3 introduced aliasing as a fact about `is` (§3.4); lists are
where it becomes daily reality. Binding never copies — two names bound
to one list are two views of the same object:

```
>>> a = [1, 2]
>>> b = a
>>> a.append(3)
>>> b
[1, 2, 3]
```

The subtle version of this is the difference between `a += [x]` and
`a = a + [x]`. **`+` builds a new list; `+=` mutates in place.**
Rebinding `a` to a new list leaves `b` looking at the old one, while
`+=` changes the one list they share:

```
>>> a += [4]        # in place: b sees it
>>> b
[1, 2, 3, 4]
>>> a = a + [5]     # new list: b does not
>>> a
[1, 2, 3, 4, 5]
>>> b
[1, 2, 3, 4]
```

The two spellings also differ in what they accept — CPython's
asymmetry, matched exactly. `+` insists on a list; `+=`, like
`extend`, takes any iterable:

```
>>> a + 'xy'
TypeError: can only concatenate list (not "str") to list
>>> a += 'xy'
>>> a
[1, 2, 3, 4, 5, 'x', 'y']
```

`*` repeats — `[0] * 8` is a zeroed row, the initialization idiom —
and `*=` repeats in place under the same rules (`n <= 0` empties;
a non-int count is `TypeError: can't multiply sequence by non-int of
type 'float'`). One famous trap: repetition copies *references*, so
repeating a nested list makes rows that are all the same object:

```
>>> grid = [[0]] * 2
>>> grid[0].append(1)
>>> grid
[[0, 1], [0, 1]]
```

One grid, or so it looked. The fix is §6.7's comprehension —
`[[0] for _ in range(2)]` builds a genuinely new inner list each time.

### 6.3 Tuples

A tuple is a fixed sequence: built once, never edited. Where a list
says "readings, and more may come," a tuple says "these values, in
these positions, *are* the thing" — a coordinate, an RGB triple, a
(plate, well) address, a (mean, sd) result. Indexing, slicing, `len`,
`in`, and iteration all work exactly as they do for lists; what's
missing is every way to change one:

```
>>> coord = (3, 7)
>>> coord[0]
3
>>> coord[0] = 5
TypeError: 'tuple' object does not support item assignment
```

No `append`, no `sort` — a tuple has exactly two methods, `index` and
`count`, the two that don't mutate. They work like their list cousins
(`==`-based, `index` with the optional start/stop window), with one
faithful quirk: a tuple's `index` miss message differs from a list's,
because CPython's does:

```
>>> rgb = (255, 160, 0)
>>> rgb.index(160)
1
>>> rgb.index(7)
ValueError: tuple.index(x): x not in tuple
>>> rgb.count(0)
1
```

**Writing tuples.** Parentheses with commas — and for one element, the
comma is what matters. `(10)` is just a parenthesized number;
`(10,)` is a tuple. The empty tuple is `()`:

```
>>> (10,)
(10,)
>>> len(())
0
```

In assignment contexts the parentheses can drop entirely — `a = 3, 7`
builds the same tuple — which is what makes the unpacking idioms below
read the way they do.

**Hashability is inherited from the elements.** A tuple of hashable
values is hashable — that is why the composite dict key from §3.5,
`results[(plate, well)]`, works. Hashing recurses, so a tuple that
*contains* a mutable container is itself unhashable, with the inner
type's own message:

```
>>> {('P1', 'A1'): 0.42}
{('P1', 'A1'): 0.42}
>>> {('P1', [1, 2]): 0.42}
TypeError: unhashable type: 'list'
```

**Operators.** `+` concatenates (tuples only — `(1,) + [2]` is
`TypeError: can only concatenate tuple (not "list") to tuple`) and `*`
repeats, both producing new tuples. `+=` therefore means something
different for tuples than for lists: with no way to mutate, it falls
through to concatenate-and-rebind, so an alias keeps the old tuple —
the exact opposite of §6.2's list behavior:

```
>>> t = (1, 2)
>>> u = t
>>> t += (3,)
>>> t
(1, 2, 3)
>>> u
(1, 2)
```

Immutable does not mean frozen contents, though: a tuple holding a
list holds *that list*, and the list is as editable as ever. The tuple
fixes which objects sit in its slots, not what those objects do.

#### Unpacking

Unpacking is assignment run in reverse: a sequence of names on the
left, one iterable on the right, and each name binds one element.

```
>>> pair = ('A1', 0.42)
>>> well, conc = pair
>>> well
'A1'
>>> conc
0.42
```

The counts must match exactly, and each direction of mismatch has its
own message — as does unpacking something that isn't iterable at all:

```
>>> a, b = (1, 2, 3)
ValueError: too many values to unpack (expected 2)
>>> a, b, c = (1, 2)
ValueError: not enough values to unpack (expected 3, got 2)
>>> a, b = 5
TypeError: cannot unpack non-iterable int object
```

**The right side is evaluated completely before any name is bound.**
That ordering is a guarantee, not an accident, and it is what makes
the classic swap work — the right-hand tuple is built from the *old*
bindings, so neither name is clobbered while the other still needs it:

```
>>> a, b = 1, 2
>>> a, b = b, a
>>> (a, b)
(2, 1)
```

Targets nest — a parenthesized group on the left unpacks the matching
element on the right, recursively:

```
>>> plate, (row, col) = 'P1', (0, 3)
>>> row
0
```

And each target slot may be anything assignable — a name, a subscript,
an attribute — not just a plain name. Square brackets on the left work
identically to parentheses (`[a, b] = pair`), matching CPython.

The right side can be any iterable, not just a tuple — a list, a
string, a range:

```
>>> first, second = 'AB'
>>> x, y, z = range(3)
>>> z
2
```

**Unpacking in a `for` header, and starred targets.** A `for` loop
unpacks each item into its targets, as an assignment does, and one
target may be starred to collect the rest as a list:

```
>>> for well, conc in [('A1', 0.42), ('A2', 0.11)]:
...     print(f"{well}: {conc}")
... 
A1: 0.42
A2: 0.11
>>> first, *rest = [0.42, 0.11, 0.38]
>>> rest
[0.11, 0.38]
```

### 6.4 Dicts

A dict maps keys to values — the data structure lab work runs on,
because measurements come *keyed*: by well, by sample ID, by gene, by
timestamp. Literals pair keys with values in braces; lookup and
assignment use square brackets:

```
>>> conc = {'A1': 0.42, 'A2': 0.38}
>>> conc['A1']
0.42
>>> conc['B1'] = 0.11      # new key: added
>>> conc['A1'] = 0.44      # existing key: overwritten
>>> conc
{'A1': 0.44, 'A2': 0.38, 'B1': 0.11}
```

That echo shows the ordering rule: a dict remembers **insertion
order** — the order keys first arrived, regardless of later
re-assignment — as Python has guaranteed since 3.7. Iterating a dict
yields its keys in that order, `len(d)` counts entries, and `in`
tests *keys*, not values:

```
>>> len(conc)
3
>>> 'A2' in conc
True
>>> 0.38 in conc
False
```

A missing key raises `KeyError`, and the message is simply **the
key's repr** — quoted for strings, bare for numbers — which is worth
knowing before you first meet one in a traceback:

```
>>> conc['Z9']
KeyError: 'Z9'
>>> {1: 'x'}[2]
KeyError: 2
```

What counts as "the same key" is §3.5's story: equality, across
numeric types, with the first-inserted key object retained. And one
way to remove a key: `del d[k]`, or `d.pop(k)`, which also hands back
the value.

#### The ten methods

**Views:** `keys()`, `values()`, `items()` — important enough to get
their own subsection below.

**Lookup with a fallback:** `get(k[, default])`, `setdefault(k[,
default])`. `get` is the no-drama lookup — a miss returns the default
(`None` if you gave none) instead of raising. `setdefault` goes one
step further: on a miss it *inserts* the default, then returns
whatever is now there — the standard first-seen initializer:

```
>>> d = {'a': 1}
>>> d.get('a')
1
>>> d.get('z', 9)
9
>>> d.setdefault('a', 5)
1
>>> d.setdefault('b', 5)
5
>>> d
{'a': 1, 'b': 5}
```

**Remove:** `pop(k[, default])`, `popitem()`, `clear()`. `pop`
removes a key and returns its value; without a default, a miss is the
same `KeyError` as subscripting. `popitem` removes and returns the
**most recently inserted** entry as a `(key, value)` tuple — LIFO,
matching CPython — with its own message on an empty dict:

```
>>> d = {'a': 1, 'b': 2}
>>> d.pop('a')
1
>>> d.pop('a', 9)
9
>>> d.popitem()
('b', 2)
>>> d
{}
>>> d.popitem()
KeyError: 'popitem(): dictionary is empty'
```

**Merge in:** `update(...)` — the general "pour these entries in"
method, and the semantic anchor for `|=` below. Its one positional
argument may be a mapping *or* an iterable of key–value pairs, and
keyword arguments add string-keyed entries on top:

```
>>> d = {'a': 1}
>>> d.update([('b', 2)])
>>> d.update(c=3)
>>> d.update({'d': 4}, e=5)
>>> d
{'a': 1, 'b': 2, 'c': 3, 'd': 4, 'e': 5}
```

A malformed source gets one of two precise complaints — not iterable
at all, or iterable of the wrong shape:

```
>>> {}.update(1)
TypeError: 'int' object is not iterable
>>> {}.update([(1, 2, 3)])
ValueError: dictionary update sequence element #0 has length 3; 2 is required
```

**Duplicate:** `copy()` — a new dict, same entries, shallow exactly
as `list.copy` was (§6.2): independent dicts, shared values.

#### Views: live windows onto the dict

`keys()`, `values()`, and `items()` do not return lists. They return
**views** — lightweight objects that stay attached to the dict and
always show its *current* contents:

```
>>> d = {'a': 1}
>>> k = d.keys()
>>> d['b'] = 2
>>> list(k)
['a', 'b']
```

The view saw a key inserted after the view was created — no snapshot,
no refresh call. Views know their size, test membership, iterate in
the dict's insertion order, and print with their own reprs:

```
>>> d = {'a': 1, 'b': 2}
>>> d.keys()
dict_keys(['a', 'b'])
>>> d.values()
dict_values([1, 2])
>>> d.items()
dict_items([('a', 1), ('b', 2)])
>>> ('a', 1) in d.items()
True
```

Their equality rules are CPython's, and they are stricter than they
look. **Keys and items views are set-like**: they compare equal to
sets (and to each other's kind) with the same elements — order
ignored — and *never* to lists. **Values views compare equal to
nothing but themselves** — not even to another values view of the
same dict:

```
>>> d.keys() == {'b', 'a'}
True
>>> d.keys() == ['a', 'b']
False
>>> d.values() == d.values()
False
```

(Two calls, two view objects, `False`.) Views are unhashable
(`TypeError: unhashable type: 'dict_keys'`), and they feed anything
that takes an iterable — `sorted(d.items())`, `sum(d.values())` — the
combinations §6.8 collects.

#### Merging: `|` and `|=`

Python 3.9's merge operator works on dicts: `|` builds a **new** dict,
left entries first, and on a duplicate key **the right side wins**:

```
>>> defaults = {'temp': 37, 'co2': 5}
>>> overrides = {'co2': 8}
>>> defaults | overrides
{'temp': 37, 'co2': 8}
>>> defaults
{'temp': 37, 'co2': 5}
```

`|=` merges **in place** — and here Boa reproduces a CPython
asymmetry pinned this session against 3.12.3, because it is easy to
get wrong. Per PEP 584, `|=` accepts exactly what `update` accepts:
a mapping, an iterable of pairs, even a live `items()` view — while
bare `|` insists on dicts on both sides:

```
>>> d = {}
>>> d |= [('a', 1), ('b', 2)]
>>> d
{'a': 1, 'b': 2}
>>> d | [('c', 3)]
TypeError: unsupported operand type(s) for |: 'dict' and 'list'
```

Being in-place, `|=` is alias-visible, exactly like the list `+=` of
§6.2:

```
>>> d = {'a': 1}
>>> e = d
>>> d |= {'b': 2}
>>> e
{'a': 1, 'b': 2}
```

And when `|=`'s source is unusable, the error is **`update`'s own**,
propagated directly — there is no fallback to an unsupported-operand
complaint, because `__ior__` never fails over to the operator
protocol:

```
>>> d |= 5
TypeError: 'int' object is not iterable
>>> d |= [1]
TypeError: cannot convert dictionary update sequence element #0 to a sequence
```

Contrast held for §6.5: for *sets*, the in-place operators refuse
non-sets with an operand error that names the augmented symbol. Two
container types, two deliberate CPython designs, both reproduced
byte for byte.

### 6.5 Sets

A set holds each value once and answers one question fast: *is this in
there?* Duplicates vanish on entry, membership is O(1)-ish, and the
algebra — union, intersection, difference — is built in. In lab code
sets are the natural shape of "the flagged wells," "the genes both
runs detected," "the samples we haven't processed yet."

```
>>> flagged = {'A2', 'B1', 'A2'}
>>> flagged
{'A2', 'B1'}
>>> 'A2' in flagged
True
```

Elements must be hashable — the same §3.5 rule that governs dict keys,
with the same collapse (`{1, 1.0, True}` is one element) and the same
refusal for mutable containers:

```
>>> {'P1', ['A1', 'A2']}
TypeError: unhashable type: 'list'
```

Sets themselves are mutable, hence unhashable — a set can't be an
element of a set. And recall §6.1's spelling trap: `{}` is an empty
dict; the empty set is written and echoed `set()`.

**Order: a documented Boa refinement.** CPython's set iteration order
is hash-dependent — effectively arbitrary, and famously unstable
across runs for strings. Boa's sets instead iterate in **insertion
order**, deterministically. Contents, equality, and membership are
identical to CPython's; only the *ordering* of iteration and reprs
differs, and always in the more reproducible direction. This is
Appendix A's kind of deviation: deliberate, visible above (`'A2'`
before `'B1'`, as entered), and relied on nowhere by correct code —
CPython programs must not depend on set order anyway. One place it
pleasantly shows: `set.pop()` removes the **first-inserted** element,
where CPython documents "an arbitrary element."

#### The thirteen methods

**Edit one element:** `add(x)`, `remove(x)`, `discard(x)`. `remove`
raises on a miss — `KeyError`, the key's repr, like a dict — while
`discard` is the shrugging version:

```
>>> s = {1, 2}
>>> s.add(3)
>>> s.remove(1)
>>> s
{2, 3}
>>> s.remove(9)
KeyError: 9
>>> s.discard(9)
>>> s.add([1])
TypeError: unhashable type: 'list'
```

**Take from it:** `pop()` — removes and returns the first-inserted
element (the refinement above), with its own empty-set message:

```
>>> s = {7}
>>> s.pop()
7
>>> s
set()
>>> s.pop()
KeyError: 'pop from an empty set'
```

**Whole-set:** `clear()` empties in place; `copy()` is a new set with
the same elements.

**Bulk in:** `update(*iterables)` — pours in the elements of any
number of iterables of any kind:

```
>>> s = {1}
>>> s.update({2}, [3])
>>> s
{1, 2, 3}
```

**The algebra, as methods:** `union(*others)`,
`intersection(*others)`, `difference(*others)` — each takes any
number of iterables and returns a **new** set —
`symmetric_difference(other)` takes exactly one. Result order is the
insertion-order rule applied left to right: the receiver's survivors
first, in their order, then any newcomers in theirs:

```
>>> run1 = {'tp53', 'brca1', 'egfr'}
>>> run2 = {'egfr', 'kras'}
>>> run1.intersection(run2)
{'egfr'}
>>> run1.difference(run2)
{'tp53', 'brca1'}
>>> run1.union(run2)
{'tp53', 'brca1', 'egfr', 'kras'}
>>> run1.symmetric_difference(run2)
{'tp53', 'brca1', 'kras'}
```

**Relation tests:** `issubset(other)`, `issuperset(other)` — one
iterable each:

```
>>> {1, 2}.issubset([1, 2, 3])
True
>>> {1, 2}.issuperset({1})
True
```

The arity policing is CPython's, message for message —
`set.add() takes exactly one argument (0 given)`,
`set.pop() takes no arguments (1 given)`,
`set.union() takes no keyword arguments`.

#### Operators require sets; methods take iterables

Every algebra method has an operator twin: `|` union, `&`
intersection, `-` difference, `^` symmetric difference, and the
comparison chain for subset tests. But CPython draws a deliberate line
that Boa reproduces exactly: **the operators insist on sets on both
sides**, while the methods coerce any iterable. This is Python
protecting you from ambiguity — `{1} | [1, 2]` could mean too many
things — and the refusals say so:

```
>>> a = {'A1', 'A2'}
>>> b = {'A2', 'B1'}
>>> a | b
{'A1', 'A2', 'B1'}
>>> a & b
{'A2'}
>>> a - b
{'A1'}
>>> a ^ b
{'A1', 'B1'}
>>> a | ['B2']
TypeError: unsupported operand type(s) for |: 'set' and 'list'
>>> a.union(['B2'])
{'A1', 'A2', 'B2'}
```

**Subset ordering** rides the comparison operators: `<=` is subset,
`<` is *proper* subset (subset and not equal), with `>=`/`>` the
superset mirrors. Unlike numbers, sets are only **partially** ordered
— two sets can each be `<` the other in neither direction:

```
>>> {1} <= {1, 2}
True
>>> {1, 2} < {1, 2}
False
>>> {1} < {2}
False
>>> {2} < {1}
False
```

Neither `{1}` nor `{2}` contains the other, so both comparisons are
honestly `False` — no ordering exists, and none is invented.

#### The in-place operators

`|=`, `&=`, `-=`, `^=` mutate the receiver — alias-visible, exactly
like list `+=` (§6.2) and dict `|=` (§6.4):

```
>>> a = {1, 2}
>>> b = a
>>> a |= {3}
>>> b
{1, 2, 3}
>>> a &= {2, 3, 4}
>>> b
{2, 3}
```

Like their binary twins — and *unlike* dict's `|=`, which takes
anything `update` takes — the set in-place operators **require a set
operand**, and their refusal names the augmented symbol, an
oracle-pinned CPython subtlety (`for |=:`, not `for |:`):

```
>>> a |= [1, 2]
TypeError: unsupported operand type(s) for |=: 'set' and 'list'
>>> a -= 'ab'
TypeError: unsupported operand type(s) for -=: 'set' and 'str'
```

Want the take-any-iterable behavior in place? That is what `update`
(and its cousins) are for.

One aliasing edge is handled the careful way: an operand aliased to
the receiver. `s ^= s` computes both "what leaves" and "what arrives"
from snapshots taken *before* either mutation, so the answer is the
mathematical one — everything leaves, nothing arrives:

```
>>> s = {1, 2}
>>> s ^= s
>>> s
set()
```

The §6.4 contrast, completed: dicts merge permissively and propagate
`update`'s errors; sets operate strictly and speak in operand errors.
Both are CPython's designs, reproduced byte for byte — down to which
symbol the message names.

### 6.6 `range` and the Boa range literals

A range is not a list of numbers. It is **three numbers pretending to
be a sequence**: a start, a stop, and a step, producing values one at
a time as you iterate. Nothing is materialized up front — a range over
a trillion values costs the same memory as a range over three, because
each stores exactly three integers.

```
>>> range(5)
range(0, 5)
>>> list(range(5))
[0, 1, 2, 3, 4]
>>> list(range(2, 20, 5))
[2, 7, 12, 17]
>>> list(range(3, 0, -1))
[3, 2, 1]
```

The constructor forms are Python's — `range(stop)`, `range(start,
stop)`, `range(start, stop, step)` — with `stop` always **exclusive**,
the same half-open convention slices use, and a negative step counting
down. The repr always shows start and stop, and shows the step only
when it isn't 1.

Because membership is arithmetic, not search, it is instant at any
scale — this is the laziness made visible:

```
>>> 10 ** 12 in range(10 ** 18)
True
```

No sequence was built and no scan happened: bounds check, divisibility
check, done. Membership uses `==` semantics, like everything in
chapter 3 — a float that *is* an integer counts; one that isn't,
doesn't; non-numbers are simply absent:

```
>>> 2.0 in range(5)
True
>>> 2.5 in range(5)
False
>>> 'a' in range(5)
False
```

**The three numbers are attributes** — readable, and read-only with
CPython's bare getset message:

```
>>> r = range(1, 10, 2)
>>> r.start
1
>>> r.stop
10
>>> r.step
2
>>> r.start = 5
AttributeError: readonly attribute
```

**Ranges index and slice** like any sequence — and slicing a range
yields another *range*, three new numbers, still nothing materialized:

```
>>> range(10)[2]
2
>>> range(10)[-1]
9
>>> range(10)[20]
IndexError: range object index out of range
>>> range(10)[::2]
range(0, 10, 2)
```

**Equality is by sequence denoted**, not by the numbers stored — two
ranges are `==` when they would produce the same values, CPython's
deliberately clever rule:

```
>>> range(0) == range(2, 2, 3)
True
```

Both are empty, so both denote the same (empty) sequence — start and
step never mattered. And since ranges are immutable they are hashable
(§6.1's table): a range can key a dict.

#### `index` and `count`

Ranges have exactly two methods, and both carry chapter-3 `==`
semantics — the same `exactInt` conversion membership uses, so the
three can never disagree about what counts as an element:

```
>>> r = range(0, 10, 2)
>>> r.index(6)
3
>>> range(10).index(2.0)
2
>>> range(5).count(True)
1
>>> r.count(7)
0
>>> r.count('a')
0
```

A hit's position is computed, not found — `(value - start) / step` —
and since a range never repeats a value, `count` only ever answers 0
or 1.

A miss in `index` exposes a genuine CPython split, oracle-pinned
against 3.12.3 because it is unguessable: **exact ints and bools miss
on the O(1) fast path**, whose message formats the value, while
**everything else falls through to the generic sequence scan**, whose
message doesn't:

```
>>> range(10).index(20)
ValueError: 20 is not in range
>>> range(10).index(20.5)
ValueError: sequence.index(x): x not in sequence
>>> range(10).index('a')
ValueError: sequence.index(x): x not in sequence
```

Same miss, two messages — two implementation paths inside CPython,
reproduced faithfully. Unlike their `list` cousins, neither method
takes start/stop arguments, and the arity messages are the qualified
METH_O form:

```
>>> range(5).count(1, 2)
TypeError: range.count() takes exactly one argument (2 given)
>>> range(5).index()
TypeError: range.index() takes exactly one argument (0 given)
```

One last faithful split: assigning to a *method* attribute gets a
different read-only message than the getset attributes above —

```
>>> range(5).index = 1
AttributeError: 'range' object attribute 'index' is read-only
```

— `readonly attribute` for `start`/`stop`/`step`, the possessive form
for `index`/`count`. CPython distinguishes them; so does Boa.

#### The Boa range literals: `..` and `..<`

Under `ki_syntax` (§2.2), Boa adds two operators that build ranges the
way you say them: `a..b` runs from `a` **through** `b` inclusive, and
`a..<b` stops **before** `b`:

```
>>> 2..5
range(2, 6)
>>> list(1..4)
[1, 2, 3, 4]
>>> list(0..<8)
[0, 1, 2, 3, 4, 5, 6, 7]
```

The echo tells the whole story: a range literal is **pure surface
syntax over the `range` type**. `2..5` doesn't build some new kind of
value — it *is* `range(2, 6)`, with every behavior this section
described: laziness, O(1) membership, the attributes, the two methods,
slicing, sequence equality:

```
>>> 1..4 == range(1, 5)
True
>>> (2..5).start
2
```

The literals cover the everyday case and stay simple on purpose: the
step is always 1, and the bounds must be ints, with Boa's own message
when they aren't:

```
>>> 1.5..4
TypeError: '..' range bounds must be int, not 'float'
```

(Need a step? That's what `range(start, stop, step)` is for.) An empty
span is an empty range, matching both `range` and Kotlin's own `..`:

```
>>> list(5..1)
[]
```

Where they shine is anywhere a count reads more naturally as a span —
`for cycle in 1..40:` for forty PCR cycles, `x in 0..96` for a plate
bound, the inclusive phrasing matching how protocols are written.
Under `# boa: python` the literals are unrecognized like every
`ki_syntax` extension (§2.2), and `range(...)` is the portable
spelling.

### 6.7 Comprehensions

A comprehension builds a whole collection from one expression: take an
iterable, transform each element, keep the ones you want, collect the
results. It is the single most idiomatic line of Python there is, and
Boa implements it the way CPython itself does — as a hidden function,
which is the key to every scoping fact below.

All **three kinds** share one grammar, differing only in their
brackets and what they collect:

```
>>> [x * 2 for x in [1, 2, 3]]
[2, 4, 6]
>>> {c for c in 'mississippi'}
{'m', 'i', 's', 'p'}
>>> {k: k ** 2 for k in range(4)}
{0: 0, 1: 1, 2: 4, 3: 9}
```

A list comprehension keeps everything in order; a set comprehension
deduplicates (in first-appearance order — §6.5's refinement at work
in that echo); a dict comprehension pairs a key expression with a
value expression. Dict comprehensions inherit dict key semantics: a
repeated key keeps its **first slot** and its **last value** —

```
>>> {k % 2: k for k in range(4)}
{0: 2, 1: 3}
```

— and, a detail that matters once expressions have side effects, each
pair evaluates **key first, then value**, matching CPython's bytecode
order. The element slot takes any expression, including a conditional:

```
>>> [x if x > 1 else -x for x in [0, 1, 2, 3]]
[0, -1, 2, 3]
```

#### Clause chains

After the first `for`, clauses stack: `if` clauses filter, and more
`for` clauses nest, **rightmost fastest** — read them left to right
exactly as you would read nested statements:

```
>>> [x for x in range(10) if x % 3 == 0]
[0, 3, 6, 9]
>>> [x for x in range(20) if x % 2 == 0 if x % 3 == 0]
[0, 6, 12, 18]
>>> [(i, j) for i in range(2) for j in range(2)]
[(0, 0), (0, 1), (1, 0), (1, 1)]
```

A later clause sees the targets bound by earlier ones — the inner
loop's bounds can depend on the outer loop's variable:

```
>>> [i * 10 + j for i in range(3) for j in range(i)]
[10, 20, 21]
```

And comprehensions nest as expressions, which redeems §6.2's shared-row
trap: where `[[0]] * 2` made two names for one list, a comprehension
runs its element expression **once per iteration**, building genuinely
fresh rows:

```
>>> [[j for j in range(i)] for i in range(3)]
[[], [0], [0, 1]]
>>> grid = [[0] for _ in range(2)]
>>> grid[0].append(1)
>>> grid
[[0, 1], [0]]
```

One grid entry changed, the other didn't — compare §6.2's echo.

#### Scoping: the hidden function at work

CPython compiles every comprehension into an invisible function
(`<listcomp>` in tracebacks) and calls it immediately; Boa builds the
same model. Three consequences, each surprising exactly once:

**The iteration variable does not leak** — unlike a `for` statement's,
which stays bound after the loop. The target lives and dies inside the
hidden function:

```
>>> x = 99
>>> q = [x for x in range(3)]
>>> x
99
```

**The outermost iterable is evaluated eagerly, in the enclosing
scope** — before the hidden function exists. That is why the target
can shadow the very name it iterates:

```
>>> x = [1, 2]
>>> [x for x in x]
[1, 2]
```

The final `x` was read *outside*, while the old binding still held;
the first two `x`s belong to the comprehension. (CPython passes it in
as the hidden function's one argument, named `.0`.)

**Everything else resolves through the closure chain**, like any
nested function — enclosing locals, globals, builtins:

```
>>> n = 3
>>> [x * n for x in range(3)]
[0, 3, 6]
>>> def squares(k):
...     return [x ** 2 for x in range(k)]
... 
>>> squares(4)
[0, 1, 4, 9]
```

The model also has teeth: a comprehension-local name read before its
clause binds it raises `UnboundLocalError`, exactly as it would in a
written-out function — the hidden function is real, not a metaphor.

#### Comprehensions are ordinary expressions

They go anywhere an expression goes — arguments, f-strings, other
comprehensions — and compose with everything, Boa extensions included:

```
>>> sum([x * x for x in range(4)])
14
>>> sorted({c for c in 'cab'})
['a', 'b', 'c']
>>> f"{[x for x in range(3)]}"
'[0, 1, 2]'
>>> [n * n for n in 1..4]
[1, 4, 9, 16]
```

And because comprehensions are plain Python, all of this (minus the
range literal) works unchanged under `# boa: python`.

#### The sorting idiom

The classic partner to a comprehension is `sorted` with a computed
key — the pattern LabNexus's own example file uses to rank students.
Records arrive as dicts; a lambda builds a **tuple key**, sorting by
score descending (the minus flips the order) and breaking ties by
name, case-insensitively:

```
>>> students = [
...     {"name": "Charlie", "score": 85},
...     {"name": "Alice", "score": 92},
...     {"name": "Bob", "score": 85},
... ]
>>> ranked = sorted(
...     students,
...     key=lambda student: (-student["score"], student["name"].lower())
... )
>>> [s["name"] for s in ranked]
['Alice', 'Bob', 'Charlie']
```

Alice leads on score; Bob and Charlie tie at 85 and fall back to the
tuple's second element. Tuples compare lexicographically — element by
element, first difference wins — which is what makes them the natural
multi-level sort key; §6.8 gives that comparison rule in full. The
final line is the idiom's payoff: one comprehension to project the
ranked records down to exactly what you need.

#### Unpacking targets, and generator expressions

A clause's `for` takes the same targets as the `for` statement (§6.3):

```
>>> pairs = [('A1', 0.42), ('A2', 0.11)]
>>> [conc for well, conc in pairs]
[0.42, 0.11]
```

**Generator expressions**, the lazy sibling written with parentheses,
compute one value each time one is asked for, so they work on sources
too large to hold, or endless. As a call's only argument they need no
parentheses of their own:

```
>>> sum(x * x for x in range(5))
30
>>> next(n for n in range(1, 1000) if n * n > 50)
8
```

### 6.8 Cross-cutting machinery

Everything in this chapter shares one substrate: membership, comparison,
iteration, and a family of builtins that treat every collection alike.
This section is that substrate, made explicit.

#### `in`, precisely

`in` adapts to its container. For a string it means *substring* (§5.3);
for a dict, *key*; for a range, arithmetic (§6.6); for sets and dicts
it is a hash lookup, O(1)-ish; for lists and tuples it is a scan. The
scan compares each element the same careful way throughout Python:
**identity first, then equality** — is it the *same object*, and if
not, is it `==`? The shortcut is invisible until the one value that is
never equal to anything:

```
>>> nan = float('nan')
>>> nan == nan
False
>>> nan in [nan]
True
```

`nan != nan` (§4.5), yet the membership test passes — the element *is*
the very object being sought, and identity answers before equality is
consulted. This is CPython's rule, and it is why containers holding
`nan` still behave sanely.

One faithful wrinkle: asking `in` of a non-container gets a
*different* message than iterating one — CPython has two, and Boa
matches each:

```
>>> 4 in 5
TypeError: argument of type 'int' is not iterable
>>> for x in 5: pass
... 
TypeError: 'int' object is not iterable
```

#### Lexicographic comparison

Lists compare with lists, and tuples with tuples, the way words
alphabetize: **element by element, first difference decides**, and if
one is a prefix of the other, the shorter one is smaller.

```
>>> [1, 2, 3] < [1, 2, 4]
True
>>> (1, 2) < (1, 2, 0)
True
>>> ['b'] < ['a', 'z']
False
```

Matching elements are skipped using full `==` — cross-type numeric
equality included (`1` matches `1.0` and the comparison moves on) —
and only the first *difference* must be orderable. When it isn't, the
error names the two elements, not the containers:

```
>>> [1, 'a'] < [1, 2]
TypeError: '<' not supported between instances of 'str' and 'int'
```

Kinds never mix under ordering — a tuple is not `<` or `>` any list —
while `==` across kinds is quietly `False` rather than an error, even
for identical contents:

```
>>> (1, 2) < [1, 2]
TypeError: '<' not supported between instances of 'tuple' and 'list'
>>> range(3) == [0, 1, 2]
False
```

Same values, different kind: not equal, not comparable. (Strings order
by code point, §5.3; sets order by subset, §6.5 — the two deliberate
exceptions to the sequence rule.) Element-wise comparison is also what
made §6.7's tuple sort key work: `(-score, name)` sorts by score, then
name, for free.

#### The iteration protocol, and single-pass iterators

Every construct in this chapter that walks a collection — `for`,
comprehensions, unpacking, constructors, `sum`, membership scans —
uses one protocol: ask for an **iterator** with `iter()`, then pull
values with `next()` until it runs dry. You can drive it by hand:

```
>>> it = iter([10, 20])
>>> next(it)
10
>>> next(it)
20
>>> next(it, 'done')
'done'
```

An exhausted `next()` raises `StopIteration` unless you gave it a
default — the exception `for` loops catch silently as "we're done."
A non-iterable refuses at the `iter()` step with the message the
`for x in 5` transcript above showed.

The distinction that matters daily: a *collection* hands out a fresh
iterator every time — loop a list twice and it works twice — but an
**iterator spends itself**:

```
>>> it = iter(range(3))
>>> list(it)
[0, 1, 2]
>>> list(it)
[]
```

The first `list()` drained it; the second found nothing. This is why
builtins that *return* iterators — `zip`, `enumerate`, `reversed`,
`map`, `filter` (chapter 12) — are one-shot values: capture their
output in a `list()` if you need it more than once. Ranges, despite
their laziness, are on the reusable side of the line: `range(3)` is a
description, not a cursor, and every use starts fresh.

#### Constructors

Each collection type's name is its converter, taking any iterable —
which makes moving between shapes a one-call affair:

```
>>> list({3, 1, 2})
[3, 1, 2]
>>> tuple([1, 2])
(1, 2)
>>> set('mississippi')
{'m', 'i', 's', 'p'}
>>> dict(zip(['A1', 'A2'], [0.42, 0.38]))
{'A1': 0.42, 'A2': 0.38}
```

(That first echo is §6.5's insertion-order refinement again — the
set's own order, preserved.) With no argument each builds its empty
value — `list()`, `tuple()`, `dict()`, `set()`, the last being the
only way to *write* an empty set (§6.1). `dict` accepts what `update`
accepts (§6.4) — a mapping or pairs, plus keyword entries — with the
same two malformed-pair errors; the `dict(zip(keys, values))` pairing
above is the classic column-stitcher.

#### The measuring builtins

**`len`** counts elements for every type in this chapter — list,
tuple, dict (entries), set, range, view — and strings (code points,
§5.1). Anything else:

```
>>> len(5)
TypeError: object of type 'int' has no len()
```

**`sum`** adds up an iterable, from an optional start value (default
0). It refuses strings with a message that ships its own advice:

```
>>> sum([2, 4, 6])
12
>>> sum([1, 2], 10)
13
>>> sum(['a', 'b'], '')
TypeError: sum() can't sum strings [use ''.join(seq) instead]
```

**`min` and `max`** take either one iterable or several bare
arguments, an optional `key=` (same contract as `sort`'s), and — for
the one-iterable form only — a `default=` for when it's empty; with
no default, empty raises:

```
>>> min(3, 1, 2)
1
>>> max([0.42, 0.11, 0.38])
0.42
>>> min([], default=0)
0
>>> min([])
ValueError: min() iterable argument is empty
```

**`sorted`** is `list.sort`'s expression twin (§6.2): same stable
engine, same `<`-only rule, same keyword-only `key=`/`reverse=` — but
it takes **any iterable** and returns a **new list**, always, no
matter what went in:

```
>>> sorted('cab')
['a', 'b', 'c']
>>> sorted({'b': 2, 'a': 1})
['a', 'b']
```

One CPython quirk, preserved because byte-exact means byte-exact: hand
`sorted` a bad keyword and the message blames `sort()` — the shared
implementation showing through:

```
>>> sorted([1], x=1)
TypeError: 'x' is an invalid keyword argument for sort()
```

That completes the collections. Chapter 7 puts them to work — flow
control, where `for` meets everything built here, and Boa's `when`
structure joins the family.