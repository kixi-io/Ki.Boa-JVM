package io.kixi.boa.expr

/** Lexical token kinds for Boa's statement & expression grammar. */
enum class TokenType {
    // Literals
    INT,        // integer literal      -> BigInteger value
    FLOAT,      // float literal        -> Double value
    STRING,     // string literal       -> String value (unescaped)
    NAME,       // identifier

    // Keyword literals
    TRUE, FALSE, NONE,

    // Keywords (expression level)
    AND, OR, NOT, IN, IS, IF, ELSE,

    // Arithmetic operators
    PLUS,       // +
    MINUS,      // -
    STAR,       // *
    SLASH,      // /   (true division)
    DSLASH,     // //  (floor division)
    PERCENT,    // %   (modulo)
    DSTAR,      // **  (exponentiation)

    // Bitwise / set operators
    PIPE,       // |
    CARET,      // ^
    AMP,        // &
    TILDE,      // ~
    LSHIFT,     // <<
    RSHIFT,     // >>

    // Comparison operators
    EQEQ,       // ==
    NE,         // !=
    LT,         // <
    LE,         // <=
    GT,         // >
    GE,         // >=

    // Assignment
    ASSIGN,     // =
    PLUSEQ, MINUSEQ, STAREQ, SLASHEQ, DSLASHEQ, PERCENTEQ, DSTAREQ,
    PIPEEQ, CARETEQ, AMPEQ, LSHIFTEQ, RSHIFTEQ,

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
 * @param pos     0-based column where the token starts (for error reporting)
 * @param value   parsed literal value: [java.math.BigInteger] for INT,
 *                [Double] for FLOAT, [String] for STRING/NAME, otherwise null
 */
data class Token(
    val type: TokenType,
    val text: String,
    val pos: Int,
    val value: Any? = null
)
