package io.kixi.boa.expr

import java.math.BigInteger

/**
 * A CSV dialect as `csv.reader` and `csv.writer` use it (CPython's
 * `_csv.Dialect`): immutable, validated when made. A character that is
 * not set (`quotechar=None`) is null.
 */
internal class CsvDialect(
    val delimiter: Int,
    val quotechar: Int?,
    val escapechar: Int?,
    val doublequote: Boolean,
    val skipinitialspace: Boolean,
    val lineterminator: String,
    val quoting: Int,
    val strict: Boolean
) : PyObject {

    override val pyType: BoaType get() = TYPE

    override fun pyRepr(): String = "<_csv.Dialect object at 0x%016x>".format(System.identityHashCode(this).toLong())

    /** A dialect character as a str, None when not set. */
    private fun char(cp: Int?): String? = cp?.let { String(Character.toChars(it)) }

    override fun attr(name: String): Any? = when (name) {
        "delimiter" -> char(delimiter)
        "quotechar" -> char(quotechar)
        "escapechar" -> char(escapechar)
        "doublequote" -> doublequote
        "skipinitialspace" -> skipinitialspace
        "lineterminator" -> lineterminator
        "quoting" -> BigInteger.valueOf(quoting.toLong())
        "strict" -> strict
        else -> PyObject.NO_ATTR
    }

    override fun pySetAttr(name: String, value: Any?): Boolean {
        if (attr(name) !== PyObject.NO_ATTR) throw AttributeError("attribute '$name' of '_csv.Dialect' objects is not writable")
        return false
    }

    companion object {
        val TYPE = BoaType("Dialect", { it is CsvDialect })
    }
}

/**
 * Python's `csv` module (CPython 3.12): `reader`, `writer`, `DictReader`,
 * `DictWriter`, the dialects (`excel`, `excel-tab`, `unix` and
 * `register_dialect`), the quoting constants and `csv.Error`. The reader
 * is CPython's `_csv.c` state machine, character for character, and the
 * writer its quoting rules, so a file Boa writes is the file CPython
 * writes (`\r\n` line ends by default), and a malformed file fails with
 * CPython's message. Both work over any iterable of strings and anything
 * with a `write` method: files opened with `newline=''`, `io.StringIO`,
 * a list of lines.
 */
internal object CsvModule {

    const val QUOTE_MINIMAL = 0
    const val QUOTE_ALL = 1
    const val QUOTE_NONNUMERIC = 2
    const val QUOTE_NONE = 3
    const val QUOTE_STRINGS = 4
    const val QUOTE_NOTNULL = 5

    /** `csv.Error`. */
    val ERROR: BoaClass = Exceptions.moduleClass(BoaClass("Error", listOf(Exceptions.EXCEPTION), LinkedHashMap(), module = "_csv"))

    /** A `csv.Error` with [msg]. */
    private fun error(msg: String): BoaRaise = BoaRaise(Exceptions.create(ERROR, listOf(msg)))

    private val DIALECT_PARAMS = listOf(
        "delimiter", "doublequote", "escapechar", "lineterminator", "quotechar", "quoting", "skipinitialspace", "strict"
    )

    /** What one imported `csv` module holds: its dialect registry and field size limit. */
    private class State {
        val dialects = LinkedHashMap<String, CsvDialect>()
        var fieldLimit = 131072L
    }

    // ── dialects ────────────────────────────────────────────────────────────

    /** A one-character option, with CPython's TypeErrors; null for None when [orNone]. */
    private fun char(name: String, v: Any?, orNone: Boolean): Int? {
        if (v == null && orNone) return null
        val s = v as? String ?: throw TypeError(
            if (orNone) "\"$name\" must be string or None, not ${Py.typeName(v)}" else "\"$name\" must be string, not ${Py.typeName(v)}"
        )
        if (s.codePointCount(0, s.length) != 1) throw TypeError("\"$name\" must be a 1-character string")
        return s.codePointAt(0)
    }

