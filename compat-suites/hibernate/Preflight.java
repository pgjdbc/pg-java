import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Preflight database connectivity probe for the Hibernate compat suite.
 *
 * <p>Run via the single-file source launcher with the compat uber-jar on the classpath
 * ({@code java -cp <uber.jar>:<slf4j-api.jar> Preflight.java <jdbcUrl> <user> <password>}). It opens
 * a real JDBC connection through the compat driver and runs {@code SELECT 1}, so a down or
 * misconfigured server fails the harness fast -- instead of turning every Hibernate test into a
 * connection failure that reads as a massive compat regression.
 *
 * <p>Prints {@code PREFLIGHT_OK} and exits 0 on success; prints the error and exits nonzero
 * otherwise. Uses only {@code java.sql} plus an explicit driver load, so the compat driver is
 * exercised exactly as Hibernate loads it. Identical in spirit to the pgjdbc suite's probe.
 */
public class Preflight {
    public static void main(String[] args) {
        if (args.length < 3) {
            System.err.println("usage: Preflight <jdbcUrl> <user> <password>");
            System.exit(64);
        }
        // The single-file source launcher does not trigger ServiceLoader auto-registration, so load
        // the compat driver explicitly (this also confirms the jar actually ships org.postgresql.Driver).
        try {
            Class.forName("org.postgresql.Driver");
        } catch (ClassNotFoundException e) {
            System.err.println("preflight: org.postgresql.Driver not on the classpath (bad uber-jar?)");
            System.exit(2);
        }
        DriverManager.setLoginTimeout(8);
        try (Connection c = DriverManager.getConnection(args[0], args[1], args[2]);
                Statement s = c.createStatement();
                ResultSet rs = s.executeQuery("SELECT 1")) {
            if (rs.next() && rs.getInt(1) == 1) {
                System.out.println("PREFLIGHT_OK");
                return;
            }
            System.err.println("preflight: unexpected result from SELECT 1");
            System.exit(3);
        } catch (Exception e) {
            System.err.println("preflight: " + e.getClass().getName() + ": " + e.getMessage());
            System.exit(2);
        }
    }
}
