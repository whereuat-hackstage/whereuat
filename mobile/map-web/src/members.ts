import { type GeoJSONSource, type Map } from 'maplibre-gl';

import { type MemberPin } from '../../src/features/map/protocol';

// Group members as live dots with their names (#13). Positions come from the app.
const SOURCE = 'members';
const DOT_LAYER = 'members-dot';
const NAME_LAYER = 'members-name';

const LIVE_COLOR = '#FF2D95';
const STALE_COLOR = '#8a8a8a';
const ME_COLOR = '#3B82F6';
const SMS_COLOR = '#F5A524';
/** Zoom used when the app centres the map on someone. */
const FOCUS_ZOOM = 17.5;

type MemberProperties = Omit<MemberPin, 'lat' | 'lng'>;

const empty: GeoJSON.FeatureCollection<GeoJSON.Point, MemberProperties> = {
  type: 'FeatureCollection',
  features: [],
};

/** Adds the layers on top of everything else, so people are never hidden by the model. */
export function addMembers(map: Map): void {
  map.addSource(SOURCE, { type: 'geojson', data: empty });
  map.addLayer({
    id: DOT_LAYER,
    type: 'circle',
    source: SOURCE,
    paint: {
      'circle-radius': 7,
      'circle-color': [
        'case',
        ['get', 'me'],
        ME_COLOR,
        ['get', 'sms'],
        SMS_COLOR,
        ['get', 'stale'],
        STALE_COLOR,
        LIVE_COLOR,
      ],
      'circle-stroke-width': 2,
      'circle-stroke-color': '#ffffff',
    },
  });
  map.addLayer({
    id: NAME_LAYER,
    type: 'symbol',
    source: SOURCE,
    layout: {
      'text-field': ['get', 'name'],
      'text-font': ['Noto Sans Regular'],
      'text-size': 12,
      'text-anchor': 'bottom',
      'text-offset': [0, -0.9],
      // A friend's name matters more than a stand's: never hide it to avoid overlaps.
      'text-allow-overlap': true,
      'text-ignore-placement': true,
    },
    paint: { 'text-color': '#ffffff', 'text-halo-color': '#111111', 'text-halo-width': 1.4 },
  });
}

export function setMembers(map: Map, members: MemberPin[]): void {
  map.getSource<GeoJSONSource>(SOURCE)?.setData({
    type: 'FeatureCollection',
    features: members.map(({ lat, lng, ...properties }) => ({
      type: 'Feature',
      geometry: { type: 'Point', coordinates: [lng, lat] },
      properties,
    })),
  });
}

/** Centres the map on a person picked in the app's member list. */
export function focusOn(map: Map, lat: number, lng: number): void {
  map.easeTo({ center: [lng, lat], zoom: Math.max(map.getZoom(), FOCUS_ZOOM), duration: 700 });
}
