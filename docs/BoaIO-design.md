# Boa I/O: Design v1.0 (phase E)

**Status:** implemented (the MVP agreed in Oct 2026). **Scope:** binary data
and files the way Python 3.12 does them (`bytes`, `open()`, file objects,
`io.StringIO` / `BytesIO`, `pathlib`, the common `os` / `os.path`), plus
`ki.io`, KS's `IO` in Python's spelling, and a host switch that turns file
access off. **Rule:** everything but `ki.io` is Python, so CPython 3.12.3
is the specification. Two cross-check corpora hold Boa to it byte for byte:
`bytes_cases.txt` (38 cases) and `io_cases.txt` (48 cases, each run in its
own empty directory on both sides). `IOSpec` covers the rest.

---

## 1. `bytes` and text encodings

* Literals `b'...'`, `rb'...'` / `br'...'` (ASCII only; `\xhh`, octal and
  the single-letter escapes); CPython's repr (`b"it's"`, `b'\x00\xff'`);
  indexing to ints, slicing, `+`, `*`, `in` (an int or a subsequence),
  ordering, hashing, iteration; `bytes()` from nothing, a count, a str
  with its encoding, bytes, or an iterable of ints.
* Methods: `decode`, `hex`, `bytes.fromhex`, `find`, `index`, `count`,
  `startswith`, `endswith`, `split`, `strip` / `lstrip` / `rstrip`,
  `join`, `replace`, `upper`, `lower`; `str.encode`.
* Codecs (`expr/Codecs.kt`): UTF-8, ASCII and Latin-1 are Boa's own, with
  CPython's exact errors (`'utf-8' codec can't decode bytes in position
  0-1: unexpected end of data`), its maximal-subpart rule for
  `errors='replace'`, and `ignore`. Every other encoding is a Java
  charset (`utf-16` writes CPython's little-endian BOM), with CPython's
  message shape. Unknown encodings are `LookupError`; an unknown error
  handler is looked up only when an error needs it, as in CPython.
* `UnicodeDecodeError` / `UnicodeEncodeError` carry CPython's message as
  their one argument; `encoding`, `start`, `end` and `reason` are
  attributes (CPython's `args` has five fields).
* Found on the way: `repr` of a str now escapes every character
  `str.isprintable()` rejects (`'\x82'`, `'\xa0'`, `'​'`), as
  CPython does; Boa used to escape only C0 controls.

## 2. Files

* `open(file, mode='r', buffering=-1, encoding=None, errors=None,
  newline=None, closefd=True, opener=None)` with CPython's validation and
  messages (`invalid mode`, `must have exactly one of
  create/read/write/append mode`, `binary mode doesn't take an encoding
  argument`, ...). `file` is a str or a `pathlib.Path`; modes `r`, `w`,
  `a`, `x`, with `b`/`t`, and `+` in binary.
* Text files are `TextIOWrapper`s, decoded incrementally with the codecs
  above (a character split across the reader's 64 KiB chunks decodes
  correctly). Newlines are CPython's: universal on read when `newline`
  is None, untranslated with `''`, and `\n` written as the platform's line
  separator. The default encoding is UTF-8 everywhere (CPython uses the
  locale's, which is UTF-8 on macOS and Linux; Python 3.15 makes UTF-8
  the default everywhere).
* Binary files are `BufferedReader`, `BufferedWriter` or `BufferedRandom`,
  with `seek` (all three `whence`) and `tell`.
* `read`, `readline`, `readlines`, `write` (returning the count),
  `writelines`, iteration and `next(f)`, `close` (idempotent), `closed`,
  `name`, `mode`, `encoding`, `flush`, `readable`, `writable`, `with`.
  `print(..., file=f)` writes through `f.write`, so any object with a
  `write` method works.
* CPython's errors: `FileNotFoundError: [Errno 2] No such file or
  directory: 'x'`, `FileExistsError` (17), `IsADirectoryError` (21),
  `PermissionError` (13), `io.UnsupportedOperation: not readable`, and
  `ValueError: I/O operation on closed file.`
* A file left open is flushed and closed when it is garbage collected, as
  CPython closes one at deallocation (`java.lang.ref.Cleaner`).
* OSError is CPython's: `errno`, `strerror` and `filename` attributes, the
  `[Errno 2] ...: 'x'` string, `args` of two, and `OSError(2, 'x')`
  constructing the `FileNotFoundError` its errno names.

## 3. `io`, `pathlib`, `os`

* `io.StringIO` (positions in code points, overwrite-at-position writes,
  `getvalue`, `seek`, `tell`, `truncate`) and `io.BytesIO`;
  `io.UnsupportedOperation` (an OSError and a ValueError); `io.open`.
* `pathlib.Path` is a `PosixPath` or `WindowsPath` as the host is.
  Pure: `/` (either side), `name`, `stem`, `suffix`, `suffixes`, `parent`,
  `parents`, `parts`, `anchor`, `joinpath`, `with_name`, `with_stem`,
  `with_suffix`, `relative_to`, `match`, `is_absolute`, `as_posix`,
  equality, ordering, hashing, CPython's normalization of `//` and `.`.
  Filesystem: `exists`, `is_file`, `is_dir`, `stat` (`st_size`,
  `st_mtime`), `iterdir`, `glob`, `rglob`, `mkdir`, `rmdir`, `unlink`,
  `touch`, `rename`, `replace`, `open`, `read_text`, `write_text`,
  `read_bytes`, `write_bytes`, `absolute`, `resolve`, `expanduser`,
  `Path.cwd()`, `Path.home()`.
