import { type LngLatLike } from 'maplibre-gl';

// Festival corners from the 3D export (COORDONATE.md). Corner A is the origin of the 3D model.
export const CORNER_A: [number, number] = [28.639494, 43.964127];
export const CORNER_B: [number, number] = [28.645778, 43.962366];
export const CORNER_C: [number, number] = [28.647189, 43.965204];
export const CORNER_D: [number, number] = [28.6411, 43.966849];

export const FESTIVAL_CENTER: LngLatLike = [28.64339, 43.964637];

// The festival area: the corners proposed in COORDONATE.md, the same as the backend's
// `whereuat.festival.area` (backend/src/main/resources/application.yaml), so the board covers
// every cell the heatmap can show. Change both together.
export const FESTIVAL_AREA: [number, number][] = [
  [28.639228, 43.963737],
  [28.645679, 43.961928],
  [28.647361, 43.96532],
  [28.641154, 43.966989],
];
