package cz.propertytracker.source.archviolation;

import cz.propertytracker.crawl.http.HttpSession;
import cz.propertytracker.source.common.TextNormalizer;

/** An "adapter" that only uses what adapters may use (test sources only). */
final class CleanAdapter {
  HttpSession http;

  String clean(String s) {
    return TextNormalizer.normalize(s);
  }
}
