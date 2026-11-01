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
  (checked as `collections.abc`'s classes of the same names are, section 5), `Literal`, `Final`, `ClassVar`, `Annotated`, `TypeVar` (bound,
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

* `typing.Mapping` and the other collection forms are not class bases (`class M(typing.Mapping)`
  is refused); `collections.abc.Mapping` is, with its mixin methods.
* `typing.get_type_hints` is not there yet; `__annotations__` is.
* Class reprs stay Boa's (`<class 'Point'>`), while a generic alias of a user class reads
  `__main__.Stack[int]`, as CPython's does.

## 5. NamedTuple, TypedDict and the collection ABCs (Nov 2026)

* `typing.NamedTuple`, as a function (`NamedTuple('Reading', [('well', str), ('od', float)])`)
  and as a class statement with defaults and methods. The class is a namedtuple class
  (`collections.namedtuple`, built in Kotlin by `NamedTuples.make`): its instances are tuples, it
  has `__annotations__`, and a script may subclass it.
* `typing.TypedDict`, as a function and as a class statement, with `total=False`, `Required[...]`,
  `NotRequired[...]` and TypedDict bases; `__annotations__`, `__required_keys__`,
  `__optional_keys__` and `__total__` are CPython's. Calling one makes a plain dict; `isinstance`
  and `issubclass` refuse it, as CPython does; as an enforced annotation it checks for a dict.
* Both build the class themselves, as CPython's metaclasses for them do: a base that is a
  `BoaTypeForm` with `buildsClass` gets the class's name, its bases as written, the namespace its
  body left and its keywords (`BoaTypeForm.buildClass`), and `Interpreter.makeClass` binds what it
  returns. Class keywords are accepted only when such a base is present.
* The collection ABCs of `typing` and `collections.abc` answer from one table (`Abcs`, in
  `expr/CollectionsAbc.kt`): the built-in types CPython registers (`list` is a `MutableSequence`,
  `dict` a `MutableMapping`), CPython's `__subclasshook__` for the one-method ABCs (a class with
  `__iter__` is `Iterable` unless a class on its MRO sets it to None), and `register()`.
  `isinstance((1, []), typing.Hashable)` is now True, as in CPython (the type is hashable), and a
  class with only `__getitem__` is no longer `Iterable`.

