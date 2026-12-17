package cz.propertytracker.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cz.propertytracker.support.PostgisContainer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * The non-superuser roles (R2 item 4) on the compose image, both ways: a fresh volume initialised
 * by {@code db/init} and an existing superuser-owned install moved over by {@code
 * db/migrate-roles.sh}. Checks that the app migrates as {@code tracker_app}, {@code tracker_ro}
 * reads new views, Metabase can use its database as {@code metabase_app}, {@code tracker_backup}
 * dumps both databases, and nobody of them is a superuser.
 */
class DbRolesIT {

  static final String SUPERUSER = "tracker";
  static final String SUPERUSER_PASSWORD = "superuser-test-password";
  static final String DB = "tracker";
  static final Map<String, String> PASSWORDS =
      Map.of(
          "TRACKER_APP_PASSWORD", "app-test-password-0001",
          "TRACKER_RO_PASSWORD", "ro-test-password-00001",
          "METABASE_DB_PASSWORD", "mb-test-password-00001",
          "TRACKER_BACKUP_PASSWORD", "backup-test-password-01");

  /** The compose db service: our init scripts only (compose mounts db/init over the image's). */
  static PostgreSQLContainer container(MountableFile init01, boolean withRoles) {
    PostgreSQLContainer c =
        new PostgreSQLContainer(PostgisContainer.IMAGE)
            .withDatabaseName(DB)
            .withUsername(SUPERUSER)
            .withPassword(SUPERUSER_PASSWORD)
            .withEnv(PASSWORDS)
            .withCopyToContainer(
                Transferable.of("#!/bin/bash\n# hidden: compose mounts db/init here\n"),
                "/docker-entrypoint-initdb.d/10_postgis.sh")
            .withCopyFileToContainer(init01, "/docker-entrypoint-initdb.d/01-init.sh");
    if (withRoles) {
      c =
          c.withCopyFileToContainer(
              MountableFile.forHostPath("db/init/roles.bash"),
              "/docker-entrypoint-initdb.d/roles.bash");
    }
    return c;
  }

  static String url(PostgreSQLContainer c, String db) {
    return "jdbc:postgresql://" + c.getHost() + ":" + c.getMappedPort(5432) + "/" + db;
  }

  static Connection connect(PostgreSQLContainer c, String db, String user) throws SQLException {
    String password =
        switch (user) {
          case SUPERUSER -> SUPERUSER_PASSWORD;
          case "tracker_app" -> PASSWORDS.get("TRACKER_APP_PASSWORD");
          case "tracker_ro" -> PASSWORDS.get("TRACKER_RO_PASSWORD");
          case "metabase_app" -> PASSWORDS.get("METABASE_DB_PASSWORD");
          case "tracker_backup" -> PASSWORDS.get("TRACKER_BACKUP_PASSWORD");
          default -> throw new IllegalArgumentException(user);
        };
    return DriverManager.getConnection(url(c, db), user, password);
  }

  static void exec(Connection c, String... sql) throws SQLException {
    try (Statement s = c.createStatement()) {
      for (String q : sql) {
        s.execute(q);
      }
    }
  }

