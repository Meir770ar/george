// George's web app works only with the Mac reachable, so nothing is kept for offline use.
// The worker is here so the phone can install the app; it passes every request through.
self.addEventListener("install", () => self.skipWaiting());
self.addEventListener("activate", (event) => event.waitUntil(self.clients.claim()));
self.addEventListener("fetch", () => {});