    /**
     * CPython's `_call_dialect`: a dialect from [dialect] (a registered
     * name, a dialect object, or any object with dialect attributes, such as
     * `csv.excel` or a script's `csv.Dialect` subclass) with [params]
     * overriding its attributes, validated with CPython's messages.
     */
    private fun dialectOf(state: State, dialectArg: Any?, params: Map<String, Any?>): CsvDialect {
        val bad = params.keys.firstOrNull { it !in DIALECT_PARAMS && it != "dialect" }
        if (bad != null) throw TypeError("'$bad' is an invalid keyword argument for this function")
        var dialect = dialectArg ?: params["dialect"]
        if (dialect is String) dialect = state.dialects[dialect] ?: throw error("unknown dialect")
        val given = params.filterKeys { it != "dialect" }
        if (dialect is CsvDialect && given.isEmpty()) return dialect
        val values = HashMap<String, Any?>()
        val present = HashSet<String>()
        for (name in DIALECT_PARAMS) {
            if (given.containsKey(name)) { values[name] = given[name]; present.add(name) }
            else if (dialect != null) {
                try {
                    values[name] = Methods.getAttr(dialect, name)
                    present.add(name)
                } catch (e: BoaError) {
                    if (!Exceptions.matches(Exceptions.instanceFor(e), Exceptions.ATTRIBUTE_ERROR)) throw e
                }
            }
        }
        /** The value found for option [name]. */
        fun v(name: String) = values[name]
        /** True when option [name] was given or found on the dialect. */
        fun has(name: String) = name in present
        val delimiter = if (has("delimiter")) char("delimiter", v("delimiter"), false)!! else ','.code
        val doublequote = if (has("doublequote")) Py.truthy(v("doublequote")) else true
        val escapechar = if (has("escapechar")) char("escapechar", v("escapechar"), true) else null
        val lineterminator: String? = if (has("lineterminator")) when (val t = v("lineterminator")) {
            null -> null
            is String -> t
            else -> throw TypeError("\"lineterminator\" must be a string")
        } else "\r\n"
        val quotechar = if (has("quotechar")) char("quotechar", v("quotechar"), true) else '"'.code
        var quoting = if (has("quoting")) {
            val q = v("quoting")
            if (q !is BigInteger) throw TypeError("\"quoting\" must be an integer")
            if (q.bitLength() > 31) throw OverflowError("Python int too large to convert to C int")
            q.toInt()
        } else QUOTE_MINIMAL
        val skipinitialspace = if (has("skipinitialspace")) Py.truthy(v("skipinitialspace")) else false
        val strict = if (has("strict")) Py.truthy(v("strict")) else false
        if (quoting !in QUOTE_MINIMAL..QUOTE_NOTNULL) throw TypeError("bad \"quoting\" value")
        if (has("quotechar") && v("quotechar") == null && !has("quoting")) quoting = QUOTE_NONE
        if (quoting != QUOTE_NONE && quotechar == null) throw TypeError("quotechar must be set if quoting enabled")
        if (lineterminator == null) throw TypeError("lineterminator must be set")
        return CsvDialect(delimiter, quotechar, escapechar, doublequote, skipinitialspace, lineterminator, quoting, strict)
    }

    // ── reading ─────────────────────────────────────────────────────────────

    /** The states of CPython's reader. */
    private enum class ParseState {
        START_RECORD, START_FIELD, ESCAPED_CHAR, IN_FIELD, IN_QUOTED_FIELD,
        ESCAPE_IN_QUOTED_FIELD, QUOTE_IN_QUOTED_FIELD, EAT_CRNL, AFTER_ESCAPED_CRNL
    }

    /** The end of a line, as CPython's parser sees it after a line's last character. */
    private const val EOL = -2

