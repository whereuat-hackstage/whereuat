// Festival places from the 3D export (map-web/data/beach-please.geojson). Shared by the app and the
// map page, so keep this file free of React Native imports.

export type PlaceCategory =
  | 'stage'
  | 'music'
  | 'experience'
  | 'sport'
  | 'vip'
  | 'entrance'
  | 'facility'
  | 'bar'
  | 'cafe'
  | 'food'
  | 'fashion'
  | 'partner';

export type Place = {
  /** Same id as the object in the 3D model, e.g. `Stage_A`. */
  id: string;
  name: string;
  category: PlaceCategory;
  /** [lng, lat] */
  center: [number, number];
};

export const PLACE_CATEGORIES: Record<PlaceCategory, { label: string; color: string }> = {
  stage: { label: 'Stage', color: '#d7263d' },
  music: { label: 'Music spot', color: '#9b5de5' },
  experience: { label: 'Experience', color: '#f46036' },
  sport: { label: 'Sport', color: '#1b998b' },
  vip: { label: 'VIP', color: '#c5a000' },
  entrance: { label: 'Entrance', color: '#2e9e44' },
  facility: { label: 'Facility', color: '#5c6b73' },
  bar: { label: 'Bar', color: '#3a86ff' },
  cafe: { label: 'Cafe', color: '#8d6e63' },
  food: { label: 'Food', color: '#ff9f1c' },
  fashion: { label: 'Fashion', color: '#ef476f' },
  partner: { label: 'Partner', color: '#00a6d6' },
};
