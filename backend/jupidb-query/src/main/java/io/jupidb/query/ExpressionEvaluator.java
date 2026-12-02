package io.jupidb.query;

import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.sql.Expression;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Evaluates typed SQL AST expressions against bound RowContexts and parameter bindings.
 */
public final class ExpressionEvaluator {
    private ExpressionEvaluator() {}

    public static Value evaluate(Expression expr, RowContext ctx, List<Value> params) {
        return switch (expr) {
            case Expression.LiteralExpr lit -> lit.value();
            case Expression.ParameterExpr p -> {
                int idx = p.index() - 1;
                if (params == null || idx < 0 || idx >= params.size()) {
                    throw new JupiException.SemanticException(
                            "Missing bound value for parameter ?" + p.index());
                }
                Value v = params.get(idx);
                yield v == null ? Value.NullValue.INSTANCE : v;
            }
            case Expression.ColumnRefExpr col -> ctx.resolve(col.qualifier(), col.columnName());
            case Expression.UnaryExpr u -> switch (u.op()) {
                case NEGATE -> negate(evaluate(u.operand(), ctx, params));
                case NOT -> evalNot(evaluate(u.operand(), ctx, params));
            };
            case Expression.IsNullExpr isn -> {
                Value v = evaluate(isn.target(), ctx, params);
                boolean result = isn.negated() ? !v.isNull() : v.isNull();
                yield new Value.BooleanValue(result);
            }
            case Expression.LikeExpr like -> {
                Value target = evaluate(like.target(), ctx, params);
                Value pat = evaluate(like.pattern(), ctx, params);
                if (target.isNull() || pat.isNull()) yield Value.NullValue.INSTANCE;
                boolean matches = matchLike(target.displayString(), pat.displayString());
                yield new Value.BooleanValue(like.negated() ? !matches : matches);
            }
            case Expression.InListExpr in -> {
                Value target = evaluate(in.target(), ctx, params);
                if (target.isNull()) yield Value.NullValue.INSTANCE;
                boolean found = false;
                boolean sawNull = false;
                for (Expression item : in.items()) {
                    Value iv = evaluate(item, ctx, params);
                    if (iv.isNull()) {
                        sawNull = true;
                    } else if (safeEquals(target, iv)) {
                        found = true;
                        break;
                    }
                }
                if (found) yield new Value.BooleanValue(!in.negated());
                if (sawNull) yield Value.NullValue.INSTANCE;
                yield new Value.BooleanValue(in.negated());
            }
            case Expression.BetweenExpr btw -> {
                Value target = evaluate(btw.target(), ctx, params);
                Value low = evaluate(btw.low(), ctx, params);
                Value high = evaluate(btw.high(), ctx, params);
                if (target.isNull() || low.isNull() || high.isNull()) yield Value.NullValue.INSTANCE;
                boolean inside = target.compareTo(low) >= 0 && target.compareTo(high) <= 0;
                yield new Value.BooleanValue(btw.negated() ? !inside : inside);
            }
            case Expression.BinaryExpr bin -> evalBinary(bin, ctx, params);
            case Expression.FunctionCallExpr fn -> evalScalarFunction(fn, ctx, params);
        };
    }

    public static boolean isTruthy(Expression expr, RowContext ctx, List<Value> params) {
        if (expr == null) return true;
        Value v = evaluate(expr, ctx, params);
        if (v.isNull()) return false;
        if (v instanceof Value.BooleanValue b) return b.value();
        throw new JupiException.TypeMismatchException("Expected boolean predicate, got " + v.type());
    }

    public static DataType inferType(Expression expr, List<RowContext.BoundColumn> cols) {
        return switch (expr) {
            case Expression.LiteralExpr lit -> lit.value().type();
            case Expression.ParameterExpr ignored -> DataType.VARCHAR;
            case Expression.ColumnRefExpr col -> {
                RowContext dummy = new RowContext(cols, List.of(), null);
                yield dummy.resolveColumn(col.qualifier(), col.columnName()).type();
            }
            case Expression.UnaryExpr u -> u.op() == Expression.UnaryOp.NOT
                    ? DataType.BOOLEAN : inferType(u.operand(), cols);
            case Expression.IsNullExpr ignored1 -> DataType.BOOLEAN;
            case Expression.LikeExpr ignored2 -> DataType.BOOLEAN;
            case Expression.InListExpr ignored3 -> DataType.BOOLEAN;
            case Expression.BetweenExpr ignored4 -> DataType.BOOLEAN;
            case Expression.BinaryExpr b -> switch (b.op()) {
                case EQ, NEQ, LT, LTE, GT, GTE, AND, OR -> DataType.BOOLEAN;
                case ADD, SUB, MUL, DIV, MOD -> {
                    DataType lt = inferType(b.left(), cols);
                    DataType rt = inferType(b.right(), cols);
                    if (lt == DataType.DOUBLE || rt == DataType.DOUBLE || b.op() == Expression.BinaryOp.DIV) {
                        yield DataType.DOUBLE;
                    }
                    if (lt == DataType.BIGINT || rt == DataType.BIGINT) {
                        yield DataType.BIGINT;
                    }
                    yield DataType.INT;
                }
            };
            case Expression.FunctionCallExpr fn -> switch (fn.name()) {
                case "COUNT", "LENGTH" -> DataType.BIGINT;
                case "AVG" -> DataType.DOUBLE;
                case "SUM" -> fn.args().isEmpty() ? DataType.DOUBLE : inferType(fn.args().getFirst(), cols);
                case "MIN", "MAX", "COALESCE" -> fn.args().isEmpty() ? DataType.VARCHAR : inferType(fn.args().getFirst(), cols);
                case "LOWER", "UPPER" -> DataType.VARCHAR;
                case "ABS", "ROUND" -> DataType.DOUBLE;
                default -> DataType.VARCHAR;
            };
        };
    }

