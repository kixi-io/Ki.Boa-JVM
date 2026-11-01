package io.kixi.boa.expr

import io.kixi.Call
import io.kixi.NSID
import io.kixi.boa.Interop
import io.kixi.kd.KD
import io.kixi.kd.Tag
import java.math.BigDecimal
import java.math.BigInteger

/**
 * A KD tag (or an annotation) in Boa (`docs/BoaRevDB-design.md`): the very
 * [Call] that Ki.KD, KS and RevDB use, seen through Python members. Nothing
 * is copied: a change made in Boa (`t['mw'] = 500Da`, `t.add(child)`) is a
 * change to [call], so a host or RevDB that receives the tag back
 * ([Interop.toKotlin] unwraps it) sees it.
 *
 * | Boa                          | KD                                         |
 * |------------------------------|--------------------------------------------|
 * | `t.name`, `t.namespace`      | the tag's name and namespace               |
 * | `t.value`, `t.values`        | its first value, all its values (a list)   |
 * | `t['mw']`, `t.get('mw', d)`  | an attribute (`ns:name` for a namespaced one) |
 * | `t[0]`                       | a value by position                        |
 * | `t.attrs`                    | the attributes, as a dict                  |
 * | `t.children`, `for c in t`, `len(t)` | its child tags                     |
 * | `t.child('well')`, `t.children_named('well')` | children by name          |
 * | `t.annotations`, `t.annotation('node')` | its annotations (`@node(...)`)  |
 * | `t.add(child)`, `t.remove(child)` | add or remove a child tag             |
 * | `'mw' in t`                  | whether it has the attribute               |
 * | `str(t)`, `repr(t)`          | its KD text                                |
 *
 * `t.values`, `t.attrs`, `t.children` and `t.annotations` are new lists and
 * dicts, so changing one of them changes nothing; assign `t.values = [...]`
 * or `t.value = x`, or use the subscripts and `add` / `remove`, which change
 * the tag. Values cross as everywhere in Boa ([Interop]); a Boa int stored
 * into a tag becomes KD's Int (or Long when it does not fit), so it prints
 * as KD writes a plain whole number.
 *
 * Two wrappers of the same tag are `is` each other ([Py.identical]) and equal.
 */
internal class BoaTag private constructor(val call: Call) : PyObject {

    private val isTag: Boolean get() = call is Tag

    override val pyType: BoaType get() = if (isTag) TAG else ANNOTATION

    override fun pyRepr(): String = call.toString()

    override fun pyEq(other: Any?): Boolean = other is BoaTag && other.call == call

    override fun pyHash(): Int = System.identityHashCode(call)

    override fun pyBool(): Boolean = true

    override fun pyLen(): BigInteger? = if (isTag) BigInteger.valueOf((call as Tag).children.size.toLong()) else null

    override fun pyIter(): Iterator<Any?>? =
        if (isTag) (call as Tag).children.toList().map<Tag, Any?> { of(it) }.iterator() else null

    override fun pyContains(item: Any?): Boolean? = item is String && call.attributes.containsKey(nsid(item))

