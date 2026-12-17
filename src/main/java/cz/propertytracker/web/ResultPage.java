package cz.propertytracker.web;

import java.util.List;

/**
 * One page of rows.
 *
 * @param rows the rows of this page
 * @param total rows over all pages
 * @param page 1-based page number
 * @param pageSize rows per page
 */
public record ResultPage<T>(List<T> rows, long total, int page, int pageSize) {

  public ResultPage {
    rows = List.copyOf(rows);
  }

  /** Number of pages (at least 1). */
  public int pages() {
    return (int) Math.max(1, (total + pageSize - 1) / pageSize);
  }

  public boolean hasPrevious() {
    return page > 1;
  }

  public boolean hasNext() {
    return page < pages();
  }

  /** 1-based number of the first row shown, 0 when empty. */
  public long from() {
    return rows.isEmpty() ? 0 : (long) (page - 1) * pageSize + 1;
  }

  /** 1-based number of the last row shown, 0 when empty. */
  public long to() {
    return rows.isEmpty() ? 0 : from() + rows.size() - 1;
  }
}
