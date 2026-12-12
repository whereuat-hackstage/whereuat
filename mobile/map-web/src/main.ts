import 'maplibre-gl/dist/maplibre-gl.css';
import './style.css';

import { Map, setWorkerUrl } from 'maplibre-gl';
import workerSource from 'maplibre-gl/dist/maplibre-gl-worker.mjs?raw';

import { addBoard } from './board';
import { onAppMessage, send } from './bridge';
import { FESTIVAL_CENTER } from './festival';
import { addHeatmap, setHeatmap } from './heatmap';
import { addMembers, focusOn, setMembers } from './members';
import { addModel } from './model';
import { addPlaces, clearSelection, LABEL_LAYER } from './places';
import { addViewControls, setViewMode } from './view';

// The page is a single HTML string inside the app, so there is no worker file next to it to load.
setWorkerUrl(URL.createObjectURL(new Blob([workerSource], { type: 'text/javascript' })));

// Whole world for now, with online tiles. Later: restrict to the festival and go offline (#29).
const STYLE_URL = 'https://tiles.openfreemap.org/styles/dark';

window.addEventListener('error', (event) => send({ type: 'error', message: event.message }));

const map = new Map({
  container: 'map',
  style: STYLE_URL,
  center: FESTIVAL_CENTER,
  zoom: 15.5,
  maxPitch: 70,
  attributionControl: { compact: true },
  // Smooth edges on the 3D model.
  canvasContextAttributes: { antialias: true },
});

// Bottom to top (#30): base map, festival board, places, heatmap, 3D model, place names, people.
map.once('load', () => {
  addBoard(map);
  addPlaces(map);
  // Above the place polygons, under the model: crowds show on the ground between buildings.
  addHeatmap(map, LABEL_LAYER);
  addModel(map, LABEL_LAYER);
  addViewControls(map);
  addMembers(map);
  onAppMessage((message) => {
    switch (message.type) {
      case 'clearSelection':
        clearSelection(map);
        break;
      case 'setViewMode':
        setViewMode(map, message.mode);
        break;
      case 'setMembers':
        setMembers(map, message.members);
        break;
      case 'focus':
        focusOn(map, message.lat, message.lng);
        break;
      case 'setHeatmap':
        setHeatmap(map, message.cells);
        break;
    }
  });
  send({ type: 'ready' });
});
map.on('error', (event) => send({ type: 'error', message: event.error.message }));
