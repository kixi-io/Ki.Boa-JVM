# The `boa` command (Dec 2026)

- `boa script.boa a b` runs a script file again, as do `boa -c "2 ** 10 // 3"` and a program on
  stdin. Its class, `io.kixi.boa.Run`, had been missing since July. A file runs exactly as under
  `boar script.boa`: only what it prints is shown, `sys.argv` holds its arguments, and an uncaught
  error prints a traceback and exits 1. `-c` also prints the values of expressions. `RunSpec`.
- `examples/numbers.boa` and the scripts in `bench/` print their results with `print`.

# Host errors by name (Dec 2026)

- `BoaHostObject.errorType(kind)` gives the class of a host's own errors (those `hostError(kind,
  message)` raises), for the host to bind under that name: `interpreter["DeviceError"] =
  BoaHostObject.errorType("DeviceError")` lets a script write `except DeviceError as e:`. One class
  per kind, an `Exception` subclass, shared by every interpreter. `HostDataSpec`.

# Stopping a script (Dec 2026)

- A host stops a running script as Ctrl-C stops Python: it interrupts the script's thread
  (`Thread.interrupt()`), and the statement about to run raises `KeyboardInterrupt`. Before, only
  `time.sleep` noticed, so a loop that never slept could not be stopped. Every loop body and
  function body is statements, so any script is stopped at its next statement.
- The interrupt is delivered once, as CPython's is: the thread's flag is cleared when
  `KeyboardInterrupt` is raised (by a statement or by `time.sleep`, which used to leave it set), so
  a script that catches it can loop and sleep while it cleans up. A host that means it again
  interrupts again.
- `except Exception` does not catch it (`KeyboardInterrupt` is a `BaseException`); `finally`
  clauses run. `InterruptSpec`.
- Not covered: one expression that never ends by itself (`sum(x for x in range(10 ** 12))`) is
  not a statement boundary and runs on.
- Boa has no `threading` or `asyncio` yet: stopping needs neither.

# Tracebacks (Nov 2026)

- An uncaught error reports where it happened, as CPython 3.12 does: `Traceback (most recent call
  last):`, then each frame the error left, outermost first, with its file, line, function and
  source line, then the error. A cause or context comes first, chained with CPython's words; a
  frame repeated more than three times in a row is folded into `[Previous line repeated N more
  times]`. `boar file.boa` prints it; hosts get it from `BoaError.renderTraceback` (LabNexus's
  Scripts app shows it, naming files by their path in the scripts folder), and `BoaError.frames`
  lists the frames (`TraceEntry`).
- A syntax error in a file names its file, line and column, with the line and a caret, as CPython
  does. Whole programs check brackets as CPython does: `unmatched ')'`, `closing parenthesis ']'
  does not match opening parenthesis '('` (with `on line N` when it opened on another line), and
  `'(' was never closed` at the bracket left open. A block header without its colon says
  `expected ':'`.
- Scripts see the frames: `e.__traceback__` and `sys.exc_info()[2]` are traceback objects
  (`tb_lineno`, `tb_next`, `tb_frame.f_code.co_name` and `co_filename`); `traceback.format_exc`,
  `print_exc`, `format_exception`, `format_tb`, `print_tb`, `extract_tb`, `walk_tb`,
  `FrameSummary` and `StackSummary` show them, so `logging.exception` logs them too. A bare
  `raise` keeps the frames; `raise e` again adds the line it is raised from;
  `e.with_traceback(tb)` continues `tb`. `e.add_note(text)`, its notes printed after the
  exception. SyntaxError objects have `filename`, `lineno`, `offset` and `text` when Boa knows
  where the mistake is.
- Every statement carries its line (`Stmt.line`; `Stmt` is now a sealed class, the line outside
  its equality), set by the parser from the chunk's first line in its file.
- Replaces the "sys.stdout redirection, traceback, importlib" section's deviation: tracebacks
  have their frame lines now.
- Documented deviations: no `^^^^` markers under the failing part of a line; a lambda or a
  comprehension is not a frame of its own (its error shows at the line that called it);
  `traceback.extract_stack` and `format_stack` give nothing, since Boa keeps no live stack; the
  interactive REPL still prints only the error's last line, as the guide's transcripts show.
- Test: `TracebackSpec` (11 tests, CPython 3.12's output for the same files).

# The match statement (Nov 2026)

- Python's `match` statement (PEP 634), as CPython 3.12 runs it, in every mode, `# boa: python`
  included. Every pattern kind: literals (numbers, negative numbers, strings and bytes, adjacent
  literals joined; `None`, `True` and `False` matched with `is`, the rest with `==`), captures,
  the wildcard `_`, value patterns (`Color.RED`, `math.pi`: a dotted name, looked up each time the
  pattern is tried), groups, sequences (`[first, *rest]`, `(x, y)`, `case a, b:`), mappings
  (`{"well": w, **rest}`), classes (`Point(0, y=y)`), or-patterns (`|`), `as` patterns and guards
  (`if ...`, which may hold `:=`). The subject may be a tuple (`match x, y:`, `match *xs, last:`)
  or an assignment expression.
- CPython's semantics. The subject is evaluated once and the cases are tried in order; a pattern
  binds its names only when the whole of it matches, and they stay bound after the statement, also
  when the guard then fails; the names a pattern binds are local to the function, as an
  assignment's are. A sequence is a list, tuple, range or deque, or an instance of a class that
  derives from (or is registered with) `collections.abc.Sequence`, never a str or bytes; a
  mapping is a dict (`Counter`, `OrderedDict` and `defaultdict` too), a mappingproxy, or a
  `collections.abc.Mapping` class (`UserDict`, `ChainMap`). Keys are read with `get`, so a
  `defaultdict` gains no entry and a `Counter` gives no 0 for a missing key; `**rest` is a new
  dict. A class pattern checks `isinstance` (a metaclass's `__instancecheck__` and the
  `collections.abc` classes included), then reads every attribute before matching any; positional
  sub-patterns go through `__match_args__` (dataclasses and namedtuples set it), and `bool`,
  `bytes`, `dict`, `float`, `frozenset`, `int`, `list`, `set`, `str`, `tuple` and the classes
  deriving from them match the subject itself (`case int(n):`) unless they define
  `__match_args__`. A missing attribute fails the match; any other exception propagates. The
  subject's `__len__`, `__iter__`, `__getitem__`, `get`, `keys` and attributes are called exactly
  where CPython calls them. A `match` whose cases hold `yield` works in a generator.
- CPython's compile-time errors and messages: `wildcard makes remaining patterns unreachable`,
  `name capture 'x' makes remaining patterns unreachable`, `multiple assignments to name 'x' in
  pattern`, `alternative patterns bind different names`, `mapping pattern checks duplicate key
  ('a')` (`1`, `1.0` and `True` are one key), `attribute name repeated in class pattern: x`,
  `multiple starred names in sequence pattern`, `patterns may only match literals and attribute
  lookups` (f-strings), `imaginary number required in complex literal`, `positional patterns follow
  keyword patterns`, `cannot use '_' as a target`, `cannot assign to __debug__`; and the runtime
  ones: `TypeError: Point() accepts 0 positional sub-patterns (1 given)`, `Point.__match_args__
  must be a tuple (got list)`, `__match_args__ elements must be strings (got int)`, `Point() got
  multiple sub-patterns for attribute 'x'`, `called match pattern must be a class`, and
  `ValueError: mapping pattern checks duplicate key ('a')` for value patterns that turn out equal.
- `match` and `case` are soft keywords, as in CPython: `match = 3`, `match(x)`, `match[0]`,
  `match.x`, `match: int = 5` and `case = 1` keep working, and a statement may use them as names
  (`match match:` / `case case:`).
