// Copy this file to config.js and fill in your Spotify app's Client ID.
// config.js is git-ignored. (A PKCE Client ID isn't a secret, but it keeps the repo tidy.)
export const CONFIG = {
  clientId: 'PASTE_YOUR_CLIENT_ID_HERE',
  // Must exactly match a Redirect URI in your Spotify app settings.
  // Spotify doesn't accept "localhost", so use the 127.0.0.1 loopback address.
  redirectUri: 'http://127.0.0.1:8080/',
};