    /** `csv.reader`: CPython's `_csv.reader`, a line-by-line state machine over any iterable of strings. */
    private class Reader(private val state: State, private val input: Iterator<Any?>, val dialect: CsvDialect) : PyIterator {
        var lineNum = 0L
        private var fields = ArrayList<Any?>()
        private val field = StringBuilder()
        private var fieldLen = 0L
        private var unquotedField = true
        private var st = ParseState.START_RECORD

        override val pyType: BoaType get() = READER_TYPE

        override fun pyRepr(): String = "<_csv.reader object at 0x%016x>".format(System.identityHashCode(this).toLong())

        override fun attr(name: String): Any? = when (name) {
            "dialect" -> dialect
            "line_num" -> BigInteger.valueOf(lineNum)
            else -> PyObject.NO_ATTR
        }

        /** Starts a new record. */
        private fun reset() {
            fields = ArrayList()
            st = ParseState.START_RECORD
            field.setLength(0)
            fieldLen = 0
            unquotedField = true
        }

        /** Ends the current field; an unquoted one is a float under QUOTE_NONNUMERIC. */
        private fun saveField() {
            var value: Any? = field.toString()
            if (unquotedField && fieldLen != 0L && dialect.quoting == QUOTE_NONNUMERIC) value = Builtins.FLOAT.construct!!(listOf(value))
            field.setLength(0)
            fieldLen = 0
            fields.add(value)
            unquotedField = true
        }

        /** Adds [c] to the current field, within the field size limit. */
        private fun addChar(c: Int) {
            if (fieldLen >= state.fieldLimit) throw error("field larger than field limit (${state.fieldLimit})")
            field.appendCodePoint(c)
            fieldLen++
        }

        /** CPython's `parse_process_char`: one character, or [EOL]. */
        private fun process(cIn: Int) {
            var c = cIn
            val d = dialect
            when (st) {
                ParseState.START_RECORD, ParseState.START_FIELD -> {
                    if (st == ParseState.START_RECORD) {
                        if (c == EOL) return
                        if (c == '\n'.code || c == '\r'.code) { st = ParseState.EAT_CRNL; return }
                        st = ParseState.START_FIELD
                    }
                    when {
                        c == '\n'.code || c == '\r'.code || c == EOL -> {
                            saveField()
                            st = if (c == EOL) ParseState.START_RECORD else ParseState.EAT_CRNL
                        }
                        c == d.quotechar && d.quoting != QUOTE_NONE -> {
                            unquotedField = false
                            st = ParseState.IN_QUOTED_FIELD
                        }
                        c == d.escapechar -> st = ParseState.ESCAPED_CHAR
                        c == ' '.code && d.skipinitialspace -> {}
                        c == d.delimiter -> saveField()
                        else -> { addChar(c); st = ParseState.IN_FIELD }
                    }
                }
                ParseState.ESCAPED_CHAR -> {
                    if (c == '\n'.code || c == '\r'.code) {
                        addChar(c)
                        st = ParseState.AFTER_ESCAPED_CRNL
                        return
                    }
                    if (c == EOL) c = '\n'.code
                    addChar(c)
                    st = ParseState.IN_FIELD
                }
                ParseState.AFTER_ESCAPED_CRNL, ParseState.IN_FIELD -> {
                    if (st == ParseState.AFTER_ESCAPED_CRNL && c == EOL) return
                    when {
                        c == '\n'.code || c == '\r'.code || c == EOL -> {
                            saveField()
                            st = if (c == EOL) ParseState.START_RECORD else ParseState.EAT_CRNL
                        }
                        c == d.escapechar -> st = ParseState.ESCAPED_CHAR
                        c == d.delimiter -> { saveField(); st = ParseState.START_FIELD }
                        else -> { addChar(c); st = ParseState.IN_FIELD }
                    }
                }
                ParseState.IN_QUOTED_FIELD -> when {
                    c == EOL -> {}
                    c == d.escapechar -> st = ParseState.ESCAPE_IN_QUOTED_FIELD
                    c == d.quotechar && d.quoting != QUOTE_NONE ->
                        st = if (d.doublequote) ParseState.QUOTE_IN_QUOTED_FIELD else ParseState.IN_FIELD
                    else -> addChar(c)
                }
                ParseState.ESCAPE_IN_QUOTED_FIELD -> {
                    if (c == EOL) c = '\n'.code
                    addChar(c)
                    st = ParseState.IN_QUOTED_FIELD
                }
                ParseState.QUOTE_IN_QUOTED_FIELD -> when {
                    d.quoting != QUOTE_NONE && c == d.quotechar -> { addChar(c); st = ParseState.IN_QUOTED_FIELD }
                    c == d.delimiter -> { saveField(); st = ParseState.START_FIELD }
                    c == '\n'.code || c == '\r'.code || c == EOL -> {
                        saveField()
                        st = if (c == EOL) ParseState.START_RECORD else ParseState.EAT_CRNL
                    }
                    !d.strict -> { addChar(c); st = ParseState.IN_FIELD }
                    else -> throw error("'${String(Character.toChars(d.delimiter))}' expected after '${String(Character.toChars(d.quotechar!!))}'")
                }
                ParseState.EAT_CRNL -> when {
                    c == '\n'.code || c == '\r'.code -> {}
                    c == EOL -> st = ParseState.START_RECORD
                    else -> throw error("new-line character seen in unquoted field - do you need to open the file with newline=''?")
                }
            }
        }

