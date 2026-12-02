package io.jupidb.sql;

import io.jupidb.core.ColumnDefinition;
import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;

import java.util.*;

/**
 * Recursive-descent SQL parser transforming token streams into typed AST Statements.
 * Reports exact line and column diagnostics on syntax errors.
 */
public final class Parser {
    private final List<Token> tokens;
    private int pos = 0;
    private int nextParamIndex = 1;

    public Parser(List<Token> tokens) {
        this.tokens = Objects.requireNonNull(tokens);
    }

    public static Statement parseSingle(String sql) {
        List<Token> toks = new Lexer(sql).tokenize();
        Parser parser = new Parser(toks);
        Statement stmt = parser.parseStatement();
        while (parser.match(TokenType.SEMICOLON)) {
            // allow trailing semicolons
        }
        if (!parser.check(TokenType.EOF)) {
            Token t = parser.peek();
            throw new JupiException.SqlSyntaxException(
                    "Unexpected token '" + t.lexeme() + "' after statement", t.line(), t.column());
        }
        return stmt;
    }

    public static List<Statement> parseAll(String sql) {
        List<Token> toks = new Lexer(sql).tokenize();
        Parser parser = new Parser(toks);
        List<Statement> list = new ArrayList<>();
        while (!parser.check(TokenType.EOF)) {
            while (parser.match(TokenType.SEMICOLON)) {}
            if (parser.check(TokenType.EOF)) break;
            list.add(parser.parseStatement());
            while (parser.match(TokenType.SEMICOLON)) {}
        }
        return list;
    }

    public Statement parseStatement() {
        Token t = peek();
        return switch (t.type()) {
            case SELECT -> parseSelect();
            case INSERT -> parseInsert();
            case UPDATE -> parseUpdate();
            case DELETE -> parseDelete();
            case CREATE -> parseCreate();
            case DROP -> parseDrop();
            case ALTER -> parseAlter();
            case USE -> {
                advance();
                yield new Statement.UseDatabaseStmt(expectIdentifier("database name"));
            }
            case SHOW -> parseShow();
            case BEGIN -> parseBegin();
            case COMMIT -> {
                advance();
                match(TokenType.TRANSACTION);
                yield new Statement.CommitStmt();
            }
            case ROLLBACK -> {
                advance();
                match(TokenType.TRANSACTION);
                yield new Statement.RollbackStmt();
            }
            case EXPLAIN -> {
                advance();
                yield new Statement.ExplainStmt(parseStatement());
            }
            default -> throw new JupiException.SqlSyntaxException(
                    "Unexpected keyword or token '" + t.lexeme() + "' at start of statement", t.line(), t.column());
        };
    }

    private Statement parseShow() {
        advance(); // SHOW
        if (match(TokenType.DATABASES)) {
            return new Statement.ShowDatabasesStmt();
        }
        if (match(TokenType.TABLES)) {
            return new Statement.ShowTablesStmt();
        }
        Token cur = peek();
        throw new JupiException.SqlSyntaxException("Expected DATABASES or TABLES after SHOW", cur.line(), cur.column());
    }

    private Statement parseBegin() {
        advance(); // BEGIN
        match(TokenType.TRANSACTION);
        String isolation = "SERIALIZABLE";
        if (match(TokenType.ISOLATION)) {
            expect(TokenType.LEVEL, "LEVEL");
            if (match(TokenType.READ)) {
                expect(TokenType.COMMITTED, "COMMITTED");
                isolation = "READ_COMMITTED";
            } else if (match(TokenType.SERIALIZABLE)) {
                isolation = "SERIALIZABLE";
            } else {
                Token cur = peek();
                throw new JupiException.SqlSyntaxException("Expected READ COMMITTED or SERIALIZABLE", cur.line(), cur.column());
            }
        }
        return new Statement.BeginStmt(isolation);
    }

    private Statement parseCreate() {
        advance(); // CREATE
        if (match(TokenType.DATABASE)) {
            boolean ifNotExists = parseIfNotExists();
            String name = expectIdentifier("database name");
            return new Statement.CreateDatabaseStmt(name, ifNotExists);
        }
        if (match(TokenType.TABLE)) {
            return parseCreateTable();
        }
        boolean unique = match(TokenType.UNIQUE);
        if (match(TokenType.INDEX)) {
            return parseCreateIndex(unique);
        }
        Token cur = peek();
        throw new JupiException.SqlSyntaxException("Expected DATABASE, TABLE, or INDEX after CREATE", cur.line(), cur.column());
    }

