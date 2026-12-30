import java.nio.file.*;
import java.sql.*;
import java.util.*;

/**
 * Import an offline, read-only backup. The order follows the foreign keys of the last H2 release.
 */
class MigrateH2 {
  static final List<String> TABLES =
      List.of(
          "project",
          "source_version",
          "source_unit",
          "criterion",
          "review_issue",
          "job",
          "plan_version",
          "test_case",
          "criterion_case",
          "case_step",
          "assertion",
          "idempotency",
          "environment",
          "approval",
          "test_run",
          "run_scope",
          "run_budget",
          "audit_event");

  public static void main(String[] args) throws Exception {
    String url =
        "jdbc:h2:file:"
            + Path.of(args[0]).toAbsolutePath()
            + ";IFEXISTS=TRUE;ACCESS_MODE_DATA=r;MODE=MySQL;DATABASE_TO_LOWER=TRUE";
    try (var source =
            DriverManager.getConnection(
                url,
                System.getenv().getOrDefault("REALENV_H2_USER", ""),
                System.getenv().getOrDefault("REALENV_H2_PASSWORD", ""));
        var pg =
            DriverManager.getConnection(
                System.getenv("REALENV_DB_URL"),
                System.getenv("REALENV_DB_USER"),
                System.getenv("REALENV_DB_PASSWORD"));
        var sql = pg.createStatement()) {
      pg.setAutoCommit(false);
      try {
        sql.execute(Files.readString(Path.of("control/src/main/resources/schema.sql")));
        sql.execute("lock table project in access exclusive mode");
        for (String table : TABLES) {
          if (count(pg, table) != 0) throw new IllegalStateException("Target not empty: " + table);
        }
        for (String table : TABLES) copy(source, pg, table);
        pg.commit();
      } catch (Exception e) {
        pg.rollback();
        throw e;
      }
    }
  }

  static long count(Connection db, String table) throws SQLException {
    try (var stmt = db.createStatement();
        var result = stmt.executeQuery("select count(*) from " + table)) {
      result.next();
      return result.getLong(1);
    }
  }

  static void copy(Connection source, Connection target, String table) throws SQLException {
    try (var query = source.createStatement();
        var rows = query.executeQuery("select * from " + table)) {
      int n = rows.getMetaData().getColumnCount();
      var columns = new ArrayList<String>();
      for (int i = 1; i <= n; i++) {
        String name = rows.getMetaData().getColumnName(i);
        if (!name.matches("[a-z_]+")) throw new SQLException("Invalid legacy column");
        columns.add(name);
      }
      String insert =
          "insert into "
              + table
              + " ("
              + String.join(",", columns)
              + ") values ("
              + String.join(",", Collections.nCopies(n, "?"))
              + ")";
      try (var statement = target.prepareStatement(insert)) {
        while (rows.next()) {
          for (int i = 1; i <= n; i++) {
            if (rows.getMetaData().getColumnType(i) == Types.TIMESTAMP) {
              statement.setObject(i, rows.getObject(i, java.time.LocalDateTime.class));
            } else statement.setObject(i, rows.getObject(i));
          }
          statement.executeUpdate();
        }
      }
      long total = count(target, table);
      if (total != count(source, table)) throw new SQLException("Count mismatch for " + table);
      System.out.println(table + " " + total);
    }
  }
}
