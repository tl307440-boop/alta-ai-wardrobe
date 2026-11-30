<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import { useWardrobeStore } from '@/stores/wardrobe';
import { useLookbookStore } from '@/stores/lookbook';
import { useAiJobsStore } from '@/stores/aiJobs';
import { useToastStore } from '@/stores/toast';
import { computeAsymptoticProgress } from '@/composables/useSimulatedProgress';
import AppIcon from '@/components/AppIcon.vue';
import AltaProgressBar from '@/components/AltaProgressBar.vue';
import ItemDetailDrawer from '@/components/ItemDetailDrawer.vue';
import ProductModal from '@/components/ProductModal.vue';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const wardrobeStore = useWardrobeStore();
const lookbookStore = useLookbookStore();
const aiJobsStore = useAiJobsStore();
const toast = useToastStore();

const ready = ref(false);
const createSheetOpen = ref(false);
const tasksMenuOpen = ref(false);
const nowTick = ref(Date.now());
let tickTimer: number | null = null;

onMounted(async () => {
  tickTimer = window.setInterval(() => {
    nowTick.value = Date.now();
  }, 1000);
  try {
    if (!authStore.user) {
      await authStore.fetchMe();
    }
    if (!authStore.isAuthenticated) {
      router.replace('/login');
      return;
    }
    await wardrobeStore.bootstrap();
    await Promise.all([lookbookStore.bootstrap(), aiJobsStore.bootstrap()]);
  } finally {
    ready.value = true;
  }
});

onUnmounted(() => {
  if (tickTimer !== null) {
    window.clearInterval(tickTimer);
    tickTimer = null;
  }
});

interface HeaderBgTask {
  key: string;
  label: string;
  shortTitle: string;
  progress: number;
  elapsedSec: number;
  to: { path: string; query?: Record<string, string> };
}

const headerTasks = computed<HeaderBgTask[]>(() => {
  const now = nowTick.value;
  const list: HeaderBgTask[] = [];
  for (const job of lookbookStore.activeTryOnJobs) {
    const started = job.createdAt ? new Date(job.createdAt).getTime() : now;
    const elapsedMs = Number.isNaN(started) ? 0 : Math.max(0, now - started);
    const p = computeAsymptoticProgress(elapsedMs, 38000, 8);
    list.push({
      key: `tryon-${job.id}`,
      shortTitle: 'AI 试穿生成中',
      label: job.planThemeTitle ? `AI 试穿 · ${job.planThemeTitle}` : 'AI 试穿渲染中…',
      progress: p,
      elapsedSec: Math.floor(elapsedMs / 1000),
      to: { path: '/lookbook', query: { mode: 'tryon', planId: String(job.planId) } },
    });
  }
  for (const job of aiJobsStore.activeJobs) {
    const started = job.createdAt ? new Date(job.createdAt).getTime() : now;
    const elapsedMs = Number.isNaN(started) ? 0 : Math.max(0, now - started);
    const expected = job.jobType === 'CUSTOM_MODEL_GEN' ? 28000 : 22000;
    const p = Math.max(job.progressHint || 10, computeAsymptoticProgress(elapsedMs, expected, 10));
    const isModel = job.jobType === 'CUSTOM_MODEL_GEN';
    list.push({
      key: `aijob-${job.id}`,
      shortTitle: isModel ? 'AI 捏模特中' : '棚拍重建中',
      label: job.stageLabel || job.title || (isModel ? '正在生成专属模特…' : 'AI 棚拍平铺重建中…'),
      progress: p,
      elapsedSec: Math.floor(elapsedMs / 1000),
      to: isModel
        ? { path: '/lookbook', query: { mode: 'tryon' } }
        : { path: '/scan', query: { mode: 'item' } },
    });
  }
  return list;
});

function handleHeaderTasksClick() {
  if (headerTasks.value.length === 1) {
    tasksMenuOpen.value = false;
    void router.push(headerTasks.value[0].to);
  } else if (headerTasks.value.length > 1) {
    tasksMenuOpen.value = !tasksMenuOpen.value;
  }
}

function jumpToTask(task: HeaderBgTask) {
  tasksMenuOpen.value = false;
  void router.push(task.to);
}

const dockItems = [
  { name: 'dashboard', path: '/', label: '首页', icon: 'home' },
  { name: 'wardrobe', path: '/wardrobe', label: '衣橱', icon: 'shirt' },
  { name: 'lookbook', path: '/lookbook', label: '搭配画板', icon: 'layers' },
  { name: 'inspo', path: '/inspo', label: '灵感发现', icon: 'search' },
  { name: 'profile', path: '/profile', label: '我的', icon: 'user' },
];

const createActions = [
  {
    key: 'scan-item',
    icon: 'camera',
    title: 'AI 拍照 / 截图录入衣物',
    path: '/scan',
    query: { mode: 'item' } as Record<string, string>,
  },
  {
    key: 'scan-inspiration',
    icon: 'scan',
    title: 'AI 街拍拆解找同款',
    path: '/scan',
    query: { mode: 'inspiration' } as Record<string, string>,
  },
  {
    key: 'calendar-ootd',
    icon: 'calendar',
    title: '记录今日实拍 OOTD',
    path: '/calendar',
    query: undefined as Record<string, string> | undefined,
  },
];