    private Statement parseCreateTable() {
        boolean ifNotExists = parseIfNotExists();
        String tableName = expectIdentifier("table name");
        expect(TokenType.LPAREN, "'('");

        List<ColumnDefinition> columns = new ArrayList<>();
        List<String> tablePkCols = new ArrayList<>();

        do {
            if (match(TokenType.PRIMARY)) {
                expect(TokenType.KEY, "KEY");
                expect(TokenType.LPAREN, "'('");
                do {
                    tablePkCols.add(expectIdentifier("primary key column"));
                } while (match(TokenType.COMMA));
                expect(TokenType.RPAREN, "')'");
            } else {
                columns.add(parseColumnDefinition());
            }
        } while (match(TokenType.COMMA));

        expect(TokenType.RPAREN, "')'");

        if (columns.isEmpty()) {
            Token cur = peek();
            throw new JupiException.SqlSyntaxException("CREATE TABLE requires at least one column", cur.line(), cur.column());
        }

        // Apply table-level PRIMARY KEY constraint onto matching columns
        if (!tablePkCols.isEmpty()) {
            Set<String> pkSet = new HashSet<>();
            for (String p : tablePkCols) pkSet.add(p.toLowerCase(Locale.ROOT));
            List<ColumnDefinition> updated = new ArrayList<>(columns.size());
            for (ColumnDefinition col : columns) {
                if (pkSet.contains(col.name().toLowerCase(Locale.ROOT))) {
                    updated.add(new ColumnDefinition(col.name(), col.type(), false, true, true, col.defaultValue()));
                } else {
                    updated.add(col);
                }
            }
            columns = updated;
        }

        return new Statement.CreateTableStmt(tableName, ifNotExists, columns, tablePkCols);
    }

    private ColumnDefinition parseColumnDefinition() {
        String colName = expectIdentifier("column name");
        Token typeTok = peek();
        String typeName;
        if (typeTok.type() == TokenType.IDENTIFIER || typeTok.type() == TokenType.DEFAULT) {
            typeName = advance().lexeme();
        } else {
            throw new JupiException.SqlSyntaxException("Expected column data type", typeTok.line(), typeTok.column());
        }
        // Optional length/precision e.g. VARCHAR(255) or DECIMAL(10, 2)
        if (match(TokenType.LPAREN)) {
            while (!check(TokenType.RPAREN) && !check(TokenType.EOF)) {
                advance();
            }
            expect(TokenType.RPAREN, "')'");
        }

        DataType dataType;
        try {
            dataType = DataType.fromSqlName(typeName);
        } catch (IllegalArgumentException e) {
            throw new JupiException.SqlSyntaxException(e.getMessage(), typeTok.line(), typeTok.column());
        }

        boolean nullable = true;
        boolean primaryKey = false;
        boolean unique = false;
        Value defaultVal = Value.NullValue.INSTANCE;

        while (true) {
            if (match(TokenType.PRIMARY)) {
                expect(TokenType.KEY, "KEY");
                primaryKey = true;
                nullable = false;
                unique = true;
            } else if (match(TokenType.UNIQUE)) {
                unique = true;
            } else if (match(TokenType.NOT)) {
                expect(TokenType.NULL, "NULL");
                nullable = false;
            } else if (match(TokenType.NULL)) {
                nullable = true;
            } else if (match(TokenType.DEFAULT)) {
                Expression expr = parsePrimary();
                if (expr instanceof Expression.LiteralExpr lit) {
                    defaultVal = lit.value().isNull() ? Value.NullValue.INSTANCE : lit.value().coerceTo(dataType);
                } else if (expr instanceof Expression.UnaryExpr u && u.op() == Expression.UnaryOp.NEGATE
                        && u.operand() instanceof Expression.LiteralExpr lit) {
                    defaultVal = negateLiteral(lit.value()).coerceTo(dataType);
                } else {
                    Token cur = peek();
                    throw new JupiException.SqlSyntaxException("DEFAULT must be a literal constant", cur.line(), cur.column());
                }
            } else {
                break;
            }
        }
        return new ColumnDefinition(colName, dataType, nullable, primaryKey, unique, defaultVal);
    }

