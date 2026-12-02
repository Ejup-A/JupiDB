package io.jupidb.sql;

import io.jupidb.core.JupiException;

import java.util.*;

/**
 * Hand-written SQL lexer producing positional tokens with line/column diagnostics.
 */
public final class Lexer {
    private static final Map<String, TokenType> KEYWORDS = Map.ofEntries(
            Map.entry("SELECT", TokenType.SELECT),
            Map.entry("DISTINCT", TokenType.DISTINCT),
            Map.entry("FROM", TokenType.FROM),
            Map.entry("WHERE", TokenType.WHERE),
            Map.entry("AS", TokenType.AS),
            Map.entry("AND", TokenType.AND),
            Map.entry("OR", TokenType.OR),
            Map.entry("NOT", TokenType.NOT),
            Map.entry("IS", TokenType.IS),
            Map.entry("NULL", TokenType.NULL),
            Map.entry("TRUE", TokenType.TRUE),
            Map.entry("FALSE", TokenType.FALSE),
            Map.entry("IN", TokenType.IN),
            Map.entry("BETWEEN", TokenType.BETWEEN),
            Map.entry("LIKE", TokenType.LIKE),
            Map.entry("ORDER", TokenType.ORDER),
            Map.entry("BY", TokenType.BY),
            Map.entry("ASC", TokenType.ASC),
            Map.entry("DESC", TokenType.DESC),
            Map.entry("LIMIT", TokenType.LIMIT),
            Map.entry("OFFSET", TokenType.OFFSET),
            Map.entry("GROUP", TokenType.GROUP),
            Map.entry("HAVING", TokenType.HAVING),
            Map.entry("INNER", TokenType.INNER),
            Map.entry("LEFT", TokenType.LEFT),
            Map.entry("JOIN", TokenType.JOIN),
            Map.entry("ON", TokenType.ON),
            Map.entry("INSERT", TokenType.INSERT),
            Map.entry("INTO", TokenType.INTO),
            Map.entry("VALUES", TokenType.VALUES),
            Map.entry("UPDATE", TokenType.UPDATE),
            Map.entry("SET", TokenType.SET),
            Map.entry("DELETE", TokenType.DELETE),
            Map.entry("CREATE", TokenType.CREATE),
            Map.entry("DROP", TokenType.DROP),
            Map.entry("ALTER", TokenType.ALTER),
            Map.entry("DATABASE", TokenType.DATABASE),
            Map.entry("DATABASES", TokenType.DATABASES),
            Map.entry("USE", TokenType.USE),
            Map.entry("TABLE", TokenType.TABLE),
            Map.entry("TABLES", TokenType.TABLES),
            Map.entry("INDEX", TokenType.INDEX),
            Map.entry("UNIQUE", TokenType.UNIQUE),
            Map.entry("PRIMARY", TokenType.PRIMARY),
            Map.entry("KEY", TokenType.KEY),
            Map.entry("DEFAULT", TokenType.DEFAULT),
            Map.entry("IF", TokenType.IF),
            Map.entry("EXISTS", TokenType.EXISTS),
            Map.entry("ADD", TokenType.ADD),
            Map.entry("COLUMN", TokenType.COLUMN),
            Map.entry("BEGIN", TokenType.BEGIN),
            Map.entry("TRANSACTION", TokenType.TRANSACTION),
            Map.entry("ISOLATION", TokenType.ISOLATION),
            Map.entry("LEVEL", TokenType.LEVEL),
            Map.entry("READ", TokenType.READ),
            Map.entry("COMMITTED", TokenType.COMMITTED),
            Map.entry("SERIALIZABLE", TokenType.SERIALIZABLE),
            Map.entry("COMMIT", TokenType.COMMIT),
            Map.entry("ROLLBACK", TokenType.ROLLBACK),
            Map.entry("EXPLAIN", TokenType.EXPLAIN),
            Map.entry("SHOW", TokenType.SHOW)
    );

    private final String input;
    private int pos = 0;
    private int line = 1;
    private int col = 1;

    public Lexer(String input) {
        this.input = Objects.requireNonNull(input, "SQL input cannot be null");
    }

