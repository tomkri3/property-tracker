package cz.propertytracker.web;

import jakarta.servlet.http.HttpServletRequest;

/** htmx request headers. */
final class Htmx {

  private Htmx() {}

  /**
   * True if htmx asked for a part of the page: {@code HX-Request} without {@code
   * HX-History-Restore-Request} (a history restore needs the whole page).
   */
  static boolean partial(HttpServletRequest request) {
    return "true".equals(request.getHeader("HX-Request"))
        && !"true".equals(request.getHeader("HX-History-Restore-Request"));
  }
}
