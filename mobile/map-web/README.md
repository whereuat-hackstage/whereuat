# map-web: the festival map page

The page shown in the app's map screen (issues #29, #30). It is a small Vite + TypeScript project
with MapLibre GL JS and three.js (the 3D model). It is built into **one HTML file**,
`assets/map/index.html`, which the app loads as an asset (`src/features/map/mapPage.ts`): no
server needed, works in Expo Go and in dev builds. Being an asset rather than JS, the ~6 MB page
stays out of the JS bundle and is cached by hash on the phone.

## Commands (run from `mobile/`)

| Command             | What it does                                                                      |
| ------------------- | --------------------------------------------------------------------------------- |
| `npm run map:dev`   | Serves the page at `http://localhost:5173` for working on it in a desktop browser |
| `npm run map:build` | Builds `assets/map/index.html`                                                    |

After changing anything in `map-web/`, run `npm run map:build` and commit the rebuilt
`assets/map/index.html` with your change. The app only sees the built file.

## Messages between the app and the page

Types live in [`src/features/map/protocol.ts`](../src/features/map/protocol.ts), shared by both sides.

Page → app (`window.ReactNativeWebView.postMessage(JSON.stringify(message))`):

| Message                             | When                                                                     |
| ----------------------------------- | ------------------------------------------------------------------------ |
| `{ type: 'ready' }`                 | The base map and the festival places have loaded                         |
| `{ type: 'error', message }`        | A map or script error                                                    |
| `{ type: 'placeTapped', place }`    | A place was tapped: `{ id, name, category, center }`                     |
| `{ type: 'selectionCleared' }`      | Empty ground was tapped while a place was selected                       |
| `{ type: 'viewModeChanged', mode }` | The map went flat (`2d`) or tilted past 15° (`3d`), by button or gesture |

App → page (`injectJavaScript(toPageScript(message))`, which calls `window.whereuat.receive`):

| Message                           | Effect                                                                                                                                                                       |
| --------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `{ type: 'clearSelection' }`      | Removes the selected place's highlight                                                                                                                                       |
| `{ type: 'setViewMode', mode }`   | `3d`: tilts to 60°. `2d`: flat, north up                                                                                                                                     |
| `{ type: 'setMembers', members }` | Replaces the people on the map (#13): `[{ id, name, lat, lng, me, stale }]`. `me` is drawn blue, `stale` (no update for 60 s) grey, the others pink                          |
| `{ type: 'focus', lat, lng }`     | Centres the map there, zooming in to at least 17.5                                                                                                                           |
| `{ type: 'setHeatmap', cells }`   | Replaces the crowd heatmap (#30): `[{ h3, lat, lng, people }]` from `GET /festival/heatmap`. The app polls it every 30 s while the map screen is focused and the app is open |

## Layers

Bottom to top (#30):

1. Base map (OpenFreeMap `dark`)
2. Festival board: a flat dark fill of the festival area (`src/board.ts`, the same corners as the
   backend's `whereuat.festival.area`). It hides the base map's streets under the festival. Flat on
   purpose: a `fill-extrusion` would hide the heatmap
3. Festival places: coloured polygons and outlines, also the tap targets (`src/places.ts`)
4. Crowd heatmap: a MapLibre `heatmap` layer, one point per H3 cell weighted by `people`, blended
   like a population density map, yellow to dark red (`src/heatmap.ts`)
5. 3D model, from zoom 15 (`src/model.ts`)
6. Place names, from zoom 17
7. People: dots and names, always on top (`src/members.ts`)

## Festival places

`data/beach-please.geojson` comes from the 3D export (`beach-please-export.zip`): one polygon per
object, with the same ids as the objects in the 3D model (e.g. `Stage_A`). Categories, their labels
and colours are in [`src/features/map/places.ts`](../src/features/map/places.ts).

## 3D model

`data/models/beach-please.glb` is drawn by a three.js custom layer (`src/model.ts`) from zoom 15,
inside MapLibre's WebGL context. `beach-please-boxes.glb` is the same layout as plain boxes, useful
to check placement: switch the import at the top of `src/model.ts`.

To update the model, export from Blender with the same conventions and replace the file, then run
`npm run map:build`:

- 1 unit = 1 m, origin at corner A (43.964127, 28.639494), Blender Z up, +Y north
- glTF binary (`.glb`), Draco off, no lights or cameras (the page has its own lights)
- keep object names: they are the place ids. If objects move, `beach-please.geojson` must be
  regenerated too, or the tap polygons no longer match the buildings

## Notes

- Base map: OpenFreeMap's `dark` style (Dark Matter), whole world, online tiles, no API key. It
  will be restricted to the festival and made to work offline later. Changing the style is one
  line (`STYLE_URL` in `src/main.ts`); the place label font must exist in the new style's glyphs.
- MapLibre runs its tile parsing in a Web Worker. The worker script is inlined in the page and
  started from a blob URL (`setWorkerUrl` in `src/main.ts`), which is why the WebView gets an https
  `baseUrl` instead of `about:blank`.
