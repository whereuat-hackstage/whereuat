import { type ExpressionSpecification, type Map, type PointLike } from 'maplibre-gl';

import { PLACE_CATEGORIES, type Place } from '../../src/features/map/places';
import placesGeoJson from '../data/beach-please.geojson?raw';
import { send } from './bridge';

const SOURCE = 'places';
const FILL_LAYER = 'places-fill';
const OUTLINE_LAYER = 'places-outline';
export const LABEL_LAYER = 'places-labels';

// Stands are a few metres wide: a fingertip that lands just outside one should still pick it.
const TAP_TOLERANCE_PX = 10;

type PlacesCollection = GeoJSON.FeatureCollection<GeoJSON.Polygon, Place>;

const places: PlacesCollection = JSON.parse(placesGeoJson);
// Look places up by id: properties read back from rendered features turn arrays (center) into strings.
const placesById = new globalThis.Map(places.features.map((f) => [f.properties.id, f.properties]));

// TypeScript can't check a `match` built with a spread, hence the cast.
const categoryColor = [
  'match',
  ['get', 'category'],
  ...Object.entries(PLACE_CATEGORIES).flatMap(([category, { color }]) => [category, color]),
  '#888888',
] as unknown as ExpressionSpecification;

const isSelected: ExpressionSpecification = ['boolean', ['feature-state', 'selected'], false];

let selectedId: string | null = null;

export function addPlaces(map: Map): void {
  map.addSource(SOURCE, { type: 'geojson', data: places, promoteId: 'id' });
  map.addLayer({
    id: FILL_LAYER,
    type: 'fill',
    source: SOURCE,
    paint: {
      'fill-color': categoryColor,
      'fill-opacity': ['case', isSelected, 0.85, 0.45],
    },
  });
  map.addLayer({
    id: OUTLINE_LAYER,
    type: 'line',
    source: SOURCE,
    paint: {
      'line-color': ['case', isSelected, '#111111', categoryColor],
      'line-width': ['case', isSelected, 2.5, 1],
    },
  });
  map.addLayer({
    id: LABEL_LAYER,
    type: 'symbol',
    source: SOURCE,
    minzoom: 17,
    layout: {
      'text-field': ['get', 'name'],
      'text-font': ['Noto Sans Regular'],
      'text-size': 11,
      'text-max-width': 8,
    },
    paint: { 'text-color': '#333333', 'text-halo-color': '#ffffff', 'text-halo-width': 1.2 },
  });

  map.on('click', (event) => {
    const place = placeAt(map, event.point);
    if (place) {
      select(map, place.id);
      send({ type: 'placeTapped', place });
    } else if (selectedId !== null) {
      select(map, null);
      send({ type: 'selectionCleared' });
    }
  });
}

export function clearSelection(map: Map): void {
  select(map, null);
}

function placeAt(map: Map, point: { x: number; y: number }): Place | undefined {
  const t = TAP_TOLERANCE_PX;
  const around: [PointLike, PointLike] = [
    [point.x - t, point.y - t],
    [point.x + t, point.y + t],
  ];
  const [hit] = map.queryRenderedFeatures([point.x, point.y], { layers: [FILL_LAYER] });
  const [near] = hit ? [hit] : map.queryRenderedFeatures(around, { layers: [FILL_LAYER] });
  return near ? placesById.get(String(near.id)) : undefined;
}

function select(map: Map, id: string | null): void {
  if (selectedId !== null) {
    map.setFeatureState({ source: SOURCE, id: selectedId }, { selected: false });
  }
  selectedId = id;
  if (id !== null) {
    map.setFeatureState({ source: SOURCE, id }, { selected: true });
  }
}
