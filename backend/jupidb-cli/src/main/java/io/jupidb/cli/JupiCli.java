package io.jupidb.cli;

import io.jupidb.protocol.WireClient;
import io.jupidb.query.QueryResult;

import java.io.BufferedReader;
import java.io.Console;
import java.io.InputStreamReader;
import java.util.List;

/**
 * Interactive and single-command terminal SQL shell for JupiDB over JPWP TCP wire protocol.
 */
public final class JupiCli {
    private JupiCli() {}

    public static void main(String[] args) throws Exception {
        String host = "127.0.0.1";
        int port = 5433;
        String user = "admin";
        String password = System.getenv("JUPIDB_PASSWORD");
        String database = "default";
        String singleSql = null;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--host", "-h" -> host = args[++i];
                case "--port", "-p" -> port = Integer.parseInt(args[++i]);
                case "--user", "-U" -> user = args[++i];
                case "--password", "-W" -> password = args[++i];
                case "--db", "-d" -> database = args[++i];
                case "--command", "-c" -> singleSql = args[++i];
                case "--help" -> {
                    printUsage();
                    return;
                }
                default -> {
                    System.err.println("Unknown option: " + args[i]);
                    printUsage();
                    System.exit(2);
                }
            }
        }

        if (password == null || password.isBlank()) {
            Console console = System.console();
            if (console != null) {
                char[] pw = console.readPassword("Password for %s: ", user);
                password = pw == null ? "" : new String(pw);
            } else {
                System.err.println("Password required via --password or JUPIDB_PASSWORD");
                System.exit(1);
            }
        }

        try (WireClient client = WireClient.connect(host, port, user, password, database)) {
            if (singleSql != null) {
                QueryResult res = client.execute(singleSql, List.of());
                System.out.println(ResultTableFormatter.format(res));
                return;
            }

            System.out.printf("Connected to JupiDB %s (%s:%d/%s as %s [%s])%n",
                    client.authInfo().serverVersion(), host, port,
                    client.authInfo().database(), client.authInfo().username(), client.authInfo().role());
            System.out.println("Type SQL statements ending with ';', or \\dt, \\db, \\q");

            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
            StringBuilder buffer = new StringBuilder();
            while (true) {
                System.out.print(buffer.isEmpty() ? "jupidb> " : "     -> ");
                System.out.flush();
                String line = reader.readLine();
                if (line == null) break;
                String trimmed = line.trim();

                if (buffer.isEmpty() && trimmed.startsWith("\\")) {
                    if ("\\q".equals(trimmed) || "\\quit".equals(trimmed)) break;
                    if ("\\dt".equals(trimmed)) {
                        runAndPrint(client, "SHOW TABLES");
                        continue;
                    }
                    if ("\\db".equals(trimmed)) {
                        runAndPrint(client, "SHOW DATABASES");
                        continue;
                    }
                    if ("\\help".equals(trimmed)) {
                        System.out.println("Meta-commands: \\dt (tables), \\db (databases), \\q (quit)");
                        continue;
                    }
                }

                buffer.append(line).append('\n');
                if (trimmed.endsWith(";")) {
                    String sql = buffer.toString().trim();
                    buffer.setLength(0);
                    runAndPrint(client, sql);
                }
            }
        }
    }

    private static void runAndPrint(WireClient client, String sql) {
        try {
            QueryResult res = client.execute(sql, List.of());
            System.out.println(ResultTableFormatter.format(res));
        } catch (Exception e) {
            System.err.println("ERROR: " + e.getMessage());
        }
    }

    private static void printUsage() {
        System.out.println("""
                Usage: jupidb-cli [options]
                  --host, -h <host>       Server host (default 127.0.0.1)
                  --port, -p <port>       TCP wire port (default 5433)
                  --user, -U <username>   Username (default admin)
                  --password, -W <pass>   Password (or JUPIDB_PASSWORD env)
                  --db, -d <database>     Target database (default default)
                  --command, -c <sql>     Execute single SQL command and exit""");
    }
}
