package cz.propertytracker.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import cz.propertytracker.watchlist.WatchlistIntegrationTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** The "Metabase" link of the navigation (METABASE_URL). */
@WatchlistIntegrationTest
@TestPropertySource(properties = "tracker.web.metabase-url=http://tracker.example.test")
class MetabaseLinkIT {

  @Autowired WebApplicationContext context;

  @Test
  void theLinkIsOnEveryPageWithTheKeySet() throws Exception {
    MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    for (String path : new String[] {"/new", "/", "/bargains", "/changes", "/watchlist"}) {
      String html =
          mvc.perform(get(path).with(user("test-user")))
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(html)
          .as(path)
          .contains("href=\"http://tracker.example.test\"")
          .contains("target=\"_blank\"")
          .contains("rel=\"noopener noreferrer\"")
          .contains("Metabase");
    }
  }

  @Test
  void aValueThatIsNotAnHttpUrlFailsFast() {
    assertThatThrownBy(
            () -> new WebProperties("u", "p", 10, Duration.ofMinutes(15), "javascript:x"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("METABASE_URL");
    assertThatThrownBy(() -> new WebProperties("u", "p", 10, Duration.ofMinutes(15), "tracker"))
        .isInstanceOf(IllegalStateException.class);
    // a host name with an underscore has no URI host, but is a valid address for the link
    assertThat(
            new WebProperties("u", "p", 10, Duration.ofMinutes(15), "http://tracker_home:3000")
                .metabaseUrl())
        .isEqualTo("http://tracker_home:3000");
    assertThatThrownBy(() -> new WebProperties("u", "p", 10, Duration.ofMinutes(15), "http://"))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () -> new WebProperties("u", "p", 10, Duration.ofMinutes(15), "//tracker.test/x"))
        .isInstanceOf(IllegalStateException.class);
    assertThat(new WebProperties("u", "p", 10, Duration.ofMinutes(15), "").metabaseUrl()).isEmpty();
  }
}