    private static Value evalBinary(Expression.BinaryExpr bin, RowContext ctx, List<Value> params) {
        if (bin.op() == Expression.BinaryOp.AND) {
            Value l = evaluate(bin.left(), ctx, params);
            if (!l.isNull() && !asBool(l)) return new Value.BooleanValue(false);
            Value r = evaluate(bin.right(), ctx, params);
            if (!r.isNull() && !asBool(r)) return new Value.BooleanValue(false);
            if (l.isNull() || r.isNull()) return Value.NullValue.INSTANCE;
            return new Value.BooleanValue(true);
        }
        if (bin.op() == Expression.BinaryOp.OR) {
            Value l = evaluate(bin.left(), ctx, params);
            if (!l.isNull() && asBool(l)) return new Value.BooleanValue(true);
            Value r = evaluate(bin.right(), ctx, params);
            if (!r.isNull() && asBool(r)) return new Value.BooleanValue(true);
            if (l.isNull() || r.isNull()) return Value.NullValue.INSTANCE;
            return new Value.BooleanValue(false);
        }

        Value left = evaluate(bin.left(), ctx, params);
        Value right = evaluate(bin.right(), ctx, params);
        if (left.isNull() || right.isNull()) {
            return Value.NullValue.INSTANCE;
        }

        return switch (bin.op()) {
            case EQ -> new Value.BooleanValue(safeEquals(left, right));
            case NEQ -> new Value.BooleanValue(!safeEquals(left, right));
            case LT -> new Value.BooleanValue(compareComparable(left, right) < 0);
            case LTE -> new Value.BooleanValue(compareComparable(left, right) <= 0);
            case GT -> new Value.BooleanValue(compareComparable(left, right) > 0);
            case GTE -> new Value.BooleanValue(compareComparable(left, right) >= 0);
            case ADD, SUB, MUL, DIV, MOD -> evalArithmetic(bin.op(), left, right);
            default -> throw new IllegalStateException();
        };
    }

    private static Value evalArithmetic(Expression.BinaryOp op, Value left, Value right) {
        if (!left.type().isNumeric() || !right.type().isNumeric()) {
            throw new JupiException.TypeMismatchException(
                    "Arithmetic requires numeric types, found " + left.type() + " and " + right.type());
        }
        if (left instanceof Value.DoubleValue || right instanceof Value.DoubleValue || op == Expression.BinaryOp.DIV) {
            double a = ((Number) left.toJavaObject()).doubleValue();
            double b = ((Number) right.toJavaObject()).doubleValue();
            return switch (op) {
                case ADD -> new Value.DoubleValue(a + b);
                case SUB -> new Value.DoubleValue(a - b);
                case MUL -> new Value.DoubleValue(a * b);
                case DIV -> {
                    if (b == 0.0) throw new JupiException.SemanticException("Division by zero");
                    yield new Value.DoubleValue(a / b);
                }
                case MOD -> new Value.DoubleValue(a % b);
                default -> throw new IllegalStateException();
            };
        }
        long a = ((Number) left.toJavaObject()).longValue();
        long b = ((Number) right.toJavaObject()).longValue();
        long res = switch (op) {
            case ADD -> Math.addExact(a, b);
            case SUB -> Math.subtractExact(a, b);
            case MUL -> Math.multiplyExact(a, b);
            case MOD -> {
                if (b == 0L) throw new JupiException.SemanticException("Modulo by zero");
                yield a % b;
            }
            default -> throw new IllegalStateException();
        };
        if (left instanceof Value.BigIntValue || right instanceof Value.BigIntValue) {
            return new Value.BigIntValue(res);
        }
        return (res >= Integer.MIN_VALUE && res <= Integer.MAX_VALUE)
                ? new Value.IntValue((int) res)
                : new Value.BigIntValue(res);
    }

