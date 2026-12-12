// The map of the New inbox: one marker per listed property that has a position, linking to its
// page. Reads data-lat / data-lon / data-href / data-label of the cards; no inline script (CSP).
(function () {
  "use strict";
  var el = document.getElementById("inbox-map");
  if (!el || typeof L === "undefined") {
    return;
  }
  var cards = document.querySelectorAll("ol.inbox > li[data-lat]");
  var map = L.map(el, { scrollWheelZoom: false });
  L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    maxZoom: 19,
    attribution:
      '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
  }).addTo(map);
  var points = [];
  Array.prototype.forEach.call(cards, function (li) {
    var lat = parseFloat(li.dataset.lat);
    var lon = parseFloat(li.dataset.lon);
    var href = li.dataset.href || "";
    // only a relative link to a property page is ever used
    if (!isFinite(lat) || !isFinite(lon) || href.indexOf("/property/") !== 0) {
      return;
    }
    var a = document.createElement("a");
    a.href = href;
    a.textContent = li.dataset.label || "Property";
    L.marker([lat, lon]).bindPopup(a).addTo(map);
    points.push([lat, lon]);
  });
  if (points.length === 0) {
    el.hidden = true;
    return;
  }
  map.fitBounds(points, { padding: [24, 24], maxZoom: 15 });
})();
