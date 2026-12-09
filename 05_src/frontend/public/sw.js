/*
 * 예전 위치(/sw.js)의 서비스 워커를 정리한다. 학원관리 앱은 /app/ 으로 옮겼고 새 서비스 워커는 /app/sw.js 다.
 * 이미 설치된 출결 등록 앱이 이 파일을 받으면 스스로 등록을 해제하고 캐시를 지운다.
 */
self.addEventListener('install', () => self.skipWaiting())
self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.map((k) => caches.delete(k))))
      .then(() => self.registration.unregister()),
  )
})
