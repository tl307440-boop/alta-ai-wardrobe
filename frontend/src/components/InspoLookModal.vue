<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { useLookbookStore } from '@/stores/lookbook';
import { useToastStore } from '@/stores/toast';
import { useOutfitRemix, type RemixDraftCandidate } from '@/composables/useOutfitRemix';
import { getThumbUrl } from '@/utils/mediaThumb';
import { fetchSameOriginImageAsJpegFile, handoffImageUrlToVisionStudio } from '@/utils/outfitImageHandoff';
import {
  disposeParsedClothesMap,
  extractDiscoveredGarment,
  parseClothesSemanticMap,
  planGarmentsFromSemanticMap,
  preloadSegFormerSession,
  type DiscoveredGarmentResult,
  type ParsedClothesMap,
} from '@/utils/segformer';
import type { InspoLook, InspoLookPiece } from '@/types';
import AppIcon from './AppIcon.vue';
import GarmentVisual from './GarmentVisual.vue';
import ImageLightboxModal, { type LightboxImageItem } from './ImageLightboxModal.vue';

const props = withDefaults(
  defineProps<{
    look: InspoLook | null;
    autoCutout?: boolean;
  }>(),
  {
    autoCutout: false,
  }
);

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'toggle-like', lookId: string): void;
  (e: 'select-piece', piece: InspoLookPiece): void;
}>();

const router = useRouter();
const lookbookStore = useLookbookStore();
const toast = useToastStore();
const { remixing, sendToLookbookRemix } = useOutfitRemix();
const lookLightboxOpen = ref(false);

const lookLightboxImages = computed<LightboxImageItem[]>(() =>
  props.look?.modelImageUrl
    ? [
        {
          src: props.look.modelImageUrl,
          thumbSrc: getThumbUrl(props.look.modelImageUrl, 480),
          title: props.look.title,
          subtitle: `${props.look.creatorName} · ${props.look.city}`,
          downloadName: `alta-look-${props.look.id}.jpg`,
        },
      ]
    : []
);

const lookCutoutCache = new Map<string, InspoLookPiece[]>();

const menuOpen = ref(false);
const commentsOpen = ref(false);
const commentInput = ref('');
const localComments = ref<string[]>([]);
const failedPieceImgs = ref<Record<string, boolean>>({});
const modelImgFailed = ref(false);
const restyling = ref(false);
const cutoutRunning = ref(false);
const handingOff = ref(false);
const mergedPieces = ref<InspoLookPiece[]>([]);

let lookRunId = 0;

const displayedPieces = computed(() =>
  mergedPieces.value.length > 0 ? mergedPieces.value : (props.look?.pieces || [])
);

function slotLabelForCat(cat: string): string {
  switch (cat) {
    case 'outerwear':
      return '外套';
    case 'top':
      return '上衣';
    case 'dress':
      return '连衣裙';
    case 'bottom':
      return '下装';
    case 'shoes':
      return '鞋履';
    case 'bag':
      return '包袋';
    default:
      return '配饰';
  }
}

function compatibleCat(segCat: string, pieceCat: string): boolean {
  if (segCat === pieceCat) return true;
  if ((segCat === 'top' || segCat === 'outerwear') && (pieceCat === 'top' || pieceCat === 'outerwear')) return true;
  if (segCat === 'dress' && (pieceCat === 'top' || pieceCat === 'bottom')) return true;
  if ((segCat === 'bag' || segCat === 'accessory') && (pieceCat === 'bag' || pieceCat === 'accessory')) return true;
  return false;
}