        override fun pyNext(): Any? {
            reset()
            do {
                if (!input.hasNext()) {
                    if (fieldLen != 0L || st == ParseState.IN_QUOTED_FIELD) {
                        if (dialect.strict) throw error("unexpected end of data")
                        saveField()
                        break
                    }
                    return PyIterator.EXHAUSTED
                }
                val line = input.next()
                if (line !is String) throw error(
                    "iterator should return strings, not ${Py.typeName(line)} (the file should be opened in text mode)"
                )
                lineNum++
                var i = 0
                while (i < line.length) {
                    val c = line.codePointAt(i)
                    process(c)
                    i += Character.charCount(c)
                }
                process(EOL)
            } while (st != ParseState.START_RECORD)
            val out = fields
            fields = ArrayList()
            return out
        }
    }

    private val READER_TYPE = BoaType("reader", { it is Reader })

    // ── writing ─────────────────────────────────────────────────────────────

    /** `csv.writer`: CPython's `_csv.writer`, each row joined, quoted and escaped, then given to the file's `write`. */
    private class Writer(private val write: Any?, val dialect: CsvDialect) : PyObject {
        override val pyType: BoaType get() = WRITER_TYPE

        override fun pyRepr(): String = "<_csv.writer object at 0x%016x>".format(System.identityHashCode(this).toLong())

        override fun attr(name: String): Any? = when (name) {
            "dialect" -> dialect
            "writerow" -> BoaBoundMethod(name, WRITER_TYPE.name, this) { _, a, kw, call ->
                if (kw.isNotEmpty()) throw TypeError("writerow() takes no keyword arguments")
                if (a.size != 1) throw TypeError("writerow() takes exactly one argument (${a.size} given)")
                writerow(a[0], call)
            }
            "writerows" -> BoaBoundMethod(name, WRITER_TYPE.name, this) { _, a, kw, call ->
                if (kw.isNotEmpty()) throw TypeError("writerows() takes no keyword arguments")
                if (a.size != 1) throw TypeError("writerows() takes exactly one argument (${a.size} given)")
                for (row in Py.iterator(a[0])) writerow(row, call)
                null
            }
            else -> PyObject.NO_ATTR
        }

