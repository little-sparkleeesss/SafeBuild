import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { hasValidSession } from '@/composables/useAuth'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    public?: boolean
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/LoginView.vue'),
    meta: { title: '登录', public: true },
  },
  {
    path: '/',
    component: () => import('@/layouts/AppShell.vue'),
    children: [
      { path: '', redirect: { name: 'dashboard' } },
      {
        path: 'dashboard',
        name: 'dashboard',
        component: () => import('@/views/DashboardView.vue'),
        meta: { title: '监控看板' },
      },
      {
        path: 'alarms',
        name: 'alarms',
        component: () => import('@/views/AlarmsView.vue'),
        meta: { title: '报警中心' },
      },
      {
        path: 'scene',
        name: 'scene',
        component: () => import('@/views/SceneView.vue'),
        meta: { title: '三维现场' },
      },
      {
        path: 'video',
        name: 'video',
        component: () => import('@/views/VideoView.vue'),
        meta: { title: '视频监控' },
      },
      {
        path: 'devices',
        name: 'devices',
        component: () => import('@/views/DevicesView.vue'),
        meta: { title: '设备管理' },
      },
      {
        path: 'points',
        name: 'points',
        component: () => import('@/views/PointsView.vue'),
        meta: { title: '监测点管理' },
      },
    ],
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    redirect: { name: 'dashboard' },
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    if (savedPosition) return savedPosition
    return { top: 0 }
  },
})

router.beforeEach((to) => {
  const authed = hasValidSession()
  const isPublic = Boolean(to.meta.public)

  if (!authed && !isPublic) {
    const redirect = to.fullPath && to.fullPath !== '/' && to.fullPath !== '/dashboard' ? to.fullPath : undefined
    return {
      name: 'login',
      query: redirect ? { redirect } : {},
    }
  }

  if (authed && to.name === 'login') {
    return { name: 'dashboard' }
  }

  return true
})

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : ''
  document.title = title ? `${title} · 建筑安全智能监控平台` : '建筑安全智能监控平台'
})

export default router
