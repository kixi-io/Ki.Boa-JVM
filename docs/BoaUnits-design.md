# Boa Units and Embedding: Design v0.1 (phase A)

**Status:** implemented, Oct 2026 (`QuantitySpec`, `QuantityHashSpec`,
`EmbeddingSpec`). **Scope:** quantities, currencies and
measures in Boa, built on Ki.Core (`io.kixi.uom.Quantity`, `UnitAlgebra`,
`io.kixi.Measure`), plus the embedding API hosts such as RevGrid need.
**Rule of thumb:** where Python has an answer, Boa gives Python's; where
Python has none (units), Boa does what KS does.

Boa depends only on Ki.Core and Ki.KD. Nothing here knows about any host.

---

## 1. Python safety

Every new form below is a `SyntaxError` in CPython 3.12.3 (verified), so
adding it cannot change the meaning of a valid Python program. All of it is
gated by `KI_SYNTAX`: under `# boa: python` each form is rejected with
`SyntaxError: invalid syntax`.

| Form | CPython 3.12.3 |
|---|---|
| `23cm`, `5.5e-7m` | `invalid decimal literal` |
| `25°C`, `5±1` | `invalid character` |
| `$5`, `€5`, `¥5`, `£5`, `₿5` | `invalid syntax` / `invalid character` |
| `x as cm` (outside `with`, `except`, `import`, `case`) | `invalid syntax` |

Rules that keep it that way:

1. A unit suffix is never a Python keyword. `1if x else 2`, `1or 2`,
   `1in xs` stay Python (CPython accepts them with a `SyntaxWarning`).
2. A unit suffix must resolve to a Ki unit (`Unit.getUnit`, ASCII aliases
   included). An unknown suffix lexes exactly as before.
3. No suffix after `0x`/`0o`/`0b` integers.
4. `j`/`J` are never units: they are Python's complex suffix.
5. KS's `Ξ` (ether) prefix is **not** supported: `Ξ` is a legal Python
   identifier start, so `Ξ2 = 5` is valid Python. Write `2.5ETH`.
6. KS's number-type suffixes (`:i`, `:L`, `:d`, `:f`) are not supported:
   they collide with slices (`xs[5cm:i]`), dict displays and annotations.
7. `as` becomes a hard keyword in every mode, as it is in Python
   (`as = 5` is a `SyntaxError` in CPython). Inside the headers of
   `with`, `except`, `import` and `case` (future statements) Python's
   meaning wins: `with open(p) as cm:` binds `cm`.

## 2. Literals

```python
length = 23cm          # Quantity, Int amount
dose = 2.5mg           # Quantity, Dec amount (exact)
tiny = 5.5e-7m         # Python exponent, Dec amount
far = 5.5e(8)km        # KS exponent forms: e(n), en7 (negative), ep8 (positive)
temp = 25°C            # also 25dC
area = 51.4m²          # also m2
price = $8.02          # currency prefix: $ € ¥ £ ₿
fee = 100USD           # currency suffix
ic50 = 0.0042±0.0006µM # Measure; the unit written once applies to both
```

* A liter is written `1.L`, with a dot (2026-10-30), as in KS, KD and KQ:
  in Ki `1L` is a Long, so the liter puts a dot between the number and the
  `L` (`2.5.L`, `1e3.L`). `ℓ` and `LT` are the other spellings; a liter
  prints as `ℓ`. CPython rejects `1.L` (`invalid decimal literal`), so
  nothing Python means changes, and `1..L` stays a range. A unit named
  on its own, with no number before it (`2500mL as L`, `.to('L')`,
  `Quantity(5, 'L')`), may be a plain `L` (2026-10-31): nothing there can
  make it a Long. The lexer still reads units after a number without it.