    private Statement parseCreateIndex(boolean unique) {
        boolean ifNotExists = parseIfNotExists();
        String indexName = expectIdentifier("index name");
        expect(TokenType.ON, "ON");
        String tableName = expectIdentifier("table name");
        expect(TokenType.LPAREN, "'('");
        List<String> cols = new ArrayList<>();
        do {
            cols.add(expectIdentifier("index column"));
        } while (match(TokenType.COMMA));
        expect(TokenType.RPAREN, "')'");
        return new Statement.CreateIndexStmt(indexName, tableName, cols, unique, ifNotExists);
    }

    private Statement parseDrop() {
        advance(); // DROP
        if (match(TokenType.DATABASE)) {
            boolean ifExists = parseIfExists();
            return new Statement.DropDatabaseStmt(expectIdentifier("database name"), ifExists);
        }
        if (match(TokenType.TABLE)) {
            boolean ifExists = parseIfExists();
            return new Statement.DropTableStmt(expectIdentifier("table name"), ifExists);
        }
        if (match(TokenType.INDEX)) {
            boolean ifExists = parseIfExists();
            return new Statement.DropIndexStmt(expectIdentifier("index name"), ifExists);
        }
        Token cur = peek();
        throw new JupiException.SqlSyntaxException("Expected DATABASE, TABLE, or INDEX after DROP", cur.line(), cur.column());
    }

    private Statement parseAlter() {
        advance(); // ALTER
        expect(TokenType.TABLE, "TABLE");
        String tableName = expectIdentifier("table name");
        if (match(TokenType.ADD)) {
            match(TokenType.COLUMN);
            return new Statement.AlterTableAddColumnStmt(tableName, parseColumnDefinition());
        }
        if (match(TokenType.DROP)) {
            match(TokenType.COLUMN);
            return new Statement.AlterTableDropColumnStmt(tableName, expectIdentifier("column name"));
        }
        Token cur = peek();
        throw new JupiException.SqlSyntaxException("Expected ADD or DROP in ALTER TABLE", cur.line(), cur.column());
    }

    private Statement parseInsert() {
        advance(); // INSERT
        expect(TokenType.INTO, "INTO");
        String tableName = expectIdentifier("table name");

        List<String> cols = new ArrayList<>();
        if (match(TokenType.LPAREN)) {
            do {
                cols.add(expectIdentifier("column name"));
            } while (match(TokenType.COMMA));
            expect(TokenType.RPAREN, "')'");
        }

        expect(TokenType.VALUES, "VALUES");
        List<List<Expression>> rows = new ArrayList<>();
        do {
            expect(TokenType.LPAREN, "'('");
            List<Expression> row = new ArrayList<>();
            do {
                row.add(parseExpression());
            } while (match(TokenType.COMMA));
            expect(TokenType.RPAREN, "')'");
            rows.add(row);
        } while (match(TokenType.COMMA));

        return new Statement.InsertStmt(tableName, cols, rows);
    }

