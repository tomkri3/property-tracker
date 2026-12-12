"""All dashboards, in the order they are pinned in the collection (Explore listings first)."""

from dashboards import (
    crawl_health,
    duplicates,
    explore,
    interest,
    listing_map,
    market,
    price_drops,
    properties,
    relists,
    removed,
    sold,
    watchlist,
)

ALL = [
    explore.DASHBOARD,
    market.DASHBOARD,
    price_drops.DASHBOARD,
    removed.DASHBOARD,
    listing_map.DASHBOARD,
    crawl_health.DASHBOARD,
    interest.DASHBOARD,
    watchlist.DASHBOARD,
    # Phase 2 (P2-MB): properties across sites, the matching behind them, relists, sold calibration.
    properties.DASHBOARD,
    duplicates.DASHBOARD,
    relists.DASHBOARD,
    sold.DASHBOARD,
]

# The dashboard Metabase opens on (custom homepage).
HOME = explore.NAME


def all_cards():
    """Every card once, in dashboard order. Card names are unique across dashboards."""
    seen: dict[str, object] = {}
    for dashboard in ALL:
        for card in dashboard.cards():
            if card.name in seen and seen[card.name] is not card:
                raise ValueError(f"two different cards are named {card.name!r}")
            seen[card.name] = card
    return list(seen.values())