    override fun attr(name: String): Any? = when (name) {
        "name" -> call.nsid.name
        "namespace" -> call.nsid.namespace
        "value" -> call.values.firstOrNull().let { Interop.toBoa(it) }
        "values" -> call.values.mapTo(ArrayList()) { Interop.toBoa(it) }
        "attrs" -> BoaDict().also { d -> for ((k, v) in call.attributes) d.setItem(key(k), Interop.toBoa(v)) }
        "children" -> if (isTag) (call as Tag).children.mapTo(ArrayList<Any?>()) { of(it) } else PyObject.NO_ATTR
        "annotations" -> if (isTag) (call as Tag).annotations.mapTo(ArrayList<Any?>()) { of(it) } else PyObject.NO_ATTR
        "get" -> method("get") { args, kwargs ->
            val a = Args("get", listOf("key", "default"), 1, args, kwargs)
            val k = keyArg("get", a["key"])
            val n = nsid(k)
            if (call.attributes.containsKey(n)) Interop.toBoa(call.attributes[n]) else a["default"]
        }
        "child" -> tagMethod("child") { tag, args, kwargs ->
            val a = Args("child", listOf("name", "namespace"), 1, args, kwargs, mapOf("namespace" to ""))
            tag.getChild(str("child", a["name"]), str("child", a["namespace"]))?.let { of(it) }
        }
        "children_named" -> tagMethod("children_named") { tag, args, kwargs ->
            val a = Args("children_named", listOf("name", "namespace"), 1, args, kwargs, mapOf("namespace" to ""))
            tag.getChildren(str("children_named", a["name"]), str("children_named", a["namespace"]))
                .mapTo(ArrayList<Any?>()) { of(it) }
        }
        "annotation" -> tagMethod("annotation") { tag, args, kwargs ->
            val a = Args("annotation", listOf("name"), 1, args, kwargs)
            val n = str("annotation", a["name"])
            tag.annotations.firstOrNull { it.nsid.name == n }?.let { of(it) }
        }
        "add" -> tagMethod("add") { tag, args, kwargs ->
            val a = Args("add", listOf("child"), 1, args, kwargs)
            tag.children.add(childArg("add", a["child"]))
            null
        }
        "remove" -> tagMethod("remove") { tag, args, kwargs ->
            val a = Args("remove", listOf("child"), 1, args, kwargs)
            val child = childArg("remove", a["child"])
            val i = tag.children.indexOfFirst { it === child }
            if (i < 0) throw ValueError("Tag.remove(child): the tag is not one of its children")
            tag.children.removeAt(i)
            null
        }
        "copy" -> method("copy") { args, _ ->
            if (args.isNotEmpty()) throw TypeError("Tag.copy() takes no arguments (${args.size} given)")
            of(KD.read(call.toString()))
        }
        else -> PyObject.NO_ATTR
    }

    /** `t.value = x` (the first value, added when there is none) and `t.values = [...]`. */
    override fun pySetAttr(name: String, value: Any?): Boolean {
        when (name) {
            "value" -> if (call.values.isEmpty()) call.values.add(kd(value)) else call.values[0] = kd(value)
            "values" -> {
                val items = ArrayList<Any?>()
                for (v in Py.iterator(value)) items.add(kd(v))
                call.values.clear()
                call.values.addAll(items)
            }
            else -> throw AttributeError(
                "'${pyType.name}' object has no attribute '$name' to set; a KD attribute is set as t['$name'] = value"
            )
        }
        return true
    }

    override fun pyGetItem(index: Any?): Any? = when (index) {
        is String -> {
            val n = nsid(index)
            if (!call.attributes.containsKey(n)) throw KeyError(index)
            Interop.toBoa(call.attributes[n])
        }
        is BigInteger, is Boolean -> Interop.toBoa(call.values[valueIndex(index)])
        else -> throw TypeError("${pyType.name} indices must be str (an attribute) or int (a value), not ${Py.typeName(index)}")
    }

    override fun pySetItem(index: Any?, value: Any?): Boolean {
        when (index) {
            is String -> call.attributes[nsid(index)] = kd(value)
            is BigInteger, is Boolean -> call.values[valueIndex(index)] = kd(value)
            else -> throw TypeError("${pyType.name} indices must be str (an attribute) or int (a value), not ${Py.typeName(index)}")
        }
        return true
    }

    override fun pyDelItem(index: Any?): Boolean {
        when (index) {
            is String -> {
                val n = nsid(index)
                if (!call.attributes.containsKey(n)) throw KeyError(index)
                call.attributes.remove(n)
            }
            is BigInteger, is Boolean -> call.values.removeAt(valueIndex(index))
            else -> throw TypeError("${pyType.name} indices must be str (an attribute) or int (a value), not ${Py.typeName(index)}")
        }
        return true
    }

    private fun valueIndex(index: Any?): Int {
        val i = Py.asBigInt(index)!!
        val len = call.values.size
        val j = if (i.signum() < 0) i.add(BigInteger.valueOf(len.toLong())) else i
        if (j.signum() < 0 || j >= BigInteger.valueOf(len.toLong())) throw IndexError("tag value index out of range")
        return j.toInt()
    }

    private fun tagMethod(name: String, body: (Tag, List<Any?>, Map<String, Any?>) -> Any?): Any? =
        if (isTag) method(name) { args, kwargs -> body(call as Tag, args, kwargs) } else PyObject.NO_ATTR

    private fun keyArg(fname: String, v: Any?): String =
        v as? String ?: throw TypeError("Tag.$fname() key must be str, not ${Py.typeName(v)}")

    private fun childArg(fname: String, v: Any?): Tag =
        (v as? BoaTag)?.call as? Tag ?: throw TypeError("Tag.$fname() takes a Tag, not ${Py.typeName(v)}")

