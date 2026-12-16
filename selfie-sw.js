// selfie-sw.js
// sELFie(selfie.html)を、ホーム画面のアプリとして、電波がないところでも開けるようにする。
// まずネットから取り、取れなければ前に取っておいたものを使う(更新はすぐ届く)
const CACHE = 'selfie-v2';
const FILES = ['selfie.html', 'elfproto.js', 'elfsender.js', 'selfie.webmanifest',
               'selfie-icon-192.png', 'selfie-icon-512.png', 'selfie-icon-maskable-512.png'];

self.addEventListener('install', (e) => {
  e.waitUntil(caches.open(CACHE).then((c) => c.addAll(FILES)).then(() => self.skipWaiting()));
});
self.addEventListener('activate', (e) => {
  e.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});
self.addEventListener('fetch', (e) => {
  if (e.request.method !== 'GET') return;
  e.respondWith(fetch(e.request).then((res) => {
    if (res.ok && new URL(e.request.url).origin === location.origin) {
      const copy = res.clone();
      caches.open(CACHE).then((c) => c.put(e.request, copy));
    }
    return res;
  }).catch(() => caches.match(e.request, { ignoreSearch: true })));
});
