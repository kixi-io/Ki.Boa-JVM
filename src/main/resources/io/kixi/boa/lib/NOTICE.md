# Boa's standard library modules written in Python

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

A module taken from CPython keeps its code as it is; where Boa needs a
change, the table says what changed and why.