async function runLookCutout() {
  const look = props.look;
  if (!look || cutoutRunning.value) return;
  if (lookCutoutCache.has(look.id)) {
    mergedPieces.value = [...lookCutoutCache.get(look.id)!];
    toast.show('已显示该造型的本地抠图单品');
    return;
  }

  const runId = ++lookRunId;
  cutoutRunning.value = true;
  let parsed: ParsedClothesMap | null = null;
  try {
    const file = await fetchSameOriginImageAsJpegFile(look.modelImageUrl, `look-${look.id}`);
    if (runId !== lookRunId) return;
    parsed = await parseClothesSemanticMap(file, 60000);
    if (runId !== lookRunId) return;
    const specs = planGarmentsFromSemanticMap(parsed);
    const extracted: DiscoveredGarmentResult[] = [];
    for (const spec of specs) {
      if (runId !== lookRunId) break;
      const item = await extractDiscoveredGarment(parsed, spec, `look-${look.id}`);
      if (item) extracted.push(item);
    }
    if (runId !== lookRunId) return;

    const usedIdx = new Set<number>();
    const nextPieces: InspoLookPiece[] = (look.pieces || []).map((orig) => {
      const idx = extracted.findIndex((seg, i) => !usedIdx.has(i) && compatibleCat(seg.category, orig.category));
      if (idx >= 0) {
        usedIdx.add(idx);
        const seg = extracted[idx];
        return {
          ...orig,
          imageUrl: seg.cutoutDataUrl,
          cutoutFile: seg.cutoutFile,
          cropFile: seg.cropFile,
          bbox: seg.bbox,
          color: orig.color || seg.color,
          colorHex: orig.colorHex || seg.colorHex,
        };
      }
      return { ...orig };
    });

    extracted.forEach((seg, i) => {
      if (usedIdx.has(i)) return;
      nextPieces.push({
        id: `seg-${look.id}-${i}`,
        brand: look.creatorName || 'ALTA 严选',
        name: seg.name,
        category: seg.category,
        slotLabel: slotLabelForCat(seg.category),
        color: seg.color,
        colorHex: seg.colorHex,
        price: 299,
        imageUrl: seg.cutoutDataUrl,
        svgType: seg.svgType,
        taobaoUrl: `https://s.taobao.com/search?q=${encodeURIComponent(`${seg.color} ${seg.name}`)}`,
        jdUrl: `https://search.jd.com/Search?keyword=${encodeURIComponent(`${seg.color} ${seg.name}`)}`,
        similarItems: [],
        cutoutFile: seg.cutoutFile,
        cropFile: seg.cropFile,
        bbox: seg.bbox,
      });
    });

    lookCutoutCache.set(look.id, nextPieces);
    mergedPieces.value = nextPieces;
    toast.show(
      extracted.length > 0
        ? `已从造型中抠出 ${extracted.length} 件透明单品`
        : '暂未在画面中检测到可分离单品'
    );
  } catch (e: any) {
    if (runId === lookRunId) {
      toast.show(e?.message || '造型抠图失败，可送入 AI 识别工作台重试');
    }
  } finally {
    disposeParsedClothesMap(parsed);
    if (runId === lookRunId) {
      cutoutRunning.value = false;
    }
  }
}

async function handoffLookToStudio() {
  const look = props.look;
  if (!look || handingOff.value) return;
  handingOff.value = true;
  menuOpen.value = false;
  try {
    await handoffImageUrlToVisionStudio(look.modelImageUrl, `look-${look.id}`, router, () =>
      emit('close')
    );
  } catch (e: any) {
    toast.show(e?.message || '送入 AI 识别工作台失败');
  } finally {
    handingOff.value = false;
  }
}

watch(
  () => props.look,
  (val) => {
    lookRunId += 1;
    menuOpen.value = false;
    commentsOpen.value = false;
    commentInput.value = '';
    modelImgFailed.value = false;
    cutoutRunning.value = false;
    localComments.value = val?.sampleComments ? [...val.sampleComments] : [];
    if (val) {
      mergedPieces.value = lookCutoutCache.get(val.id) ? [...lookCutoutCache.get(val.id)!] : [];
      preloadSegFormerSession();
      if (props.autoCutout && !lookCutoutCache.has(val.id)) {
        void runLookCutout();
      }
    } else {
      mergedPieces.value = [];
    }
  },
  { immediate: true }
);

function submitComment() {
  const txt = commentInput.value.trim();
  if (!txt) return;
  localComments.value.unshift(`我：${txt}`);
  commentInput.value = '';
  toast.show('评论已发布');
}

