package io.jupidb.sql;

public record Token(TokenType type, String lexeme, int line, int column) {}
