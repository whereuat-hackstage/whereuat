// https://docs.expo.dev/guides/customizing-metro/
const { getDefaultConfig } = require('expo/metro-config');

const config = getDefaultConfig(__dirname);

// The map page (assets/map/index.html, built from map-web/) is loaded as an asset.
config.resolver.assetExts.push('html');

module.exports = config;
