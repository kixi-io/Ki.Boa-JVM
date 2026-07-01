# Ki.Boa-JVM

**Boa** is the Python-syntax member of the [Ki](https://kixi.io) language family,
sitting alongside **KD** (Ki Data) and **KS** (Ki Script). Where KS is Ki's own
scripting syntax, Boa's goal is to feel like Python — `boa` runs scripts, `boar`
drops you into a Python-style REPL, and errors are modeled on CPython's.

This repository is the JVM implementation, written in Kotlin and built with
Gradle. It's structured to match its sister project **Ki.KS-JVM**: same plugins,
same composite-build wiring for Core/KD, same REPL approach, and the same
distribution/publishing tasks.

> **Status:** `0.1.0`. The current deliverable is a small but faithful
> **expression system for basic number operations using Python 3 syntax**
> (`+ - * / // % **`, parentheses, int/float literals). It's the seed the rest
> of the language grows from.

---

## The Ki universe & repository layout

Boa depends on **Core** (`Ki.Core-JVM`) and **KD** (`Ki.KD-JVM`), and it wires
them in exactly the way KS does — as **Gradle composite builds** pointing at
sibling checkouts. Clone all four repos next to each other:

```
kixi/
├── Ki.Core-JVM/
├── Ki.KD-JVM/
├── Ki.KS-JVM/
└── Ki.Boa-JVM/   <- this project
```

`settings.gradle.kts` declares:

```kotlin
includeBuild("../Ki.Core-JVM")
includeBuild("../Ki.KD-JVM")
```

and `build.gradle.kts` depends on them as `api(...)` (so anything that depends
on Boa transitively gets Core + KD, matching KS):

```kotlin
api("io.kixi:Ki.Core-JVM:$coreVersion")
api("io.kixi:Ki.KD-JVM:$kdVersion")
```

When the sibling directories are present, the composite builds substitute those
coordinates with your local Core/KD sources. The `coreVersion` / `kdVersion`
values in `gradle.properties` act as the fallback Maven coordinates otherwise.

---

## Prerequisites

- **JDK 21** (the build pins `jvmToolchain(21)`; Gradle can auto-provision it).
- The bundled **Gradle wrapper** (`./gradlew`) — no system Gradle needed.
- **Ki.Core-JVM** and **Ki.KD-JVM** checked out as siblings (see above).

---

## Working in IntelliJ IDEA (preferred)

1. Clone Core, KD, and Boa as siblings.
2. **File ▸ Open** and select the `Ki.Boa-JVM` folder. IntelliJ detects the
   Gradle project and imports it; the composite builds bring Core and KD in as
   included builds automatically.
3. Make sure the Gradle JVM is **21** (*Settings ▸ Build Tools ▸ Gradle*).
4. Run things from the Gradle tool window:
   - **`build`** — compile + run the Kotest suite.
   - **`repl`** — launch the REPL. ⚠️ JLine needs a real terminal, so run this
     from IntelliJ's **Terminal** tab (`./gradlew -q --console=plain repl`),
     not the Run panel.

You can also run `io.kixi.boa.Run` (script runner) or
`io.kixi.boa.tools.ReplKt` (REPL) directly as run configurations.

---

## Working in the terminal

```bash
# Compile and run tests
./gradlew build

# Launch the REPL (dev) — mirrors KS's ksr.sh
./boar.sh
#   or:
./gradlew -q --console=plain repl

# Evaluate expressions without the REPL
./gradlew -q runtimeJar
java -cp build/libs/boa-runtime.jar io.kixi.boa.Run -c "2 ** 10 // 3"
```

### REPL session

```
$ ./boar.sh
Boa 0.1.0 — Python-syntax scripting for the Ki universe
Enter an expression (e.g. 2 ** 10 // 3). Type 'exit' or Ctrl-D to quit.
>>> 7 // 2
3
>>> 7 / 2
3.5
>>> -7 % 3
2
>>> 2 ** 0.5
1.4142135623730951
>>> 1 / 0
ZeroDivisionError: division by zero
>>> exit
```

---

## Building a distribution

The distribution tasks mirror KS. They bundle a fat runtime JAR with the `boa`
and `boar` launchers plus an installer:

```bash
./gradlew kiDist        # -> build/dist/... boa.tar.gz  (Unix/macOS)
./gradlew kiDistZip     # -> boa.zip                    (Windows)
./gradlew installLocal  # install into ~/.ki/boa and link boa/boar onto PATH
```

After `installLocal` (or unpacking the archive and running `install.sh` /
`install.ps1`):

```bash
boar               # REPL
boa script.boa     # run a file
boa -c "40 + 2"    # one-off expression
```

---

## What the expression system supports

Python 3 numeric semantics, validated against CPython (see below):

| Category   | Operators / forms                                              |
|------------|---------------------------------------------------------------|
| Arithmetic | `+`  `-`  `*`  `/`  `//`  `%`  `**`, unary `+`/`-`, parentheses |
| Int types  | decimal, `0x`/`0o`/`0b`, digit separators (`1_000_000`)        |
| Float types| `3.14`, `1.`, `.5`, exponents (`1e9`, `2.5E-3`)               |

Semantics follow Python precisely:

- `/` always yields a **float**; `//` and `%` follow Python's
  floor/sign rules (`-7 // 2 == -4`, `-7 % 3 == 2`).
- Ints are arbitrary-precision (`BigInteger`); `int ** negative` promotes to
  float, as in Python.
- Division/modulo by zero raise Python's exact messages, e.g.
  `ZeroDivisionError: float division by zero`.
- Results are printed using Python's `repr` formatting (same scientific-notation
  thresholds), so `0.1 + 0.2` prints `0.30000000000000004`.

**Current limitation:** a negative base raised to a fractional exponent (which
yields a complex number in Python) raises `NotImplementedError` rather than
returning a complex value. Complex support is out of scope for `0.1.0`.

---

## How the test expectations were generated

The Kotest suite in `src/test/kotlin/.../ExprTest.kt` doesn't hand-guess
outputs — every expected value and error message was produced by running the
same expression in **real Python 3** and capturing the result, then asserting
Boa matches byte-for-byte. This covers the arithmetic battery (sign rules,
int/float promotion, all division-by-zero variants) and float `repr`
formatting. If you extend the semantics, generate new expectations the same way
so Boa stays a faithful Python subset.

---

## Publishing to GitHub Packages

Publishing targets `maven.pkg.github.com/kixi-io/Ki.Boa-JVM`, using
`GITHUB_ACTOR` / `GITHUB_TOKEN` for credentials — identical to KS.

- **CI:** `.github/workflows/build.yml` builds and tests on every push/PR and
  publishes on a GitHub **release**. Because Boa uses composite builds, the
  workflow checks out `Ki.Core-JVM` and `Ki.KD-JVM` as sibling directories
  first. If those repos are private, swap the checkout token for a PAT secret
  with read access.
- **Locally:**
  ```bash
  GITHUB_ACTOR=you GITHUB_TOKEN=ghp_xxx ./gradlew publish
  ```

---

## Versioning

The single source of truth is `boaVersion` in `gradle.properties`. The Gradle
project version, the published Maven coordinates, and the distribution `VERSION`
file all read from it, and it's baked into `boa-version.txt` at build time so
`Boa.VERSION` reports the right value at runtime. (KS split this across two
places that drifted; Boa keeps one.)

---

## License

MIT © Daniel Leuck / kixi-io. See `LICENSE`.
