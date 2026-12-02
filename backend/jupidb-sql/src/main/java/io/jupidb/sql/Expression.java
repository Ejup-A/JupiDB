package io.jupidb.sql;

import io.jupidb.core.Value;

import java.util.List;

/**
 * Typed SQL expression AST nodes.
 */
public sealed interface Expression
        permits Expression.LiteralExpr, Expression.ParameterExpr, Expression.ColumnRefExpr,
                Expression.BinaryExpr, Expression.UnaryExpr, Expression.IsNullExpr,
                Expression.LikeExpr, Expression.InListExpr, Expression.BetweenExpr,
                Expression.FunctionCallExpr {

    enum BinaryOp {
        ADD, SUB, MUL, DIV, MOD,
        EQ, NEQ, LT, LTE, GT, GTE,
        AND, OR
    }

    enum UnaryOp {
        NEGATE, NOT
    }

    record LiteralExpr(Value value) implements Expression {}

    record ParameterExpr(int index) implements Expression {} // 1-based parameter index

    record ColumnRefExpr(String qualifier, String columnName) implements Expression {}

    record BinaryExpr(Expression left, BinaryOp op, Expression right) implements Expression {}

    record UnaryExpr(UnaryOp op, Expression operand) implements Expression {}

    record IsNullExpr(Expression target, boolean negated) implements Expression {}

    record LikeExpr(Expression target, Expression pattern, boolean negated) implements Expression {}

    record InListExpr(Expression target, List<Expression> items, boolean negated) implements Expression {}

    record BetweenExpr(Expression target, Expression low, Expression high, boolean negated) implements Expression {}

    record FunctionCallExpr(String name, boolean distinct, boolean starArg, List<Expression> args) implements Expression {}
}
