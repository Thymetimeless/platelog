// Network-first for our own files, cache as fallback, so the app opens offline after the first visit.
// API calls (AI providers, Open Food Facts, our own /api/ with the user's diary) are never cached.
// shortcut: old hashed assets stay in the cache until CACHE is renamed; bump it if storage ever matters.
const CACHE = 'platelog-v1'

self.addEventListener('install', () => self.skipWaiting())
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()))

self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url)
  if (e.request.method !== 'GET' || url.origin !== self.location.origin || url.pathname.includes('/api/')) return
  e.respondWith(
    caches.open(CACHE).then(async (cache) => {
      try {
        const res = await fetch(e.request)
        if (res.ok) cache.put(e.request, res.clone())
        return res
      } catch {
        return (await cache.match(e.request)) ?? (await cache.match('./')) ?? Response.error()
      }
    }),
  )
})