        /** CPython's `join_append_data`: one field, escaped and doubled, and whether it must be quoted. */
        private fun appendField(rec: StringBuilder, first: Boolean, text: String?, quotedIn: Boolean) {
            val d = dialect
            var quoted = quotedIn
            val body = StringBuilder()
            if (text != null) {
                var i = 0
                while (i < text.length) {
                    val c = text.codePointAt(i)
                    i += Character.charCount(c)
                    var wantEscape = false
                    if (c == d.delimiter || c == d.escapechar || c == d.quotechar || c == '\n'.code || c == '\r'.code ||
                        d.lineterminator.codePoints().anyMatch { it == c }) {
                        if (d.quoting == QUOTE_NONE) wantEscape = true
                        else {
                            if (c == d.quotechar) {
                                if (d.doublequote) body.appendCodePoint(c) else wantEscape = true
                            } else if (c == d.escapechar) wantEscape = true
                            if (!wantEscape) quoted = true
                        }
                        if (wantEscape) {
                            val esc = d.escapechar ?: throw error("need to escape, but no escapechar set")
                            body.appendCodePoint(esc)
                        }
                    }
                    body.appendCodePoint(c)
                }
            }
            if (!first) rec.appendCodePoint(d.delimiter)
            if (quoted) rec.appendCodePoint(d.quotechar!!).append(body).appendCodePoint(d.quotechar) else rec.append(body)
        }

        /** `writerow`: the row joined and written, returning what `write` returns. */
        fun writerow(row: Any?, call: BoaCall): Any? {
            val d = dialect
            val items = try {
                Py.iterator(row)
            } catch (e: TypeError) {
                throw error("iterable expected, not ${Py.typeName(row)}")
            }
            val rec = StringBuilder()
            var count = 0
            var nullField = false
            for (field in items) {
                val quoted = when (d.quoting) {
                    QUOTE_NONNUMERIC -> !Py.isNumber(field)
                    QUOTE_ALL -> true
                    QUOTE_STRINGS -> field is String
                    QUOTE_NOTNULL -> field != null
                    else -> false
                }
                nullField = field == null
                val text = when (field) {
                    null -> null
                    is String -> field
                    is Double -> Py.repr(field)
                    else -> Py.str(field)
                }
                appendField(rec, count == 0, text, quoted)
                count++
            }
            if (count > 0 && rec.isEmpty()) {
                if (d.quoting == QUOTE_NONE || (nullField && (d.quoting == QUOTE_STRINGS || d.quoting == QUOTE_NOTNULL)))
                    throw error("single empty field record must be quoted")
                appendField(rec, true, null, true)
            }
            rec.append(d.lineterminator)
            return call(write, listOf(rec.toString()))
        }
    }

    private val WRITER_TYPE = BoaType("writer", { it is Writer })

    // ── DictReader and DictWriter ───────────────────────────────────────────

    /** `csv.DictReader`: rows as dicts keyed by the first row (or [fieldnames]); CPython's `csv.py` class. */
    private class DictReader(
        private var fieldnamesValue: Any?,
        val restkey: Any?,
        val restval: Any?,
        val reader: Reader,
        val dialect: Any?
    ) : PyIterator {
        var lineNum: Any? = BigInteger.ZERO

        override val pyType: BoaType get() = DICT_READER_TYPE

        override fun pyRepr(): String = "<csv.DictReader object at 0x%016x>".format(System.identityHashCode(this).toLong())

        /** The `fieldnames` property: the first row, read on first use; also brings `line_num` up to date. */
        fun fieldnames(): Any? {
            if (fieldnamesValue == null) {
                val first = reader.pyNext()
                if (first !== PyIterator.EXHAUSTED) fieldnamesValue = first
            }
            lineNum = BigInteger.valueOf(reader.lineNum)
            return fieldnamesValue
        }

        override fun attr(name: String): Any? = when (name) {
            "fieldnames" -> fieldnames()
            "restkey" -> restkey
            "restval" -> restval
            "reader" -> reader
            "dialect" -> dialect
            "line_num" -> lineNum
            else -> PyObject.NO_ATTR
        }

        override fun pySetAttr(name: String, value: Any?): Boolean = when (name) {
            "fieldnames" -> { fieldnamesValue = value; true }
            "line_num" -> { lineNum = value; true }
            else -> false
        }

        override fun pyNext(): Any? {
            if (Py.eq(lineNum, BigInteger.ZERO)) fieldnames()
            var row = reader.pyNext()
            if (row === PyIterator.EXHAUSTED) return row
            lineNum = BigInteger.valueOf(reader.lineNum)
            // Blank lines are skipped, as CPython's DictReader skips them: they would give a row of restvals.
            while (row is List<*> && row.isEmpty()) {
                row = reader.pyNext()
                if (row === PyIterator.EXHAUSTED) return row
            }
            val values: List<Any?> = (row as List<*>).toList()
            val names = Py.iterator(fieldnames()).asSequence().toList()
            val d = BoaDict()
            for (i in 0 until minOf(names.size, values.size)) d.setItem(names[i], values[i])
            if (names.size < values.size) d.setItem(restkey, ArrayList(values.subList(names.size, values.size)))
            else if (names.size > values.size) for (key in names.subList(values.size, names.size)) d.setItem(key, restval)
            return d
        }
    }

