# map-web: the festival map page

The page shown in the app's map screen (issues #29, #30). It is a small Vite + TypeScript project
with MapLibre GL JS (and, later, three.js for the 3D model). It is built into **one HTML file** and
embedded in the app as a string, so it needs no server and works in Expo Go and in dev builds.

## Commands (run from `mobile/`)

| Command             | What it does                                                                             |
| ------------------- | ---------------------------------------------------------------------------------------- |
| `npm run map:dev`   | Serves the page at `http://localhost:5173` for working on it in a desktop browser        |
| `npm run map:build` | Builds `map-web/dist/index.html` and regenerates `src/features/map/mapPage.generated.ts` |

After changing anything in `map-web/`, run `npm run map:build` and commit the regenerated
`mapPage.generated.ts` with your change. The app only sees the generated file.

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

| Message                         | Effect                                   |
| ------------------------------- | ---------------------------------------- |
| `{ type: 'clearSelection' }`    | Removes the selected place's highlight   |
| `{ type: 'setViewMode', mode }` | `3d`: tilts to 60°. `2d`: flat, north up |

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

- Base map: whole world from OpenFreeMap (online tiles) for now. It will be restricted to the
  festival and switched to the offline `basemap.png` later.
- MapLibre runs its tile parsing in a Web Worker. The worker script is inlined in the page and
  started from a blob URL (`setWorkerUrl` in `src/main.ts`), which is why the WebView gets an https
  `baseUrl` instead of `about:blank`.
