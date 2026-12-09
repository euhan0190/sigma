import { onMounted, ref, shallowRef } from 'vue'

/** 화면 진입 시 데이터를 불러오고, 다시 불러올 때는 이전 화면을 유지한다(깜빡임 방지). */
export function useAsync<T>(loader: () => Promise<T>, options: { immediate?: boolean } = {}) {
  const data = shallowRef<T | null>(null)
  const loading = ref(false)
  const error = ref<string | null>(null)

  async function load() {
    loading.value = true
    error.value = null
    try {
      data.value = await loader()
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
    } finally {
      loading.value = false
    }
  }

  if (options.immediate !== false) onMounted(load)
  return { data, loading, error, reload: load }
}