    private val DICT_READER_TYPE = BoaType("DictReader", { it is DictReader })

    /** `csv.DictWriter`: dicts written as rows in [fieldnames] order; CPython's `csv.py` class. */
    private class DictWriter(
        val fieldnames: Any?,
        val restval: Any?,
        val extrasaction: String,
        val writer: Writer
    ) : PyObject {
        override val pyType: BoaType get() = DICT_WRITER_TYPE

        override fun pyRepr(): String = "<csv.DictWriter object at 0x%016x>".format(System.identityHashCode(this).toLong())

        /** The field names as a list. */
        private fun names(): List<Any?> = Py.iterator(fieldnames).asSequence().toList()

        /** CPython's `_dict_to_list`: the row's values in field order, after the extras check. */
        private fun row(rowdict: Any?, call: BoaCall): List<Any?> {
            val names = names()
            if (extrasaction == "raise") {
                val keys = call(Methods.getAttr(rowdict, "keys"), emptyList())
                val wrong = Py.iterator(keys).asSequence().filter { k -> names.none { Py.eq(it, k) } }.toList()
                if (wrong.isNotEmpty())
                    throw ValueError("dict contains fields not in fieldnames: " + wrong.joinToString(", ") { Py.repr(it) })
            }
            val get = Methods.getAttr(rowdict, "get")
            return names.map { call(get, listOf(it, restval)) }
        }

        override fun attr(name: String): Any? = when (name) {
            "fieldnames" -> fieldnames
            "restval" -> restval
            "extrasaction" -> extrasaction
            "writer" -> writer
            "writeheader" -> BoaBoundMethod(name, DICT_WRITER_TYPE.name, this) { _, a, kw, call ->
                PyFunctionArgs("DictWriter.writeheader", listOf("self"), 1, listOf(this) + a, kw)
                writer.writerow(names().toMutableList(), call)
            }
            "writerow" -> BoaBoundMethod(name, DICT_WRITER_TYPE.name, this) { _, a, kw, call ->
                val p = PyFunctionArgs("DictWriter.writerow", listOf("self", "rowdict"), 2, listOf(this) + a, kw)
                writer.writerow(row(p["rowdict"], call), call)
            }
            "writerows" -> BoaBoundMethod(name, DICT_WRITER_TYPE.name, this) { _, a, kw, call ->
                val p = PyFunctionArgs("DictWriter.writerows", listOf("self", "rowdicts"), 2, listOf(this) + a, kw)
                for (r in Py.iterator(p["rowdicts"])) writer.writerow(row(r, call), call)
                null
            }
            else -> PyObject.NO_ATTR
        }
    }

    private val DICT_WRITER_TYPE = BoaType("DictWriter", { it is DictWriter })

    // ── the module ──────────────────────────────────────────────────────────

    /** `fieldnames` as given, a one-shot iterator made a list as CPython makes it. */
    private fun fieldnamesArg(v: Any?): Any? =
        if (v is BoaIterator || v is PyIterator) Py.iterator(v).asSequence().toMutableList() else v

