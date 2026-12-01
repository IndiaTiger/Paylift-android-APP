'use strict';
// Real OpenStreetMap data without an API key: Photon (search / reverse geocoding) and OSRM
// (driving routes). The public instances are shared, best-effort services for light demo use;
// production requires self-hosted or contracted URLs (config.js enforces this).
// Data (c) OpenStreetMap contributors, ODbL. The required attribution is put in each subtitle.
const { ApiError } = require('../util');
const { requestJson } = require('./http');

const ATTRIBUTION = '© OpenStreetMap contributors';
const CACHE_TTL_MS = 10 * 60 * 1000;
const CACHE_MAX = 500;

function osmAdapter(cfg, decodePolyline, cache) {
  async function get(url) {
    const hit = cache.get(url);
    if (hit && hit.expires > Date.now()) return hit.value;
    const value = await requestJson(url, { errorCode: 'MAPS_UPSTREAM_ERROR', headers: { 'User-Agent': cfg.osmUserAgent } });
    if (cache.size >= CACHE_MAX) cache.delete(cache.keys().next().value);
    cache.set(url, { value, expires: Date.now() + CACHE_TTL_MS });
    return value;
  }

  const toPlace = ({ properties: p, geometry }) => {
    const area = [...new Set([p.street, p.district, p.city, p.state].filter(Boolean))].filter((x) => x !== p.name);
    return {
      name: p.name || [p.housenumber, p.street].filter(Boolean).join(' ') || p.city || 'Unnamed place',
      subtitle: [area.join(', '), ATTRIBUTION].filter(Boolean).join(' · '),
      lat: geometry.coordinates[1],
      lng: geometry.coordinates[0],
      category: p.osm_value || 'Place',
      source: 'openstreetmap',
    };
  };

  return {
    name: 'osm',
    async geocode(query) {
      if (query.length < 3) return [];
      const params = new URLSearchParams({ q: query, limit: '8', lat: String(cfg.mapsBiasLat), lon: String(cfg.mapsBiasLng) });
      return ((await get(`${cfg.photonUrl}/api/?${params}`)).features || []).map(toPlace);
    },
    async reverseGeocode(point) {
      const f = (await get(`${cfg.photonUrl}/reverse?lat=${point.lat}&lon=${point.lng}`)).features?.[0];
      if (!f) throw new ApiError(404, 'NO_ADDRESS', 'No address found');
      return { ...toPlace(f), lat: point.lat, lng: point.lng };
    },
    async route(o, d) {
      let r;
      try {
        r = await get(`${cfg.osrmUrl}/route/v1/driving/${o.lng},${o.lat};${d.lng},${d.lat}?overview=simplified&geometries=polyline`);
      } catch (e) {
        if (e.upstreamStatus === 400) throw new ApiError(422, 'NO_ROUTE', 'No route between these points');
        throw e;
      }
      const route = r.code === 'Ok' && r.routes?.[0];
      if (!route) throw new ApiError(422, 'NO_ROUTE', 'No route between these points');
      return {
        distanceMeters: Math.round(route.distance),
        durationMinutes: Math.max(1, Math.ceil(route.duration / 60)),
        polyline: decodePolyline(route.geometry),
        source: 'openstreetmap',
      };
    },
  };
}

module.exports = { osmAdapter, ATTRIBUTION };