  static String query(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getString(1);
    }
  }

  static void migrateAsApp(PostgreSQLContainer c, String... locations) {
    Flyway.configure()
        .dataSource(url(c, DB), "tracker_app", PASSWORDS.get("TRACKER_APP_PASSWORD"))
        .locations(locations)
        .load()
        .migrate();
  }

  static ExecResult bash(PostgreSQLContainer c, String script) throws Exception {
    return c.execInContainer("bash", "-c", script);
  }

  // --- checks shared by both ways ---------------------------------------------------------------

  static void noRoleIsASuperuser(PostgreSQLContainer c) throws SQLException {
    try (Connection su = connect(c, DB, SUPERUSER)) {
      assertThat(
              query(
                  su,
                  """
                  select string_agg(rolname || ':' || rolsuper, ',' order by rolname) from pg_roles
                  where rolname in ('tracker_app', 'tracker_ro', 'metabase_app', 'tracker_backup')
                  """))
          .isEqualTo("metabase_app:false,tracker_app:false,tracker_backup:false,tracker_ro:false");
    }
    try (Connection app = connect(c, DB, "tracker_app")) {
      assertThatThrownBy(() -> exec(app, "copy (select 1) to program 'true'"))
          .hasMessageContaining("permission denied");
      assertThatThrownBy(() -> exec(app, "create role fixa_intruder"))
          .hasMessageContaining("permission denied");
    }
  }

  static void trackerObjectsBelongToTrackerApp(PostgreSQLContainer c) throws SQLException {
    try (Connection su = connect(c, DB, SUPERUSER)) {
      assertThat(
              query(
                  su,
                  """
                  select coalesce(string_agg(c.relname, ','), '') from pg_class c
                  join pg_namespace n on n.oid = c.relnamespace
                  where n.nspname = 'public' and c.relkind in ('r', 'v', 'm', 'S')
                    and c.relowner <> 'tracker_app'::regrole
                    and not exists (select 1 from pg_depend d
                      where d.classid = 'pg_class'::regclass and d.objid = c.oid
                      and d.deptype = 'e')
                  """))
          .isEmpty();
      assertThat(
              query(
                  su,
                  "select pg_get_userbyid(relowner) from pg_class"
                      + " where relname = 'flyway_schema_history'"))
          .isEqualTo("tracker_app");
    }
  }

  static void trackerRoReadsButNeverWrites(PostgreSQLContainer c, String view) throws SQLException {
    try (Connection ro = connect(c, DB, "tracker_ro")) {
      assertThat(query(ro, "select count(*) from " + view)).isNotNull();
      assertThatThrownBy(() -> exec(ro, "delete from crawl_run")).isInstanceOf(SQLException.class);
    }
  }

  static void metabaseAppOwnsItsDatabase(PostgreSQLContainer c) throws SQLException {
    try (Connection su = connect(c, DB, SUPERUSER)) {
      assertThat(
              query(
                  su, "select pg_get_userbyid(datdba) from pg_database where datname = 'metabase'"))
          .isEqualTo("metabase_app");
    }
    try (Connection mb = connect(c, "metabase", "metabase_app")) {
      exec(
          mb,
          "create table fixa_mb_check (id serial primary key, v text)",
          "insert into fixa_mb_check (v) values ('x')",
          "drop table fixa_mb_check");
    }
    assertThatThrownBy(() -> connect(c, DB, "metabase_app").close())
        .hasMessageContaining("permission denied for database");
    assertThatThrownBy(() -> connect(c, "metabase", "tracker_ro").close())
        .hasMessageContaining("permission denied for database");
  }

  static void backupDumpsBothDatabases(PostgreSQLContainer c) throws Exception {
    // re-review (FIX-D): pg_read_all_data does not cover large objects; a dump of a database with
    // one owned by its role failed. Neither app uses them today, but a dump must never fail on one.
    try (Connection mb = connect(c, "metabase", "metabase_app")) {
      exec(mb, "select lo_from_bytea(0, convert_to('metabase large object', 'UTF8'))");
    }
    try (Connection app = connect(c, DB, "tracker_app")) {
      exec(app, "select lo_from_bytea(0, convert_to('tracker large object', 'UTF8'))");
    }
    c.copyFileToContainer(MountableFile.forHostPath("backup/backup.sh"), "/backup/backup.sh");
    String env =
        "export PGHOST=127.0.0.1 PGUSER=tracker_backup PGDATABASE=tracker BACKUP_DIR=/tmp/backups"
            + " PGPASSWORD='"
            + PASSWORDS.get("TRACKER_BACKUP_PASSWORD")
            + "'; ";
    ExecResult once = bash(c, env + "bash /backup/backup.sh --once");
    assertThat(once.getExitCode()).as(once.getStdout() + once.getStderr()).isZero();
    assertThat(once.getStdout()).contains("wrote tracker-").contains("wrote metabase-");
    assertThat(bash(c, env + "bash /backup/backup.sh --check").getExitCode()).isZero();
    ExecResult list =
        bash(
            c,
            "pg_restore --list /tmp/backups/tracker-*.dump | grep -c 'TABLE DATA public listing '");
    assertThat(list.getStdout().strip()).isEqualTo("1");
    for (String db : new String[] {"tracker", "metabase"}) {
      ExecResult blobs = bash(c, "pg_restore --list /tmp/backups/" + db + "-*.dump");
      assertThat(blobs.getStdout()).as(db).contains("BLOB");
      ExecResult data =
          bash(
              c,
              "pg_restore --data-only --file=- /tmp/backups/" + db + "-*.dump | grep -c lo_open");
      assertThat(data.getStdout().strip()).as(db).isNotEqualTo("0");
    }
    try (Connection backup = connect(c, DB, "tracker_backup")) {
      assertThatThrownBy(() -> exec(backup, "create table fixa_backup_write (x int)"))
          .isInstanceOf(SQLException.class);
    }
  }

  // --- the two ways -----------------------------------------------------------------------------

  @Test
  void aFreshVolumeGetsTheRolesAndTheAppMigratesAsTrackerApp() throws Exception {
    try (PostgreSQLContainer c = container(MountableFile.forHostPath("db/init/01-init.sh"), true)) {
      c.start();

      migrateAsApp(c, "classpath:db/migration");

      noRoleIsASuperuser(c);
      trackerObjectsBelongToTrackerApp(c);
      trackerRoReadsButNeverWrites(c, "v_interest_listings");
      try (Connection app = connect(c, DB, "tracker_app")) {
        exec(app, "create view v_fixa_later as select id from listing");
      }
      trackerRoReadsButNeverWrites(c, "v_fixa_later");
      metabaseAppOwnsItsDatabase(c);
      backupDumpsBothDatabases(c);
    }
  }

  @Test
  void anExistingSuperuserInstallIsMovedOverWithoutBreakingOpenSessions() throws Exception {
    try (PostgreSQLContainer c =
        container(MountableFile.forClasspathResource("ops/old-01-init.sh"), false)) {
      c.start();
      // the install as it was: Flyway and Metabase as the superuser
      Flyway.configure()
          .dataSource(url(c, DB), SUPERUSER, SUPERUSER_PASSWORD)
          .locations("classpath:db/migration")
          .load()
          .migrate();
      try (Connection mb = connect(c, "metabase", SUPERUSER)) {
        exec(
            mb,
            "create table core_user (id serial primary key, email text)",
            "create table report_card (id bigint generated by default as identity primary key,"
                + " name text)",
            "create sequence standalone_seq",
            "create view v_users as select id from core_user",
            "insert into core_user (email) values ('someone@example.org')");
      }
      try (Connection oldApp = connect(c, DB, SUPERUSER)) {
        exec(
            oldApp,
            "insert into crawl_run (source, partition, kind, mode, started_at)"
                + " values ('fake', 'SALE/FLAT/MSK', 'FULL', 'FULL', now())");

        c.copyFileToContainer(MountableFile.forHostPath("db"), "/tracker-db");
        ExecResult migrated = c.execInContainer("bash", "/tracker-db/migrate-roles.sh");
        assertThat(migrated.getExitCode()).as(migrated.getStdout() + migrated.getStderr()).isZero();
        assertThat(migrated.getStdout()).contains("tracker=0 metabase=0");

        // the session opened before the move still works
        exec(
            oldApp,
            "insert into crawl_run (source, partition, kind, mode, started_at)"
                + " values ('fake', 'SALE/FLAT/MSK', 'FULL', 'FULL', now())");
        assertThat(query(oldApp, "select count(*) from crawl_run")).isEqualTo("2");
      }

      noRoleIsASuperuser(c);
      trackerObjectsBelongToTrackerApp(c);
      // a later migration as tracker_app: alter a table, replace a view, add a view
      migrateAsApp(c, "classpath:db/migration", "classpath:ops/flyway-roles-test");
      trackerObjectsBelongToTrackerApp(c);
      trackerRoReadsButNeverWrites(c, "v_fixa_roles_new");
      trackerRoReadsButNeverWrites(c, "v_removed_listings");
      trackerRoReadsButNeverWrites(c, "v_interest_listings");

      try (Connection mb = connect(c, "metabase", "metabase_app")) {
        exec(
            mb,
            "insert into core_user (email) values ('other@example.org')",
            "insert into report_card (name) values ('card')",
            "select nextval('standalone_seq')",
            "alter table core_user add column locale text",
            "drop view v_users");
      }
      metabaseAppOwnsItsDatabase(c);

      ExecResult again = c.execInContainer("bash", "/tracker-db/migrate-roles.sh");
      assertThat(again.getExitCode()).as(again.getStdout() + again.getStderr()).isZero();
      backupDumpsBothDatabases(c);
    }
  }
}
