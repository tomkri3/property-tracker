// The property page's map: Leaflet with OpenStreetMap tiles (loaded by the browser, with
// attribution). Reads the position from data-lat / data-lon of #map; no inline script (CSP).
(function () {
  "use strict";
  var el = document.getElementById("map");
  if (!el || typeof L === "undefined") {
    return;
  }
  var lat = parseFloat(el.dataset.lat);
  var lon = parseFloat(el.dataset.lon);
  if (!isFinite(lat) || !isFinite(lon)) {
    return;
  }
  var map = L.map(el, { scrollWheelZoom: false }).setView([lat, lon], 15);
  L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    maxZoom: 19,
    attribution:
      '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
  }).addTo(map);
  L.marker([lat, lon]).addTo(map);
})();
