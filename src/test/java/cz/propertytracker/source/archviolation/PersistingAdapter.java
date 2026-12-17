package cz.propertytracker.source.archviolation;

import cz.propertytracker.crawl.CrawlRunner;
import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.listing.ListingRepository;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A deliberately broken "adapter" (test sources only): {@code CrawlArchitectureTest} proves its
 * rule rejects it. Never use as an example.
 */
final class PersistingAdapter {
  JdbcClient jdbc;
  ListingRepository repository;
  CrawlRunner runner;
  HttpSession allowed;
}