- Boa additions. In KI_SYNTAX a quantity literal is a literal pattern (`case 0mL:`, `case -2°C:`),
  matched with `==`, so `50mm` matches `case 5cm:`; in Python mode it is CPython's `invalid
  syntax`. In full Boa a name that a pattern binds keeps its declared annotation, as an
  assignment does (`n: int = 0` refuses `case str() as n:`); Python mode does not enforce it.
- Documented deviations: no complex literal patterns (`case 1+2j:`), since Boa has no complex
  numbers; a `yield` in a subject or a guard is refused, as anywhere inside an expression (Boa's
  generator rule); the IndentationError for a `match` or `case` without a block leaves out
  CPython's "on line N", as Boa's other block messages do.
- For hosts and Kotlin code: `Match`, `MatchCase` and the `Pattern` nodes (`MatchValue`,
  `MatchSingleton`, `MatchSequence`, `MatchStar`, `MatchMapping`, `MatchClass`, `MatchAs`,
  `MatchOr`) mirror CPython's AST; the parser makes CPython's compile-time checks, `Patterns`
  matches, and `Interpreter.matchBody` picks the case (shared with the generator runner).
- Tests: cross-check corpus `match_cases.txt` (52 cases, against CPython 3.12.3; the compile-time
  errors are compared message for message through `exec`, since CPython's REPL reports some of
  them as soon as the `case` line is entered), `MatchSpec`.

# sys.stdout redirection, traceback, importlib (Nov 2026)

- `print` writes through `sys.stdout` when a script replaces it; `contextlib.redirect_stdout` and
  `redirect_stderr`; `sys.__stdout__`, `sys.__stderr__`.
- `sys.exc_info()`, `sys.exception()`; `traceback` (`format_exc`, `print_exc`,
  `format_exception`, `format_exception_only`, `print_exception`) with CPython's exception lines and
  cause/context chaining.
- `importlib.import_module`, `__import__`.
- Documented deviation: tracebacks have no frame lines (`File "...", line N`), since Boa has no
  frames to show.
- Test: cross-check corpus `stdlib7_cases.txt`.

# decimal, fractions, string, pprint, logging, warnings (Nov 2026)

- `decimal` (CPython's pure-Python `_pydecimal`), `fractions`, `numbers`, `string` (with
  `Formatter` over a Kotlin `_string`) and `pprint`: CPython 3.12.3's modules (`lib/NOTICE.md` says
  what changed: `pprint` and `numbers` leave out `bytearray` and `complex`).
- `logging` (loggers, levels, `StreamHandler`, `FileHandler`, `NullHandler`, `%`/`{}`/`$`
  formatters, `basicConfig`, the module functions) and `warnings` (`warn`, filters,
  `catch_warnings(record=True)`): Boa's own, with CPython's API and rules. The warning categories
  (`UserWarning`, `DeprecationWarning`, ...) are builtins.
- `contextvars` (`ContextVar`, `Token`), `sys.hash_info`.
- Library modules run in Python's semantics (`# boa: python`), whatever the script's pragmas.
- `hash()` of numbers is CPython's (modulo 2**61 - 1): `hash(1.5) == hash(Decimal('1.5'))`, and
  dicts and sets use the same values.
- `__qualname__` of nested functions and classes is CPython's (`outer.<locals>.inner`); it was
  the bare name.
- Documented deviations: a warning's location is the script with line 0, and log records carry no
  line or function (Boa has no frames to inspect); `decimal`'s error messages are the pure-Python
  module's, which differ from CPython's C module.
- Tests: cross-check corpora `stdlib5_cases.txt`, `stdlib6_cases.txt`.

# os.walk, glob, shutil, tempfile (Nov 2026)

- `os.walk` (top-down with pruning through `dirnames`, or bottom-up), `os.scandir` (`DirEntry`,
  usable in `with`), `os.environ`, `os.getenv`, `os.replace`, `os.removedirs`, `os.cpu_count`,
  `os.getpid`, `os.urandom`, `os.devnull`, `os.fsencode`, `os.fsdecode`.
- `glob` (`glob`, `iglob`, recursive `**`, `root_dir`, `include_hidden`, `escape`), `shutil`
  (`copyfile`, `copy`, `copy2`, `copytree`, `rmtree`, `move`, `which`, `disk_usage`), `tempfile`
  (`gettempdir`, `mkdtemp`, `mkstemp`, `TemporaryDirectory`). All follow the host's working
  directory and file-access switch (`docs/BoaIO-design.md`).
- Documented deviations: directory listings from `scandir`, `walk` and `glob` come back sorted
  (CPython's order is the file system's); `os.environ` is a plain dict, and changing it does not
  change the environment of anything Boa starts; no `NamedTemporaryFile` yet.
- Test: cross-check corpus `files2_cases.txt`.

# difflib, shlex, fnmatch, colorsys, graphlib; os.path (Nov 2026)

- `difflib`, `shlex`, `fnmatch`, `colorsys` and `graphlib`: CPython 3.12.3's modules, unchanged
  (PSF License; `lib/NOTICE.md`).
- A builtin value's special methods read as attributes: `junk.__contains__`, `d.__getitem__`,
  `x.__eq__(y)`; the container protocol only on containers, as in CPython.
- `os.path`: `getmtime`, `getatime`, `getctime`, `islink`, `lexists`, `samefile`, `realpath`,
  `relpath`, `commonpath`, `commonprefix`, `normcase`, `splitdrive`, `splitroot`, `expandvars`,
  `curdir`, `pardir`, `pathsep` and the other constants; `posixpath` is `os.path`.
- Test: cross-check corpus `stdlib4_cases.txt`.

# Classes in full: metaclasses, descriptors, dataclasses, enum and abc (Nov 2026)