* Every literal's amount is an exact `Dec`, integers included, as in KS
  (Ki.Core's `Quantity.parse` default), so `0.1cm + 0.2cm == 0.3cm` and a
  literal means the same in Boa, KS, KD and RevDB. Boa's own `float` never
  appears inside a literal; `Quantity(5, "cm")` also takes the amount as a
  `Dec`.
* `-5cm` is unary minus applied to `5cm`.

## 3. Operators

| Expression | Result |
|---|---|
| `q + q`, `q - q` | same dimension, converted (Ki.Core); else `TypeError` |
| `q + n`, `n + q`, `q - n`, `n - q` | `n` is an amount in `q`'s unit (KS's rule, made symmetric so `sum()` works) |
| `q * n`, `n * q`, `q / n`, `q % n` | scale the amount |
| `q * q`, `q / q`, `q ⚭ q` | `UnitAlgebra` (`150mM * 1ℓ` is `150mmol`); same-dimension `/` is a plain number (`300mm / 1m` is `0.3`) |
| `-q`, `+q`, `abs(q)` | as for numbers |
| `q as cm`, `q.to("cm")` | conversion; `as` takes a unit symbol, `.to()` a str (for a target held in a variable) |
| `a ± b` | `Measure`; binds tighter than `*` and `/`, looser than unary minus; non-associative |
| `m + m`, `m * n`, ... | `Measure.combine` (first-order propagation) |

`n` is an `int`, `float`, `bool` or `Dec`. `//` and `**` on quantities are
not supported yet (`TypeError: unsupported operand type(s)`).

Precedence (low to high) adds two levels to Python's:
`comparison < as < range (..) < | ... < + - < * / // % ⚭ < ± < unary < **`.
`10cm + 4mm as mm` converts the sum.

## 4. Equality, hashing, order, truth

* `==` is by amount, as in KS: `10cm == 100mm`, `0°C == 273.15K`. Different
  dimensions, different currencies, or a quantity against a plain number:
  `False`, never an error.
* `hash()` agrees with `==`: the amount on the dimension's exact base scale
  (Ki.Core's own `BaseScale` rule), reduced to a fraction. A property test
  checks every registered unit pair.
* `<` etc. compare amounts within a dimension; across dimensions
  `TypeError` with Ki.Core's message. Measures compare only with measures.
* A quantity is falsy when its amount is zero.

## 5. Values and members

* `type(23cm)` is `<class 'Quantity'>`; `type(1±0.1)` is `<class 'Measure'>`.
  Both names are builtins under `KI_TYPES`, so `isinstance`, annotations
  (`dose: Quantity = 5mg`) and `when ... is Quantity` work.
* `Quantity("5cm")`, `Quantity(5, "cm")`, `Measure(value, uncertainty)`.
* `q.value` (`int`, `Dec` or `float`), `q.unit` (the symbol, a `str`, as in
  KS), `q.to(unit)`.
* `m.value`, `m.uncertainty`, `m.relative`, `m.unit`, `m.to(unit)`.
* `repr` round-trips under `KI_SYNTAX`: `23cm`, `2.5cm`, `$8.02`, `-$5`,
  `2.5ETH` (a currency whose prefix Boa does not read uses its suffix),
  `0.0042±0.0006µM`. No `:i`-style suffixes.
* Same-dimension division gives an `int` when whole (`1m / 1m` is `1`),
  else an exact `Dec` (`300mm / 1m` is `Dec('0.3')`), as in KS.
* Errors: unit mismatches are `TypeError` (as pint's `DimensionalityError`
  is); a malformed measure is `ValueError`.

## 6. Embedding API

* `BoaProgram.compile(src, capabilities)` (or `Interpreter.compile(src)`)
  parses once (chunks, pragmas applied in order at compile time);
  `exec(program)` / `execProgram(program)` run it any number of times, in
  any interpreter, under the capabilities it was compiled with. A syntax
  error anywhere surfaces at compile time, before anything runs, as with
  CPython running a file. `execProgram(src)` is unchanged: it still parses
  and runs one chunk at a time.
* `Boa.KEYWORDS` and `Boa.SOFT_KEYWORDS` are public, so hosts stop
  mirroring Boa's private lexer table.
* `Interop` passes Ki.Core values (`Quantity`, `Measure`, bag values)
  through unchanged in both directions.

## 7. Deferred

`//` and `**` on quantities; `.grid {}` and `.vec {}` literals; unit
objects as first-class values (`q.unit` is a `str` for now); the `as`
exclusions in `with`/`except`/`import`/`case`, which arrive with those
statements (phase C).
