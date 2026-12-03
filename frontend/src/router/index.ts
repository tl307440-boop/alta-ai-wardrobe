import { createRouter, createWebHistory } from 'vue-router';
import { TOKEN_KEY } from '@/api/http';

const router = createRouter({
  history: createWebHistory(),
  scrollBehavior(to, from) {
    // 同页切换 query（如 /profile?tab=...）不回顶，保持当前滚动位置
    if (to.path === from.path) return false;
    return { top: 0, behavior: 'smooth' };
  },
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/AuthView.vue'),
      meta: { public: true },
    },
    {
      path: '/',
      component: () => import('@/views/AppLayout.vue'),
      children: [
        {
          path: '',
          name: 'dashboard',
          component: () => import('@/views/DashboardView.vue'),
          meta: { title: '今日精选', dockIndex: 0 },
        },
        {
          path: 'wardrobe',
          name: 'wardrobe',
          component: () => import('@/views/WardrobeView.vue'),
          meta: { title: '我的衣橱', dockIndex: 1 },
        },
        {
          path: 'inspo',
          name: 'inspo',
          component: () => import('@/views/InspoView.vue'),
          meta: { title: '灵感发现', dockIndex: 3 },
        },
        {
          path: 'profile',
          name: 'profile',
          component: () => import('@/views/ProfileView.vue'),
          meta: { title: '我的', dockIndex: 4 },
        },
        {
          path: 'lookbook',
          name: 'lookbook',
          component: () => import('@/views/LookbookView.vue'),
          meta: { title: '智能搭配画板', dockIndex: 2 },
        },
        {
          path: 'scan',
          name: 'scan',
          component: () => import('@/views/VisionStudioView.vue'),
          meta: { title: 'AI 识别', dockIndex: 1 },
        },
        {
          path: 'calendar',
          name: 'calendar',
          component: () => import('@/views/CalendarView.vue'),
          meta: { title: '穿搭日历与收藏', dockIndex: 4 },
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/',
    },
  ],
});

const CHUNK_RELOAD_AT_KEY = 'alta_chunk_reload_at';

/**
 * Recovers seamlessly when a user keeps an older tab open across deployments
 * and navigates to a lazy route whose hashed Vite chunk has been replaced.
 */
export function recoverFromStaleChunk(targetPath?: string): void {
  if (typeof window === 'undefined') return;
  try {
    const last = Number(sessionStorage.getItem(CHUNK_RELOAD_AT_KEY) || '0');
    if (last > 0 && Date.now() - last < 15_000) {
      return;
    }
    sessionStorage.setItem(CHUNK_RELOAD_AT_KEY, String(Date.now()));
  } catch {
    // Ignore storage restriction
  }
  if (targetPath && targetPath !== window.location.pathname + window.location.search) {
    window.location.assign(targetPath);
  } else {
    window.location.reload();
  }
}

router.onError((err, to) => {
  const msg = String((err as any)?.message || err || '');
  if (/Failed to fetch dynamically imported module|Importing a module script failed|error loading dynamically imported module|Unable to preload CSS/i.test(msg)) {
    recoverFromStaleChunk(to?.fullPath);
  }
});

router.beforeEach((to) => {
  const token = localStorage.getItem(TOKEN_KEY) || sessionStorage.getItem(TOKEN_KEY);
  if (!to.meta.public && !token) {
    return { name: 'login' };
  }
  if (to.name === 'login' && token) {
    return { name: 'dashboard' };
  }
  return true;
});

export default router;