- Metaclasses, for real: `class Meta(type)` with `__new__`, `__init__`, `__call__`, `__prepare__`,
  properties and methods; `class C(Base, metaclass=Meta, tag='x')`, the most derived metaclass of
  the bases (CPython's "metaclass conflict" when there is none), and a function as `metaclass=`.
  A class made by a script's metaclass is an instance of it: `type(Color)` is `EnumType`, and
  `for c in Color`, `len(Color)`, `Color['RED']`, `Color.RED in Color`, `reversed(Color)`,
  `repr(Color)`, `Color(1)` and `Color.x = 1` ask the metaclass's `__iter__`, `__len__`,
  `__getitem__`, `__contains__`, `__reversed__`, `__repr__`, `__call__` and `__setattr__`;
  `isinstance` and `issubclass` ask its `__instancecheck__` and `__subclasscheck__`. `type`
  keeps its methods (`type.__new__`, `type.__call__`, `mro`, `__subclasses__`, ...) for
  `super()` to reach. An ordinary class has no metaclass of its own: `type(Person)` is still
  `<class 'type'>`, and it takes the same fast paths as before.
- `type(name, bases, namespace, **kwargs)`, with the bases' metaclass. Class attributes of the
  type itself: `__name__`, `__qualname__` (nested classes), `__bases__`, `__base__`, `__mro__`,
  `__doc__` (the docstring, else None), `__module__`, `__dict__` and `vars(cls)` (a read-only
  `mappingproxy`), `__subclasses__()`, `__annotations__`, `__abstractmethods__`.
- Making and calling a class run as in CPython: `__new__` (implicitly static), then `__init__`
  when `__new__` gave an instance of the class; `object.__new__` and `object.__init__` with
  CPython's checks and messages (`A() takes no arguments`, `object.__new__() takes exactly one
  argument (the type to instantiate)`); `__init_subclass__` (implicitly a class method) with the
  class keywords, `__set_name__` on each attribute that has it, `__class_getitem__`.
- Attribute access on instances: `__getattribute__`, `__setattr__` and `__delattr__` of your own,
  reaching `object.__setattr__(self, name, value)` and `super().__getattribute__(name)`; the
  descriptor protocol for your classes (`__get__`, `__set__`, `__delete__`; a data descriptor
  wins over the instance dict, a non-data one does not); `obj.__class__` (assignable between
  script classes); `obj.__dict__` and `vars(obj)` as the live dict (`obj.__dict__['x'] = 1` sets
  the attribute; `obj.__dict__ = {...}` replaces it); `__slots__` (only those names, no
  `__dict__`, CPython's conflict check). `property`, `staticmethod`, `classmethod` and
  `functools.cached_property` (now named by `__set_name__`) work as before; the three built-in
  descriptors answer `__isabstractmethod__`.
- `int`, `str` and `float` can be base classes: `class Level(int)`, `class Tag(str)`, an
  `IntEnum` member. An instance is its value to arithmetic, comparisons, hashing, truth,
  `int()`/`float()`/`str()`/`format()`/`%`, indexing, `len`, `in`, `str` methods (`tag.upper()`),
  `str.join`, `math` functions and `json`, and `isinstance(Level(3), int)` holds;
  `int.__new__(cls, 3)`, `super().__new__(cls, v)` and `int.__dict__` work.
- `dataclasses`, ported from CPython 3.12: `@dataclass` and `@dataclass(...)` with `init`,
  `repr`, `eq`, `order`, `unsafe_hash`, `frozen` (`FrozenInstanceError`), `match_args`,
  `kw_only`, `slots`; `field()` with `default`, `default_factory`, `init`, `repr`, `hash`,
  `compare`, `metadata`, `kw_only`; `KW_ONLY`, `InitVar`, `ClassVar`, `__post_init__`, fields
  inherited from dataclass bases, the generated `__doc__`, CPython's messages (mutable default,
  non-default argument after a default, frozen and non-frozen bases, ...); `fields`, `asdict`,
  `astuple`, `replace`, `is_dataclass`, `make_dataclass`. String annotations and `from
  __future__ import annotations` work. The methods are generated as source and run with `exec`,
  as CPython does, so their behavior and error messages are CPython's.
- `enum`, ported from CPython 3.12: `Enum`, `IntEnum`, `StrEnum`, `ReprEnum`, `Flag`, `IntFlag`
  (boundaries `STRICT`, `CONFORM`, `EJECT`, `KEEP`), `auto`, `unique`, `member`, `nonmember`,
  `property`, `EnumType` / `EnumMeta`, `show_flag_values`; aliases, `__members__`, lookup by
  value and by name, `_missing_`, `_ignore_`, `_order_`, `_generate_next_value_`, methods and
  properties on members, a custom `__new__` setting `_value_`, the functional API
  (`Enum('Animal', 'ANT BEE')`), Flag composition, iteration and inversion, and CPython's reprs
  and messages (`<Color.RED: 1>`, `3 is not a valid Color`, `cannot reassign member 'RED'`).
- `abc` (after CPython's `_py_abc`): `ABC`, `ABCMeta`, `abstractmethod` (with `property`,
  `classmethod`, `staticmethod`), `register` (virtual subclasses for `isinstance` and
  `issubclass`, usable as a decorator), `__subclasshook__`, `update_abstractmethods`,
  `get_cache_token`, and the deprecated `abstractclassmethod`, `abstractstaticmethod`,
  `abstractproperty`. Instantiating a class with abstract methods left is 3.12's TypeError
  (`Can't instantiate abstract class Shape without an implementation for abstract methods
  'area', 'perimeter'`), raised by `object.__new__` for any class with a non-empty
  `__abstractmethods__`.
- `types.MappingProxyType`, which `C.__dict__`, `vars(C)` and an enum's `__members__` are.
- Also: a class body's annotations are recorded in `__annotations__` and never enforced on the
  class attribute (`items: list = field(default_factory=list)`, a descriptor), as CPython does;
  `isinstance(list[int], type)` and the other typing forms are False (`typing.Any` stays a
  type); any value answers `__class__`; `copy.copy` and `copy.deepcopy` keep the value an
  `int`, `str`, `float` or tuple subclass instance stands for.
- With collections (merged): `tuple` joins the built-in bases (namedtuple's `TupleBase`), so
  `class Pair(tuple)` works and `Point.__bases__` holds `tuple` itself; a namedtuple's `__slots__
  = ()` now holds, so its fields and new attributes cannot be assigned (CPython's `can't set
  attribute`); `typing.NamedTuple` and `TypedDict` class statements take their keywords through
  the class keyword evaluation above, and `collections.abc` keeps its `virtual` checks beside
  metaclass hooks.
- For hosts and Kotlin code: `ClassMachinery` holds class creation, calls and attribute access;
  `BuiltinBases` the `int`, `str` and `float` bases; the evaluator's call hook passes keyword
  arguments (`BoaCall.callKw`); `BoaInstance.attrDict()` is the live `__dict__`.
- Documented deviations. A `__prepare__` namespace that is not a dict sees each binding of the
  class body through its `__setitem__`, and the body reads back what it then holds, rather than
  every name read going through its `__getitem__` (enum's `_EnumDict` is a mapping class of its
  own, not a dict subclass); a metaclass's `__getattribute__` is not consulted (its
  `__getattr__` is). Built-in types other than `int`, `str`, `float` and `type` still cannot be
  subclassed; a `str` subclass also has `__radd__` and `__rmul__`, which CPython's `str` does
  without, and built-in functions other than those above may refuse an `int` or `str` subclass
  instance. `object` and the built-in classes list no `__subclasses__()` (they are shared by
  every interpreter); assigning a class's `__name__` is not supported; slot names are not member
  descriptors in the class dict; `__class__` assignment does not compare layouts. `abc` holds
  registered classes strongly and caches no checks. `enum` provides no pickling, `verify`,
  `EnumCheck`, `global_enum` or `_simple_enum`, issues no DeprecationWarning for a class nested
  in an enum, and has no `__dir__` of its own. `dataclasses`: the generated `__init__` carries
  its annotations in `__annotations__` but not in its source, so Boa's annotation enforcement
  never applies to it; a string annotation is a `ClassVar` or `InitVar` when it names
  `ClassVar` / `typing.ClassVar` or `InitVar` / `dataclasses.InitVar` (CPython looks the name up
  in the class's module); `make_dataclass` sets `__module__` to `'__main__'` unless given one.
- Tests: cross-check corpora `classes_cases.txt` (44 cases), `abc_cases.txt` (10),
  `enum_cases.txt` (38), `dataclasses_cases.txt` (42), against CPython 3.12.3.

# collections, collections.abc, typing.NamedTuple and TypedDict (Nov 2026)

- `collections.Counter`: counting from an iterable, a mapping or keywords, missing keys count 0
  (and are not stored), `most_common` (CPython's order: by count, ties in insertion order),
  `elements`, `total`, counting `update` and `subtract`, `+ - | &` and unary `+` / `-` (only
  positive counts kept), their in-place forms, 3.10's equality (a missing element counts as
  zero) and inclusion comparisons (`<=`, `<`), `del c[missing]` without a KeyError, and the
  repr `Counter({'a': 5, 'b': 2})`. `Counter.fromkeys` raises CPython's NotImplementedError.
- `collections.defaultdict`: `default_factory` (readable and writable), `__missing__`, a factory
  that is any callable (called in the interpreter that made the dict), `defaultdict(list, {...},
  k=v)`, the repr `defaultdict(<class 'list'>, {...})`, `copy` and `|` keeping the type.
- `collections.OrderedDict`: `move_to_end(key, last=True)`, `popitem(last=True)`, equality that
  is order-sensitive between OrderedDicts and not with a dict, `odict_keys` / `odict_values` /
  `odict_items` views, `fromkeys`, `|` and `|=`, and 3.12's repr `OrderedDict({'a': 1})`.
- `Counter`, `defaultdict` and `OrderedDict` are dicts (Kotlin subclasses of `BoaDict`), so every
  dict method, operator and builtin takes them: `isinstance(c, dict)`, `issubclass(Counter,
  dict)`, `dict(c)`, `len`, `in`, `sorted(c.items())`, `json.dumps(c)`, `{**c}`; a Kotlin host gets
  a `BoaDict`. Each has its own name in messages (`'Counter'`, `'collections.OrderedDict'`).
- `collections.deque`: `maxlen` (a full deque drops from the other end), `append` / `appendleft` /
  `pop` / `popleft` / `extend` / `extendleft` / `rotate` / `insert` / `remove` / `index` / `count` /
  `reverse` / `clear` / `copy`, indexing (`d[0]`, `d[-1] = x`, `del d[i]`), iteration and
  `reversed` (changing the deque while iterating raises `RuntimeError: deque mutated during
  iteration`), comparisons with another deque, `+`, `*`, in-place `+=` (any iterable) and `*=`,
  `deque[int]`, and CPython's reprs and messages (`'collections.deque' object`).
- `collections.ChainMap` (`maps`, `new_child`, `parents`, writes to the first mapping, `|`), and
  `UserDict`, `UserList` and `UserString`, ported from CPython 3.12 into `lib/collections`. These
  are the way to write your own dict-, list- or str-like class, since Boa cannot subclass the
  built-in containers.
- `collections.namedtuple`: CPython 3.12's field validation and messages (`Field names cannot
  start with an underscore: '_b'`), `rename=`, `defaults=`, `module=`, `__new__` with Python's
  argument errors (`Point.__new__() missing 1 required positional argument: 'y'`), `_make`,
  `_replace`, `_asdict`, `_fields`, `_field_defaults`, `__match_args__`, a `_tuplegetter` per field
  (its `__doc__` replaceable), `Point.__new__.__defaults__`, and the repr `Point(x=1, y=2)`.
- The namedtuple design. A namedtuple's instances are tuples and its class is an ordinary class:
  the class derives from a class standing for `tuple` (`TupleBase`, written in Kotlin), and each
  instance is a `BoaInstance` that carries its tuple (`BoaInstance.payload`), on which that class's
  methods work. So an instance is a tuple to everything (`isinstance(p, tuple)`, indexing,
  slicing, unpacking, `==` and ordering with tuples, the same hash, `p + (3,)`, `'%s %s' % p`,
  `json.dumps` writes a list) and the class is subclassed as CPython's idiom does (`class
  Point(namedtuple('Point', 'x y')): ...`, with `__new__` overrides and `super().__new__(cls, ...)`).
  The alternative, a Kotlin `BoaTuple` subclass for instances, would have made them tuples to
  Kotlin code too, but not subclassable without teaching attribute lookup, `type()`, reprs and
  every special method about a second kind of instance. The cost of this choice: a namedtuple
  passed to Kotlin is a `BoaInstance`, and the few built-in paths that need a tuple's items take
  them through `Py.tupleItems`.
- `typing.NamedTuple`, as a function and as a class statement (fields with defaults, methods,
  subclassing the result), and `typing.TypedDict`, as a function and
  as a class statement, with `total=False`, `Required[...]`, `NotRequired[...]` and TypedDict
  bases; calling one makes a plain dict, and `__required_keys__`, `__optional_keys__`,
  `__annotations__` and `__total__` are CPython's. Both build their class through a new hook,
  `BoaTypeForm.buildsClass` / `buildClass`, which `Interpreter.makeClass` calls after the body runs
  (class keywords such as `total=False` are accepted only for such a base). `typing.Deque`,
  `DefaultDict`, `OrderedDict` and `Counter` are the `collections` types.
- `collections.abc`: `Hashable`, `Iterable`, `Iterator`, `Reversible`, `Generator`, `Sized`,
  `Container`, `Collection`, `Callable`, `Set`, `MutableSet`, `Mapping`, `MutableMapping`,
  `MappingView`, `KeysView`, `ItemsView`, `ValuesView`, `Sequence`, `MutableSequence`,
  `ByteString`, `Buffer` and the async ones, ported from CPython's `_collections_abc` into
  `lib/_collections_abc.boa`. Subclassing one gives its mixin methods (a `Mapping` that defines
  `__getitem__`, `__iter__` and `__len__` gets `get`, `keys`, `items`, `values`, `__contains__` and
  `__eq__`; a `Set` gets the set operators; a `MutableSequence` gets `append`, `extend`, `pop`,
  `remove`, `+=`). `isinstance` and `issubclass` answer as CPython's do: built-in types by what
  CPython registers, CPython's `__subclasshook__` for the one-method classes (`__iter__` makes a
  class `Iterable`, unless set to None), and `register()`. `Mapping[str, int]` is a generic alias
  and a base. typing's collection forms now share these checks (`Abcs`).
- A class's own `__new__` makes its instances, CPython's `type.__call__`: `__new__` gets the class
  and the arguments, and `__init__` runs only when it returns an instance of the class (a
  singleton, a cache, a namedtuple subclass with defaults); `object.__new__(cls)` is there for
  `super().__new__(cls)`.
- The mapping protocol: an object whose class has `keys()` (a `Mapping` subclass, `ChainMap`,
  `UserDict`) is a mapping to `dict(m)`, `d.update(m)`, `{**m}` and `f(**m)`, read by `keys()` and
  `__getitem__`, as CPython reads one.
- A standard library module written in Boa may be a package (`lib/<name>/__init__.boa`, so
  `collections.abc` imports), and Kotlin types implementing `PyObject` may define operators,
  in-place operators, unary operators, ordering and `reversed()` (`pyBinary`, `pyInPlace`,
  `pyUnary`, `pyRichCompare`, `pyReversed`) and their own name in messages (`tpName`).
- Fixed: a sequence repeated by a non-int names the right operand (`[1] * 'a'` is "non-int of
  type 'str'"), as CPython checks the left operand first.
- Documented deviations: `Counter`, `OrderedDict`, `defaultdict` and `deque` cannot be subclassed
  from Boa (`TypeError: inheriting from builtin type 'Counter' is not supported`; use `UserDict`,
  or a `collections.abc` base); a namedtuple class and the `collections.abc` classes print without their module
  (`<class 'Point'>`, as Boa's classes do), and `Point._make` reprs as a built-in method;
  `Counter.elements()` is an iterator named `itertools.chain` (`type(...).__name__` included), and
  the deque iterators' names carry their module; the multiset operators compare counts with 0, so
  quantities count with `update` but not with `+`; the `collections.abc` classes do not enforce
  abstract methods on instantiation; `typing.Mapping` and the other typing collection forms are
  not class bases (use `collections.abc`); `super()` in a `typing.NamedTuple` method reaches
  `tuple` (CPython 3.12 raises RuntimeError); a namedtuple's `__module__` is `__main__` unless
  `module=` says otherwise, and a class docstring is not its `__doc__` (Boa keeps no class
  docstrings yet); positional-only markers (`/`) were dropped from the ported
  `UserDict.__init__` and `MutableMapping.update`, since Boa's parser does not take them, so
  `UserDict(dict=...)` binds the parameter rather than a key.
- Tests: cross-check corpora `collections_cases.txt`, `namedtuple_cases.txt`,
  `collections_abc_cases.txt`; `CollectionsModuleSpec`.

# contextlib, types, hashlib, base64, uuid; positional-only parameters (Nov 2026)

- `contextlib`: `contextmanager`, `ContextDecorator`, `AbstractContextManager`, `suppress`,
  `closing`, `nullcontext`, `ExitStack`. Not yet: `redirect_stdout` and `redirect_stderr` (Boa's
  `print` writes to the host's output, not through `sys.stdout`).
- `types`: `SimpleNamespace`, and the type objects (`FunctionType`, `GeneratorType`, `ModuleType`,
  `NoneType`, `GenericAlias`, `UnionType`, ...).
- `hashlib` (`md5`, `sha1`, SHA-2, SHA-3, `new`; no BLAKE2 or SHAKE), `base64` (Base64, URL-safe,
  Base32, Base16, `encodebytes`; errors are `binascii.Error`), `uuid` (`UUID`, `uuid1`, `uuid3`,
  `uuid4`, `uuid5`, the `NAMESPACE_*` constants).
- Positional-only parameters, `def f(a, b, /, c)` (PEP 570), with CPython's errors.
- Test: cross-check corpus `stdlib3_cases.txt`.

# The rest of math (Nov 2026)

- `gamma`, `lgamma`, `erf`, `erfc`, `isqrt`, `cbrt`, `exp2`, `expm1`, `log1p`, `frexp`, `ldexp`,
  `modf`, `acosh`, `asinh`, `atanh`, `ulp`, `nextafter` (with `steps`), `remainder`, `dist`,
  `sumprod`; `hypot` is now correctly rounded.
- `gamma` and `lgamma` port CPython's own code and match it exactly; `asinh`, `acosh` and `atanh`
  follow fdlibm, as glibc does.
- Documented deviation: `erf`, `erfc` and `cbrt` come from the platform's C library in CPython, so
  their last digit varies by platform (glibc's `cbrt(27)` is `3.0000000000000004`). Boa's `erf`
  and `erfc` are correctly rounded and its `cbrt` is fdlibm's.
- A float's repr is the shortest that reads back, also for the smallest subnormals (`5e-324`).
- Test: cross-check corpus `math2_cases.txt`.

# copy, heapq, bisect, textwrap; number methods; methods read from types (Nov 2026)

- `copy.copy` and `copy.deepcopy` (lists, dicts, sets, tuples, instances of your classes, `__copy__`
  and `__deepcopy__(memo)`; shared and cyclic references stay shared).
- `heapq`, `bisect` and `textwrap` are CPython 3.12.3's own modules, unchanged, under the PSF
  License (Dan, 2026-11-01). `lib/NOTICE.md` records where each library module came from.
- `int` and `float` methods and attributes: `bit_length`, `bit_count`, `to_bytes`, `from_bytes`,
  `is_integer`, `as_integer_ratio`, `hex`, `fromhex`, `real`, `imag`, `numerator`, `denominator`.
- A builtin type's method read from the type: `str.upper`, `list.append`, `dict.get`
  (`map(str.upper, names)`, `sorted(words, key=str.lower)`), with CPython's messages when misused;
  `dict.fromkeys`.
- Builtin iterators have `__next__` and `__iter__`; builtin functions and methods have
  `__name__`, `__qualname__` and `__self__`.
- Test: cross-check corpus `stdlib2_cases.txt`.


# re, json and csv (Nov 2026)

- `re`: `compile`, `match`, `fullmatch`, `search`, `findall`, `finditer`, `sub`, `subn` (`\1`,
  `\g<1>`, `\g<name>` or a function), `split` (with `maxsplit` and captured separators), `escape`,
  `purge`, the flags (`re.I | re.M`, inline `(?i)`, scoped `(?i:...)`), `re.error`, `Pattern`
  (`pattern`, `flags`, `groups`, `groupindex`, `pos` / `endpos`) and `Match` (`group`, `groups`,
  `groupdict`, `start`, `end`, `span`, `m[1]`, `lastindex`, `lastgroup`, `expand`, ...), for str and
  bytes patterns. CPython's own parser is ported (`expr/ReParser.kt`), so a bad pattern raises
  `re.error` with CPython's message and position; the pattern is then written out for
  `java.util.regex` with Python's meaning (`\w`, `\d`, `\s`, `$`, `\Z`, `\b`, named groups,
  conditionals, case folding). Positions are code points, also in text with emoji, and empty
  matches advance as CPython's scanner does (`re.sub('x*', '-', 'abxd')` is `'-a-b--d-'`).
- `json`: `dumps`, `dump`, `loads`, `load` with `indent`, `sort_keys`, `separators`,
  `ensure_ascii`, `skipkeys`, `allow_nan`, `default`, `object_hook`, `object_pairs_hook`,
  `parse_float`, `parse_int`, `parse_constant`; `JSONEncoder` and `JSONDecoder` as classes a
  script subclasses (`def default(self, o)`, `cls=`); `JSONDecodeError` with CPython's message
  and position (`Expecting value: line 1 column 1 (char 0)`). Output is CPython's byte for byte.
  Quantities and `Dec` are not JSON types: CPython's `TypeError` unless `default` handles them
  (`parse_float=Dec` reads numbers exactly).
- `csv`: `reader`, `writer` (`writerow`, `writerows`), `DictReader`, `DictWriter` (`writeheader`),
  the dialects `excel`, `excel-tab` and `unix`, `register_dialect` and the rest of the registry,
  `delimiter`, `quotechar`, `escapechar`, `doublequote`, `skipinitialspace`, `lineterminator`,
  `strict`, every `QUOTE_*` constant, `field_size_limit` and `csv.Error`. CPython's reader state
  machine and writer quoting are ported, over files (`open(path, newline='')`), `io.StringIO` and
  any iterable of strings; rows end in `\r\n` by default.
- `re.error`, `json.JSONDecodeError`, `json.JSONEncoder`, `json.JSONDecoder` and `csv.Error` are
  shared by every interpreter, like the built-in exceptions (`Exceptions.moduleClass`), so they
  are immutable and their Kotlin methods bind as the built-ins' do (`super().__init__(...)`).
- Documented deviations. `re`: the flags are plain ints (`re.I | re.M` is `10`, not a
  `RegexFlag`); `re.Pattern` and `re.Match` print without their module; `groupindex` is a plain
  dict copy; a backreference inside a look-behind and repeat counts above 2147483647 raise
  `NotImplementedError` (java.util.regex cannot express them); a match that recurses past the
  JVM's stack (a long run of `(?:ab|cd)*`) raises `RecursionError`; a repeat whose body can match
  the empty string (`(?:a*?){2}`) may choose another valid match than CPython or keep what an
  empty pass captured; `lastindex` comes from group positions, so a group inside a look-behind
  can change it; the `DEBUG` flag prints nothing, and `Scanner` and `Pattern.scanner` are
  missing. `json`: a `cls=` with its own `__init__` is called without keyword arguments, so options
  other than the defaults are refused (`NotImplementedError`); exception constructors take
  positional arguments only; nesting past the JVM's stack raises `RecursionError`; bytes are
  decoded strictly (no `surrogatepass`); `iterencode` gives the text as one chunk. `csv`: the
  dialect registry and `field_size_limit` belong to each interpreter, not the process;
  `DictReader` and `DictWriter` cannot be subclassed; `DictWriter` lists unknown fields in the
  dict's order (CPython's set order varies by run); `Sniffer` is missing.
- Tests: cross-check corpora `re_cases.txt`, `re_random_cases.txt` (`harness/gen_re_random.py`),
  `json_cases.txt`, `csv_cases.txt`; `ReModuleSpec`, `JsonModuleSpec`, `CsvModuleSpec`.

# Special methods on your classes (Nov 2026)

- A class's special methods work as in CPython 3.12, looked up on the class along its MRO (never
  the instance dict, never `__getattr__`), inherited and overridable: a `Vector` adds, scales and
  compares, a `Plate` is indexed, iterated and asked `"B3" in plate`, samples sort by `__lt__`.
- Operators `+ - * / // % ** << >> & | ^ @` by `__add__` / `__radd__` and friends, with
  `NotImplemented` (a new builtin, type `NotImplementedType`): the left operand's method, then the
  right's reflected one when the types differ, a subclass's own reflected method first. Built-in
  operands meet instances in both orders (`2 * v`, `[0] * n` by `n.__index__`, `sum` from 0);
  `str % obj` formats. Unary `-`, `+`, `~` and `abs()`; `divmod()` by `__divmod__`.
- In-place `+=` and the rest: `__iadd__` first, then the binary protocol, then a list's in-place
  rules; the error names the augmented operator (`for +=:`).
- Comparisons `== != < <= > >=` by `__eq__` and friends, reflected (`a < b` asks `b.__gt__(a)`);
  `!=` inverts `__eq__`; `==` falls back to identity. The method's own result is the expression's
  value. `sorted`, `list.sort`, `min`, `max`, and lists and tuples of objects use them; a list or
  tuple comparison now names its operator (`'<=' not supported ...`) and treats NaN as CPython.
  `object` has `__eq__`, `__ne__`, the ordering methods and `__hash__`, for `super().__eq__(x)`
  and `__hash__ = object.__hash__`.
- Hashing by `__hash__`, with CPython's values (`hash()` reduces a big int as CPython does); a
  class that defines `__eq__` without `__hash__` gets `__hash__ = None` and is unhashable. Dicts
  and sets use `__hash__` and `__eq__`, and containers compare an element to itself as equal
  (`x in [x]`, `[x].count(x)`), asking the element's `__eq__` first, as CPython does.
- Truth by `__bool__`, then `__len__`; `len()` by `__len__` with CPython's checks.
- Containers: `__getitem__` (a slice arrives as a `slice` object), `__setitem__`, `__delitem__`
  (`Ops.delItem`, which `del` uses), `__contains__` (else a search by iteration), `__iter__` and
  `__next__` (with StopIteration and `next(x, default)`), the old protocol by `__getitem__`, and
  `__reversed__`. CPython's messages throughout (`iter() returned non-iterator of type 'list'`).
- Calls by `__call__` (keywords included; `callable()`); `__index__` wherever an int is needed
  (subscripts, `range`, `bin`, `hex`, `oct`, `chr`, repetition); `int()` by `__int__`, `float()`
  by `__float__`, `round()` by `__round__`.
- `__getattr__` answers when normal lookup fails, an AttributeError from a property's getter
  included; `hasattr` and `getattr(x, n, default)` now also catch a script's own AttributeError.
- `slice` keeps its bounds as given (`slice('A', 'C')`), as CPython does; the built-in sequences
  read them as ints when sliced, so `None[1.5:]` is "not subscriptable". Slices are hashable
  (3.12): `{}[1:2]` is a KeyError.
- Not done: `__getattribute__`, `__setattr__`, `__delattr__`, `__trunc__`, `__length_hint__`
  (`list(x)` does not ask `__len__` for a size), three-argument `pow` and the `math` functions
  with objects, and `x[1:2, 3]` (the parser takes one slice per subscript).
- Tests: cross-check corpus `dunders_cases.txt` (37 cases against CPython 3.12.3), `DundersSpec`.

# sys, time, datetime, random and statistics (Nov 2026)

- `sys`: `argv` (the host's `Interpreter.argv`, empty by default), `version` (`3.12.3 (Boa ...)`),
  `version_info` (3.12), `hexversion`, `implementation.name == 'boa'`, `platform`, `byteorder`,
  `maxsize`, `float_info`, `getrecursionlimit()`, `exit()` raising `SystemExit` with its `code`, and
  `stdout` / `stderr` whose `write` goes where `print` goes (`Interpreter.printOut`), so
  `print(x, file=sys.stderr)` reaches the host.
- `time`: `time`, `time_ns`, `perf_counter`, `monotonic` (and their `_ns` forms), `sleep` (a host that
  interrupts the thread gets `KeyboardInterrupt`), `gmtime`, `localtime`, `mktime`, `asctime`, `ctime`,
  `strftime`, `strptime`, `struct_time`, `timezone`, `altzone`, `daylight`, `tzname`. Local time is the
  JVM's default zone; `strftime` is glibc's in the C locale, flags included (`%-d`, `%_H`, `%^a`).
- `datetime` on `java.time`: `date`, `time`, `datetime`, `timedelta`, `timezone` (UTC and fixed offsets)
  with CPython's validation messages, reprs and `str()` forms, `timedelta` normalization (floats
  rounded half to even), arithmetic and comparison, hashing, `today` / `now` / `utcnow` /
  `fromtimestamp` / `fromordinal` / `fromisocalendar`, `isoformat` / `fromisoformat` (3.12's extended
  forms), `strftime` / `strptime`, `replace`, `astimezone`, `weekday` / `isoweekday` / `isocalendar`,
  `timetuple`, and `f"{when:%Y-%m-%d}"`.
- `random`: CPython's Mersenne Twister, seeding (ints by `init_by_array`, str and bytes by SHA-512,
  floats by their hash) and algorithms, so a seeded script draws CPython's numbers: `random`,
  `getrandbits`, `randrange`, `randint`, `choice`, `choices`, `shuffle`, `sample`, `uniform`,
  `triangular`, `gauss`, `normalvariate`, `lognormvariate`, `expovariate`, `vonmisesvariate`,
  `gammavariate`, `betavariate`, `paretovariate`, `weibullvariate`, `randbytes`, `getstate` /
  `setstate`, `Random(seed)` and `SystemRandom`. Each interpreter has its own module generator.
