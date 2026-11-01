# Boa with RevDB and KQ

Status: built (Nov 2026). Decisions by Dan, 2026-11-01. RevDB's own design is
`RevDB-JVM/docs/RevDB-Design-v0.9.md`; its section 8.1 describes the KS side,
which this follows.

## 1. Decisions

1. **The host binds `db`.** LabNexus gives every Boa run a `db`, as it gives
   KS one. Boa never depends on RevDB; the Boa REPL has no database for now
   (a later release may add one through an adapter, section 6).
2. **KQ is written as `lang KQ { ... }`**, KS's syntax, with no quotes around
   it, highlighted as KQ in the Scripts app. Values from the script go in as
   `$name` and `${expression}`, always as parameters, never as text. A string
   is only for a query the script builds while it runs:
   `db.kq(text, minimum=1)`, the values as keyword arguments (Dan: quotes
   only when needed, in Boa and in KS).
3. **Rows are like Python's `sqlite3.Row`**, with a named tuple's attribute
   access: `row['name']`, `row[0]`, `row.name`, unpacking, `dict(row)`,
   `row.keys()`.
4. **KD documents are Ki's own `Tag`**, seen through Python members, not
   copied: a change made in Boa is a change to the tag RevDB gets back.

## 2. What a script writes

```python
if "compounds" not in db.collections():
    db.create_collection(lang KD {
        rev:collection compounds { index name unique=true; index mw }
    })
db.insert("compounds", lang KD { compound name="aspirin" mw=180.16Da logP=1.2bd })

limit = 250Da
for name, mw in db.kq(lang KQ {
    from c in compounds
    where c.mw < $limit
    orderby c.mw
    select c.name, c.mw
}):
    print(name, mw as kDa)

doc = db.get(cid)          # the document, a KD tag
doc['mw'] = 180.2Da
db.replace(cid, doc)
print(db.explain(lang KQ { from c in compounds where c.mw < $limit select c.name }))
```

## 3. Boa (Ki.Boa-JVM)

* **`lang Name { ... }` blocks** (`LangBlock`, Ki syntax): any language
  registered with Ki.Core's `io.kixi.lang.EmbeddedLanguages` (KD from Ki.KD,
  KQ from RevDB when it is on the classpath). The language scans its own
  block (`EmbeddedLanguage.scan`), so KQ's strings and comments decide where
  the block ends and which `$name` is an interpolation; Boa's lexer makes the
  block one token, and `Input.Scanner` reads it by the generic rules of
  embedded languages so the REPL and file chunking never mistake a `#` or an
  apostrophe in it for Python. Each interpolation is a Boa expression,
  evaluated where the block is and passed to `evaluate` as a Kotlin value. An
  error the language reports is a `KQError` (named after the language) at its
  place in the block. `lang` stays an ordinary name everywhere else, since
  Python never writes `lang Name {`; under `# boa: python` there are no
  blocks.
* **KD tags** (`BoaTag`, a view of `io.kixi.Call`): `t.name`, `t.namespace`,
  `t.value`, `t.values`, `t['attr']`, `t[0]`, `t.get`, `t.attrs`,
  `t.children`, iteration and `len` over the children, `t.child(name)`,
  `t.children_named(name)`, `t.annotations`, `t.annotation('node')`,
  `t.add`, `t.remove`, `t.copy()`, `'attr' in t`, `str(t)` as KD text.
  Assignment and `del` through subscripts, `t.value = x`, `t.values = [...]`.
  `Interop` wraps a tag going into Boa and unwraps it coming out.
* **`ki.kd`**: `Tag(name, *values, namespace='', **attributes)`, `read`,
  `read_all`, `write`. **`ki.io`**: `read_kd(source)`, `write_kd(tag, target)`.
* **Rows** (`BoaRow`, made by hosts with `Interop.row(columns, values)`).
* **Host objects** (`BoaHostObject`): a host declares methods (with
  parameter names, optional ones, `**kwargs`) and properties; Boa binds
  arguments with Python's rules and messages and converts values both ways.
  `hostError(kind, message)` raises an exception of the host's own kind,
  caught by `except Exception`.

## 4. LabNexus

* **`BoaRevDB`** (`io.kixi.labnexus.revdb`): the `db` object over
  `RevDBService`, following `RevNexusDB.open` as KS's `RevDBHandle` does:
  `kq`, `explain`, `get`, `insert`, `replace`, `delete`, `import_kd`,
  `create_collection`, `collections`, `count`, `label`. Documents go in as
  tags or KD text. Results: rows; a document as its tag; a group as the list
  of its elements; a link as a row (`source`, `kind`, `target`, `location`,
  `tag`). A bad query is `KQError`, any other refusal `RevDBError`. A KQ change
  runs in its own transaction.
* **`Boa.bindHost`** binds a value in every `Boa.run`, as `KS.bindHost` does;
  `RevNexusDB` binds `db`. RevGrid formulas get no `db`, as KS's do not.
* **`BoaHighlighter`** paints a block with `KQHighlighter` or
  `KDHighlighter`, as `KSHighlighter` does.
* **KS's `db.explain`** takes a `lang KQ` block too, and the KS lessons write
  their KQ as blocks.
* Lesson: `RevDB1-Basics.boa` (KS's `KQ1-Basics.ks` in Boa), run twice by
  `BoaRevDBTest`.

## 5. Limits

* A host's error positions inside a block are the block's own lines (KQ
  counts from the block's first line), not the script's.
* No transactions spanning several statements, as in KS: each call and each
  KQ change is its own transaction.

## 6. Later

* **The Boa REPL with RevDB** (Dan asked, 2026-11-01): an adapter outside
  Boa's core that opens a database file and binds `db` the same way, for
  example `boar --db lab.revdb`, or `import ki.revdb` with
  `revdb.open(path)`.