async function remixLookToLookbook() {
  if (!props.look || remixing.value || cutoutRunning.value) return;
  const look = props.look;
  menuOpen.value = false;

  const hasCutouts = displayedPieces.value.some((p) => Boolean(p.cutoutFile || p.cropFile));
  if (!hasCutouts) {
    toast.show('正在先抠出造型上身单品，随后送入画板试穿…');
    await runLookCutout();
  }

  const candidates: RemixDraftCandidate[] = displayedPieces.value.slice(0, 6).map((p) => ({
    name: p.name,
    category: p.category || 'top',
    color: p.color || '米白',
    colorHex: p.colorHex || '#EFECE6',
    svgType: p.svgType,
    cropFile: p.cropFile || null,
    cutoutFile: p.cutoutFile || null,
    processedImageUrl:
      !p.cutoutFile && !p.cropFile && p.imageUrl && !p.imageUrl.startsWith('svg://') && !p.imageUrl.startsWith('data:')
        ? p.imageUrl
        : undefined,
    searchKeywords: `${p.brand || ''} ${p.color || ''} ${p.name}`.trim(),
    styleTags: ['灵感 Remix', look.styleTag || '日常穿搭'].filter(Boolean),
  }));

  await sendToLookbookRemix({
    themeTitle: `灵感 Remix · ${look.title.slice(0, 22)}`,
    sceneTag: look.styleTag || '灵感 Remix 试穿',
    sourceLabel: `来自「${look.creatorName}」造型抠图`,
    sourceImageUrl: look.modelImageUrl,
    candidates,
    targetMode: 'collage',
    onBeforeNavigate: () => emit('close'),
  });
}

async function restyleWithMyCloset() {
  if (!props.look || restyling.value) return;
  const look = props.look;
  restyling.value = true;
  toast.show(`正在按「${look.styleTag}」灵感匹配你的衣橱单品…`);
  const query = `参考「${look.creatorName}」的${look.styleTag}造型（${look.title}），优先用我衣橱已有单品搭配`;
  lookbookStore.triggerMode = 'nl';
  lookbookStore.nlQuery = query;
  try {
    await lookbookStore.generateRecommendation({
      triggerType: 'nl_query',
      userQuery: query,
    });
    emit('close');
    router.push('/lookbook');
    toast.show(`已按「${look.styleTag}」灵感为你生成个人衣橱复刻方案`);
  } catch (e: any) {
    toast.show(e?.message || '复刻搭配失败，请重试');
  } finally {
    restyling.value = false;
  }
}

function isRealImg(url?: string, key?: string) {
  if (!url || url.startsWith('svg://')) return false;
  if (key && failedPieceImgs.value[key]) return false;
  return true;
}

function markPieceFailed(key: string) {
  failedPieceImgs.value = { ...failedPieceImgs.value, [key]: true };
}
</script>

