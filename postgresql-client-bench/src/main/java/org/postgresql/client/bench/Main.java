package org.postgresql.client.bench;

import org.postgresql.client.bench.cli.BenchCommand;

/**
 * Entry point for the pg-java benchmark tool. Delegates to the picocli command.
 *
 * <p>The JDBC driver under test is never bundled: supply it on the classpath or with
 * {@code --driver-jar}. See {@code docs/plans/jdbc-bench-module.md}.
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) {
        System.exit(BenchCommand.run(args));
    }
}
