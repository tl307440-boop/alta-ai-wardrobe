<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import AppIcon from './AppIcon.vue';

export interface LightboxImageItem {
  src: string;
  thumbSrc?: string;
  title?: string;
  subtitle?: string;
  downloadName?: string;
}

const props = withDefaults(
  defineProps<{
    open: boolean;
    images: LightboxImageItem[];
    initialIndex?: number;
  }>(),
  {
    initialIndex: 0,
  }
);

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'index-change', index: number): void;
}>();

const currentIndex = ref(0);
const zoom = ref(1);
const panX = ref(0);
const panY = ref(0);
const dragging = ref(false);
const dragStart = ref({ x: 0, y: 0, panX: 0, panY: 0 });
const hdLoaded = ref(false);
const hdFailed = ref(false);

const currentItem = computed<LightboxImageItem | null>(() => {
  if (!props.images.length) return null;
  const idx = Math.max(0, Math.min(currentIndex.value, props.images.length - 1));
  return props.images[idx] || null;
});

function resetTransform() {
  zoom.value = 1;
  panX.value = 0;
  panY.value = 0;
  dragging.value = false;
}

watch(
  () => [props.open, props.initialIndex, props.images.length] as const,
  ([isOpen, initIdx]) => {
    if (isOpen) {
      currentIndex.value = Math.max(0, Math.min(initIdx || 0, Math.max(0, props.images.length - 1)));
      resetTransform();
      hdLoaded.value = false;
      hdFailed.value = false;
    }
  },
  { immediate: true }
);

watch(
  () => currentItem.value?.src,
  () => {
    resetTransform();
    hdLoaded.value = false;
    hdFailed.value = false;
  }
);

function step(delta: number) {
  const len = props.images.length;
  if (len <= 1) return;
  currentIndex.value = (currentIndex.value + delta + len) % len;
  emit('index-change', currentIndex.value);
}

function toggleZoom() {
  if (zoom.value > 1.05) {
    resetTransform();
  } else {
    zoom.value = 2;
    panX.value = 0;
    panY.value = 0;
  }
}

function onWheel(e: WheelEvent) {
  e.preventDefault();
  const delta = e.deltaY < 0 ? 0.25 : -0.25;
  const next = Math.max(1, Math.min(3.5, Number((zoom.value + delta).toFixed(2))));
  zoom.value = next;
  if (next <= 1.02) {
    panX.value = 0;
    panY.value = 0;
  }
}

function onPointerDown(e: PointerEvent) {
  if (zoom.value <= 1.02) return;
  dragging.value = true;
  dragStart.value = { x: e.clientX, y: e.clientY, panX: panX.value, panY: panY.value };
  (e.currentTarget as HTMLElement)?.setPointerCapture?.(e.pointerId);
}

function onPointerMove(e: PointerEvent) {
  if (!dragging.value) return;
  panX.value = dragStart.value.panX + (e.clientX - dragStart.value.x);
  panY.value = dragStart.value.panY + (e.clientY - dragStart.value.y);
}

function onPointerUp() {
  dragging.value = false;
}

function onKeydown(e: KeyboardEvent) {
  if (!props.open) return;
  if (e.key === 'Escape') {
    e.preventDefault();
    emit('close');
  } else if (e.key === 'ArrowLeft') {
    e.preventDefault();
    step(-1);
  } else if (e.key === 'ArrowRight') {
    e.preventDefault();
    step(1);
  }
}

onMounted(() => window.addEventListener('keydown', onKeydown));
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown));
</script>