<template>
  <transition name="modal-fade">
    <div
      v-if="look"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/35 backdrop-blur-[3px] p-0 sm:p-5"
      @click.self="emit('close')"
    >
      <div
        class="modal-sheet relative w-full h-full sm:h-[88vh] sm:max-w-[900px] bg-white sm:rounded-[32px] shadow-float overflow-hidden flex flex-col"
      >
        <!-- Top Floating Controls (Matches Alta Image 2: Top-left "<", Top-right "...") -->
        <button
          @click="emit('close')"
          title="返回灵感广场"
          class="absolute top-4 left-4 z-30 w-10 h-10 rounded-full bg-white/95 hover:bg-[#F5F5F5] border border-black/[0.08] shadow-card flex items-center justify-center text-black transition active:scale-95"
        >
          <AppIcon name="chevron-left" :size="20" />
        </button>

        <div class="absolute top-4 right-4 z-30">
          <button
            @click="menuOpen = !menuOpen"
            title="更多操作"
            class="w-10 h-10 rounded-full bg-white/95 hover:bg-[#F5F5F5] border border-black/[0.08] shadow-card flex items-center justify-center text-black transition active:scale-95"
          >
            <AppIcon name="more-horizontal" :size="18" />
          </button>
          <div
            v-if="menuOpen"
            class="absolute right-0 mt-2 w-48 bg-white rounded-2xl border border-black/10 shadow-float py-1.5 text-[13px]"
          >
            <button
              @click="
                menuOpen = false;
                void runLookCutout();
              "
              :disabled="cutoutRunning"
              class="w-full px-4 py-2 text-left hover:bg-[#F5F5F5] flex items-center gap-2 text-black disabled:opacity-55"
            >
              <AppIcon v-if="cutoutRunning" name="loader" :size="14" class="animate-spin" />
              <AppIcon v-else name="scissors" :size="14" />
              {{ cutoutRunning ? '正在抠图拆衣…' : 'AI 抠出上身单品' }}
            </button>
            <button
              @click="handoffLookToStudio"
              :disabled="handingOff"
              class="w-full px-4 py-2 text-left hover:bg-[#F5F5F5] flex items-center gap-2 text-black disabled:opacity-55"
            >
              <AppIcon name="scan" :size="14" />
              送入 AI 识别工作台
            </button>
            <button
              @click="remixLookToLookbook"
              :disabled="remixing || cutoutRunning"
              class="w-full px-4 py-2 text-left hover:bg-[#F5F5F5] flex items-center gap-2 text-black disabled:opacity-55"
            >
              <AppIcon v-if="remixing" name="loader" :size="14" class="animate-spin" />
              <AppIcon v-else name="layers" :size="14" />
              {{ remixing ? '送入画板中…' : '抠图进画板试穿' }}
            </button>
            <button
              @click="restyleWithMyCloset"
              :disabled="restyling"
              class="w-full px-4 py-2 text-left hover:bg-[#F5F5F5] flex items-center gap-2 text-black disabled:opacity-55 disabled:cursor-not-allowed"
            >
              <AppIcon v-if="restyling" name="loader" :size="14" class="animate-spin" />
              <AppIcon v-else name="sparkles" :size="14" />
              {{ restyling ? '正在匹配衣橱…' : '用我的衣橱复刻' }}
            </button>
            <button
              @click="
                menuOpen = false;
                emit('toggle-like', look.id);
              "
              class="w-full px-4 py-2 text-left hover:bg-[#F5F5F5] flex items-center gap-2 text-black"
            >
              <AppIcon name="heart" :size="14" :fill="look.liked ? '#000000' : 'none'" />
              {{ look.liked ? '取消收藏该造型' : '收藏该造型' }}
            </button>
          </div>
        </div>

        <!-- Stage Area: Left Floating Piece Rail + Center Full-Body Model + Right Bottom Actions -->
        <div class="relative flex-1 bg-white flex items-center justify-center overflow-hidden">
          <!-- Left Vertical Floating Pieces Rail (Matches Alta Image 2 Left Column) -->
          <div
            class="absolute left-3 sm:left-5 top-16 bottom-6 z-20 flex flex-col gap-2.5 overflow-y-auto no-scrollbar py-1 pr-1"
          >
            <button
              v-for="p in displayedPieces"
              :key="p.id"
              @click="emit('select-piece', p)"
              class="group flex flex-col items-center w-[62px] sm:w-[74px] shrink-0 focus:outline-none"
              :title="`${p.brand} · ${p.name}（点击查看淘宝/京东同款）`"
            >
              <div
                class="w-[58px] h-[58px] sm:w-[68px] sm:h-[68px] rounded-2xl border border-black/[0.08] group-hover:border-black shadow-card group-hover:shadow-editorial p-1.5 flex items-center justify-center overflow-hidden transition-all duration-200 group-hover:scale-105"
                :class="p.cutoutFile ? 'cutout-checker' : 'bg-white'"
              >
                <img
                  v-if="isRealImg(p.imageUrl, p.id)"
                  :src="p.imageUrl"
                  :alt="p.name"
                  @error="markPieceFailed(p.id)"
                  class="w-full h-full object-contain"
                />
                <GarmentVisual
                  v-else
                  :image-url="p.imageUrl"
                  :svg-type="p.svgType"
                  :color-hex="p.colorHex"
                  :alt="p.name"
                  class="w-full h-full"
                />
              </div>
              <span
                class="mt-1 w-full text-center text-[10.5px] font-medium text-black truncate px-0.5 group-hover:underline"
              >
                {{ p.brand }}
              </span>
            </button>
          </div>

          <!-- Center Full-Body Model Editorial Photo -->
          <div class="w-full h-full flex flex-col items-center justify-center px-20 sm:px-28 pt-10 pb-16">
            <div class="relative w-full h-full flex items-center justify-center group/look">
              <img
                v-if="!modelImgFailed"
                :src="look.modelImageUrl"
                :alt="look.title"
                @error="modelImgFailed = true"
                @click="lookLightboxOpen = true"
                title="点击查看高清原图"
                class="max-h-full max-w-full object-contain rounded-2xl select-none cursor-zoom-in"
              />
              <button
                v-if="!modelImgFailed"
                type="button"
                @click.stop="lookLightboxOpen = true"
                title="查看高清大图"
                class="opacity-0 group-hover/look:opacity-100 focus:opacity-100 absolute top-2 right-2 w-8 h-8 rounded-full bg-black/70 hover:bg-black text-white flex items-center justify-center shadow-sm transition"
              >
                <AppIcon name="maximize" :size="13" />
              </button>
              <div
                v-else
                class="w-60 h-80 rounded-3xl bg-[#F5F5F5] flex flex-col items-center justify-center p-8 gap-3"
              >
                <GarmentVisual :svg-type="look.fallbackSvgType" color-hex="#E5E5E5" class="w-40 h-40" />
                <span class="text-[12px] text-[#666666]">{{ look.title }}</span>
              </div>
            </div>
          </div>

          <!-- Bottom Center Minimal Creator Caption -->
          <div
            class="absolute bottom-4 left-20 right-20 z-20 flex flex-col items-center text-center pointer-events-none"
          >
            <div class="inline-flex items-center gap-2 px-3.5 py-1.5 rounded-full bg-white/90 backdrop-blur-md border border-black/[0.08] shadow-sm pointer-events-auto">
              <span class="text-[12.5px] font-semibold text-black">{{ look.creatorName }}</span>
              <span class="text-black/20">·</span>
              <span class="inline-flex items-center gap-1 text-[11.5px] text-[#666666]">
                <AppIcon name="map-pin" :size="11" />
                {{ look.city }}
              </span>
              <span class="hidden sm:inline text-black/20">·</span>
              <span class="hidden sm:inline text-[11.5px] text-black/75">{{ look.title }}</span>
            </div>
            <p class="text-[11px] text-[#666666] mt-1.5 bg-white/80 px-2.5 py-0.5 rounded-full">
              点击左侧任意单品/饰品，查看淘宝 &amp; 京东相似同款
            </p>
          </div>

          <!-- Bottom-Right Vertical Social Actions (Matches Alta Image 2: Cutout / Heart / Comment / Restyle) -->
          <div class="absolute right-4 sm:right-6 bottom-6 z-20 flex flex-col items-center gap-4">
            <button
              @click="runLookCutout"
              :disabled="cutoutRunning"
              class="flex flex-col items-center gap-1 group focus:outline-none disabled:opacity-70"
              title="AI 抠出上身单品"
            >
              <span
                class="w-10 h-10 rounded-full bg-white/95 hover:bg-black hover:text-white border border-black/[0.08] shadow-card flex items-center justify-center transition group-active:scale-90 text-black"
              >
                <AppIcon v-if="cutoutRunning" name="loader" :size="17" class="animate-spin" />
                <AppIcon v-else name="scissors" :size="17" />
              </span>
              <span class="text-[10.5px] font-medium text-black">{{ cutoutRunning ? '抠图中' : 'AI抠图' }}</span>
            </button>

            <button
              @click="emit('toggle-like', look.id)"
              class="flex flex-col items-center gap-1 group focus:outline-none"
              title="喜欢 / 收藏"
            >
              <span
                class="w-10 h-10 rounded-full bg-white/95 hover:bg-[#F5F5F5] border border-black/[0.08] shadow-card flex items-center justify-center transition group-active:scale-90"
              >
                <AppIcon
                  name="heart"
                  :size="19"
                  :fill="look.liked ? '#000000' : 'none'"
                  class="text-black"
                />
              </span>
              <span class="text-[11.5px] font-mono text-black">{{ look.likesCount }}</span>
            </button>

            <button
              @click="commentsOpen = !commentsOpen"
              class="flex flex-col items-center gap-1 group focus:outline-none"
              title="查看或发表评论"
            >
              <span
                class="w-10 h-10 rounded-full bg-white/95 hover:bg-[#F5F5F5] border border-black/[0.08] shadow-card flex items-center justify-center transition group-active:scale-90"
              >
                <AppIcon name="message" :size="18" class="text-black" />
              </span>
              <span class="text-[11.5px] font-mono text-black">{{ localComments.length }}</span>
            </button>

            <button
              @click="remixLookToLookbook"
              :disabled="remixing || cutoutRunning"
              class="flex flex-col items-center gap-1 group focus:outline-none disabled:opacity-70"
              title="抠图进画板试穿 (Remix)"
            >
              <span
                class="w-10 h-10 rounded-full bg-black text-white hover:bg-[#262626] shadow-card flex items-center justify-center transition group-active:scale-90"
              >
                <AppIcon v-if="remixing" name="loader" :size="17" class="animate-spin" />
                <AppIcon v-else name="layers" :size="17" />
              </span>
              <span class="text-[10.5px] font-medium text-black">{{ remixing ? '送入中' : '画板试穿' }}</span>
            </button>

            <button
              @click="restyleWithMyCloset"
              :disabled="restyling || remixing"
              class="flex flex-col items-center gap-1 group focus:outline-none disabled:opacity-70 disabled:cursor-not-allowed"
              title="用我的衣橱复刻此造型"
            >
              <span
                class="w-10 h-10 rounded-full bg-white/95 text-black hover:bg-[#F5F5F5] border border-black/[0.12] shadow-card flex items-center justify-center transition group-active:scale-90"
              >
                <AppIcon v-if="restyling" name="loader" :size="17" class="animate-spin" />
                <AppIcon v-else name="refresh" :size="17" />
              </span>
              <span class="text-[11px] font-mono text-black">{{ restyling ? '匹配中' : look.restylesCount }}</span>
            </button>
          </div>
        </div>

        <!-- Collapsible Bottom Comments Drawer -->
        <div
          v-if="commentsOpen"
          class="border-t border-black/[0.08] bg-[#FAFAFA] px-5 py-4 space-y-3 shrink-0"
        >
          <div class="flex items-center justify-between">
            <span class="text-[12.5px] font-semibold text-black">造型讨论（{{ localComments.length }}）</span>
            <button @click="commentsOpen = false" class="text-[12px] text-[#666666] hover:text-black">收起</button>
          </div>
          <div class="max-h-28 overflow-y-auto space-y-1.5">
            <div
              v-for="(c, i) in localComments"
              :key="i"
              class="text-[12.5px] text-[#333333] bg-white px-3 py-1.5 rounded-xl border border-black/[0.06]"
            >
              {{ c }}
            </div>
          </div>
          <div class="flex gap-2">
            <input
              v-model="commentInput"
              @keyup.enter="submitComment"
              type="text"
              placeholder="说点穿搭心得或求同款..."
              class="flex-1 px-3.5 py-2 rounded-full bg-white border border-black/10 focus:border-black outline-none text-[12.5px]"
            />
            <button
              @click="submitComment"
              :disabled="!commentInput.trim()"
              class="px-4 py-2 rounded-full bg-black text-white text-[12px] font-medium hover:bg-[#262626] transition disabled:opacity-40 disabled:cursor-not-allowed"
            >
              发送
            </button>
          </div>
        </div>
      </div>
    </div>
  </transition>

  <ImageLightboxModal
    :open="lookLightboxOpen"
    :images="lookLightboxImages"
    @close="lookLightboxOpen = false"
  />
</template>

<style scoped>
.cutout-checker {
  background-color: #ffffff;
  background-image: repeating-conic-gradient(#f3f3f3 0% 25%, #ffffff 0% 50%);
  background-size: 10px 10px;
}
</style>
