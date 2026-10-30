# Boa Type Bags: Design v1.0 (phase D)

**Status:** implemented, Oct 2026. **Scope:** Ki type bags (Ki.Core
`io.kixi.types`; Ki.Docs `ki-type-bags.md`, milestone TB6) in Boa: the
same three paths KS has (literals, members, `import ki.<bag>`), plus the
Python protocols a scientist expects of a value (`len`, `in`, truth,
ordering, `type`, `isinstance`). Boa has no code for any particular bag;
everything goes through Ki.Core's registry (`expr/Bags.kt`). **Rule:** a
bag literal is a SyntaxError in CPython 3.12.3 wherever Boa reads one
(checked), and is gated by `ki_syntax`; everything else is ordinary Python
syntax (`import`, attribute access, calls).

---

## 1. Literals

* `.dna("ATG")`, `.el(Na)`, `.protein(MKT)`: KD's dot literal, read exactly
  as KS reads it. The lexer takes a `.`, a lowercase letter, letters and a
  `(` in operand position, and scans to the matching `)` on the same line,
  skipping strings. The whole text goes to the bag that claims the name
  when the expression is evaluated, so a program compiled before the bag
  is loaded still works, and the reference is what activates the bag.
* Python safety: in operand position (after `=`, `(`, `[`, `,`, `return`,
  `if`, `in`, `not`, an operator, a line start) CPython rejects
  `.name(...)` with `invalid syntax`. After an operand the same text is
  attribute access (`x.dna(...)`, `x .dna(...)`, `(x).dna(...)`), and a
  relative import (`from .mod import x`) is untouched. `.5` is still a
  float.
* Errors: a literal no bag reads is `NameError: no type bag reads .x(…)
  (available: bio, sci, …)`; a reserved KD literal (`.id(…)`, `.blob(…)`)
  says Boa doesn't read it; text the bag refuses is a ValueError with the
  bag's message. The inside is KD, whose strings take double quotes, so
  Python's habit `.smiles('CCO')` is a ValueError that shows the literal
  with double quotes rather than whatever the bag makes of `'CCO'`, and
  with the bare form first when the bag reads that too (`.dna(ATG) or
  .dna("ATG")`, as KS writes a sequence).

## 2. Values

* `repr` is the literal (`.dna("ATG")`), which reads back; a type with no
  literal shows the value's own text. `str` (and so `print` and an
  f-string) is the value's own text, as KS shows it (`ATG`, `C6H12O6`,
  `Na`): Python's split, where `repr` is for reading back and `str` for
  people. A class with no text of its own (only `Object.toString`) shows
  its literal under `str` too. A list shows its items' `repr`, as Python's
  does.
* `type(s)` is the bag type (`<class 'DNA'>`, `__name__` `'DNA'`), one
  object per bag type for the life of the JVM, so `type(s) is DNA` holds
  across imports and interpreters.
* `==` and `hash` are the Kotlin class's, as for every Ki.Core type (type
  bags design, 2), so bag values work as dict keys and set members.
* Ordering: two values of one ordered type compare by their sort keys, as
  KQ and RevDB's indexes order them; anything else is Python's
  `'<' not supported between instances of 'Shape' and 'Shape'`.
* Python protocols, mapped to the curated members when the type has them:
  `len(s)` is the `length` property, `x in s` is `contains(x)`, and truth
  follows `length` (as an object with `__len__`); a type without them
  gives Python's TypeErrors (`object of type 'Shape' has no len()`).
  Iteration and `s[i]` are not mapped (no member in the contract says
  what they mean); write `s.slice(a, b)`.

## 3. Members

* `s.gc`, `s.length` (properties) and `s.slice(1, 4)`, `s.translate()`
  (methods, bound to the value), from `TypeBags.member`, so members other
  bags add (`extensions`) work too. Names are the bag's, the same in KS,
  KQ and Boa (`reverseComplement`, not `reverse_complement`): one
  spelling everywhere a script or query might meet the value.
* Values cross as everywhere in Boa (`Interop`): arguments go to the bag as
  Kotlin values (an int as a Long), results come back as Boa values (a
  Kotlin `List<Int>` as a list of ints, a map as a dict), and bag values
  pass through unchanged.
* CPython's messages: `'Seq' object has no attribute 'x'`,
  `slice() takes exactly 2 arguments (1 given)`, `takes no keyword
  arguments`, and `'Seq' object attribute 'gc' is read-only` for
  assignment to a member.
* Bag exceptions become Python's: bad input (`KiException`, Ki's
  `ParseException`, `IllegalArgumentException`) is a ValueError carrying
  the bag's words, a unit mismatch or an argument of the wrong class a
  TypeError, an index out of range an IndexError; anything else is a
  RuntimeError naming the call.

## 4. `import ki.<bag>`

* `import ki.bio` (binds `ki`), `import ki.bio as bio`, `from ki import
  bio`, `from ki.bio import revcomp, DNA`, `from ki.bio import *`. The
  type bags design's decision 3: the `ki.` prefix is kept, and the Kotlin
  package name never shows.
* Module `ki.bio` holds the bag's functions (builtin functions, the bag's
  arity with CPython's wording), its constants and its types (type
  objects). A type is callable with text: `DNA("ATG")` reads the literal
  `.dna("ATG")`; with a value of the type it returns it.
* Importing activates the bag (and the bags it requires); discovery alone
  activates nothing. A bag that is not available is CPython's
  `ModuleNotFoundError: No module named 'ki.nosuch'`; `ki` itself is a
  package.
* Bag types work in annotations under `type_enforcement`
  (`def f(s: DNA) -> int`) and in `issubclass` (Kotlin subclassing:
  `issubclass(DNA, Sequence)`).

## 5. RevGrid

Nothing in LabNexus changed for this: RevGrid's lab functions already
return bag values, and Boa formulas now read their members and literals.
`RGBoaFormulasTest` holds Boa to KS's display for literals and members of
Ki.Bio and Ki.Sci values, and checks that `from ki.bio import ...` in a
linked script reaches the formulas.

## 6. Tests

`TypeBagsSpec` (16 tests) against a sample bag copied into Boa's tests
from Ki.Core's (type bags design, 7: each repo's tests carry their own),
plus a bag discovered from its manifest that a script's `import` or
literal activates. Boa's build does not depend on any real bag.

## 7. Deferred

Iteration and indexing of bag values, operators on them (none in the
contract), snake_case aliases, `from ki import *` binding bags not yet
imported, and `ExtLiteral` values from a host (they show as their literal,
with no members).
