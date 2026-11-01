# Type hints in Boa

Status: built (Nov 2026). Decisions by Dan, 2026-11-01. Code: `expr/Typing.kt`,
annotations in `Interpreter.kt` (`makeFunction`, `AnnAssign`, `Environment.assignAnnotated`).

Typed Python is ordinary Python now, so it has to run in Boa as written: `def mean(xs:
list[float]) -> float`, `level: int | None = None`, `Optional["Node"]`, `from __future__ import
annotations`, `class Stack(Generic[T])`. Before this, `list[int]` was "not subscriptable", `int |
None` was an unsupported `|`, `-> None` and string annotations were "not types", `...` was a
syntax error, and `float` refused an int.

## 1. Decisions

1. **An enforced `float` accepts an int** (and a bool), PEP 484's numeric tower: `def scale(c:
   float, factor: float = 10)` runs. The value is not converted (`x: float = 1` keeps the int 1)
   and `isinstance(1, float)` stays False. Replaces the C1 rule that `float` was isinstance.
2. **Generics are checked by their container only**: `xs: list[float]` accepts any list, as cheap
   as `xs: list`; elements are not checked. So enforcement never refuses what a type checker
   accepts, and never costs O(n).

## 2. What works

* `list[int]`, `dict[str, float]`, `tuple[int, ...]`, `type[C]`, `set[str]` (`types.GenericAlias`,
  CPython's reprs); calling one constructs the container (`list[int]([1, 2])`).
* `int | None`, `str | Path` (`types.UnionType`), flattened and deduplicated; `isinstance(x, int |
  str)`. `isinstance(x, list[int])` raises CPython's TypeError.
* `typing`: `Any`, `Optional`, `Union`, `List`/`Dict`/`Set`/`Tuple`/`Type`, `Callable`,
  `Iterable`, `Iterator`, `Generator`, `Sequence`, `Mapping` and the other collection ABCs
  (structural checks), `Literal`, `Final`, `ClassVar`, `Annotated`, `TypeVar` (bound,
  constraints), `Generic`, `Protocol`, `NewType`, `cast`, `overload`/`final`/`runtime_checkable`
  (identity), `get_args`, `get_origin`, `NoReturn`, `Never`, `Self`, `TYPE_CHECKING` (False).
* Generic classes: `class Stack(Generic[T])` gets `__parameters__`, and `Stack[int]()` works;
  `__class_getitem__` is honored.
* String annotations are forward references, looked up the first time a value is checked (by
  then `class Node` exists). A name that is not defined checks nothing and is looked up again
  next time, so `if TYPE_CHECKING:` imports work.
* `from __future__ import annotations` (PEP 563): annotations are kept as their source text, never
  evaluated unless enforcement needs them; `__future__` has CPython's feature objects.
* `__annotations__` on functions, classes and modules, as CPython records them; `self.x: int = 0`
  and `grid[0]: str = ""` assign (attributes are not enforced). A local variable's annotation
  is not evaluated when enforcement is off (PEP 526).
* A class body's annotations are recorded in `__annotations__` and not enforced: they describe
  the instances' attributes (a dataclass's fields), so `items: list = field(default_factory=list)`
  and a descriptor as the class attribute are fine, as in CPython.
* `-> None` checks NoneType. A stub body (`...`, after an optional docstring) is not
  return-checked: `def area(self) -> float: ...` is a protocol's or an abstract method's.
* `...` and `Ellipsis`.

## 3. Enforcement, in short

What an annotation checks with: `Typing.annotationType`. None is NoneType, `float` is
`FLOAT_ANNOTATION`, a string is a bound forward reference, a typing form gives its
`annotationView` (a union's members converted, `Final[int]` and `Annotated[float, ...]` their inner
type, a TypeVar its bound or constraints or nothing, `Literal` its values).

## 4. Limits

* `NamedTuple`, `TypedDict` and `collections.abc` arrive with collections and dataclasses.
* `typing.get_type_hints` is not there yet; `__annotations__` is.
* Class reprs stay Boa's (`<class 'Point'>`), while a generic alias of a user class reads
  `__main__.Stack[int]`, as CPython's does.