    /** `csv.reader(csvfile, dialect='excel', **fmtparams)`. */
    private fun reader(state: State, a: List<Any?>, kw: Map<String, Any?>): Reader {
        if (a.isEmpty()) throw TypeError(" expected at least 1 argument, got 0")
        if (a.size > 2) throw TypeError(" expected at most 2 arguments, got ${a.size}")
        val input = Py.iterator(a[0])
        return Reader(state, input, dialectOf(state, a.getOrNull(1), kw))
    }

    /** `csv.writer(csvfile, dialect='excel', **fmtparams)`. */
    private fun writer(state: State, a: List<Any?>, kw: Map<String, Any?>): Writer {
        if (a.isEmpty()) throw TypeError(" expected at least 1 argument, got 0")
        if (a.size > 2) throw TypeError(" expected at most 2 arguments, got ${a.size}")
        val write = try {
            Methods.getAttr(a[0], "write")
        } catch (e: BoaError) {
            throw TypeError("argument 1 must have a \"write\" method")
        }
        if ((Builtins.python["callable"] as BoaCallable)(listOf(write)) != true) throw TypeError("argument 1 must have a \"write\" method")
        return Writer(write, dialectOf(state, a.getOrNull(1), kw))
    }

    /** The dialect classes of `csv.py`: `Dialect`, `excel`, `excel_tab` and `unix_dialect`, fresh for each module. */
    private fun dialectClasses(state: State): List<BoaClass> {
        val base = BoaClass("Dialect", listOf(BoaClass.OBJECT), linkedMapOf<String, Any?>(
            "_name" to "", "_valid" to false, "delimiter" to null, "quotechar" to null, "escapechar" to null,
            "doublequote" to null, "skipinitialspace" to null, "lineterminator" to null, "quoting" to null
        ), module = "csv")
        base.dict["__init__"] = BoaCallable("__init__", 1, 1) { a ->
            val self = a[0] as? BoaInstance ?: throw TypeError("Dialect.__init__() needs a Dialect instance")
            if (self.cls !== base) self.dict["_valid"] = true
            try {
                dialectOf(state, self, emptyMap())
            } catch (e: TypeError) {
                throw error(e.detail)
            }
            null
        }
        val excel = BoaClass("excel", listOf(base), linkedMapOf<String, Any?>(
            "delimiter" to ",", "quotechar" to "\"", "doublequote" to true, "skipinitialspace" to false,
            "lineterminator" to "\r\n", "quoting" to BigInteger.valueOf(QUOTE_MINIMAL.toLong())
        ), module = "csv")
        val excelTab = BoaClass("excel_tab", listOf(excel), linkedMapOf<String, Any?>("delimiter" to "\t"), module = "csv")
        val unix = BoaClass("unix_dialect", listOf(base), linkedMapOf<String, Any?>(
            "delimiter" to ",", "quotechar" to "\"", "doublequote" to true, "skipinitialspace" to false,
            "lineterminator" to "\n", "quoting" to BigInteger.valueOf(QUOTE_ALL.toLong())
        ), module = "csv")
        return listOf(base, excel, excelTab, unix)
    }

