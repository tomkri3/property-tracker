package cz.propertytracker.ops;

import static org.assertj.core.api.Assertions.assertThat;

import cz.propertytracker.support.PostgisContainer;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;

/**
 * {@code backup/backup.sh} (R2 item 7): runs {@code backup/backup_test.sh} (a fake pg_dump, no
 * database) in the image the compose {@code backup} service uses: the healthcheck, retention per
 * database after its own successful dump, the catch-up dump on start, the retry of only the failed
 * database, leftover partial files, a stop during a dump, the DST-safe schedule (FIX-D), umask 077.
 */
class BackupScriptIT {

  @Test
  void theBackupScriptPassesItsShellTests() throws Exception {
    try (GenericContainer<?> c =
        new GenericContainer<>(PostgisContainer.IMAGE)
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("sleep", "infinity"))
            .withCopyFileToContainer(
                MountableFile.forHostPath("backup/backup.sh"), "/backup/backup.sh")
            .withCopyFileToContainer(
                MountableFile.forHostPath("backup/backup_test.sh"), "/backup/backup_test.sh")) {
      c.start();
      ExecResult r = c.execInContainer("bash", "/backup/backup_test.sh");
      assertThat(r.getExitCode()).as(r.getStdout() + r.getStderr()).isZero();
      assertThat(r.getStdout()).contains(" 0 failed").doesNotContain("FAIL ");
    }
  }
}