    private Statement parseSelect() {
        advance(); // SELECT
        boolean distinct = match(TokenType.DISTINCT);

        List<Statement.SelectItem> items = new ArrayList<>();
        do {
            if (match(TokenType.STAR)) {
                items.add(new Statement.SelectItem(null, null, true, null));
            } else {
                // Check for table.*
                if (check(TokenType.IDENTIFIER) && peekAhead(1).type() == TokenType.DOT
                        && peekAhead(2).type() == TokenType.STAR) {
                    String qualifier = advance().lexeme();
                    advance(); // .
                    advance(); // *
                    items.add(new Statement.SelectItem(null, null, true, qualifier));
                } else {
                    Expression expr = parseExpression();
                    String alias = null;
                    if (match(TokenType.AS)) {
                        alias = expectIdentifier("column alias");
                    } else if (check(TokenType.IDENTIFIER) && !isClauseStart(peek())) {
                        alias = advance().lexeme();
                    }
                    items.add(new Statement.SelectItem(expr, alias, false, null));
                }
            }
        } while (match(TokenType.COMMA));

        String fromTable = null;
        String fromAlias = null;
        List<Statement.JoinClause> joins = new ArrayList<>();
        if (match(TokenType.FROM)) {
            fromTable = expectIdentifier("table name");
            if (match(TokenType.AS)) {
                fromAlias = expectIdentifier("table alias");
            } else if (check(TokenType.IDENTIFIER) && !isClauseStart(peek())) {
                fromAlias = advance().lexeme();
            }

            while (check(TokenType.INNER) || check(TokenType.LEFT) || check(TokenType.JOIN)) {
                Statement.JoinType joinType = Statement.JoinType.INNER;
                if (match(TokenType.LEFT)) {
                    joinType = Statement.JoinType.LEFT;
                } else {
                    match(TokenType.INNER);
                }
                expect(TokenType.JOIN, "JOIN");
                String joinTable = expectIdentifier("joined table name");
                String joinAlias = null;
                if (match(TokenType.AS)) {
                    joinAlias = expectIdentifier("joined table alias");
                } else if (check(TokenType.IDENTIFIER) && !isClauseStart(peek())) {
                    joinAlias = advance().lexeme();
                }
                expect(TokenType.ON, "ON");
                Expression onCond = parseExpression();
                joins.add(new Statement.JoinClause(joinType, joinTable, joinAlias, onCond));
            }
        }

        Expression where = null;
        if (match(TokenType.WHERE)) {
            where = parseExpression();
        }

        List<Expression> groupBy = new ArrayList<>();
        if (match(TokenType.GROUP)) {
            expect(TokenType.BY, "BY");
            do {
                groupBy.add(parseExpression());
            } while (match(TokenType.COMMA));
        }

        Expression having = null;
        if (match(TokenType.HAVING)) {
            having = parseExpression();
        }

        List<Statement.OrderByItem> orderBy = new ArrayList<>();
        if (match(TokenType.ORDER)) {
            expect(TokenType.BY, "BY");
            do {
                Expression expr = parseExpression();
                boolean asc = true;
                if (match(TokenType.DESC)) {
                    asc = false;
                } else {
                    match(TokenType.ASC);
                }
                orderBy.add(new Statement.OrderByItem(expr, asc));
            } while (match(TokenType.COMMA));
        }

        Integer limit = null;
        if (match(TokenType.LIMIT)) {
            Token num = expect(TokenType.INTEGER, "integer LIMIT");
            limit = Integer.parseInt(num.lexeme());
        }

        Integer offset = null;
        if (match(TokenType.OFFSET)) {
            Token num = expect(TokenType.INTEGER, "integer OFFSET");
            offset = Integer.parseInt(num.lexeme());
        }

        return new Statement.SelectStmt(distinct, items, fromTable, fromAlias, joins,
                where, groupBy, having, orderBy, limit, offset);
    }

    private Statement parseUpdate() {
        advance(); // UPDATE
        String tableName = expectIdentifier("table name");
        expect(TokenType.SET, "SET");
        List<Statement.Assignment> assignments = new ArrayList<>();
        do {
            String col = expectIdentifier("column name");
            expect(TokenType.EQ, "'='");
            Expression val = parseExpression();
            assignments.add(new Statement.Assignment(col, val));
        } while (match(TokenType.COMMA));

        Expression where = null;
        if (match(TokenType.WHERE)) {
            where = parseExpression();
        }
        return new Statement.UpdateStmt(tableName, assignments, where);
    }

    private Statement parseDelete() {
        advance(); // DELETE
        expect(TokenType.FROM, "FROM");
        String tableName = expectIdentifier("table name");
        Expression where = null;
        if (match(TokenType.WHERE)) {
            where = parseExpression();
        }
        return new Statement.DeleteStmt(tableName, where);
    }

    // ---- Expression Parsing with Precedence ----

    private Expression parseExpression() {
        return parseOr();
    }

    private Expression parseOr() {
        Expression left = parseAnd();
        while (match(TokenType.OR)) {
            left = new Expression.BinaryExpr(left, Expression.BinaryOp.OR, parseAnd());
        }
        return left;
    }

