import { onBeforeUnmount, onMounted, ref } from 'vue'
import NoSleep from 'nosleep.js'

/**
 * 출결 등록 앱(PWA) 기기 기능.
 *  - 설치 정보(manifest)는 이 화면에서만 붙인다 → 설치하면 바로 출결 등록 화면으로 열린다
 *  - 화면 꺼짐 방지(Screen Wake Lock): 화면이 다시 보일 때마다 다시 요청한다 (다른 앱에 다녀오면 풀리기 때문)
 *  - 주기 작업(세션 유지 등)은 화면이 보일 때 즉시 한 번 더 실행한다
 *
 * Wake Lock·서비스 워커는 HTTPS(또는 localhost)에서만 동작한다.
 * HTTP로 접속한 안드로이드 등 Wake Lock이 없는 브라우저는 소리 없는 짧은 영상을 반복 재생해 화면이 꺼지지 않게 한다 (NoSleep.js).
 */
type WakeLockSentinelLike = { released: boolean; release: () => Promise<void>; addEventListener: (t: 'release', f: () => void) => void }
type BeforeInstallPromptEvent = Event & { prompt: () => Promise<void>; userChoice: Promise<{ outcome: 'accepted' | 'dismissed' }> }

export function useKioskDevice(options: { onVisible?: () => void } = {}) {
  const native = 'wakeLock' in navigator
  const wake = ref<'on' | 'off' | 'unsupported'>('off')
  const canInstall = ref(false)
  const standalone = ref(window.matchMedia('(display-mode: standalone)').matches || (navigator as Navigator & { standalone?: boolean }).standalone === true)
  const isIos = /iphone|ipad|ipod/i.test(navigator.userAgent)
  let sentinel: WakeLockSentinelLike | null = null
  const noSleep = native ? null : new NoSleep()
  let installEvent: BeforeInstallPromptEvent | null = null
  const added: Element[] = []

  function addHead(tag: string, attrs: Record<string, string>) {
    const el = document.createElement(tag)
    for (const [k, v] of Object.entries(attrs)) el.setAttribute(k, v)
    document.head.appendChild(el)
    added.push(el)
  }

  async function keepScreenOn() {
    if (wake.value === 'unsupported' || document.visibilityState !== 'visible') return
    if (noSleep) {
      // 영상은 다른 앱에 다녀오면 멈추므로 화면이 보일 때·터치할 때마다 다시 재생한다 (소리 없는 영상은 터치 없이도 재생된다)
      try {
        await noSleep.enable()
        wake.value = 'on'
      } catch {
        wake.value = 'off'
      }
      return
    }
    if (sentinel && !sentinel.released) return
    try {
      sentinel = await (navigator as Navigator & { wakeLock: { request: (t: 'screen') => Promise<WakeLockSentinelLike> } }).wakeLock.request('screen')
      wake.value = 'on'
      sentinel.addEventListener('release', () => (wake.value = 'off'))
    } catch {
      // 절전 모드·권한 정책 등으로 거절되면 다음 화면 표시나 터치 때 다시 시도한다
      wake.value = 'off'
    }
  }

  function onVisibility() {
    if (document.visibilityState === 'visible') {
      void keepScreenOn()
      options.onVisible?.()
    }
  }

  function onBeforeInstall(e: Event) {
    e.preventDefault()
    installEvent = e as BeforeInstallPromptEvent
    canInstall.value = true
  }

  async function install() {
    if (!installEvent) return
    await installEvent.prompt()
    const choice = await installEvent.userChoice
    if (choice.outcome === 'accepted') canInstall.value = false
    installEvent = null
  }

  async function toggleFullscreen() {
    try {
      if (document.fullscreenElement) await document.exitFullscreen()
      else await document.documentElement.requestFullscreen({ navigationUI: 'hide' })
    } catch {
      /* 지원하지 않는 브라우저(iOS 등) */
    }
  }

  onMounted(() => {
    addHead('link', { rel: 'manifest', href: './checkin.manifest.json' })
    addHead('link', { rel: 'apple-touch-icon', href: './icons/apple-touch-icon.png' })
    addHead('meta', { name: 'apple-mobile-web-app-capable', content: 'yes' })
    addHead('meta', { name: 'mobile-web-app-capable', content: 'yes' })
    addHead('meta', { name: 'apple-mobile-web-app-title', content: '출결 등록' })
    addHead('meta', { name: 'apple-mobile-web-app-status-bar-style', content: 'black-translucent' })
    if ('serviceWorker' in navigator && import.meta.env.PROD) {
      navigator.serviceWorker.register('./sw.js').catch(() => undefined)
    }
    window.addEventListener('beforeinstallprompt', onBeforeInstall)
    document.addEventListener('visibilitychange', onVisibility)
    // 일부 브라우저는 사용자 터치 후에만 허용하므로 첫 터치 때도 요청한다
    document.addEventListener('pointerdown', keepScreenOn, { passive: true })
    void keepScreenOn()
  })

  onBeforeUnmount(() => {
    for (const el of added) el.remove()
    window.removeEventListener('beforeinstallprompt', onBeforeInstall)
    document.removeEventListener('visibilitychange', onVisibility)
    document.removeEventListener('pointerdown', keepScreenOn)
    void sentinel?.release().catch(() => undefined)
    noSleep?.disable()
  })

  return { wake, canInstall, standalone, isIos, install, toggleFullscreen, keepScreenOn }
}