* `os`: `getcwd`, `chdir`, `listdir`, `mkdir`, `makedirs`, `remove`,
  `unlink`, `rmdir`, `rename`, `stat`, `fspath`, `sep`, `linesep`, `name`;
  `os.path`: `join`, `split`, `splitext`, `basename`, `dirname`, `isabs`,
  `normpath`, `abspath`, `expanduser`, `exists`, `isfile`, `isdir`,
  `getsize` (posixpath's rules on macOS and Linux).

## 4. `ki.io`

KS's `IO` (Ki.KS-JVM `NativeTypeRegistry`) in Python's spelling: the
one-call file operations Kotlin and Swift have (`File.readText()`,
`String(contentsOf:)`). Text is UTF-8 unless an encoding is given and is
read and written exactly, with no newline translation; the content comes
first and the target second, as in KS (and as in `json.dump(obj, fp)`).

| `ki.io` | KS |
|---|---|
| `read(source, encoding='utf-8')` | `IO.read(source, encoding)` |
| `read_bytes(source)` | `IO.readBytes(source)` |
| `write(text, target, encoding='utf-8')` | `IO.write(text, target, encoding)` |
| `append(text, target, encoding='utf-8')` | (new) |
| `write_bytes(data, target)` | `IO.writeBytes(data, target)` |
| `lines(source, encoding='utf-8')` | (new: Kotlin's `useLines`) |

`lines` yields each line without its ending, lazily, and closes the file
when the last line is read, so `for line in lines('run.fastq'):` needs no
`with`. A source or target is a str path or a `pathlib.Path`.
`readKD` / `writeKD` wait for a Boa model of KD's `Tag` (with RevDB and KQ
in 1.1).

## 5. The host's switches

* `Interpreter.workingDirectory`: where relative paths resolve, what
  `os.getcwd()` and `Path.cwd()` return; `os.chdir` changes it for that
  interpreter only. It defaults to the JVM's working directory.
* `Interpreter.fileAccess`: false makes every file operation (`open`,
  `pathlib`'s filesystem methods, `os`, `os.path`'s file queries,
  `ki.io`) raise `PermissionError: file access is off in this
  interpreter`. Pure path arithmetic and `io.StringIO` / `BytesIO` still
  work. RevGrid turns it off for formulas and linked scripts, because a
  grid evaluates when it is opened (the Boa counterpart of KS's
  `hostLang = false` there).
* Both live in the interpreter's `IOContext`, which every execution entry
  point installs for the code it runs.

## 6. Deferred

`bytearray` and `memoryview`; text files opened for both reading and
writing (`'r+'`, `'w+'`; binary `'+'` works); `tell()` and `seek()` other
than `seek(0)` / `seek(0, 2)` on text files; `io.TextIOWrapper` and the
rest of the `io` class layering; file descriptors (`open(3)`,
`os.open`); `StringIO(newline=...)` other than `'\n'`; `os` beyond the
list above (`os.walk`, `os.environ`, `shutil`); the `glob` module (`csv`
arrived in November 2026 with `re` and `json`: CHANGELOG.md);
`ki.io.read_kd` / `write_kd`; errno numbers that differ by platform
(`ENOTEMPTY` is 66 on macOS, 39 elsewhere; Windows' own codes are not
mapped).
