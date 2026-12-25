import { createApp } from 'vue'
import '@fontsource-variable/ibm-plex-sans/index.css'
import '@fontsource/ibm-plex-mono/400.css'
import '@fontsource/ibm-plex-mono/500.css'
import '@/styles/tokens.css'
import '@/styles/base.css'
import '@/styles/components.css'
import App from '@/App.vue'
import router from '@/router'
import { setUnauthorizedHandler } from '@/api/http'
import { clearAuth } from '@/composables/useAuth'
import { disconnectMonitorSocket } from '@/composables/useMonitorSocket'

setUnauthorizedHandler(() => {
  clearAuth()
  disconnectMonitorSocket()

  const current = router.currentRoute.value
  if (current.name === 'login') return

  const query: Record<string, string> = { expired: '1' }
  if (current.fullPath && current.fullPath !== '/' && current.fullPath !== '/dashboard') {
    query.redirect = current.fullPath
  }
  void router.replace({ name: 'login', query }).catch(() => {
    // 路由跳转被重复触发时忽略
  })
})

createApp(App).use(router).mount('#app')
