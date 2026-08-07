package io.kixi.boa.expr

/** Lexical token kinds for Boa's statement & expression grammar. */
enum class TokenType {
    // Literals
    INT,        // integer literal      -> BigInteger value
    FLOAT,      // float literal        -> Double value
    STRING,     // string literal       -> String value (unescaped)
    FSTRING,    // f-string template    -> String value (unescaped, braces intact)
    NAME,       // identifier

    // Keyword literals
    TRUE, FALSE, NONE,

    // Keywords (expression level)
    AND, OR, NOT, IN, IS, IF, ELSE, LAMBDA,

    // Keywords (statement level)
    ELIF, WHILE, FOR, BREAK, CONTINUE, PASS,
    DEF, CLASS, RETURN, GLOBAL, NONLOCAL,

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
    DOTDOT,     // ..  (inclusive range, e.g. 1..10)
    DOTDOTLT,   // ..< (exclusive-end range, e.g. 0..<10)

    // Bitwise / set operators
    PIPE,       // |
    CARET,      // ^
    AMP,        // &
    TILDE,      // ~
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
    PIPEEQ, CARETEQ, AMPEQ, LSHIFTEQ, RSHIFTEQ,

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
 *                [Double] for FLOAT, [String] for STRING/NAME, otherwise null
 */
data class Token(
    val type: TokenType,
    val text: String,
    val pos: Int,
    val value: Any? = null
)