- `statistics`: `mean`, `fmean`, `geometric_mean`, `harmonic_mean`, `median` (`_low`, `_high`,
  `_grouped`), `mode`, `multimode`, `quantiles`, `variance`, `pvariance`, `stdev`, `pstdev`,
  `covariance`, `correlation` (linear and ranked), `linear_regression`, `StatisticsError`. Means and
  variances are summed exactly, as fractions, and the standard deviations take a correctly rounded
  square root, as in CPython; Ki's `Dec` plays the part of Python's `Decimal`.
- The distributions in `random` and `statistics.geometric_mean` use correctly rounded `exp`, `log`,
  `sin`, `cos`, `acos` and `pow` (`CorrectlyRounded`), the same on every JVM and processor. glibc's
  functions are correctly rounded in all but about 7 calls in 10,000, so a draw there can differ from
  CPython on Linux in its last digit, as CPython's own draws differ between Linux and macOS.
- Documented deviations: `sys.modules` and `sys.path` are not provided, and `sys.stderr` writes to the
  same sink as `stdout`; `tzinfo` cannot be subclassed (aware values use `timezone`'s fixed offsets);
  `abs()` and `divmod()` do not take a `timedelta`; `type(d).__name__` is `'datetime.date'`;
  `random.binomialvariate` and `statistics.NormalDist` are not provided; struct sequences
  (`sys.version_info`, `struct_time`) order only with the struct sequence on the left.
- For hosts, `Interpreter.argv`. Inside Boa, `Modules.registerFor` for a module that belongs to the
  interpreter importing it, and `PyObject.pyFormat` for a Kotlin type's `__format__`.
- Tests: cross-check corpora `sys_time_cases.txt`, `datetime_cases.txt`, `random_module_cases.txt`,
  `statistics_cases.txt`; `SysModuleSpec`, `TimeModuleSpec`, `DateTimeModuleSpec`, `RandomModuleSpec`,
  `StatisticsModuleSpec`.

# str methods and printf-style formatting (Nov 2026)

- Every public `str` method of CPython 3.12, with its results and error messages. New:
  `center`, `ljust`, `rjust`, `expandtabs`, `partition`, `rpartition`, `rsplit`, `rfind`,
  `rindex`, `removeprefix`, `removesuffix`, `casefold`, `swapcase`, `translate`,
  `str.maketrans` (also `''.maketrans`), `format`, `format_map`, `isalnum`, `isascii`,
  `isdecimal`, `isidentifier`, `islower`, `isnumeric`, `isprintable`, `istitle`, `isupper`.
  Widths, offsets and fill characters count code points, so emoji pad and split whole.
- Keyword arguments where CPython takes them: `split` and `rsplit` (`sep`, `maxsplit`),
  `splitlines(keepends=)`, `expandtabs(tabsize=)`; CPython's arity wording for every method.
- Exact Unicode: full case mappings (`'ß'.title()` is `'Ss'`), the final sigma, case folding,
  `title()` by cased characters (`"they're".title()` is `"They'Re"`), CPython's whitespace
  (`\x85`, `\xa0`) in `split()`, `strip()` and `isspace()`, every `splitlines` boundary.
  `isidentifier` uses ID_Start/ID_Continue, which differ from CPython's XID on 24 rare code
  points.
- `str.format` and `format_map` with CPython's field grammar: `{0.attr}`, `{0[key]}`, `!r !s !a`,
  nested specs `{:{width}.{prec}f}`, `{{ }}`, and its errors. One rendering path with
  `format()` and f-strings, a class's `__format__` included.
- The format mini-language in full: any fill character, `z`, `_` and `,` grouping (zeros grouped
  too), `n`, `c`, and floats correctly rounded on their exact value (`format(2.675, '.2f')` is
  `'2.67'`). `format(None, '>5')` and other specs on non-formatting types are now CPython's
  TypeError. A `Dec` keeps its decimal rounding; a quantity formats as its `str()`.
- printf-style `%` for str and bytes: `%d %i %u %o %x %X %e %E %f %F %g %G %c %r %s %a %%`
  (and `%b` for bytes), flags `- + space # 0`, `*` width and precision, `%(name)s` with a
  mapping, CPython's errors. `'%f' % dec` formats the exact decimal as `format()` does.
- Floats with one significant digit in the subnormal range (`5e-324`) keep Java's two digits
  (`4.9e-324`), as `repr` already did.
- Test: cross-check corpus `strmethods_cases.txt`, `StrMethodsSpec`.

# itertools, functools, operator, and missing builtins (Nov 2026)

- `itertools`, all of CPython 3.12's (`count`, `cycle`, `repeat`, `accumulate`, `batched`, `chain`,
  `compress`, `dropwhile`, `filterfalse`, `groupby`, `islice`, `pairwise`, `starmap`, `takewhile`,
  `tee`, `zip_longest`, `product`, `permutations`, `combinations`,
  `combinations_with_replacement`), written in Boa (`io/kixi/boa/lib/itertools.boa`). Arguments are
  checked at the call, as in CPython; the objects are generators, so their reprs differ.
