import { Asset } from 'expo-asset';
import { File } from 'expo-file-system';

// The map page with the 3D model is about 6 MB. As an asset it stays out of the JS bundle, and
// expo-asset keeps it in the cache by hash, so it is downloaded again only when it changes.
const MAP_PAGE = require('../../../assets/map/index.html');

let cached: Promise<string> | undefined;

/** The map page's HTML (map-web/, built by `npm run map:build`). */
export function loadMapPage(): Promise<string> {
  cached ??= readMapPage().catch((error: unknown) => {
    cached = undefined; // let the next attempt try again
    throw error;
  });
  return cached;
}

async function readMapPage(): Promise<string> {
  const asset = await Asset.fromModule(MAP_PAGE).downloadAsync();
  if (!asset.localUri) throw new Error('The map page was not downloaded');
  return new File(asset.localUri).text();
}
