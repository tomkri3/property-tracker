package cz.propertytracker.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One PostGIS container for the whole test JVM: started on first use, random host port, never
 * reused across JVMs, removed by Ryuk at exit. The same image as the compose {@code db} service.
 *
 * <p>In Spring tests use {@link PostgisTestConfiguration}; in plain tests call {@link #get()} and
 * use its JDBC URL.
 */
public final class PostgisContainer {

  public static final DockerImageName IMAGE =
      DockerImageName.parse("postgis/postgis:17-3.5").asCompatibleSubstituteFor("postgres");

  private static final PostgreSQLContainer CONTAINER =
      new PostgreSQLContainer(IMAGE)
          .withDatabaseName("tracker")
          .withUsername("tracker")
          .withPassword("tracker")
          .withReuse(false);

  private PostgisContainer() {}

  /** The started singleton container. */
  public static synchronized PostgreSQLContainer get() {
    if (!CONTAINER.isRunning()) {
      CONTAINER.start();
    }
    return CONTAINER;
  }

  /** Points {@code spring.datasource.*} at the container (starting it if needed). */
  public static void registerDataSource(DynamicPropertyRegistry registry) {
    PostgreSQLContainer c = get();
    registry.add("spring.datasource.url", c::getJdbcUrl);
    registry.add("spring.datasource.username", c::getUsername);
    registry.add("spring.datasource.password", c::getPassword);
  }
}