- `functools`: `reduce`, `partial`, `wraps`, `update_wrapper`, `lru_cache` (CPython's keys, so
  `f(4)` and `f(4.0)` are separate entries; `cache_info`, `cache_clear`; binds as a method),
  `cache`, `cached_property`, `total_ordering`, `cmp_to_key`.
- `operator`: the operators as functions (through the same code as the operators, so quantities
  work), the in-place forms, `itemgetter`, `attrgetter` (dotted names), `methodcaller`.
- Builtins: `pow` (three-argument and modular inverse), `divmod`, `bin`, `hex`, `oct`, `slice`
  (with `indices`), `frozenset` (hashable; results follow the left operand), `vars`, `dir`,
  `globals`, `locals`, `eval`, `exec`, `exit`, `quit`; sets gain `isdisjoint` and the `_update`
  methods. `globals()` and `locals()` are snapshots; `dir()` of a builtin value lists its public
  methods only.
- `PyCallable` and `PyInstanceBinding` (`PyObject.kt`): Kotlin objects scripts call, and that bind
  when read through an instance.
- Tests: cross-check corpora `itertools_cases.txt`, `functools_cases.txt`, `builtins_cases.txt`.


# Type hints (Nov 2026)

- Typed Python runs as written: `list[int]`, `dict[str, float]`, `tuple[int, ...]`, `int | None`,
  `-> None`, string forward references (`Optional["Node"]`), `from __future__ import annotations`,
  and the `typing` module (`Optional`, `Union`, `List`, `Callable`, `Iterable`, `Literal`,
  `TypeVar`, `Generic`, `Protocol`, `NewType`, `cast`, ...). `__future__` is a module.
