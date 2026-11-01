package io.kixi.boa.expr

/** Lexical token kinds for Boa's statement & expression grammar. */
enum class TokenType {
    // Literals
    INT,        // integer literal      -> BigInteger value
    FLOAT,      // float literal        -> Double value
    STRING,     // string literal       -> String value (unescaped)
    BYTES,      // bytes literal        -> ByteArray value (b'...', rb'...')
    FSTRING,    // f-string             -> FStringTemplate (text unescaped, fields lexed as code)
    QUANTITY,   // Ki quantity literal  -> io.kixi.uom.Quantity (23cm, $8.02) — KI_SYNTAX
    BAG_LITERAL, // Ki type bag literal -> String, the whole literal (.dna("ATG")) — KI_SYNTAX
    LANG_BLOCK, // an embedded language's block, `lang KQ { ... }` -> LangBlockText (KI_SYNTAX)
    UNIT,       // unit symbol after `as` that is not an identifier (°C, m²) -> String
    NAME,       // identifier

    // Keyword literals
    TRUE, FALSE, NONE,

    // Keywords (expression level)
    AND, OR, NOT, IN, IS, IF, ELSE, LAMBDA,
    AS,         // Python's hard keyword; Boa's unit conversion `q as cm` (KI_SYNTAX)

    // Keywords (statement level)
    ELIF, WHILE, FOR, BREAK, CONTINUE, PASS,
    DEF, CLASS, RETURN, GLOBAL, NONLOCAL,
    TRY, EXCEPT, FINALLY, RAISE, WITH, IMPORT, FROM, ASSERT,
    YIELD,      // `yield value`, `yield from iterable` (a generator function's body)
    DEL,        // `del target, ...`

    // Layout (multi-line source structure)
    NEWLINE,    // end of a logical line
    INDENT,     // increase in indentation — opens a block
    DEDENT,     // decrease in indentation — closes a block

    // Arithmetic operators
    PLUS,       // +
    MINUS,      // -
    STAR,       // *
    SLASH,      // /   (true division)
    DSLASH,     // //  (floor division)
    PERCENT,    // %   (modulo)
    DSTAR,      // **  (exponentiation)

    // Attribute access
    DOT,        // .   (attribute access, e.g. xs.append)

    // Range literals (Boa extension — KI_SYNTAX)
    ELLIPSIS,   // ... (Python's Ellipsis)
    DOTDOT,     // ..  (inclusive range, e.g. 1..10)
    DOTDOTLT,   // ..< (exclusive-end range, e.g. 0..<10)

    // Units of measure (Boa extensions — KI_SYNTAX)
    PLUSMINUS,  // ±  (a Measure: 5±1cm)
    COMBINE,    // ⚭  (quantity product, as in KS: 4cm ⚭ 3cm)

    // Bitwise / set operators
    PIPE,       // |
    CARET,      // ^
    AMP,        // &
    TILDE,      // ~
    AT,         // @  (a decorator at the start of a line; matrix multiplication between operands)
    COLONEQ,    // := (an assignment expression, `(n := len(xs)) > 10`)
    LSHIFT,     //
    RSHIFT,     // >>

    // Comparison operators
    EQEQ,       // ==
    NE,         // !=
    LT,         //
    LE,         // <=
    GT,         // >
    GE,         // >=

    // Assignment
    ASSIGN,     // =
    PLUSEQ, MINUSEQ, STAREQ, SLASHEQ, DSLASHEQ, PERCENTEQ, DSTAREQ,
    PIPEEQ, CARETEQ, AMPEQ, LSHIFTEQ, RSHIFTEQ, ATEQ,

    ARROW,      // ->  (return annotation)

    // Delimiters
    LPAREN,     // (
    RPAREN,     // )
    LBRACKET,   // [
    RBRACKET,   // ]
    LBRACE,     // {
    RBRACE,     // }
    COLON,      // :
    COMMA,      // ,
    SEMI,       // ;

    EOF
}

/**
 * A single lexical token.
 *
 * @param type    the token kind
 * @param text    the exact source text of the token
 * @param pos     0-based **character offset into the chunk source** where the
 *                token starts. A chunk may span several physical lines (a
 *                `def` or `class` with its block, a bracketed continuation),
 *                so this is *not* a column: a consumer that wants line and
 *                column derives them by counting newlines in the chunk source
 *                before this offset — which, combined with
 *                [io.kixi.boa.Input.LocatedChunk.startLine], yields the
 *                absolute position in the original file. Every existing
 *                producer and consumer already treats it as an offset; only
 *                this documentation was wrong.
 * @param value   parsed literal value: [java.math.BigInteger] for INT,
 *                [Double] for FLOAT, [String] for STRING/NAME, an
 *                [FStringTemplate] for FSTRING, otherwise null
 */
/**
 * What the lexer read of a `lang Name { ... }` block: the [language], the
 * block's [text] between its braces and where it starts in the chunk
 * ([textStart]), and the [interpolations] the language found in it
 * (positions in the chunk). The language scans its own block
 * (`io.kixi.lang.EmbeddedLanguage.scan`), so Boa never reads its text.
 */
data class LangBlockText(
    val language: io.kixi.lang.EmbeddedLanguage,
    val text: String,
    val textStart: Int,
    val interpolations: List<io.kixi.lang.EmbeddedInterpolation>
)

data class Token(
    val type: TokenType,
    val text: String,
    val pos: Int,
    val value: Any? = null
)
/**
 * An f-string as the lexer reads it, the value of a [TokenType.FSTRING]
 * token: its text with escapes applied, and its replacement fields with
 * their expressions already lexed as code, as CPython 3.12 does (PEP 701).
 * So a field may hold any expression, its own quotes, backslashes and
 * f-strings included. Every offset is in the lexed source.
 */
class FStringTemplate(val parts: List<FStringPart>)

/** A piece of an f-string or of a field's format spec. */
sealed interface FStringPart

/** Literal text, escapes applied, `{{` and `}}` already single. */
data class FStringText(val text: String) : FStringPart

/**
 * One `{…}` replacement field.
 *
 * @param tokens     the expression's tokens, ending with [TokenType.EOF]
 * @param debugText  for `{x=}`, the source echoed before the value (`x=`,
 *                   spacing kept); otherwise null
 * @param conversion `s`, `r` or `a` after `!`; otherwise null
 * @param spec       the format spec's own parts (text and nested fields)
 *                   after `:`; null when there is no `:`
 * @param open       offset of the field's `{`
 * @param close      offset of the field's `}`
 */
class FStringField(
    val tokens: List<Token>,
    val debugText: String?,
    val conversion: Char?,
    val spec: List<FStringPart>?,
    val open: Int,
    val close: Int
) : FStringPart