    private static Value evalScalarFunction(Expression.FunctionCallExpr fn, RowContext ctx, List<Value> params) {
        return switch (fn.name()) {
            case "LOWER" -> {
                Value v = evaluate(fn.args().getFirst(), ctx, params);
                yield v.isNull() ? Value.NullValue.INSTANCE : new Value.VarcharValue(v.displayString().toLowerCase(Locale.ROOT));
            }
            case "UPPER" -> {
                Value v = evaluate(fn.args().getFirst(), ctx, params);
                yield v.isNull() ? Value.NullValue.INSTANCE : new Value.VarcharValue(v.displayString().toUpperCase(Locale.ROOT));
            }
            case "LENGTH" -> {
                Value v = evaluate(fn.args().getFirst(), ctx, params);
                yield v.isNull() ? Value.NullValue.INSTANCE : new Value.BigIntValue(v.displayString().length());
            }
            case "COALESCE" -> {
                for (Expression arg : fn.args()) {
                    Value v = evaluate(arg, ctx, params);
                    if (!v.isNull()) yield v;
                }
                yield Value.NullValue.INSTANCE;
            }
            case "ABS" -> {
                Value v = evaluate(fn.args().getFirst(), ctx, params);
                if (v.isNull()) yield Value.NullValue.INSTANCE;
                yield switch (v) {
                    case Value.IntValue i -> new Value.IntValue(Math.abs(i.value()));
                    case Value.BigIntValue b -> new Value.BigIntValue(Math.abs(b.value()));
                    case Value.DoubleValue d -> new Value.DoubleValue(Math.abs(d.value()));
                    default -> throw new JupiException.TypeMismatchException("ABS expects numeric argument");
                };
            }
            case "ROUND" -> {
                Value v = evaluate(fn.args().getFirst(), ctx, params);
                if (v.isNull()) yield Value.NullValue.INSTANCE;
                double d = ((Number) v.toJavaObject()).doubleValue();
                yield new Value.DoubleValue(Math.round(d * 100.0) / 100.0);
            }
            default -> throw new JupiException.SemanticException("Unknown scalar function: " + fn.name());
        };
    }

    private static Value negate(Value v) {
        if (v.isNull()) return Value.NullValue.INSTANCE;
        return switch (v) {
            case Value.IntValue i -> new Value.IntValue(-i.value());
            case Value.BigIntValue b -> new Value.BigIntValue(-b.value());
            case Value.DoubleValue d -> new Value.DoubleValue(-d.value());
            default -> throw new JupiException.TypeMismatchException("Cannot negate " + v.type());
        };
    }

    private static Value evalNot(Value v) {
        if (v.isNull()) return Value.NullValue.INSTANCE;
        return new Value.BooleanValue(!asBool(v));
    }

    private static boolean asBool(Value v) {
        if (v instanceof Value.BooleanValue b) return b.value();
        throw new JupiException.TypeMismatchException("Expected BOOLEAN, found " + v.type());
    }

    private static boolean safeEquals(Value a, Value b) {
        if (a.type().isNumeric() && b.type().isNumeric()) {
            return a.compareTo(b) == 0;
        }
        if (a.type() != b.type()) {
            if (a.type() == DataType.TIMESTAMP && b.type() == DataType.VARCHAR) {
                return a.compareTo(b.coerceTo(DataType.TIMESTAMP)) == 0;
            }
            if (b.type() == DataType.TIMESTAMP && a.type() == DataType.VARCHAR) {
                return a.coerceTo(DataType.TIMESTAMP).compareTo(b) == 0;
            }
            return false;
        }
        return a.compareTo(b) == 0;
    }

    private static int compareComparable(Value a, Value b) {
        if (a.type() == DataType.TIMESTAMP && b.type() == DataType.VARCHAR) {
            return a.compareTo(b.coerceTo(DataType.TIMESTAMP));
        }
        if (b.type() == DataType.TIMESTAMP && a.type() == DataType.VARCHAR) {
            return a.coerceTo(DataType.TIMESTAMP).compareTo(b);
        }
        return a.compareTo(b);
    }

    private static boolean matchLike(String text, String pattern) {
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '%') {
                regex.append(".*");
            } else if (c == '_') {
                regex.append('.');
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        regex.append('$');
        return Pattern.compile(regex.toString(), Pattern.DOTALL).matcher(text).matches();
    }

    public static boolean containsAggregate(Expression expr) {
        if (expr == null) return false;
        return switch (expr) {
            case Expression.FunctionCallExpr fn -> isAggregateName(fn.name())
                    || fn.args().stream().anyMatch(ExpressionEvaluator::containsAggregate);
            case Expression.BinaryExpr b -> containsAggregate(b.left()) || containsAggregate(b.right());
            case Expression.UnaryExpr u -> containsAggregate(u.operand());
            case Expression.IsNullExpr i -> containsAggregate(i.target());
            case Expression.LikeExpr l -> containsAggregate(l.target()) || containsAggregate(l.pattern());
            case Expression.InListExpr in -> containsAggregate(in.target())
                    || in.items().stream().anyMatch(ExpressionEvaluator::containsAggregate);
            case Expression.BetweenExpr btw -> containsAggregate(btw.target())
                    || containsAggregate(btw.low()) || containsAggregate(btw.high());
            default -> false;
        };
    }

    public static boolean isAggregateName(String name) {
        return switch (name) {
            case "COUNT", "SUM", "AVG", "MIN", "MAX" -> true;
            default -> false;
        };
    }
}