    private fun str(fname: String, v: Any?): String =
        v as? String ?: throw TypeError("Tag.$fname() argument must be str, not ${Py.typeName(v)}")

    companion object {

        val TAG: BoaType = BoaType("Tag", { it is BoaTag && it.isTag }, constructKw = { args, kwargs, _ -> construct(args, kwargs) })
        val ANNOTATION: BoaType = BoaType("Annotation", { it is BoaTag && !it.isTag })

        /** The Boa view of [call]. */
        fun of(call: Call): BoaTag = BoaTag(call)

        /** `ns:name` or `name` to an [NSID], as KD writes an attribute's key. */
        fun nsid(key: String): NSID {
            val colon = key.indexOf(':')
            return if (colon < 0) NSID(key) else NSID(key.substring(colon + 1), key.substring(0, colon))
        }

        private fun key(n: NSID): String = if (n.namespace.isEmpty()) n.name else "${n.namespace}:${n.name}"

        /**
         * A Boa value as KD holds it: ints as Int, else Long, else as big
         * integers; tuples and lists as lists; dicts as maps; a wrapped tag
         * as the tag; the rest as [Interop.toKotlin] gives it.
         */
        fun kd(v: Any?): Any? = when (v) {
            is BigInteger -> when {
                v.bitLength() < 32 -> v.toInt()
                v.bitLength() < 64 -> v.toLong()
                else -> v
            }
            is BoaTag -> v.call
            is BoaTuple -> v.items.mapTo(ArrayList()) { kd(it) }
            is List<*> -> v.mapTo(ArrayList()) { kd(it) }
            is BoaDict -> LinkedHashMap<Any?, Any?>().also { m -> for ((k, x) in v.entries()) m[kd(k)] = kd(x) }
            is BoaSet -> v.items().mapTo(LinkedHashSet()) { kd(it) }
            is BigDecimal, is Double, is String, is Boolean, null -> v
            else -> Interop.toKotlin(v)
        }

        /** `Tag(name, *values, namespace='', **attributes)`: a new tag. */
        private fun construct(args: List<Any?>, kwargs: Map<String, Any?>): BoaTag {
            if (args.isEmpty()) throw TypeError("Tag() missing required argument 'name' (pos 1)")
            val name = args[0] as? String ?: throw TypeError("Tag() argument 'name' must be str, not ${Py.typeName(args[0])}")
            val ns = kwargs["namespace"]?.let { it as? String ?: throw TypeError("Tag() argument 'namespace' must be str, not ${Py.typeName(it)}") } ?: ""
            val tag = Tag(name, ns)
            for (v in args.drop(1)) tag.values.add(kd(v))
            for ((k, v) in kwargs) if (k != "namespace") tag.attributes[nsid(k)] = kd(v)
            return BoaTag(tag)
        }

        /** `ki.kd`: KD text in and out, and the `Tag` type. */
        fun module(): Map<String, Any?> = linkedMapOf(
            "Tag" to TAG,
            "read" to BoaCallable("read", 0, -1, setOf("text")) { a, kw, _ ->
                val p = Args("read", listOf("text"), 1, a, kw)
                val text = p["text"] as? String ?: throw TypeError("read() argument 'text' must be str, not ${Py.typeName(p["text"])}")
                of(parse { KD.read(text) })
            },
            "read_all" to BoaCallable("read_all", 0, -1, setOf("text")) { a, kw, _ ->
                val p = Args("read_all", listOf("text"), 1, a, kw)
                val text = p["text"] as? String ?: throw TypeError("read_all() argument 'text' must be str, not ${Py.typeName(p["text"])}")
                parse { KD.readDocument(text) }.mapTo(ArrayList<Any?>()) { of(it) }
            },
            "write" to BoaCallable("write", 0, -1, setOf("tag")) { a, kw, _ ->
                val p = Args("write", listOf("tag"), 1, a, kw)
                ((p["tag"] as? BoaTag) ?: throw TypeError("write() argument 'tag' must be Tag, not ${Py.typeName(p["tag"])}")).call.toString()
            },
        )

        /** KD's parse errors as Boa's ValueError, with KD's message. */
        fun <T> parse(block: () -> T): T = try {
            block()
        } catch (e: BoaError) {
            throw e
        } catch (e: io.kixi.KiException) {
            throw ValueError(e.message ?: "invalid KD")
        } catch (e: io.kixi.text.ParseException) {
            throw ValueError(e.message ?: "invalid KD")
        }
    }
}