- Enforcement: an int satisfies `float` (PEP 484's numeric tower, Dan 2026-11-01; was refused);
  generics are checked by their container only; an undefined forward reference checks nothing.
- `__annotations__` on functions, classes and modules; `self.x: int = 0`; generic classes
  (`Stack[int]()`, `__parameters__`, `__class_getitem__`); `...` and `Ellipsis`; a class's
  namespace starts with `__module__`.
- Standard library modules may now be written in Boa (`io/kixi/boa/lib/<name>.boa`), loaded
  after the Kotlin ones.
- `harness/oracle.py` keeps `from __future__` imports in force within a REPL case, as CPython's
  console does.
- Design: `docs/BoaTyping-design.md`. Test: cross-check corpus `typing_cases.txt`.


# RevDB and KQ from Boa (Nov 2026)

- `db`, bound by the host (LabNexus): `db.kq(lang KQ { from c in compounds where c.mw < $limit select c.name })`,
  `db.insert("compounds", lang KD { compound name="aspirin" mw=180.16Da })`, `db.get`, `db.replace`,
  `db.delete`, `db.import_kd`, `db.create_collection`, `db.explain`, `db.collections()`, `db.count()`.
  A query built at run time is a string with keyword parameters: `db.kq(text, minimum=1)`.
- `lang KQ { ... }` and `lang KD { ... }` blocks (Ki syntax), as in KS: the language scans its own
  block; `$name` and `${expression}` are evaluated in the script and passed as values.
- KD tags through Python members (`t.name`, `t['mw']`, `t.children`, `t.child('well')`, ...), the same
  tag the host holds; `ki.kd` (`Tag`, `read`, `read_all`, `write`); `ki.io.read_kd` / `write_kd`.
- Query rows like `sqlite3.Row`: `row['name']`, `row[0]`, `row.name`, unpacking, `dict(row)`.
- `BoaHostObject` for objects a host gives scripts, with Python's argument binding.
- Design: `docs/BoaRevDB-design.md`.

# Decorators, del, slice assignment and := (Nov 2026)

- `@decorator` on `def` and `class` (any expression, PEP 614), applied bottom to top before the name
  is bound. `property` (with `getter`, `setter`, `deleter`), `staticmethod` and `classmethod`.
- Function attributes: `__name__`, `__qualname__`, `__doc__`, `__module__`, `__defaults__`,
  `__dict__`, and any a script sets (`wrapper.calls = 0`, `__wrapped__`).
- The `del` statement (names, items, slices, attributes, sequences of them); `xs[a:b] = items` and
  extended slice assignment; `:=` with PEP 572's comprehension scoping; `d[1, 2]` tuple subscripts;
  `@` as an operator token (`__matmul__` for classes).
- Tests: cross-check corpora `decorators_cases.txt`, `delete_cases.txt`, `walrus_cases.txt`.

# Generators (Nov 2026)

- `yield`, `yield from`, and the generator protocol (`send`, `throw`, `close`, `StopIteration.value`,
  PEP 479) with CPython 3.12's messages. A generator's body runs on an explicit stack of the blocks
  that can pause (`GeneratorRunner`), so `yield` works inside `for`, `while`, `if`, `try`/`except`/
  `finally`, `with` and `when`.
- Generator expressions, lazy, compiled to hidden generator functions as CPython compiles them:
  `sum(x * x for x in xs)`, `any(...)`, `next(x for x in it if ...)`.
- Documented deviation: `yield` is a statement or an assignment's whole value (`got = yield x`), not
  part of a larger expression; and a generator dropped while paused does not run its `finally`
  blocks (CPython closes it when its last reference goes).
- Test: cross-check corpus `generators_cases.txt`.

# Unpacking (Nov 2026)

- Tuple targets in `for` statements and comprehension clauses (`for i, x in enumerate(xs)`,
  `for k, v in d.items()`, nested and starred), starred assignment (`first, *rest = xs`), `*` in
  list, tuple and set displays and `**` in dict displays.
- Fix: names bound by a tuple target (`a, b = ...`) count as the function's locals.
- Test: cross-check corpus `unpacking_cases.txt`.

# Paths from a file's own folder (Oct 2026)

- `use ./plates/PlateMap`, `use ../shared/Plate`, `use ../../assays/protein_conc` (Ki
  syntax): a path from the file's own folder, with `/` between folders, `as`, sibling
  names, `*` and `**`. Crate files, modules and the script being run each count from their
  own folder; the host passes the script's file (`Interpreter.scriptPath`). `../` may not
  leave the import folder.
- A script's own folder is searched first for plain imports, as in Python (`import helpers`
  finds the `helpers.boa` beside it); crates never look there. Python's dots
  (`from ..shared import Plate`) count from a script's folder too, except in Python mode.
