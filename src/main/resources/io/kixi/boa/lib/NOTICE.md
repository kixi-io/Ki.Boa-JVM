# Boa's standard library modules written in Python

They run in Python's semantics (`# boa: python`), whatever the importing
script's pragmas, since most are CPython's own code.

Modules here run in Boa as its standard library (`import heapq`). Some are
Boa's own; others are CPython's pure-Python modules, used under the PSF
License Agreement (`LICENSE-PSF.txt`, Copyright (c) 2001 Python Software
Foundation; All Rights Reserved), as Dan decided on 2026-11-01.

| File | Origin | Changes |
|------|--------|---------|
| `itertools.boa` | Boa's own, after the equivalents in CPython's documentation | |
| `contextlib.boa` | Boa's own, following CPython's behavior | |
| `heapq.boa` | CPython 3.12.3 `Lib/heapq.py` | Two comment lines added at the top; no code changes. |
| `bisect.boa` | CPython 3.12.3 `Lib/bisect.py` | Two comment lines added at the top; no code changes. |
| `textwrap.boa` | CPython 3.12.3 `Lib/textwrap.py` | Two comment lines added at the top; no code changes. |
| `difflib.boa` | CPython 3.12.3 `Lib/difflib.py` | Two comment lines added at the top; no code changes. |
| `shlex.boa` | CPython 3.12.3 `Lib/shlex.py` | Two comment lines added at the top; no code changes. |
| `fnmatch.boa` | CPython 3.12.3 `Lib/fnmatch.py` | Two comment lines added at the top; no code changes. |
| `colorsys.boa` | CPython 3.12.3 `Lib/colorsys.py` | Two comment lines added at the top; no code changes. |
| `graphlib.boa` | CPython 3.12.3 `Lib/graphlib.py` | Two comment lines added at the top; no code changes. |
| `_collections_abc.boa` | CPython 3.12.3 `Lib/_collections_abc.py` | Adapted to Boa's classes; see its docstring and the CHANGELOG's collections section. |
| `collections/__init__.boa` | CPython 3.12.3 `Lib/collections/__init__.py` (`ChainMap`, `UserDict`, `UserList`, `UserString`) | The other types are Kotlin (`_collections`); positional-only `/` markers dropped. |
| `collections/abc.boa` | Boa's own: re-exports `_collections_abc` | |
| `string.boa` | CPython 3.12.3 `Lib/string.py` | Two comment lines added at the top; no code changes (`_string` is Kotlin). |
| `pprint.boa` | CPython 3.12.3 `Lib/pprint.py` | The `bytearray` dispatch entry is commented out, and `bytearray` and `complex` are left out of `_builtin_scalars`: Boa has neither type yet. |
| `numbers.boa` | CPython 3.12.3 `Lib/numbers.py` | `Complex.register(complex)` is commented out: Boa has no `complex` yet. |
| `fractions.boa` | CPython 3.12.3 `Lib/fractions.py` | Two comment lines added at the top; no code changes. |
| `decimal.boa`, `_pydecimal.boa` | CPython 3.12.3 `Lib/decimal.py`, `Lib/_pydecimal.py` | Two comment lines added at the top; no code changes. CPython uses its C `_decimal`; Boa runs the pure-Python one, whose error messages differ from the C module's. |
| `warnings.boa` | Boa's own, with CPython's API and filter rules | |
| `traceback.boa` | Boa's own: CPython's exception lines, no frame lines | |
| `logging.boa` | Boa's own, following CPython 3.12's `Lib/logging/__init__.py` closely (its class structure, formats and level logic), simplified | |

A module taken from CPython keeps its code as it is; where Boa needs a
change, the table says what changed and why.