const activeDockIndex = computed(() => {
  const idx = route.meta.dockIndex;
  return typeof idx === 'number' ? idx : 0;
});

const isInspoRoute = computed(() => route.name === 'inspo');

const currentNavTitle = computed(() => String(route.meta.title || '智搭衣橱'));

async function handleCycleWeather() {
  wardrobeStore.cycleWeatherPreset();
  const w = wardrobeStore.activeWeather;
  if (wardrobeStore.usingLiveWeather) {
    toast.show(`已恢复「${w.city}」实时天气：${w.condition} ${w.temp}°C`);
  } else {
    toast.show(`已切换模拟温差：${w.condition} ${w.temp}°C，再次点击可恢复实时天气`);
  }
  if (lookbookStore.triggerMode === 'weather') {
    await lookbookStore.generateRecommendation({ triggerType: 'daily_weather' });
  }
}

function goQuickAction(path: string, query?: Record<string, string>) {
  createSheetOpen.value = false;
  router.push(query ? { path, query } : { path });
}

</script>

<template>
  <div class="min-h-screen flex flex-col bg-white text-black">
    <!-- Minimal Alta Sticky Top Header -->
    <header class="sticky top-0 z-30 bg-white/90 backdrop-blur-md border-b border-black/[0.06]">
      <div
        class="mx-auto w-full px-4 sm:px-6 h-14 flex items-center justify-between gap-3"
        :class="isInspoRoute ? 'max-w-[920px]' : 'max-w-[1080px]'"
      >
        <!-- Left: Minimal Wordmark + Route Title -->
        <div class="flex items-center gap-3 min-w-0">
          <button
            @click="router.push('/')"
            class="flex items-center gap-2 group focus:outline-none shrink-0"
          >
            <span
              class="w-7 h-7 rounded-full bg-black text-white flex items-center justify-center text-[11px] font-semibold tracking-tight group-hover:scale-105 transition"
            >
              A
            </span>
            <span class="text-[15px] font-semibold tracking-[-0.02em] text-black">ALTA · 智搭</span>
          </button>
          <span class="hidden sm:inline text-black/20">/</span>
          <span class="hidden sm:inline text-[13px] font-normal text-[#666666] truncate">
            {{ currentNavTitle }}
          </span>
        </div>

        <!-- Right: Unified Active AI Tasks Pill + Weather Capsule -->
        <div class="relative flex items-center gap-2 shrink-0">
          <div v-if="headerTasks.length > 0" class="relative">
            <button
              type="button"
              @click="handleHeaderTasksClick"
              class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-black text-white text-[11.5px] font-medium hover:bg-[#262626] transition"
            >
              <span class="w-1.5 h-1.5 rounded-full bg-emerald-400 animate-pulse" />
              <span v-if="headerTasks.length === 1">
                {{ headerTasks[0].shortTitle }} <span class="font-mono ml-0.5">{{ headerTasks[0].progress }}%</span>
              </span>
              <span v-else>
                <span class="font-mono">{{ headerTasks.length }}</span> 项 AI 任务进行中
              </span>
            </button>

            <div
              v-if="tasksMenuOpen && headerTasks.length > 1"
              class="absolute right-0 mt-2 w-72 rounded-2xl bg-white border border-black/[0.1] shadow-xl p-3 space-y-2 z-50"
            >
              <div class="flex items-center justify-between text-[11px] text-[#666666] px-1">
                <span>后台进行中任务（切页不中断）</span>
                <button type="button" @click="tasksMenuOpen = false" class="text-black hover:underline">收起</button>
              </div>
              <button
                v-for="task in headerTasks"
                :key="task.key"
                type="button"
                @click="jumpToTask(task)"
                class="w-full text-left rounded-xl p-2 hover:bg-[#F5F5F5] transition"
              >
                <AltaProgressBar
                  :progress="task.progress"
                  :label="task.label"
                  :elapsed-sec="task.elapsedSec"
                  variant="compact"
                />
              </button>
            </div>
          </div>

          <button
            @click="handleCycleWeather"
            title="点击切换实时天气 / 模拟温差"
            class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-[#F5F5F5] hover:bg-[#EBEBEB] text-[12px] text-black transition"
          >
            <span
              class="w-1.5 h-1.5 rounded-full"
              :class="wardrobeStore.usingLiveWeather ? 'bg-emerald-500' : 'bg-black'"
            />
            <span class="hidden sm:inline text-[#666666]">{{ wardrobeStore.activeWeather.city }}</span>
            <span class="font-mono font-medium">{{ wardrobeStore.activeWeather.temp }}°C</span>
          </button>
        </div>
      </div>
    </header>

    <!-- Main Centered Gallery Container (generous bottom padding for floating Liquid Glass Dock) -->
    <main
      class="flex-1 w-full mx-auto px-4 sm:px-6 pt-5 pb-28"
      :class="isInspoRoute ? 'max-w-[920px]' : 'max-w-[1080px]'"
    >
      <div v-if="!ready" class="py-24 flex flex-col items-center justify-center gap-3 text-[#666666]">
        <div class="w-8 h-8 rounded-full border-2 border-black border-t-transparent animate-spin" />
        <p class="text-[13px] tracking-wide">正在加载私人数字衣橱...</p>
      </div>
      <router-view v-else v-slot="{ Component }">
        <KeepAlive :include="['LookbookView', 'VisionStudioView', 'CalendarView', 'WardrobeView']">
          <component :is="Component" />
        </KeepAlive>
      </router-view>
    </main>

    <!-- Alta Liquid Glass Floating Bottom Dock (Unified Desktop & Mobile) -->
    <nav
      id="alta-floating-dock"
      aria-label="主导航"
      class="fixed inset-x-0 bottom-0 z-40 flex flex-col items-center justify-end pb-4 pt-6 pointer-events-none select-none"
    >
      <!-- Soft bottom fade scrim like Alta -->
      <div
        class="pointer-events-none absolute inset-0 bg-gradient-to-t from-white/90 via-white/45 to-transparent"
      />

      <div class="relative flex h-[56px] w-full max-w-[540px] items-center gap-x-3 px-4 pointer-events-auto">
        <!-- Liquid Glass Pill with Sliding Active Capsule -->
        <div class="alta-glass-dock flex h-[56px] flex-1 items-center rounded-full px-1.5">
          <div class="relative flex h-full w-full items-center">
            <!-- Sliding Active Highlight Pill -->
            <div
              aria-hidden="true"
              class="pointer-events-none absolute inset-y-1 left-0 z-0 rounded-full bg-black/[0.09] transition-transform duration-300 ease-out"
              :style="{
                width: `${100 / dockItems.length}%`,
                transform: `translateX(${activeDockIndex * 100}%)`,
              }"
            />

            <button
              v-for="(item, idx) in dockItems"
              :key="item.name"
              @click="router.push(item.path)"
              :title="item.label"
              :aria-label="item.label"
              class="relative z-10 flex h-full flex-1 items-center justify-center rounded-full focus:outline-none transition-transform active:scale-95"
            >
              <!-- Profile tab displays user initial avatar circle like Alta -->
              <template v-if="item.name === 'profile'">
                <span
                  class="w-6 h-6 rounded-full flex items-center justify-center text-[11px] font-semibold border transition"
                  :class="
                    activeDockIndex === idx
                      ? 'bg-black text-white border-black'
                      : 'bg-black/80 text-white border-black/15'
                  "
                >
                  {{ (authStore.user?.nickname || '我').slice(0, 1) }}
                </span>
              </template>
              <template v-else>
                <AppIcon
                  :name="item.icon"
                  :size="20"
                  class="transition-opacity"
                  :class="activeDockIndex === idx ? 'text-black opacity-100' : 'text-black opacity-75 hover:opacity-100'"
                />
              </template>
            </button>
          </div>
        </div>

        <!-- Independent 56x56 Black Circular "+" Quick Action Button -->
        <button
          @click="createSheetOpen = !createSheetOpen"
          aria-label="快捷创建与功能菜单"
          title="录入衣物 / 街拍拆解 / 智能搭配"
          class="relative flex h-[56px] w-[56px] shrink-0 items-center justify-center rounded-full bg-black hover:bg-[#222222] text-white shadow-float transition-all duration-200 active:scale-95 focus:outline-none"
        >
          <AppIcon
            name="plus"
            :size="22"
            class="transition-transform duration-200"
            :class="createSheetOpen ? 'rotate-45' : ''"
          />
        </button>
      </div>
    </nav>

    <!-- Alta "+" Floating Action Sheet Overlay -->
    <transition name="modal-fade">
      <div
        v-if="createSheetOpen"
        class="fixed inset-0 z-50 flex items-end justify-center bg-black/25 backdrop-blur-[2px] pb-24 px-4"
        @click.self="createSheetOpen = false"
      >
        <div
          role="dialog"
          aria-label="新建"
          class="modal-sheet w-full max-w-[420px] bg-white rounded-[28px] border border-black/[0.08] shadow-float p-4 space-y-2.5"
        >
          <button
            v-for="action in createActions"
            :key="action.key"
            @click="goQuickAction(action.path, action.query)"
            class="w-full p-3.5 rounded-2xl bg-[#F5F5F5] hover:bg-black hover:text-white transition flex items-center justify-between group text-left"
          >
            <div class="flex items-center gap-3">
              <div class="w-10 h-10 rounded-full bg-white text-black flex items-center justify-center shadow-sm">
                <AppIcon :name="action.icon" :size="18" />
              </div>
              <div class="text-[14px] font-semibold">{{ action.title }}</div>
            </div>
            <AppIcon name="arrow-right" :size="16" class="opacity-60 group-hover:translate-x-0.5 transition" />
          </button>
        </div>
      </div>
    </transition>

    <!-- Global Slide-Over Drawer & Product Modal -->
    <ItemDetailDrawer />
    <ProductModal />
  </div>
</template>