- Design: `docs/BoaCrates-design.md`, section 5.

# Your own modules, and crates (Oct 2026)

- `import helpers` imports `helpers.boa` as CPython imports a module: run once, with
  `__name__`, `__file__` and `__doc__`; packages with `__init__.boa`, namespace folders and
  relative imports too. The program being run is `__main__`. Boa looks in
  `Interpreter.importPath`, by default the working directory (RevNexus: the Boa scripts
  folder), after the built-in modules. `from m import *` honors `__all__`.
- Crates, Kotlin's packages in Boa: the `crate lab.assays` files of `lab/assays/` share one
  namespace, hold declarations only, keep their imports to themselves and may refer to
  each other in any order. `_names` are internal to the crate (enforced); `crate-info.boa`
  describes the crate; `crate_path("file.csv")` finds files shipped beside it. Loops
  between crates are refused.
- `use lab.assays.protein_conc` (Ki syntax): KS's spelling of an import, with Python's
  meaning; `use lab.**` gathers every crate below. `crate` and `use` are soft keywords.
- Design: `docs/BoaCrates-design.md`.

# The liter as 1.L (Oct 2026)

- `1.L`, `2.5.L`, `1e3.L`: a liter, as KS, KD and KQ now read it (Ki.Core's
  `Quantity.parse` reads the form). `L` after a number is a Long's suffix in Ki, so the
  liter puts a dot before the `L`; it prints as `ℓ`. `1.L.unit` is `'ℓ'`, and `1..L`
  stays a range. CPython rejects `1.L`, so Python code is unchanged.
