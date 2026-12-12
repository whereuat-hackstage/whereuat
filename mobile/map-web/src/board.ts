import { type Map } from 'maplibre-gl';

import { FESTIVAL_AREA } from './festival';

// The ground of the festival, under the heatmap and the model (#30).
const SOURCE = 'festival-board';
const FILL_LAYER = 'festival-board-fill';
const OUTLINE_LAYER = 'festival-board-outline';

const BOARD_COLOR = '#1c1c1c';
const OUTLINE_COLOR = '#5a5a5a';

/**
 * Covers the base map's streets and labels inside the festival with a plain board. Flat on
 * purpose: a `fill-extrusion` would hide the heatmap drawn on the ground.
 */
export function addBoard(map: Map): void {
  map.addSource(SOURCE, {
    type: 'geojson',
    data: {
      type: 'Feature',
      geometry: {
        type: 'Polygon',
        coordinates: [[...FESTIVAL_AREA, ...FESTIVAL_AREA.slice(0, 1)]],
      },
      properties: {},
    },
  });
  map.addLayer({
    id: FILL_LAYER,
    type: 'fill',
    source: SOURCE,
    paint: { 'fill-color': BOARD_COLOR },
  });
  map.addLayer({
    id: OUTLINE_LAYER,
    type: 'line',
    source: SOURCE,
    paint: { 'line-color': OUTLINE_COLOR, 'line-width': 1.5 },
  });
}
