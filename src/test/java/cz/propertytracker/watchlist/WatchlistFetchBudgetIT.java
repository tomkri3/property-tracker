package cz.propertytracker.watchlist;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The daily budget of live fetches caused by watchlist adds: counted per day in the database (so a
 * restart does not reset it), atomic, per day.
 */
@WatchlistIntegrationTest
class WatchlistFetchBudgetIT {

  static final LocalDate DAY = LocalDate.of(2026, 12, 10);

  @Autowired WatchlistRepository repository;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  void clean() {
    new TestListings(jdbc).truncate();
  }

  @Test
  void theBudgetOfADayIsUsedUpAfterTheLimit() {
    for (int i = 0; i < 30; i++) {
      assertThat(repository.takeFetch(DAY, 30)).as("fetch " + i).isTrue();
    }
    assertThat(repository.takeFetch(DAY, 30)).isFalse();
    assertThat(repository.takeFetch(DAY, 30)).isFalse();
    // refused takes are not counted
    assertThat(repository.fetchesOn(DAY)).isEqualTo(30);
  }

  @Test
  void aNewDayHasANewBudgetAndTheCountIsInTheDatabase() {
    for (int i = 0; i < 3; i++) {
      assertThat(repository.takeFetch(DAY, 3)).isTrue();
    }
    assertThat(repository.takeFetch(DAY, 3)).isFalse();
    assertThat(repository.takeFetch(DAY.plusDays(1), 3)).isTrue();
    assertThat(repository.fetchesOn(DAY.plusDays(1))).isEqualTo(1);
    // what a restarted scraper reads: the rows, not a counter in memory
    assertThat(
            jdbc.sql("select fetches from watchlist_fetch_budget where day = :d")
                .param("d", DAY)
                .query(Integer.class)
                .single())
        .isEqualTo(3);
  }

  @Test
  void aLimitOfZeroAllowsNoFetchAndOldDaysAreForgotten() {
    assertThat(repository.takeFetch(DAY, 0)).isFalse();
    assertThat(repository.fetchesOn(DAY)).isZero();

    assertThat(repository.takeFetch(DAY.minusDays(90), 5)).isTrue();
    assertThat(repository.takeFetch(DAY, 5)).isTrue();
    assertThat(
            jdbc.sql("select count(*) from watchlist_fetch_budget").query(Integer.class).single())
        .isEqualTo(1);
  }

  @Test
  void parallelTakesNeverExceedTheLimit() throws Exception {
    var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
    try {
      var futures = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
      for (int i = 0; i < 40; i++) {
        futures.add(pool.submit(() -> repository.takeFetch(DAY, 10)));
      }
      int granted = 0;
      for (var f : futures) {
        if (f.get()) {
          granted++;
        }
      }
      assertThat(granted).isEqualTo(10);
      assertThat(repository.fetchesOn(DAY)).isEqualTo(10);
    } finally {
      pool.shutdownNow();
    }
  }
}