    private Expression parseAnd() {
        Expression left = parseNot();
        while (match(TokenType.AND)) {
            left = new Expression.BinaryExpr(left, Expression.BinaryOp.AND, parseNot());
        }
        return left;
    }

    private Expression parseNot() {
        if (match(TokenType.NOT)) {
            return new Expression.UnaryExpr(Expression.UnaryOp.NOT, parseNot());
        }
        return parseComparison();
    }

    private Expression parseComparison() {
        Expression left = parseAdditive();

        if (match(TokenType.IS)) {
            boolean negated = match(TokenType.NOT);
            expect(TokenType.NULL, "NULL");
            return new Expression.IsNullExpr(left, negated);
        }

        boolean negated = false;
        if (check(TokenType.NOT) && (peekAhead(1).type() == TokenType.IN
                || peekAhead(1).type() == TokenType.BETWEEN
                || peekAhead(1).type() == TokenType.LIKE)) {
            advance(); // NOT
            negated = true;
        }

        if (match(TokenType.LIKE)) {
            return new Expression.LikeExpr(left, parseAdditive(), negated);
        }
        if (match(TokenType.IN)) {
            expect(TokenType.LPAREN, "'('");
            List<Expression> items = new ArrayList<>();
            do {
                items.add(parseExpression());
            } while (match(TokenType.COMMA));
            expect(TokenType.RPAREN, "')'");
            return new Expression.InListExpr(left, items, negated);
        }
        if (match(TokenType.BETWEEN)) {
            Expression low = parseAdditive();
            expect(TokenType.AND, "AND");
            Expression high = parseAdditive();
            return new Expression.BetweenExpr(left, low, high, negated);
        }

        Expression.BinaryOp op = switch (peek().type()) {
            case EQ -> Expression.BinaryOp.EQ;
            case NEQ -> Expression.BinaryOp.NEQ;
            case LT -> Expression.BinaryOp.LT;
            case LTE -> Expression.BinaryOp.LTE;
            case GT -> Expression.BinaryOp.GT;
            case GTE -> Expression.BinaryOp.GTE;
            default -> null;
        };
        if (op != null) {
            advance();
            return new Expression.BinaryExpr(left, op, parseAdditive());
        }
        return left;
    }

    private Expression parseAdditive() {
        Expression left = parseMultiplicative();
        while (check(TokenType.PLUS) || check(TokenType.MINUS)) {
            Expression.BinaryOp op = advance().type() == TokenType.PLUS
                    ? Expression.BinaryOp.ADD : Expression.BinaryOp.SUB;
            left = new Expression.BinaryExpr(left, op, parseMultiplicative());
        }
        return left;
    }

    private Expression parseMultiplicative() {
        Expression left = parseUnary();
        while (check(TokenType.STAR) || check(TokenType.SLASH) || check(TokenType.PERCENT)) {
            TokenType tt = advance().type();
            Expression.BinaryOp op = switch (tt) {
                case STAR -> Expression.BinaryOp.MUL;
                case SLASH -> Expression.BinaryOp.DIV;
                default -> Expression.BinaryOp.MOD;
            };
            left = new Expression.BinaryExpr(left, op, parseUnary());
        }
        return left;
    }

    private Expression parseUnary() {
        if (match(TokenType.MINUS)) {
            Expression operand = parseUnary();
            if (operand instanceof Expression.LiteralExpr lit && lit.value().type().isNumeric()) {
                return new Expression.LiteralExpr(negateLiteral(lit.value()));
            }
            return new Expression.UnaryExpr(Expression.UnaryOp.NEGATE, operand);
        }
        return parsePrimary();
    }

