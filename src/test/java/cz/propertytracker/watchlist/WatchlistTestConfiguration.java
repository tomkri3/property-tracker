package cz.propertytracker.watchlist;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Beans of {@link WatchlistIntegrationTest}: {@link TestSrealityAdapter} unless an adapter of
 * package {@code cz.propertytracker.source.sreality} is registered (after the merge the real one is
 * used, and the tests stay the same).
 */
@TestConfiguration(proxyBeanMethods = false)
public class WatchlistTestConfiguration {

  /** Bean name of the stand-in sreality adapter. */
  public static final String TEST_SREALITY = "testSrealityAdapter";

  @Bean
  static BeanDefinitionRegistryPostProcessor testSrealityAdapterRegistrar() {
    return new BeanDefinitionRegistryPostProcessor() {
      @Override
      public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
        for (String name : registry.getBeanDefinitionNames()) {
          String type = registry.getBeanDefinition(name).getBeanClassName();
          if (type != null && type.startsWith("cz.propertytracker.source.sreality.")) {
            return;
          }
        }
        registry.registerBeanDefinition(
            TEST_SREALITY, new RootBeanDefinition(TestSrealityAdapter.class));
      }

      @Override
      public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {}
    };
  }
}
