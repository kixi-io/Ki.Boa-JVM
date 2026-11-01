package io.kixi.boa

import io.kixi.boa.expr.BoaError
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * Python 3.12's `str` methods, `str.format` / `format_map`, the format
 * mini-language and printf-style `%` (str and bytes).
 *
 * Every expectation for Python code was produced by CPython 3.12.3 and is
 * byte-exact, error messages included. The broader replay is the
 * `strmethods_cases.txt` cross-check corpus (`CPythonCrossCheckSpec`); this
 * spec pins the behaviors that matter most and the Ki values (`Dec`,
 * quantities), which CPython does not have and which follow `format()`.
 */
class StrMethodsSpec : FunSpec({

    fun boa(vararg lines: String): String {
        val interp = Interpreter()
        val out = ArrayList<String>()
        for (line in lines) interp.exec(line) { out.add(it) }
        return out.last()
    }

    fun err(vararg lines: String): String =
        shouldThrow<BoaError> {
            val interp = Interpreter()
            for (line in lines) interp.exec(line)
        }.render()

    context("every public str method of CPython 3.12") {
        test("the method set matches dir(str)") {
            val names = listOf(
                "capitalize", "casefold", "center", "count", "encode", "endswith", "expandtabs", "find",
                "format", "format_map", "index", "isalnum", "isalpha", "isascii", "isdecimal", "isdigit",
                "isidentifier", "islower", "isnumeric", "isprintable", "isspace", "istitle", "isupper",
                "join", "ljust", "lower", "lstrip", "maketrans", "partition", "removeprefix",
                "removesuffix", "replace", "rfind", "rindex", "rjust", "rpartition", "rsplit", "rstrip",
                "split", "splitlines", "startswith", "strip", "swapcase", "title", "translate", "upper",
                "zfill"
            )
            for (n in names) boa("hasattr('', '$n')") shouldBe "True"
        }
    }

    context("case mappings are full and per code point") {
        test("special casing, final sigma and titlecase") {
            boa("'ß'.upper(), 'ß'.title(), 'ß'.casefold()") shouldBe "('SS', 'Ss', 'ss')"
            boa("'ΑΣ'.lower(), 'Σ'.lower(), 'Α.Σ'.lower(), 'ΑΣΑ'.lower()") shouldBe "('ας', 'σ', 'α.ς', 'ασα')"
            boa("'aΣ'.swapcase(), 'Straße'.swapcase()") shouldBe "('Aς', 'sTRASSE')"
            boa("'Straße ẞ ı İ ꭰ'.casefold()") shouldBe "'strasse ss ı i̇ Ꭰ'"
            boa("'ŉ'.title(), 'ﬃx'.capitalize()") shouldBe "('ʼN', 'Ffix')"
        }
        test("title follows cased characters, not letters") {
            boa("\"they're bill's friends\".title()") shouldBe "\"They'Re Bill'S Friends\""
            boa("'中a1b'.title()") shouldBe "'中A1B'"
        }
        test("astral cased letters") {
            boa("'𐐨bc'.capitalize(), '𐐀𐐨'.swapcase(), '𐐀'.lower()") shouldBe "('𐐀bc', '𐐨𐐀', '𐐨')"
        }
    }

    context("predicates") {
        test("digits, decimals and numerics are told apart") {
            boa("'²'.isdigit(), '²'.isdecimal(), '½'.isnumeric(), '三'.isnumeric(), '٣'.isdecimal()") shouldBe
                "(True, False, True, True, True)"
        }
        test("whitespace is CPython's, U+0085 included") {
            boa("'\\x85'.isspace(), '\\xa0'.isspace(), '\\u200b'.isspace()") shouldBe "(True, True, False)"
        }
        test("the empty string") {
            boa("''.isalpha(), ''.isascii(), ''.isprintable(), ''.isidentifier()") shouldBe "(False, True, True, False)"
        }
        test("case predicates") {
            boa("'Ab Cd'.istitle(), 'A1b'.istitle(), 'ǅa'.istitle(), 'a1'.islower(), 'A1'.isupper()") shouldBe
                "(True, False, True, True, True)"
        }
    }

    context("padding counts code points") {
        test("center, ljust, rjust and zfill") {
            boa("'abc'.center(6, '*'), 'a'.center(4), 'ab'.center(5)") shouldBe "('*abc**', ' a  ', '  ab ')"
            boa("'😀'.center(5, '*'), 'a'.center(5, '😀'), 'a😀'.rjust(4)") shouldBe "('**😀**', '😀😀a😀😀', '  a😀')"
            boa("'-42'.zfill(5), '😀'.zfill(3)") shouldBe "('-0042', '00😀')"
        }
        test("the fill character is exactly one code point") {
            err("'a'.center(5, 'ab')") shouldBe "TypeError: The fill character must be exactly one character long"
            err("'a'.center(5, 1)") shouldBe "TypeError: The fill character must be a unicode character, not int"
            err("'a'.center()") shouldBe "TypeError: center expected at least 1 argument, got 0"
            err("'a'.center(width=5)") shouldBe "TypeError: str.center() takes no keyword arguments"
        }
        test("expandtabs") {
            boa("'a\\tbc\\td\\n\\tx'.expandtabs()") shouldBe "'a       bc      d\\n        x'"
            boa("'😀\\tb'.expandtabs(tabsize=4)") shouldBe "'😀   b'"
            err("'a'.expandtabs(4, tabsize=4)") shouldBe "TypeError: expandtabs() takes at most 1 argument (2 given)"
        }
    }

    context("splitting, partitioning and affixes") {
        test("split and rsplit, with keywords") {
            boa("'  a  b  c  '.split(None, 1), '  a  b  c  '.rsplit(None, 1)") shouldBe
                "(['a', 'b  c  '], ['  a  b', 'c'])"
            boa("'a-b-c'.rsplit(sep='-', maxsplit=1), 'a,b,,c'.rsplit(',', 2)") shouldBe
                "(['a-b', 'c'], ['a,b', '', 'c'])"
            boa("'a😀b😀c'.rsplit('😀', 1)") shouldBe "['a😀b', 'c']"
            err("'a b'.split(foo=1)") shouldBe "TypeError: 'foo' is an invalid keyword argument for split()"
            err("'a b'.rsplit('')") shouldBe "ValueError: empty separator"
        }
        test("splitlines knows every line boundary") {
            boa("'a\\x0bb\\x0cc\\x1cd\\x85e\\u2028f'.splitlines()") shouldBe "['a', 'b', 'c', 'd', 'e', 'f']"
            boa("'a\\nb\\r\\n'.splitlines(keepends=True)") shouldBe "['a\\n', 'b\\r\\n']"
        }
        test("partition and rpartition") {
            boa("'a😀b😀c'.partition('😀'), 'abc'.rpartition('x')") shouldBe "(('a', '😀', 'b😀c'), ('', '', 'abc'))"
            err("'a'.partition('')") shouldBe "ValueError: empty separator"
        }
        test("removeprefix and removesuffix") {
            boa("'😀a'.removeprefix('😀'), 'abc'.removesuffix('bc')") shouldBe "('a', 'a')"
            err("'a'.removesuffix(None)") shouldBe "TypeError: removesuffix() argument must be str, not None"
        }
        test("strip uses CPython's whitespace") {
            boa("'\\x85 a \\x1f\\xa0'.strip()") shouldBe "'a'"
            err("'a'.strip(1)") shouldBe "TypeError: strip arg must be None or str"
        }
    }

    context("searching") {
        test("rfind and rindex") {
            boa("'abcabc'.rfind('b'), 'abcabc'.rfind('b', 0, 4), 'abc'.rfind(''), 'a😀b😀'.rfind('😀')") shouldBe
                "(4, 1, 3, 3)"
            err("'abc'.rindex('x')") shouldBe "ValueError: substring not found"
            err("'a'.rfind()") shouldBe "TypeError: rfind() takes at least 1 argument (0 given)"
            err("'a'.replace()") shouldBe "TypeError: replace expected at least 2 arguments, got 0"
        }
    }

    context("translate and maketrans") {
        test("tables map, drop and keep code points") {
            boa("'abc'.translate({97: 'x', 98: None, 99: 100})") shouldBe "'xd'"
            boa("t = str.maketrans('ab', 'xy', 'c')", "'abcabc'.translate(t)") shouldBe "'xyxy'"
            boa("''.maketrans('a', 'b'), str.maketrans({'a': 1, 98: 'x'})") shouldBe "({97: 98}, {97: 1, 98: 'x'})"
        }
        test("CPython's errors") {
            err("'abc'.translate({97: 0x110000})") shouldBe "ValueError: character mapping must be in range(0x110000)"
            err("str.maketrans('ab', 'c')") shouldBe "ValueError: the first two maketrans arguments must have equal length"
            err("str.maketrans(1)") shouldBe "TypeError: if you give only one argument to maketrans it must be a dict"
            err("str.maketrans('ab', 1)") shouldBe "TypeError: maketrans() argument 2 must be str, not int"
        }
    }

    context("str.format and format_map") {
        test("fields, conversions, attributes and items") {
            boa("'{0} {1} {0}'.format('x', 'y'), '{name}'.format(name='Ann')") shouldBe "('x y x', 'Ann')"
            boa("'{0[1]} {d[key]} {x.stop}'.format([1, 2], d={'key': 'v'}, x=range(9))") shouldBe "'2 v 9'"
            boa("'{0!r} {0!a} {0!r:>8}'.format('é')") shouldBe "\"'é' '\\\\xe9'      'é'\""
            boa("'{{}} {{{0}}}'.format(7)") shouldBe "'{} {7}'"
            boa("'{:{width}.{prec}f}'.format(3.14159, width=10, prec=2)") shouldBe "'      3.14'"
        }
        test("one formatting path for format(), f-strings and str.format") {
            boa("x = 3.14159", "f'{x:>8.3f}' == '{:>8.3f}'.format(x) == format(x, '>8.3f')") shouldBe "True"
        }
        test("a class's __format__, __str__ and __repr__") {
            val cls = "class P:\n    def __repr__(self): return 'P()'\n    def __str__(self): return 'p'\n" +
                "    def __format__(self, spec): return '[' + spec + ']'\n"
            boa(cls, "'{} {:>5} {!s} {!r}'.format(P(), P(), P(), P())") shouldBe "'[] [>5] p P()'"
        }
        test("CPython's errors") {
            err("'{1}'.format(1)") shouldBe "IndexError: Replacement index 1 out of range for positional args tuple"
            err("'{0} {}'.format(1, 2)") shouldBe
                "ValueError: cannot switch from manual field specification to automatic field numbering"
            err("'{} {0}'.format(1, 2)") shouldBe
                "ValueError: cannot switch from automatic field numbering to manual field specification"
            err("'{name}'.format()") shouldBe "KeyError: 'name'"
            err("'a } b'.format()") shouldBe "ValueError: Single '}' encountered in format string"
            err("'x {'.format()") shouldBe "ValueError: Single '{' encountered in format string"
            err("'{0!x}'.format(1)") shouldBe "ValueError: Unknown conversion specifier x"
            err("'{:{:{}}}'.format(1, 2, 3)") shouldBe "ValueError: Max string recursion exceeded"
        }
        test("format_map") {
            boa("'{a:>{w}}'.format_map({'a': 'q', 'w': 4})") shouldBe "'   q'"
            err("'{}'.format_map({})") shouldBe "ValueError: Format string contains positional fields"
            err("'{a}'.format_map(5)") shouldBe "TypeError: 'int' object is not subscriptable"
        }
    }

    context("the format mini-language") {
        test("floats are correctly rounded, half-even on the exact value") {
            boa("'{:.2f} {:.2f} {:.0f} {:.0f}'.format(2.675, 0.125, 0.5, 2.5)") shouldBe "'2.67 0.12 0 2'"
            boa("'{:.3} {:.0} {:g} {:#g}'.format(1234.5, 1.5, 0.00001, 1.0)") shouldBe "'1.23e+03 2e+00 1e-05 1.00000'"
            boa("'{:.2f} {:010} {:+}'.format(float('inf'), float('inf'), float('nan'))") shouldBe "'inf 0000000inf +nan'"
            boa("'{:z.1f} {:%}'.format(-0.04, 0.25)") shouldBe "'0.0 25.000000%'"
        }
        test("grouping, zero padding and the alternate form") {
            boa("'{:08,} {:010_x} {:#012_x} {:#010x}'.format(1234, 0xabcdef, 0xabcdef, 255)") shouldBe
                "'0,001,234 0_00ab_cdef 0x0_00ab_cdef 0x000000ff'"
            boa("'{:c} {:=^5} {:^=5}'.format(0x1F600, 1, 1)") shouldBe "'😀 ==1== ^^^^1'"
        }
        test("strings pad and truncate by code point") {
            boa("format('a😀bc', '.2'), format('😀', '^5'), format('a', '😀>3')") shouldBe "('a😀', '  😀  ', '😀😀a')"
        }
        test("CPython's errors") {
            err("format(1, '.2')") shouldBe "ValueError: Precision not allowed in integer format specifier"
            err("format('a', '=5')") shouldBe "ValueError: '=' alignment not allowed in string format specifier"
            err("format(1, ',x')") shouldBe "ValueError: Cannot specify ',' with 'x'."
            err("format(1, 'abc')") shouldBe "ValueError: Invalid format specifier 'abc' for object of type 'int'"
            err("format(None, '>5')") shouldBe "TypeError: unsupported format string passed to NoneType.__format__"
        }
    }

    context("printf-style % on str") {
        test("conversions, flags, width and precision") {
            boa("'%d %s' % (1, 'a'), '%s' % 5, '%(name)s' % {'name': 1}") shouldBe "('1 a', '5', '1')"
            boa("'%#5x|%-#8x|%#08x|%#.5x' % (255, 255, 255, 255)") shouldBe "' 0xff|0xff    |0x0000ff|0x000ff'"
            boa("'%+d % d %05d %-5d|' % (5, 5, -5, 5)") shouldBe "'+5  5 -0005 5    |'"
            boa("'%*.*f|%.*f' % (10, 2, 3.14159, -2, 1.5)") shouldBe "'      3.14|2'"
            boa("'%5s|%.1s|%c' % ('😀', '😀a', 0x1F600)") shouldBe "'    😀|😀|😀'"
            boa("s = 'x=%d'", "s %= 5", "s") shouldBe "'x=5'"
        }
        test("CPython's errors") {
            err("'ab' % 1") shouldBe "TypeError: not all arguments converted during string formatting"
            err("'%s %s' % (1,)") shouldBe "TypeError: not enough arguments for format string"
            err("'%d' % 'x'") shouldBe "TypeError: %d format: a real number is required, not str"
            err("'%x' % 2.5") shouldBe "TypeError: %x format: an integer is required, not float"
            err("'%f' % 'x'") shouldBe "TypeError: must be real number, not str"
            err("'%y' % 1") shouldBe "ValueError: unsupported format character 'y' (0x79) at index 1"
            err("'%(a)s' % 5") shouldBe "TypeError: format requires a mapping"
            err("'%(a' % {'a': 1}") shouldBe "ValueError: incomplete format key"
            err("'%s%' % 1") shouldBe "ValueError: incomplete format"
            err("'%c' % 0x110000") shouldBe "OverflowError: %c arg not in range(0x110000)"
        }
    }

    context("printf-style % on bytes") {
        test("bytes values, numbers and %c") {
            boa("b'%s|%b|%5s' % (b'ab', b'cd', b'e')") shouldBe "b'ab|cd|    e'"
            boa("b'%x %#o %+d %05.1f %c%c' % (255, 8, 3, 2.5, 65, b'B')") shouldBe "b'ff 0o10 +3 002.5 AB'"
            boa("b'%r %a' % ('é', 'é')") shouldBe "b\"'\\\\xe9' '\\\\xe9'\""
            boa("b'%(a)s' % {b'a': b'x'}") shouldBe "b'x'"
        }
        test("CPython's errors") {
            err("b'%s' % 'ab'") shouldBe
                "TypeError: %b requires a bytes-like object, or an object that implements __bytes__, not 'str'"
            err("b'ab' % 1") shouldBe "TypeError: not all arguments converted during bytes formatting"
            err("b'%c' % 256") shouldBe "OverflowError: %c arg not in range(256)"
            err("b'%f' % 'x'") shouldBe "TypeError: float argument required, not str"
        }
    }

    // Ki values have no CPython counterpart: they follow `format()`, the
    // rule for each being what `format()` already did before str.format and
    // % existed.
    context("Ki values follow format()") {
        test("a Dec formats its exact decimal value, in format(), str.format and %") {
            boa("d = Dec('2.675')", "format(d, '.2f'), '{:.2f}'.format(d), f'{d:.2f}', '%.2f' % d") shouldBe
                "('2.68', '2.68', '2.68', '2.68')"
            boa("'%s|%r|%d|%10.3f|' % (Dec('1.50'), Dec('1.50'), Dec('-2.9'), Dec('-1.2345'))") shouldBe
                "\"1.50|Dec('1.50')|-2|    -1.234|\""
            err("'%x' % Dec('2')") shouldBe "TypeError: %x format: an integer is required, not Dec"
        }
        test("a quantity formats as its str()") {
            boa("q = 5mL", "'%s|%r|{}|{:>8}|'.format(q, q) % (q, q)") shouldBe "'5mℓ|5mℓ|5mℓ|     5mℓ|'"
            err("'%d' % 5mL") shouldBe "TypeError: %d format: a real number is required, not Quantity"
            err("format(5mL, 'f')") shouldBe "ValueError: Unknown format code 'f' for object of type 'Quantity'"
        }
    }
})