    private Expression parsePrimary() {
        Token t = peek();
        return switch (t.type()) {
            case INTEGER -> {
                advance();
                long val = Long.parseLong(t.lexeme());
                if (val >= Integer.MIN_VALUE && val <= Integer.MAX_VALUE) {
                    yield new Expression.LiteralExpr(new Value.IntValue((int) val));
                }
                yield new Expression.LiteralExpr(new Value.BigIntValue(val));
            }
            case DECIMAL -> {
                advance();
                yield new Expression.LiteralExpr(new Value.DoubleValue(Double.parseDouble(t.lexeme())));
            }
            case STRING -> {
                advance();
                yield new Expression.LiteralExpr(new Value.VarcharValue(t.lexeme()));
            }
            case TRUE -> {
                advance();
                yield new Expression.LiteralExpr(new Value.BooleanValue(true));
            }
            case FALSE -> {
                advance();
                yield new Expression.LiteralExpr(new Value.BooleanValue(false));
            }
            case NULL -> {
                advance();
                yield new Expression.LiteralExpr(Value.NullValue.INSTANCE);
            }
            case PARAMETER -> {
                advance();
                yield new Expression.ParameterExpr(nextParamIndex++);
            }
            case LPAREN -> {
                advance();
                Expression inner = parseExpression();
                expect(TokenType.RPAREN, "')'");
                yield inner;
            }
            case IDENTIFIER -> {
                String first = advance().lexeme();
                if (match(TokenType.LPAREN)) {
                    yield parseFunctionCall(first);
                }
                if (match(TokenType.DOT)) {
                    String col = expectIdentifier("column name");
                    yield new Expression.ColumnRefExpr(first, col);
                }
                yield new Expression.ColumnRefExpr(null, first);
            }
            default -> throw new JupiException.SqlSyntaxException(
                    "Unexpected token '" + t.lexeme() + "' in expression", t.line(), t.column());
        };
    }

    private Expression parseFunctionCall(String fnName) {
        if (match(TokenType.STAR)) {
            expect(TokenType.RPAREN, "')'");
            return new Expression.FunctionCallExpr(fnName.toUpperCase(Locale.ROOT), false, true, List.of());
        }
        boolean distinct = match(TokenType.DISTINCT);
        List<Expression> args = new ArrayList<>();
        if (!check(TokenType.RPAREN)) {
            do {
                args.add(parseExpression());
            } while (match(TokenType.COMMA));
        }
        expect(TokenType.RPAREN, "')'");
        return new Expression.FunctionCallExpr(fnName.toUpperCase(Locale.ROOT), distinct, false, args);
    }

    private Value negateLiteral(Value v) {
        return switch (v) {
            case Value.IntValue i -> new Value.IntValue(-i.value());
            case Value.BigIntValue b -> new Value.BigIntValue(-b.value());
            case Value.DoubleValue d -> new Value.DoubleValue(-d.value());
            default -> throw new JupiException.TypeMismatchException("Cannot negate non-numeric literal");
        };
    }

    private boolean parseIfNotExists() {
        if (match(TokenType.IF)) {
            expect(TokenType.NOT, "NOT");
            expect(TokenType.EXISTS, "EXISTS");
            return true;
        }
        return false;
    }

    private boolean parseIfExists() {
        if (match(TokenType.IF)) {
            expect(TokenType.EXISTS, "EXISTS");
            return true;
        }
        return false;
    }

    private static boolean isClauseStart(Token t) {
        return switch (t.type()) {
            case FROM, WHERE, GROUP, HAVING, ORDER, LIMIT, OFFSET, INNER, LEFT, JOIN, ON, SET, VALUES -> true;
            default -> false;
        };
    }

    private String expectIdentifier(String context) {
        Token t = peek();
        if (t.type() == TokenType.IDENTIFIER) {
            return advance().lexeme();
        }
        throw new JupiException.SqlSyntaxException("Expected " + context + ", found '" + t.lexeme() + "'",
                t.line(), t.column());
    }

    private Token expect(TokenType type, String expectedText) {
        Token t = peek();
        if (t.type() != type) {
            throw new JupiException.SqlSyntaxException(
                    "Expected " + expectedText + ", found '" + t.lexeme() + "'", t.line(), t.column());
        }
        return advance();
    }

    private boolean match(TokenType type) {
        if (check(type)) {
            advance();
            return true;
        }
        return false;
    }

    private boolean check(TokenType type) {
        return peek().type() == type;
    }

    private Token peek() {
        return tokens.get(pos);
    }

    private Token peekAhead(int offset) {
        int idx = Math.min(pos + offset, tokens.size() - 1);
        return tokens.get(idx);
    }

    private Token advance() {
        Token cur = tokens.get(pos);
        if (pos < tokens.size() - 1) pos++;
        return cur;
    }
}
