package cz.propertytracker.source;

/**
 * How a partition is crawled.
 *
 * <ul>
 *   <li>{@link #FULL}: every list page to the end. Only a COMPLETE FULL run may mark listings
 *       MISSING.
 *   <li>{@link #NEWEST}: only the newest pages (e.g. bazos TOP block plus pages until a page of
 *       known IDs). Never marks anything MISSING.
 *   <li>{@link #RECONCILE}: a secondary list used to derive a flag (RE/MAX {@code ?reserved=1}).
 *       Sets {@code reserved} on ACTIVE listings it did not see. Never marks anything MISSING.
 * </ul>
 */
public enum CrawlMode {
  FULL,
  NEWEST,
  RECONCILE
}
