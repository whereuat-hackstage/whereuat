import { type GeoJSONSource, type Map } from 'maplibre-gl';

import { type HeatCell } from '../../src/features/map/protocol';

// How crowded each part of the festival is (#28, #30): one point per H3 cell, sent by the app,
// blended into one density surface like a population density map.
const SOURCE = 'heatmap';
const LAYER = 'heatmap';

type CellProperties = Pick<HeatCell, 'people'>;

const empty: GeoJSON.FeatureCollection = { type: 'FeatureCollection', features: [] };

export function addHeatmap(map: Map, beforeLayerId?: string): void {
  map.addSource(SOURCE, { type: 'geojson', data: empty });
  map.addLayer(
    {
      id: LAYER,
      type: 'heatmap',
      source: SOURCE,
      paint: {
        // The backend sends cells with 3 people or more; from 15 a cell counts fully.
        'heatmap-weight': ['interpolate', ['linear'], ['get', 'people'], 0, 0, 15, 1],
        // Neighbouring cells are about 50 m apart (H3 resolution 11): 15 px at zoom 15, doubling
        // with every zoom level. The kernel fades well before its radius, so it takes about 2.3
        // times that spacing for neighbours to blend into one surface.
        'heatmap-radius': ['interpolate', ['exponential', 2], ['zoom'], 15, 34, 19, 544],
        // Lets the busiest cells (15+ people, several of them side by side) reach dark red.
        'heatmap-intensity': 2.2,
        // Yellow to dark red, as on population density maps.
        'heatmap-color': [
          'interpolate',
          ['linear'],
          ['heatmap-density'],
          0,
          'rgba(255, 255, 178, 0)',
          0.08,
          'rgba(255, 237, 160, 0.55)',
          0.25,
          '#fed976',
          0.45,
          '#feb24c',
          0.6,
          '#fd8d3c',
          0.75,
          '#fc4e2a',
          0.88,
          '#e31a1c',
          1,
          '#b10026',
        ],
        'heatmap-opacity': 0.85,
      },
    },
    beforeLayerId,
  );
}

export function setHeatmap(map: Map, cells: HeatCell[]): void {
  map.getSource<GeoJSONSource>(SOURCE)?.setData({
    type: 'FeatureCollection',
    features: cells.map(({ lat, lng, people }) => {
      const properties: CellProperties = { people };
      return { type: 'Feature', geometry: { type: 'Point', coordinates: [lng, lat] }, properties };
    }),
  });
}
