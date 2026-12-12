import { type Map, NavigationControl } from 'maplibre-gl';

import { type ViewMode } from '../../src/features/map/protocol';
import { send } from './bridge';

const PITCH_3D = 60;
// Above this pitch the map counts as 3D, whether the button or a two-finger drag tilted it.
const PITCH_3D_THRESHOLD = 15;

let mode: ViewMode = '2d';

export function addViewControls(map: Map): void {
  map.addControl(
    new NavigationControl({ showZoom: false, showCompass: true, visualizePitch: true }),
    'top-left',
  );
  // Fires after setViewMode's animation too, so the app hears about every change once.
  map.on('pitchend', () => {
    const current: ViewMode = map.getPitch() > PITCH_3D_THRESHOLD ? '3d' : '2d';
    if (current !== mode) {
      mode = current;
      send({ type: 'viewModeChanged', mode });
    }
  });
}

export function setViewMode(map: Map, next: ViewMode): void {
  if (next === '3d') {
    map.easeTo({ pitch: PITCH_3D, duration: 600 });
  } else {
    map.easeTo({ pitch: 0, bearing: 0, duration: 600 });
  }
}
