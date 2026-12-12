import { type CustomLayerInterface, type Map, MercatorCoordinate } from 'maplibre-gl';
import {
  Camera,
  DirectionalLight,
  HemisphereLight,
  Matrix4,
  Scene,
  Vector3,
  WebGLRenderer,
} from 'three';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';

// Swap for `beach-please-boxes.glb` (same names and positions, plain boxes) to check placement.
import modelUrl from '../data/models/beach-please.glb?inline';
import { send } from './bridge';
import { CORNER_A } from './festival';

const LAYER_ID = 'festival-model';
const MIN_ZOOM = 15;

// The model is in metres from corner A, glTF style: +X east, +Y up, -Z north. Mercator has +X east,
// +Y south, +Z up. Rotating +90° around X maps (x, y, z) to (x, -z, y); scaling Y by -1 then makes
// it (x, z, y), so model south (+Z) becomes mercator south (+Y) and model up becomes mercator up.
const origin = MercatorCoordinate.fromLngLat(CORNER_A, 0);
const metre = origin.meterInMercatorCoordinateUnits();
const modelToMercator = new Matrix4()
  .makeTranslation(origin.x, origin.y, origin.z)
  .scale(new Vector3(metre, -metre, metre))
  .multiply(new Matrix4().makeRotationX(Math.PI / 2));

/** The festival's 3D model, drawn by three.js inside the map's own WebGL context. */
function createModelLayer(): CustomLayerInterface {
  const scene = new Scene();
  const camera = new Camera();
  let renderer: WebGLRenderer | undefined;
  let map: Map | undefined;

  // Blender's lights are not exported, so the scene brings its own: sky light plus a sun from the
  // south-west, so walls facing different ways get different shades.
  scene.add(new HemisphereLight(0xffffff, 0x9a9a9a, 2.2));
  const sun = new DirectionalLight(0xffffff, 1.6);
  sun.position.set(-200, 400, 250);
  scene.add(sun);

  return {
    id: LAYER_ID,
    type: 'custom',
    renderingMode: '3d',
    onAdd(addedTo, gl) {
      map = addedTo;
      renderer = new WebGLRenderer({ canvas: addedTo.getCanvas(), context: gl, antialias: true });
      // MapLibre owns the canvas: three.js must not clear what the map has already drawn.
      renderer.autoClear = false;
      new GLTFLoader()
        .loadAsync(modelUrl)
        .then((gltf) => {
          scene.add(gltf.scene);
          addedTo.triggerRepaint();
        })
        .catch((error: unknown) => send({ type: 'error', message: `3D model: ${String(error)}` }));
    },
    render(_gl, { defaultProjectionData }) {
      if (!renderer || !map || map.getZoom() < MIN_ZOOM) return;
      camera.projectionMatrix = new Matrix4()
        .fromArray(defaultProjectionData.mainMatrix)
        .multiply(modelToMercator);
      // MapLibre and three.js share the GL context: reset three's cached GL state every frame.
      renderer.resetState();
      renderer.render(scene, camera);
    },
    onRemove() {
      renderer?.dispose();
    },
  };
}

export function addModel(map: Map, beforeLayerId?: string): void {
  map.addLayer(createModelLayer(), beforeLayerId);
}