- `2500mL as L`, `.to('L')`, `Quantity(5, 'L')`: a unit named on its own, with no number
  before it, may be a plain `L` (Ki.Core's `Unit.getStandaloneUnit`), as in KS, KQ and KDS
  schemas. After a number `L` is still no unit, so `1L` stays an error.

# A class's own __str__, __repr__ and __format__ (Oct 2026)

- `str()`, `print`, `repr()`, a container's repr, the REPL's echo, `format()`, f-strings
  and an uncaught exception's message use a class's own `__str__`, `__repr__` and
  `__format__`, found along the MRO as CPython finds them (`BaseException`'s own
  `__str__` before a mixin's). `object` and `BaseException` carry theirs as real
  methods, so `super().__str__()`, `object.__repr__(self)` and `hasattr(x, '__repr__')`
  work. CPython's TypeErrors for a method that returns something else, and for a format
  spec given to an object without `__format__`.
- A class keeps the call hook of the interpreter that defined it (`BoaClass.call`), so a
  host rendering a Boa object after the script ran gets the same text.
- Fix: `int()` and `float()` read bytes as the ASCII text they hold (`int(b'0512')`,
  `int(b'ff', 16)`, `float(b'0.5')`), with CPython's messages showing the bytes.
- Tests: cross-check corpus `dunders_cases.txt` (15 cases against CPython 3.12.3);
  `bytes_cases.txt` gains the `int()` and `float()` case.

# Strings and f-strings as in Python 3.12 (Oct 2026)

Python 3.12 is the specification; `strings_cases.txt` checks it against CPython 3.12.3.

- Triple-quoted strings, for every kind of literal; a backslash at the end of a line
  continues any literal. The REPL and the file runner keep a string, or an f-string
  field, open across lines (`Input.Scanner`, which `Input.LineInfo`, `Buffer` and
  `locatedChunks` now read through), and stop at once on text that runs off its line,
  as CPython's REPL does.
- Every prefix: `u`, `rf` and `fr` join `r`, `b`, `rb`, `br` and `f`, in either case.
- Adjacent literals are joined (`"a" "b"`, `"a" f"{x}"`, `b"a" b"b"`); bytes with str is
  CPython's `cannot mix bytes and nonbytes literals`.
- Escapes: `\N{name}` and octal `\ooo` (before, `\012` was a NUL followed by `12`);
  CPython's `(unicode error)` messages for a bad `\x`, `\u`, `\U` or `\N`. An
  unterminated literal's message is CPython's without its `(detected at line N)`,
  which Boa's error display gives (it said `detected at column`, with an offset).
- f-strings as in Python 3.12 (PEP 701): the lexer reads each field as code, so a field
  holds the f-string's own quotes, backslashes, `#` comments, line breaks and other
  f-strings (149 deep, as in CPython); format specs with fields (`{x:>{w}.{p}f}`, two
  levels); `!a`; CPython's message for every malformed field. New nodes `JoinedStr`
  and `FormatValue`: an f-string calls no name, so rebinding `str` or `format` no
  longer changes one.
- `ascii()`. `format(True, '>3')` formats a bool as the int it is (`'  1'`).
- A type bag literal in single quotes: the hint offers the bare form when the bag reads
  it (`.dna(ATG) or .dna("ATG")`), as KS writes a sequence.
- Changed for hosts: a `FSTRING` token's value is an `FStringTemplate` (text, and each
  field with its tokens), no longer the template's text; LabNexus's highlighter reads it.
- Tests: cross-check corpus `strings_cases.txt` (23 cases), `StringsSpec` (messages,
  chunking, REPL completeness, a fuzz of the lexer and the scanner).

# Type bag examples and printing (Oct 2026)

- `str` of a bag value (and so `print` and f-strings) is its own text, as KS shows
  it (`C6H12O6`, a sequence's letters); `repr` stays the literal that reads back.
  Changed: before, both were the literal.
- `str` of a `Dec` is the number (`1.50`), as Python's `str(Decimal('1.50'))` is;
  the repr is still `Dec('1.50')`. Changed: before, `str` was the repr.
- A bag literal written with single quotes (`.smiles('CCO')`) is a ValueError that
  shows it with the double quotes KD needs.
- LabNexus bundles Boa versions of the type bag examples (Sci1, Sci2, Math1, Bio1
  and the measures part of Measures-Vectors); its `BoaTypeBagExamplesTest` runs them.
- Tests: `TypeBagsSpec` (str and repr, the quote hint), `VariablesAndTypingSpec`
  (str of a Dec).

# I/O (phase E, Oct 2026)

Design: `docs/BoaIO-design.md`. Python 3.12 is the specification for all but `ki.io`.

- `bytes`: literals (`b''`, `rb''`), CPython's repr, indexing, slicing, `+`, `*`, `in`,
  ordering, hashing; `decode`, `hex`, `fromhex`, `find`, `split`, `strip`, `join`,
  `replace` and friends; `str.encode`. UTF-8, ASCII and Latin-1 with CPython's exact
  errors and `replace` / `ignore`; other encodings through Java charsets.
- `open()` and file objects: text (incremental decoding, universal newlines) and
  binary (`seek`, `tell`, `+`), iteration, `with`, CPython's errors and OSError
  semantics (`errno`, `[Errno 2] ...`, `OSError(2, 'x')` is a FileNotFoundError);
  `print(file=f)`; files left open are flushed when collected.
- `io.StringIO`, `io.BytesIO`, `io.UnsupportedOperation`; `pathlib.Path`; `os` and
  `os.path` (the common subset).
- `ki.io`: KS's `IO` in Python's spelling (`read`, `write`, `append`, `read_bytes`,
  `write_bytes`) and `lines()`, which closes its file when done.
- Hosts: `Interpreter.workingDirectory` and `Interpreter.fileAccess` (off: every file
  operation raises PermissionError).
- Fix: `repr` of a str escapes every non-printable character, as CPython does.
- Tests: cross-check corpora `bytes_cases.txt` (38) and `io_cases.txt` (48, each case
  in its own directory), `IOSpec` (10); suite 599 passing.

# Type bags (phase D, Oct 2026)

Design: `docs/BoaTypeBags-design.md` (Ki type bags TB6). Bag literals are a
SyntaxError in CPython 3.12.3 wherever Boa reads one, and are gated by `ki_syntax`.

- Literals: `.dna("ATG")`, `.el(Na)`, read by their bag when evaluated, as in KS;
  they print as themselves.
- Members: `s.gc`, `s.slice(1, 4)`, including members other bags add; `len()`,
  `in` and truth through a type's `length` and `contains`; ordering by sort key;
  `==` and `hash` the Kotlin class's; `type(s)` is the bag type.
- `import ki.bio`, `from ki.bio import revcomp, DNA`: functions, constants and
  types; `DNA("ATG")` reads text; importing activates the bag.
- Bag exceptions become ValueError, TypeError, IndexError or RuntimeError with
  the bag's message.
- Tests: `TypeBagsSpec` (16) against a sample bag in Boa's tests, plus a bag
  discovered from its manifest; suite 587 passing.

# Foundations: exceptions, with, imports (phase C, Oct 2026)

Design: `docs/BoaFoundations-design.md`. All Python, so CPython 3.12.3 is the
specification; every message is oracle-pinned.

## Exceptions as objects
- The built-in exceptions are classes in CPython's hierarchy (`expr/Exceptions.kt`);
  user exceptions subclass them. `e.args`, `str(e)`, `repr(e)`, `__cause__`,
  `__context__`, `__suppress_context__`.
- Interpreter errors (`1 / 0`, unit mismatches, math domain errors) are caught by
  their class; the exception object is created only when a handler needs it.
- Uncaught exceptions render as before; hosts still catch `BoaError` (`kind` is
  the class name).

## Statements
- `try` / `except` / `else` / `finally`, `raise` (bare, `from`), `with` (user
  `__enter__`/`__exit__` and native `BoaContextManager`s, parenthesized items),
  `assert`. `as` in `with` and `except` headers binds a name; inside brackets it
  still converts units.
- `import` / `from ... import` over built-in modules: `math` (CPython 3.12's),
  and host modules via `Modules.register("lab.tools") { ... }`, one module
  object per interpreter.
- `super()` (zero-argument in methods, and `super(C, obj)`), `issubclass`,
  `type.__name__`, `module.__name__`.

## Fixes
- `sum()` follows CPython 3.12 (Neumaier-compensated floats): `sum([0.1] * 10)`
  is `1.0`.
- `delattr` on `object` (and now the built-in exception classes) uses CPython's
  `cannot set ... attribute of immutable type` wording.

## Tests
- Cross-check corpus `foundations_cases.txt` (92 cases, CPython-generated) and
  `FoundationsSpec` (16 tests); suite 571 passing.

# Units of measure & embedding API (phase A, Oct 2026)

Design: `docs/BoaUnits-design.md`. Every new form is a SyntaxError in CPython
3.12.3 and is gated by `ki_syntax`, so valid Python means what it always did.

## Units of measure (Ki.Core quantities and measures)
- Literals: `23cm`, `2.5mg` (exact Dec amounts), `5.5e-7m` and KS's `5.5e(8)km` /
  `5.5en7m` / `5.5ep8km`, `25°C`, `51.4m²`, currencies `$8.02` `€` `¥` `£` `₿` and
  `100USD`. KS's `Ξ` prefix is not read (`Ξ2` is a Python identifier); write `2.5ETH`.
- Measures: `0.0042±0.0006µM`, `mean ± sd`; `±` binds tighter than `*`.
- Conversion: `q as cm` (as in KS, a unit symbol) and `q.to("cm")`; `⚭` as in KS.
- Arithmetic through Ki.Core (`UnitAlgebra`: `150mM * 1ℓ` is `150mmol`); a plain
  number on either side of `+`/`-` is an amount in the quantity's unit, so
  `sum()` works over quantities.
- `==` by amount (`10cm == 100mm`) with a hash that agrees, checked across every
  registered unit pair; ordering within a dimension; unit mismatches are
  TypeErrors naming both units.
- `Quantity` and `Measure` builtins (`ki_types`): constructors, `isinstance`,
  annotations, `when ... is Quantity`; `.value`, `.unit`, `.to()`; `abs()`.
- `as` is now a hard keyword in every mode, as in Python.

## Embedding API
- `BoaProgram.compile(src)` / `Interpreter.compile(src)` parse once;
  `execProgram(program)` / `exec(program, echo)` run it in any interpreter.
- `Boa.KEYWORDS` and `Boa.SOFT_KEYWORDS` for hosts that validate names.
- Ki.Core values cross the Kotlin seam unchanged (`Interop`).

## Tests
- `QuantitySpec`, `QuantityHashSpec`, `EmbeddingSpec` (49 tests); suite 554 passing.

# Types, Variables & Capabilities milestone
 
## New / rewritten source (src/main/kotlin)
- `expr/Token.kt`, `expr/Lexer.kt` — strings (with escapes), identifiers, keywords,
  `#` comments (string-safe), comparison/bitwise/augmented-assignment operators.
- `expr/Node.kt`, `expr/Parser.kt` — statements (`=`, `x: T = v`, `+=` family, `;`),
  full Python precedence: ternary, or/and/not, chained comparisons, `in`/`is`,
  bitwise/shift, collections, subscripts, slices, calls.
- `expr/Values.kt` — CPython value semantics (`Py`): truthiness, cross-type numeric
  equality & hashing (`1 == 1.0 == True`), ordering, `repr`/`str`; `BoaTuple`,
  `BoaDict`, `BoaSet` with Python key semantics + Kotlin views.
- `expr/Ops.kt` — operator dispatch across all core types with CPython 3.12
  error messages; slicing engine; Ki `Dec` arithmetic (Python `decimal` rules).
- `expr/Builtins.kt` — type objects (`int float bool str list tuple dict set type`,
  Ki `Dec`) + `len repr abs round min max sum print isinstance hash`.
- `expr/BoaError.kt` — `NameError TypeError ValueError IndexError KeyError OverflowError` added.
- `Capabilities.kt` — `# boa: python|full|<features>` pragma; gates Boa extensions.
- `Interpreter.kt` — persistent environment, enforced annotations (full mode),
  Kotlin embedding API (`boa["x"] = 3`, `getKotlin`, `evalExpr`).
- `Interop.kt` — deep Kotlin↔Boa conversions (Int→int, Pair→tuple, Map→dict, …).
- `expr/Evaluator.kt` — rewritten for the full AST; original static API preserved.
- `Run.kt`, `tools/Repl.kt` — persistent session, pragmas, `:mode` REPL command.
- `expr/Num.kt`, `Boa.kt`, `build.gradle.kts` — unchanged (no new dependencies).
## Tests (src/test)
- `CPythonCrossCheckSpec` replays 1,000+ lines whose expected output was
  generated by CPython 3.12 (resources under `src/test/resources/crosscheck/`,
  regenerable with `harness/oracle.py`). Zero mismatches; the one known,
  intentional divergence (complex results → NotImplementedError) is excluded.
- `CoreTypesSpec`, `VariablesAndTypingSpec`, `CapabilitiesSpec` — curated
  behaviors, the full error surface, enforcement, pragma gating, Kotlin interop.
## Known deferrals (flagged for discussion)
complex, bytes/bytearray, frozenset, range(), attribute access/methods,
f-strings & `%` formatting, comprehensions, tuple-unpacking targets, `del`,
slice assignment. Boa sets iterate in insertion order (deterministic) rather
than CPython's hash order.

## lazy iterators (map, filter, zip with strict=, enumerate, reversed, iter, next) and keyword-argument support across the builtins, all CPython 3.12-verified; plus the CrossCheckDiagnostics tool. 