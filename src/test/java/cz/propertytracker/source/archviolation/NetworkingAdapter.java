package cz.propertytracker.source.archviolation;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

/**
 * A deliberately broken "adapter" (test sources only) that fetches around the polite client: {@code
 * CrawlArchitectureTest.adaptersDoNoNetworkIo} must reject it. Never called, never an example.
 */
final class NetworkingAdapter {

  Document jsoup() throws IOException {
    return Jsoup.connect("https://example.test/").get();
  }

  Document jsoupUrl() throws IOException {
    return Jsoup.parse(URI.create("https://example.test/").toURL(), 1000);
  }

  HttpClient javaNetHttp() {
    return HttpClient.newHttpClient();
  }

  int urlConnection() throws IOException {
    URL url = URI.create("https://example.test/").toURL();
    HttpURLConnection c = (HttpURLConnection) url.openConnection();
    return c.getResponseCode();
  }

  InputStream openStream() throws IOException {
    return URI.create("https://example.test/").toURL().openStream();
  }

  Object apache() {
    return HttpClients.createDefault();
  }
}