    public List<Token> tokenize() {
        List<Token> tokens = new ArrayList<>();
        while (!isAtEnd()) {
            char c = peek();
            if (Character.isWhitespace(c)) {
                advance();
                continue;
            }
            // Single-line comment --
            if (c == '-' && peekNext() == '-') {
                while (!isAtEnd() && peek() != '\n') advance();
                continue;
            }
            // Block comment /* ... */
            if (c == '/' && peekNext() == '*') {
                int startLine = line;
                int startCol = col;
                advance();
                advance();
                boolean closed = false;
                while (!isAtEnd()) {
                    if (peek() == '*' && peekNext() == '/') {
                        advance();
                        advance();
                        closed = true;
                        break;
                    }
                    advance();
                }
                if (!closed) {
                    throw new JupiException.SqlSyntaxException("Unterminated block comment", startLine, startCol);
                }
                continue;
            }

            int startLine = line;
            int startCol = col;

            switch (c) {
                case '(' -> { advance(); tokens.add(new Token(TokenType.LPAREN, "(", startLine, startCol)); }
                case ')' -> { advance(); tokens.add(new Token(TokenType.RPAREN, ")", startLine, startCol)); }
                case ',' -> { advance(); tokens.add(new Token(TokenType.COMMA, ",", startLine, startCol)); }
                case '.' -> { advance(); tokens.add(new Token(TokenType.DOT, ".", startLine, startCol)); }
                case ';' -> { advance(); tokens.add(new Token(TokenType.SEMICOLON, ";", startLine, startCol)); }
                case '*' -> { advance(); tokens.add(new Token(TokenType.STAR, "*", startLine, startCol)); }
                case '+' -> { advance(); tokens.add(new Token(TokenType.PLUS, "+", startLine, startCol)); }
                case '-' -> { advance(); tokens.add(new Token(TokenType.MINUS, "-", startLine, startCol)); }
                case '/' -> { advance(); tokens.add(new Token(TokenType.SLASH, "/", startLine, startCol)); }
                case '%' -> { advance(); tokens.add(new Token(TokenType.PERCENT, "%", startLine, startCol)); }
                case '?' -> { advance(); tokens.add(new Token(TokenType.PARAMETER, "?", startLine, startCol)); }
                case '=' -> { advance(); tokens.add(new Token(TokenType.EQ, "=", startLine, startCol)); }
                case '!' -> {
                    advance();
                    if (!isAtEnd() && peek() == '=') {
                        advance();
                        tokens.add(new Token(TokenType.NEQ, "!=", startLine, startCol));
                    } else {
                        throw new JupiException.SqlSyntaxException("Unexpected character '!'", startLine, startCol);
                    }
                }
                case '<' -> {
                    advance();
                    if (!isAtEnd() && peek() == '=') {
                        advance();
                        tokens.add(new Token(TokenType.LTE, "<=", startLine, startCol));
                    } else if (!isAtEnd() && peek() == '>') {
                        advance();
                        tokens.add(new Token(TokenType.NEQ, "<>", startLine, startCol));
                    } else {
                        tokens.add(new Token(TokenType.LT, "<", startLine, startCol));
                    }
                }
                case '>' -> {
                    advance();
                    if (!isAtEnd() && peek() == '=') {
                        advance();
                        tokens.add(new Token(TokenType.GTE, ">=", startLine, startCol));
                    } else {
                        tokens.add(new Token(TokenType.GT, ">", startLine, startCol));
                    }
                }
                case '\'' -> tokens.add(readStringLiteral(startLine, startCol));
                case '"', '`' -> tokens.add(readQuotedIdentifier(c, startLine, startCol));
                default -> {
                    if (Character.isDigit(c)) {
                        tokens.add(readNumber(startLine, startCol));
                    } else if (isIdentStart(c)) {
                        tokens.add(readIdentifierOrKeyword(startLine, startCol));
                    } else {
                        throw new JupiException.SqlSyntaxException(
                                "Unexpected character '" + c + "'", startLine, startCol);
                    }
                }
            }
        }
        tokens.add(new Token(TokenType.EOF, "", line, col));
        return tokens;
    }

    private Token readStringLiteral(int startLine, int startCol) {
        advance(); // opening quote
        StringBuilder sb = new StringBuilder();
        while (!isAtEnd()) {
            char c = advance();
            if (c == '\'') {
                if (!isAtEnd() && peek() == '\'') {
                    advance();
                    sb.append('\'');
                } else {
                    return new Token(TokenType.STRING, sb.toString(), startLine, startCol);
                }
            } else {
                sb.append(c);
            }
        }
        throw new JupiException.SqlSyntaxException("Unterminated string literal", startLine, startCol);
    }

    private Token readQuotedIdentifier(char quote, int startLine, int startCol) {
        advance();
        StringBuilder sb = new StringBuilder();
        while (!isAtEnd()) {
            char c = advance();
            if (c == quote) {
                return new Token(TokenType.IDENTIFIER, sb.toString(), startLine, startCol);
            }
            sb.append(c);
        }
        throw new JupiException.SqlSyntaxException("Unterminated quoted identifier", startLine, startCol);
    }

    private Token readNumber(int startLine, int startCol) {
        StringBuilder sb = new StringBuilder();
        boolean isDecimal = false;
        while (!isAtEnd() && Character.isDigit(peek())) {
            sb.append(advance());
        }
        if (!isAtEnd() && peek() == '.' && Character.isDigit(peekNext())) {
            isDecimal = true;
            sb.append(advance());
            while (!isAtEnd() && Character.isDigit(peek())) {
                sb.append(advance());
            }
        }
        return new Token(isDecimal ? TokenType.DECIMAL : TokenType.INTEGER, sb.toString(), startLine, startCol);
    }

    private Token readIdentifierOrKeyword(int startLine, int startCol) {
        StringBuilder sb = new StringBuilder();
        while (!isAtEnd() && isIdentPart(peek())) {
            sb.append(advance());
        }
        String raw = sb.toString();
        TokenType kw = KEYWORDS.get(raw.toUpperCase(Locale.ROOT));
        return new Token(kw != null ? kw : TokenType.IDENTIFIER, raw, startLine, startCol);
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private boolean isAtEnd() {
        return pos >= input.length();
    }

    private char peek() {
        return input.charAt(pos);
    }

    private char peekNext() {
        return pos + 1 < input.length() ? input.charAt(pos + 1) : '\0';
    }

    private char advance() {
        char c = input.charAt(pos++);
        if (c == '\n') {
            line++;
            col = 1;
        } else {
            col++;
        }
        return c;
    }
}