<template>
  <Teleport to="body">
    <transition name="modal-fade">
      <div
        v-if="open && currentItem"
        class="fixed inset-0 z-[90] bg-black/90 backdrop-blur-md flex flex-col select-none"
        role="dialog"
        aria-modal="true"
        aria-label="高清大图预览"
        @click.self="emit('close')"
      >
        <!-- Top Editorial Bar -->
        <div class="h-14 px-4 sm:px-6 flex items-center justify-between gap-3 text-white shrink-0 border-b border-white/10">
          <div class="min-w-0 flex items-center gap-2.5">
            <span class="px-2 py-0.5 rounded-full bg-white/15 text-[10.5px] font-mono tracking-wider shrink-0">
              HD 原图
            </span>
            <span v-if="images.length > 1" class="text-[12px] font-mono text-white/70 shrink-0">
              {{ currentIndex + 1 }} / {{ images.length }}
            </span>
            <div class="min-w-0 truncate">
              <span v-if="currentItem.title" class="text-[13px] font-medium text-white truncate">
                {{ currentItem.title }}
              </span>
              <span v-if="currentItem.subtitle" class="text-[11.5px] text-white/60 ml-2 hidden sm:inline">
                {{ currentItem.subtitle }}
              </span>
            </div>
          </div>

          <div class="flex items-center gap-2 shrink-0">
            <button
              type="button"
              @click="toggleZoom"
              class="h-8 px-3 rounded-full bg-white/10 hover:bg-white/20 text-[11.5px] font-mono text-white transition"
              title="点击切换缩放（支持滚轮无级缩放）"
            >
              {{ Math.round(zoom * 100) }}%
            </button>
            <a
              :href="currentItem.src"
              :download="currentItem.downloadName || 'alta-hd-image.png'"
              class="h-8 px-3 rounded-full bg-white/10 hover:bg-white/20 text-[11.5px] text-white inline-flex items-center gap-1.5 transition"
              title="下载高清原图"
            >
              <AppIcon name="download" :size="13" />
              <span class="hidden sm:inline">下载原图</span>
            </a>
            <button
              type="button"
              @click="emit('close')"
              class="w-8 h-8 rounded-full bg-white/15 hover:bg-white/25 text-white flex items-center justify-center transition"
              title="关闭 (Esc)"
            >
              <AppIcon name="x" :size="16" />
            </button>
          </div>
        </div>

        <!-- Stage -->
        <div
          class="relative flex-1 min-h-0 flex items-center justify-center overflow-hidden p-4 sm:p-8"
          :class="zoom > 1.02 ? (dragging ? 'cursor-grabbing' : 'cursor-grab') : 'cursor-zoom-in'"
          @click.self="emit('close')"
          @wheel="onWheel"
          @pointerdown="onPointerDown"
          @pointermove="onPointerMove"
          @pointerup="onPointerUp"
          @pointercancel="onPointerUp"
        >
          <!-- Progressive Thumbnail Placeholder While Full-Res Original Loads -->
          <img
            v-if="currentItem.thumbSrc && !hdLoaded && !hdFailed"
            :src="currentItem.thumbSrc"
            :alt="currentItem.title || '预览图'"
            class="max-w-full max-h-full object-contain rounded-2xl opacity-75 blur-[2px] pointer-events-none select-none"
          />

          <div
            v-if="!hdLoaded && !hdFailed"
            class="absolute inset-0 flex items-center justify-center pointer-events-none"
          >
            <div class="px-3.5 py-2 rounded-full bg-black/70 border border-white/15 text-white text-[12px] inline-flex items-center gap-2">
              <AppIcon name="loader" :size="14" class="animate-spin" />
              <span>正在加载高清原图…</span>
            </div>
          </div>

          <!-- High-Resolution Original Image -->
          <img
            :key="currentItem.src"
            :src="currentItem.src"
            :alt="currentItem.title || '高清大图'"
            decoding="async"
            draggable="false"
            @load="hdLoaded = true"
            @error="hdFailed = true"
            @dblclick.stop="toggleZoom"
            @click.stop="zoom <= 1.02 ? toggleZoom() : undefined"
            class="max-w-full max-h-full object-contain rounded-2xl shadow-2xl transition-opacity duration-200 select-none"
            :class="[hdLoaded ? 'opacity-100' : 'opacity-0 absolute']"
            :style="{
              transform: `translate3d(${panX}px, ${panY}px, 0) scale(${zoom})`,
              transition: dragging ? 'none' : 'transform 160ms ease, opacity 200ms ease',
            }"
          />

          <div
            v-if="hdFailed"
            class="px-4 py-3 rounded-2xl bg-white/10 text-white/80 text-[13px]"
          >
            原图加载失败，请检查文件是否存在
          </div>

          <!-- Prev / Next Gallery Arrows -->
          <button
            v-if="images.length > 1"
            type="button"
            @click.stop="step(-1)"
            class="absolute left-3 sm:left-6 top-1/2 -translate-y-1/2 w-10 h-10 rounded-full bg-black/55 hover:bg-black/80 border border-white/15 text-white flex items-center justify-center transition"
            title="上一张 (←)"
          >
            <AppIcon name="chevron-left" :size="20" />
          </button>
          <button
            v-if="images.length > 1"
            type="button"
            @click.stop="step(1)"
            class="absolute right-3 sm:right-6 top-1/2 -translate-y-1/2 w-10 h-10 rounded-full bg-black/55 hover:bg-black/80 border border-white/15 text-white flex items-center justify-center transition"
            title="下一张 (→)"
          >
            <AppIcon name="chevron-right" :size="20" />
          </button>
        </div>

        <!-- Bottom Hint Strip -->
        <div class="h-9 px-4 flex items-center justify-center text-[11px] text-white/55 shrink-0">
          滚轮或双击可缩放原图 · 放大后支持拖拽查看细节
          <span v-if="images.length > 1"> · 键盘 ← / → 切换</span>
          · Esc 关闭
        </div>
      </div>
    </transition>
  </Teleport>
</template>