    /** The module's namespace, what `import csv` binds, with its own dialect registry. */
    fun attributes(): Map<String, Any?> {
        val state = State()
        val (base, excel, excelTab, unix) = dialectClasses(state)
        state.dialects["excel"] = dialectOf(state, excel, emptyMap())
        state.dialects["excel-tab"] = dialectOf(state, excelTab, emptyMap())
        state.dialects["unix"] = dialectOf(state, unix, emptyMap())

        val dictReaderType = BoaType("DictReader", { it is DictReader }, constructKw = { a, kw, _ ->
            val p = PyFunctionArgs("DictReader.__init__", listOf("f", "fieldnames", "restkey", "restval", "dialect"), 1, a, kw,
                mapOf("dialect" to "excel"), varKeywords = true)
            val r = reader(state, listOf(p["f"], p["dialect"]), p.extra)
            DictReader(fieldnamesArg(p["fieldnames"]), p["restkey"], p["restval"], r, p["dialect"])
        })
        val dictWriterType = BoaType("DictWriter", { it is DictWriter }, constructKw = { a, kw, _ ->
            val p = PyFunctionArgs("DictWriter.__init__", listOf("f", "fieldnames", "restval", "extrasaction", "dialect"), 2, a, kw,
                mapOf("restval" to "", "extrasaction" to "raise", "dialect" to "excel"), varKeywords = true)
            val action = (p["extrasaction"] as? String
                ?: throw AttributeError("'${Py.typeName(p["extrasaction"])}' object has no attribute 'lower'")).lowercase()
            if (action != "raise" && action != "ignore")
                throw ValueError("extrasaction (${p["extrasaction"]}) must be 'raise' or 'ignore'")
            val w = writer(state, listOf(p["f"], p["dialect"]), p.extra)
            DictWriter(fieldnamesArg(p["fieldnames"]), p["restval"], action, w)
        })

        return linkedMapOf(
            "reader" to BoaCallable("reader", 0, -1, EveryKeyword, "reader") { a, kw, _ -> reader(state, a, kw) },
            "writer" to BoaCallable("writer", 0, -1, EveryKeyword, "writer") { a, kw, _ -> writer(state, a, kw) },
            "DictReader" to dictReaderType,
            "DictWriter" to dictWriterType,
            "register_dialect" to BoaCallable("register_dialect", 0, -1, EveryKeyword, "register_dialect") { a, kw, _ ->
                if (a.isEmpty()) throw TypeError("register_dialect() expected at least 1 argument, got 0")
                if (a.size > 2) throw TypeError("register_dialect() expected at most 2 arguments, got ${a.size}")
                val name = a[0] as? String ?: throw TypeError("dialect name must be a string")
                state.dialects[name] = dialectOf(state, a.getOrNull(1), kw)
                null
            },
            "unregister_dialect" to BoaCallable("unregister_dialect", 1, 1) { a ->
                if (state.dialects.remove(a[0]) == null) throw error("unknown dialect")
                null
            },
            "get_dialect" to BoaCallable("get_dialect", 1, 1) { a -> state.dialects[a[0]] ?: throw error("unknown dialect") },
            "list_dialects" to BoaCallable("list_dialects", 0, 0) { _ -> state.dialects.keys.toMutableList<Any?>() },
            "field_size_limit" to BoaCallable("field_size_limit", 0, 1, setOf("new_limit"), "field_size_limit") { a, kw, _ ->
                val p = Args("field_size_limit", listOf("new_limit"), 0, a, kw)
                val old = BigInteger.valueOf(state.fieldLimit)
                if (p.has("new_limit")) {
                    val n = p["new_limit"] as? BigInteger ?: throw TypeError("limit must be an integer")
                    state.fieldLimit = n.toLong()
                }
                old
            },
            "Error" to ERROR,
            "Dialect" to base,
            "excel" to excel,
            "excel_tab" to excelTab,
            "unix_dialect" to unix,
            "QUOTE_MINIMAL" to BigInteger.valueOf(QUOTE_MINIMAL.toLong()),
            "QUOTE_ALL" to BigInteger.valueOf(QUOTE_ALL.toLong()),
            "QUOTE_NONNUMERIC" to BigInteger.valueOf(QUOTE_NONNUMERIC.toLong()),
            "QUOTE_NONE" to BigInteger.valueOf(QUOTE_NONE.toLong()),
            "QUOTE_STRINGS" to BigInteger.valueOf(QUOTE_STRINGS.toLong()),
            "QUOTE_NOTNULL" to BigInteger.valueOf(QUOTE_NOTNULL.toLong()),
            "__version__" to "1.0",
        )
    }
}
