<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { communityApi } from '@/api/modules';
import { useLookbookStore } from '@/stores/lookbook';
import { useToastStore } from '@/stores/toast';
import { preloadSegFormerSession } from '@/utils/segformer';
import { handoffImageUrlToVisionStudio } from '@/utils/outfitImageHandoff';
import {
  useCommunityCutout,
  type CommunityEnrichedPiece,
} from '@/composables/useCommunityCutout';
import { useOutfitRemix, type RemixDraftCandidate } from '@/composables/useOutfitRemix';
import { CATEGORY_OPTIONS, COLOR_SWATCHES, SUB_CATEGORY_PRESETS } from '@/utils/constants';
import { getThumbUrl } from '@/utils/mediaThumb';
import type { CommunityPostDetail, ReferencePieceInput } from '@/types';
import AppIcon from './AppIcon.vue';
import AltaProgressBar from './AltaProgressBar.vue';
import GarmentVisual from './GarmentVisual.vue';
import CommunityFlatLayCover from './CommunityFlatLayCover.vue';
import CutoutMaskEditorModal from './CutoutMaskEditorModal.vue';
import ExternalShopLinks from './ExternalShopLinks.vue';
import ImageLightboxModal, { type LightboxImageItem } from './ImageLightboxModal.vue';

const props = withDefaults(
  defineProps<{
    postId: number | null;
    autoCutout?: boolean;
  }>(),
  {
    autoCutout: false,
  }
);

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'liked-updated', payload: { postId: number; liked: boolean; likesCount: number }): void;
  (e: 'deleted', postId: number): void;
  (e: 'open-post', postId: number): void;
}>();

const router = useRouter();
const lookbookStore = useLookbookStore();
const toast = useToastStore();
const { remixing, sendToLookbookRemix } = useOutfitRemix();
const photoLightboxOpen = ref(false);

const {
  sourceFile,
  pieces: enrichedPieces,
  processing: breakingDown,
  breakdownNotice,
  addingClosetKey: addingClosetId,
  batchSavingCloset,
  cutoutProgress,
  cutoutCount,
  resetForPost,
  hydrateFromDetail,
  runCutoutAndBreakdown,
  applyManualMask,
  toggleVisualSource,
  updatePieceMetadata,
  reconstructFlatLay,
  savePieceToCloset,
  saveAllPiecesToCloset,
} = useCommunityCutout();

const progressActive = cutoutProgress.active;
const progressPercent = cutoutProgress.progress;
const progressLabel = cutoutProgress.label;
const progressElapsed = cutoutProgress.elapsedSec;

const loading = ref(false);
const detail = ref<CommunityPostDetail | null>(null);
const commentInput = ref('');
const submittingComment = ref(false);
const restyling = ref(false);
const deletingPost = ref(false);
const handingOffStudio = ref(false);
const expandedLinksId = ref<string | null>(null);
const hoveredPieceKey = ref<string | null>(null);
const showDirectSearch = ref(false);
const editingPieceKey = ref<string | null>(null);
const editDraft = reactive({
  name: '',
  category: 'top',
  subCategory: '',
  color: '',
  colorHex: '#DFD3C3',
});

function startEditPiece(piece: CommunityEnrichedPiece) {
  if (editingPieceKey.value === piece.key) {
    editingPieceKey.value = null;
    return;
  }
  editingPieceKey.value = piece.key;
  editDraft.name = piece.name || '';
  editDraft.category = piece.category || 'top';
  editDraft.subCategory = piece.subCategory || '';
  editDraft.color = piece.color || '米白';
  editDraft.colorHex = piece.colorHex || '#DFD3C3';
}

function selectEditCategory(catKey: string) {
  editDraft.category = catKey;
  const presets = SUB_CATEGORY_PRESETS[catKey] || [];
  if (editDraft.subCategory && !presets.includes(editDraft.subCategory)) {
    editDraft.subCategory = '';
  }
}

function applyPieceCorrection(piece: CommunityEnrichedPiece) {
  updatePieceMetadata(
    piece.key,
    {
      name: editDraft.name,
      category: editDraft.category,
      subCategory: editDraft.subCategory,
      color: editDraft.color,
      colorHex: editDraft.colorHex,
    },
    detail.value
  );
  editingPieceKey.value = null;
}

const maskEditor = reactive({
  open: false,
  pieceKey: '',
  title: '',
  originalUrl: '',
  cutoutUrl: '',
});

const unsavedCount = computed(() => enrichedPieces.value.filter((p) => !p.savedToCloset).length);
const hoveredPiece = computed(
  () => enrichedPieces.value.find((p) => p.key === hoveredPieceKey.value && p.bbox) || null
);

watch(
  () => props.postId,
  async (id) => {
    commentInput.value = '';
    expandedLinksId.value = null;
    hoveredPieceKey.value = null;
    showDirectSearch.value = false;
    editingPieceKey.value = null;
    maskEditor.open = false;
    resetForPost(id ?? null);

    if (!id) {
      detail.value = null;
      return;
    }
    loading.value = true;
    try {
      const loaded = await communityApi.detail(id);
      if (props.postId !== id) return;
      detail.value = loaded;
      hydrateFromDetail(loaded);
      if (loaded.sourceType !== 'flatlay') {
        preloadSegFormerSession();
        if (props.autoCutout && cutoutCount.value === 0) {
          void runCutoutAndBreakdown(loaded, {
            forceBreakdown: false,
            cutoutOnly: Boolean(loaded.wornItems?.length),
          });
        }
      }
    } catch (e: any) {
      toast.show(e?.message || '加载穿搭详情失败');
      emit('close');
    } finally {
      loading.value = false;
    }
  },
  { immediate: true }
);

function pieceVisualUrl(piece: CommunityEnrichedPiece): string {
  if (piece.activeVisualSource === 'flatlay' && piece.flatLayStudioUrl) {
    return piece.flatLayStudioUrl;
  }
  return piece.cutoutDataUrl || piece.cropDataUrl || piece.imageUrl || '';
}

function hasTransparentCutout(piece: CommunityEnrichedPiece): boolean {
  return Boolean(
    (piece.activeVisualSource === 'flatlay' && piece.flatLayStudioUrl) || piece.cutoutDataUrl
  );
}

function canEditMask(piece: CommunityEnrichedPiece): boolean {
  return Boolean(piece.cropDataUrl && (piece.cutoutDataUrl || piece.flatLayStudioUrl));
}

function openMaskEditor(piece: CommunityEnrichedPiece) {
  const cutoutUrl = piece.cutoutDataUrl || piece.flatLayStudioUrl;
  if (!piece.cropDataUrl || !cutoutUrl) return;
  maskEditor.pieceKey = piece.key;
  maskEditor.title = piece.name;
  maskEditor.originalUrl = piece.cropDataUrl;
  maskEditor.cutoutUrl = cutoutUrl;
  maskEditor.open = true;
}

function handleApplyMask(payload: { file: File; dataUrl: string }) {
  if (maskEditor.pieceKey) {
    applyManualMask(maskEditor.pieceKey, payload);
  }
  maskEditor.open = false;
}

async function triggerBreakdown(force = false, cutoutOnly = false) {
  if (!detail.value || breakingDown.value) return;
  await runCutoutAndBreakdown(detail.value, { forceBreakdown: force, cutoutOnly });
}

async function handoffToVisionStudio() {
  if (!detail.value || handingOffStudio.value) return;
  handingOffStudio.value = true;
  try {
    const file = await handoffImageUrlToVisionStudio(
      detail.value.coverImageUrl,
      `inspo-${detail.value.id}`,
      router,
      () => emit('close')
    );
    sourceFile.value = file;
  } catch (e: any) {
    toast.show(e?.message || '送入 AI 识别工作台失败');
  } finally {
    handingOffStudio.value = false;
  }
}

const hardwareSpecs = computed(() => {
  if (!detail.value) return [];
  const d = detail.value;
  const specs: string[] = [];
  if (d.heightCm) specs.push(`${d.heightCm}cm`);
  if (d.weightKg) specs.push(`${d.weightKg}kg`);
  if (d.bodyShape) specs.push(d.bodyShape);
  if (d.colorSeason) specs.push(d.colorSeason);
  return specs;
});

async function handleToggleLike() {
  if (!detail.value) return;
  try {
    const res = await communityApi.toggleLike(detail.value.id);
    detail.value.liked = res.liked;
    detail.value.likesCount = res.likesCount;
    emit('liked-updated', res);
  } catch (e: any) {
    toast.show(e?.message || '点赞操作失败');
  }
}

async function submitComment() {
  if (!detail.value || submittingComment.value) return;
  const txt = commentInput.value.trim();
  if (!txt) return;
  submittingComment.value = true;
  try {
    const created = await communityApi.addComment(detail.value.id, txt);
    detail.value.comments.unshift(created);
    detail.value.commentsCount = detail.value.comments.length;
    commentInput.value = '';
    toast.show('评论已保存');
  } catch (e: any) {
    toast.show(e?.message || '发表评论失败');
  } finally {
    submittingComment.value = false;
  }
}

async function handleDeleteComment(commentId: number) {
  if (!detail.value) return;
  try {
    await communityApi.deleteComment(commentId);
    detail.value.comments = detail.value.comments.filter((c) => c.id !== commentId);
    detail.value.commentsCount = detail.value.comments.length;
    toast.show('评论已删除');
  } catch (e: any) {
    toast.show(e?.message || '删除评论失败');
  }
}

async function handleDeletePost() {
  if (!detail.value || !detail.value.canDelete || deletingPost.value) return;
  deletingPost.value = true;
  try {
    const pid = detail.value.id;
    await communityApi.deletePost(pid);
    toast.show('已删除该穿搭分享');
    emit('deleted', pid);
    emit('close');
  } catch (e: any) {
    toast.show(e?.message || '删除失败');
  } finally {
    deletingPost.value = false;
  }
}

async function handleSavePiece(piece: CommunityEnrichedPiece) {
  await savePieceToCloset(piece, {
    onClose: () => emit('close'),
  });
}

const photoLightboxImages = computed<LightboxImageItem[]>(() => {
  if (!detail.value || detail.value.sourceType === 'flatlay' || !detail.value.coverImageUrl) return [];
  return [
    {
      src: detail.value.coverImageUrl,
      thumbSrc: getThumbUrl(detail.value.coverImageUrl, 480),
      title: detail.value.title,
      subtitle: `${detail.value.authorName}${detail.value.heightCm ? ` · ${detail.value.heightCm}cm` : ''}`,
      downloadName: `alta-inspo-${detail.value.id}.jpg`,
    },
  ];
});

async function restyleWithMyCloset() {
  if (!detail.value || restyling.value) return;
  restyling.value = true;
  const target = detail.value;
  toast.show('正在对照原灵感图与单品结构，从你的衣橱 1:1 复刻搭配…');
  try {
    const res = await communityApi.restyle(target.id);
    target.restylesCount = res.restylesCount;

    const activeList =
      enrichedPieces.value.length > 0 ? enrichedPieces.value : res.referencePieces || [];
    const referencePieces: ReferencePieceInput[] = activeList.slice(0, 8).map((p) => ({
      name: p.name,
      category: p.category,
      subCategory: p.subCategory,
      color: p.color,
      colorHex: p.colorHex,
      matchedWardrobeItemId: p.matchedWardrobeItemId ?? null,
    }));

    const pieceSummary = activeList
      .slice(0, 6)
      .map((p) => {
        const c = (p.color || '').trim();
        const n = (p.name || '').trim();
        return c && !n.includes(c) ? `${c}${n}` : n;
      })
      .filter(Boolean)
      .join(' + ');

    const promptQuery = pieceSummary
      ? `复刻「${target.authorName}」灵感穿搭（${target.title}：${pieceSummary}）`
      : res.promptQuery;

    const inspoImgUrl = res.coverImageUrl || target.coverImageUrl;
    lookbookStore.setRestyleOrigin({
      postId: target.id,
      title: target.title,
      coverImageUrl: inspoImgUrl,
    });
    lookbookStore.triggerMode = 'nl';
    lookbookStore.nlQuery = promptQuery;

    const plan = await lookbookStore.generateRecommendation({
      triggerType: 'inspiration_restyle',
      userQuery: promptQuery,
      sourcePostId: target.id,
      inspirationImageUrl: inspoImgUrl,
      referencePieces,
    });

    await router.push({
      path: '/lookbook',
      query: {
        mode: 'collage',
        ...(plan?.id ? { planId: String(plan.id) } : {}),
        fromPostId: String(target.id),
      },
    });
    toast.show('已对照原灵感图从你的衣橱完成高相似复刻，可随时点击顶部返回原灵感页');
  } catch (e: any) {
    toast.show(e?.message || '复刻失败，请稍后重试');
  } finally {
    restyling.value = false;
  }
}

async function remixCutoutsToLookbook() {
  if (!detail.value || remixing.value || breakingDown.value) return;
  const target = detail.value;

  // Auto-run local SegFormer cutout if real photo has no extracted cutouts yet
  if (target.sourceType !== 'flatlay' && cutoutCount.value === 0) {
    toast.show('正在先抠出原图上身单品，随后送入搭配画板试穿…');
    await runCutoutAndBreakdown(target, {
      forceBreakdown: false,
      cutoutOnly: Boolean(target.wornItems?.length),
    });
  }

  const piecesWithCutouts = enrichedPieces.value.filter(
    (p) => Boolean(p.cutoutFile || p.cropFile || p.flatLayStudioUrl || (p.imageUrl && !p.imageUrl.startsWith('svg://')))
  );
  const pool = piecesWithCutouts.length > 0 ? piecesWithCutouts : enrichedPieces.value;
  const candidates: RemixDraftCandidate[] = pool.slice(0, 6).map((p) => {
    const useFlatLay = p.activeVisualSource === 'flatlay' && Boolean(p.flatLayStudioUrl);
    return {
      name: p.name,
      category: p.category || 'top',
      subCategory: p.subCategory,
      color: p.color || '米白',
      colorHex: p.colorHex || '#EFECE6',
      svgType: p.svgType,
      cropFile: useFlatLay ? null : p.cropFile,
      cutoutFile: useFlatLay ? null : p.cutoutFile,
      processedImageUrl: useFlatLay
        ? p.flatLayStudioUrl
        : !p.cutoutFile && !p.cropFile && p.imageUrl && !p.imageUrl.startsWith('svg://')
          ? p.imageUrl
          : undefined,
      searchKeywords: `${p.brand || ''} ${p.color || ''} ${p.name}`.trim(),
      styleTags: ['灵感 Remix', target.sceneTag || '日常穿搭'].filter(Boolean),
    };
  });

  if (!candidates.length) {
    toast.show('暂未从该图抠出可用单品，可尝试先点「AI 抠出上身单品」或送入识别工作台');
    return;
  }

  lookbookStore.setRestyleOrigin({
    postId: target.id,
    title: target.title,
    coverImageUrl: target.coverImageUrl,
  });

  await sendToLookbookRemix({
    themeTitle: `灵感 Remix · ${target.title.slice(0, 22)}`,
    sceneTag: target.sceneTag || '灵感 Remix 试穿',
    sourceLabel: `来自「${target.authorName}」的实拍抠图`,
    sourceImageUrl: target.coverImageUrl,
    candidates,
    targetMode: 'collage',
    fromPostId: target.id,
  });
}
</script>

<template>
  <transition name="modal-fade">
    <div
      v-if="postId"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/40 backdrop-blur-[3px] p-0 sm:p-5"
      @click.self="emit('close')"
    >
      <div
        class="modal-sheet relative w-full h-full sm:h-[90vh] sm:max-w-[980px] bg-white sm:rounded-[28px] shadow-float overflow-hidden flex flex-col"
      >
        <!-- Top Bar -->
        <div class="h-14 px-5 border-b border-black/[0.06] flex items-center justify-between shrink-0 bg-white">
          <div class="flex items-center gap-2.5 min-w-0">
            <button
              @click="emit('close')"
              class="w-8 h-8 rounded-full bg-[#F5F5F5] hover:bg-[#EBEBEB] flex items-center justify-center text-black transition"
              title="关闭"
            >
              <AppIcon name="chevron-left" :size="18" />
            </button>
            <div v-if="detail" class="flex items-center gap-2 min-w-0">
              <div class="w-7 h-7 rounded-full overflow-hidden bg-[#F5F5F5] shrink-0 border border-black/[0.06]">
                <img
                  v-if="detail.authorAvatar && !detail.authorAvatar.startsWith('svg://')"
                  :src="detail.authorAvatar"
                  :alt="detail.authorName"
                  class="w-full h-full object-cover object-top"
                />
                <div v-else class="w-full h-full flex items-center justify-center text-[11px] font-semibold text-black">
                  {{ detail.authorName.slice(0, 1) }}
                </div>
              </div>
              <span class="text-[13.5px] font-medium text-black truncate">{{ detail.authorName }}</span>
              <span v-if="detail.city || detail.weatherTemp" class="text-[11.5px] font-mono text-[#666666] hidden sm:inline">
                · {{ detail.city || '本地' }} {{ detail.weatherTemp != null ? `${detail.weatherTemp}°C` : '' }}
              </span>
            </div>
          </div>

          <div class="flex items-center gap-2 shrink-0">
            <a
              v-if="detail?.sourceUrl"
              :href="detail.sourceUrl"
              target="_blank"
              rel="noopener noreferrer"
              class="px-3 py-1.5 rounded-full bg-[#FFF0F3] text-[#FF2442] hover:bg-[#FF2442] hover:text-white text-[12px] font-medium inline-flex items-center gap-1 transition"
            >
              小红书原帖
              <AppIcon name="external-link" :size="11" />
            </a>
            <button
              v-if="detail?.canDelete"
              @click="handleDeletePost"
              :disabled="deletingPost"
              class="px-3 py-1.5 rounded-full border border-black/15 hover:border-red-500 hover:text-red-600 text-[12px] text-[#666666] flex items-center gap-1 transition"
            >
              <AppIcon name="trash" :size="13" />
              删除帖子
            </button>
            <button
              @click="emit('close')"
              class="w-8 h-8 rounded-full bg-[#F5F5F5] hover:bg-[#EBEBEB] flex items-center justify-center text-black transition"
              title="关闭"
            >
              <AppIcon name="x" :size="16" />
            </button>
          </div>
        </div>

        <!-- Body -->
        <div v-if="loading" class="flex-1 flex items-center justify-center text-[13px] text-[#666666]">
          正在加载实穿详情…
        </div>

        <div v-else-if="detail" class="flex-1 min-h-0 grid grid-cols-1 md:grid-cols-12 overflow-y-auto md:overflow-hidden">
          <!-- Left Stage: Clean Uncropped Real Photo or Flat-Lay Collage (Zero Overlay Stickers at Rest) -->
          <div class="md:col-span-5 bg-[#F7F7F7] flex items-center justify-center p-4 sm:p-6 md:overflow-hidden">
            <div
              class="w-full max-w-[390px] rounded-2xl overflow-hidden bg-white shadow-card border border-black/[0.06] flex items-center justify-center"
              :class="detail.sourceType === 'flatlay' ? 'aspect-[3/4]' : 'max-h-[68vh]'"
            >
              <CommunityFlatLayCover
                v-if="detail.sourceType === 'flatlay'"
                :cover-image-url="detail.coverImageUrl"
                :worn-items="detail.wornItems"
              />
              <div v-else class="relative inline-block max-w-full max-h-[68vh] group/cover">
                <img
                  :src="detail.coverImageUrl"
                  :alt="detail.title"
                  @click="photoLightboxOpen = true"
                  title="点击加载高清大图"
                  class="block max-w-full max-h-[68vh] object-contain cursor-zoom-in"
                />
                <button
                  type="button"
                  @click.stop="photoLightboxOpen = true"
                  title="查看高清原图"
                  class="opacity-0 group-hover/cover:opacity-100 focus:opacity-100 absolute right-2.5 bottom-2.5 w-8 h-8 rounded-full bg-black/75 hover:bg-black text-white flex items-center justify-center shadow-sm transition"
                >
                  <AppIcon name="maximize" :size="13" />
                </button>
                <div
                  v-if="hoveredPiece?.bbox"
                  class="pointer-events-none absolute border-2 border-white shadow-[0_0_0_1px_rgba(0,0,0,0.45)] rounded-xl transition-all duration-150"
                  :style="{
                    left: `${hoveredPiece.bbox.x * 100}%`,
                    top: `${hoveredPiece.bbox.y * 100}%`,
                    width: `${hoveredPiece.bbox.w * 100}%`,
                    height: `${hoveredPiece.bbox.h * 100}%`,
                  }"
                >
                  <span class="inline-block -translate-y-full -mt-1 px-2 py-0.5 rounded-full bg-black/85 text-white text-[10.5px] font-medium whitespace-nowrap">
                    {{ hoveredPiece.name }}
                  </span>
                </div>
              </div>
            </div>
          </div>

          <!-- Right Scrollable Feed: Specs + Fit Notes + Lazy Breakdown + Persisted Comments -->
          <div class="md:col-span-7 flex flex-col md:min-h-0 bg-white">
            <div class="flex-1 overflow-y-auto p-5 sm:p-6 space-y-5">
              <!-- Title & Hardware Specs Pills -->
              <div class="space-y-2.5">
                <h2 class="text-[18px] sm:text-[20px] font-semibold text-black leading-snug">
                  {{ detail.title }}
                </h2>

                <div class="flex flex-wrap items-center gap-1.5">
                  <span
                    v-for="spec in hardwareSpecs"
                    :key="spec"
                    class="px-2.5 py-0.5 rounded-full bg-[#F5F5F5] border border-black/[0.06] font-mono text-[11px] text-black"
                  >
                    {{ spec }}
                  </span>
                  <span
                    v-if="detail.sceneTag"
                    class="px-2.5 py-0.5 rounded-full bg-black text-white text-[11px] font-medium"
                  >
                    {{ detail.sceneTag }}
                  </span>
                  <span
                    v-if="detail.budgetTotal"
                    class="px-2.5 py-0.5 rounded-full bg-[#FAFAFA] border border-black/[0.08] font-mono text-[11px] text-[#444444]"
                  >
                    约 ¥{{ Number(detail.budgetTotal).toFixed(0) }}
                  </span>
                </div>

                <!-- First-person sizing & fit note -->
                <p v-if="detail.caption" class="text-[13.5px] text-[#333333] leading-relaxed whitespace-pre-line">
                  {{ detail.caption }}
                </p>

                <!-- Clickable Hashtags -->
                <div v-if="detail.hashtags?.length" class="flex flex-wrap gap-1.5 pt-0.5">
                  <a
                    v-for="tag in detail.hashtags"
                    :key="tag"
                    :href="`https://www.xiaohongshu.com/search_result?keyword=${encodeURIComponent(tag + ' 穿搭')}`"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="text-[11.5px] text-[#666666] hover:text-black transition"
                  >
                    #{{ tag }}
                  </a>
                </div>
              </div>

              <!-- On-Demand AI Cutout + Breakdown & Worn Items List -->
              <div v-if="enrichedPieces.length" class="space-y-2.5 pt-2 border-t border-black/[0.06]">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <div class="flex items-center gap-2">
                    <h3 class="text-[13.5px] font-semibold text-black">
                      同款上身单品（{{ enrichedPieces.length }} 件）
                    </h3>
                    <span class="text-[11px] text-[#666666]">
                      {{ cutoutCount > 0 ? `已抠出 ${cutoutCount} 件透明单品` : '含衣橱比对与 5 平台直搜' }}
                    </span>
                  </div>
                  <div class="flex items-center flex-wrap gap-1.5">
                    <button
                      v-if="detail.sourceType !== 'flatlay' && cutoutCount === 0"
                      type="button"
                      @click="triggerBreakdown(false, true)"
                      :disabled="breakingDown"
                      class="px-2.5 py-1 rounded-full bg-black text-white hover:bg-black/85 text-[11px] font-medium inline-flex items-center gap-1 transition disabled:opacity-50"
                    >
                      <AppIcon name="scissors" :size="11" />
                      {{ breakingDown ? '抠图中…' : '抠出实物图' }}
                    </button>
                    <button
                      v-if="unsavedCount > 0 && cutoutCount > 0"
                      type="button"
                      @click="saveAllPiecesToCloset(() => emit('close'))"
                      :disabled="batchSavingCloset"
                      class="px-2.5 py-1 rounded-full border border-black/15 bg-white hover:bg-[#F5F5F5] text-[11px] font-medium text-black inline-flex items-center gap-1 transition disabled:opacity-50"
                    >
                      <AppIcon name="plus" :size="11" />
                      {{ batchSavingCloset ? '入橱中…' : '一键全套入橱' }}
                    </button>
                    <button
                      type="button"
                      @click="handoffToVisionStudio"
                      :disabled="handingOffStudio"
                      class="px-2 py-1 rounded-full border border-black/[0.08] bg-white hover:bg-[#F5F5F5] text-[11px] text-[#555555] hover:text-black inline-flex items-center gap-1 transition disabled:opacity-50"
                    >
                      <AppIcon name="scan" :size="11" />
                      工作台
                    </button>
                    <button
                      type="button"
                      @click="triggerBreakdown(true)"
                      :disabled="breakingDown"
                      class="px-2 py-1 text-[11px] text-[#666666] hover:text-black inline-flex items-center gap-1 transition disabled:opacity-50"
                    >
                      <AppIcon name="refresh" :size="11" :class="breakingDown ? 'animate-spin' : ''" />
                      {{ breakingDown ? '识别中…' : '重新拆解' }}
                    </button>
                  </div>
                </div>

                <AltaProgressBar
                  v-if="progressActive"
                  :progress="progressPercent"
                  :label="progressLabel"
                  :elapsed-sec="progressElapsed"
                  variant="inline"
                />

                <p v-if="breakdownNotice" class="text-[11.5px] text-[#666666] bg-[#FAFAFA] px-3 py-1.5 rounded-xl border border-black/[0.05]">
                  {{ breakdownNotice }}
                </p>

                <div class="space-y-2">
                  <div
                    v-for="item in enrichedPieces"
                    :key="item.key"
                    @mouseenter="hoveredPieceKey = item.key"
                    @mouseleave="hoveredPieceKey = null"
                    class="rounded-2xl border border-black/[0.08] bg-[#FAFAFA] hover:border-black/20 p-3 space-y-2.5 transition"
                  >
                    <div class="flex items-center gap-3">
                      <div
                        class="relative group w-16 h-[76px] rounded-xl border border-black/[0.06] p-1 shrink-0 flex items-center justify-center overflow-hidden"
                        :class="[
                          hasTransparentCutout(item) ? 'cutout-checker' : 'bg-white',
                          canEditMask(item) ? 'cursor-pointer' : '',
                        ]"
                        @click="canEditMask(item) ? openMaskEditor(item) : undefined"
                        :title="canEditMask(item) ? '点击精修抠图边缘' : item.name"
                      >
                        <GarmentVisual
                          :image-url="pieceVisualUrl(item)"
                          :svg-type="item.svgType || 'tshirt'"
                          :color-hex="item.colorHex || '#DFD3C3'"
                          :alt="item.name"
                        />
                        <span
                          v-if="item.activeVisualSource === 'flatlay' && item.flatLayStudioUrl"
                          class="absolute top-1 left-1 px-1 py-0.5 rounded bg-black/80 text-white text-[9px] leading-none"
                        >
                          棚拍
                        </span>
                        <span
                          v-else-if="item.refinedManually"
                          class="absolute top-1 left-1 px-1 py-0.5 rounded bg-black/75 text-white text-[9px] leading-none"
                        >
                          精修
                        </span>
                        <div
                          v-if="canEditMask(item) && item.flatLayStatus !== 'running'"
                          class="absolute inset-0 bg-black/0 group-hover:bg-black/20 flex items-end justify-end p-1 opacity-0 group-hover:opacity-100 transition"
                        >
                          <span class="w-5 h-5 rounded-full bg-white/95 text-black flex items-center justify-center shadow-sm">
                            <AppIcon name="wand" :size="10" />
                          </span>
                        </div>
                        <div
                          v-if="item.flatLayStatus === 'running'"
                          class="absolute inset-0 bg-white/75 backdrop-blur-[1px] flex items-center justify-center"
                        >
                          <AppIcon name="loader" :size="15" class="animate-spin text-black" />
                        </div>
                      </div>

                      <div class="min-w-0 flex-1">
                        <div class="flex items-center gap-1.5 flex-wrap">
                          <span class="text-[10.5px] px-1.5 py-0.5 rounded bg-white border border-black/[0.08] text-[#666666]">
                            {{ item.slotLabel || '单品' }}
                          </span>
                          <span
                            v-if="item.subCategory"
                            class="text-[10.5px] px-1.5 py-0.5 rounded bg-[#F5F5F5] border border-black/[0.06] text-[#444444]"
                          >
                            {{ item.subCategory }}
                          </span>
                          <span
                            v-if="item.manuallyEdited"
                            class="text-[10px] px-1.5 py-0.5 rounded bg-black text-white font-medium"
                          >
                            已纠正
                          </span>
                          <span
                            v-if="item.matchedWardrobeName"
                            class="text-[10.5px] px-1.5 py-0.5 rounded bg-[#F0FDF4] text-[#15803D] font-medium"
                          >
                            衣橱已有 · {{ item.similarity || 85 }}%
                          </span>
                          <span v-else-if="detail.breakdownReady" class="text-[10.5px] px-1.5 py-0.5 rounded bg-white border border-black/[0.08] text-[#666666]">
                            衣橱缺失
                          </span>
                          <span v-if="item.brand" class="text-[11px] font-medium text-[#666666]">
                            {{ item.brand }}
                          </span>
                        </div>
                        <p class="text-[13.5px] font-medium text-black truncate mt-0.5">{{ item.name }}</p>
                        <div class="flex items-center gap-2 mt-1 text-[11.5px] text-[#666666] font-mono flex-wrap">
                          <span v-if="item.color" class="inline-flex items-center gap-1">
                            <span
                              class="w-2.5 h-2.5 rounded-full border border-black/15 inline-block"
                              :style="{ backgroundColor: item.colorHex || '#DFD3C3' }"
                            />
                            {{ item.color }}
                          </span>
                          <span v-if="item.matchedWardrobeName" class="text-[#15803D] font-sans truncate max-w-[160px]">
                            可复用「{{ item.matchedWardrobeName }}」
                          </span>
                          <span v-if="item.price != null" class="text-black font-semibold">¥{{ item.price }}</span>
                        </div>

                        <div class="flex items-center flex-wrap gap-3 pt-1.5 text-[11px] text-[#555555]">
                          <button
                            type="button"
                            @click="startEditPiece(item)"
                            class="inline-flex items-center gap-1 font-medium transition"
                            :class="editingPieceKey === item.key ? 'text-black underline underline-offset-4' : 'hover:text-black'"
                          >
                            <AppIcon name="edit" :size="11" />
                            {{ editingPieceKey === item.key ? '收起纠正' : '纠正名称/分类' }}
                          </button>
                          <button
                            v-if="canEditMask(item)"
                            type="button"
                            @click="openMaskEditor(item)"
                            class="inline-flex items-center gap-1 hover:text-black transition"
                          >
                            <AppIcon name="wand" :size="11" />
                            精修抠图
                          </button>
                          <button
                            v-if="(canEditMask(item) || item.cutoutDataUrl || item.cropDataUrl) && item.flatLayStatus !== 'done'"
                            type="button"
                            @click="reconstructFlatLay(item, detail)"
                            :disabled="item.flatLayStatus === 'running'"
                            class="inline-flex items-center gap-1 hover:text-black transition disabled:opacity-50"
                          >
                            <AppIcon
                              :name="item.flatLayStatus === 'running' ? 'loader' : 'sparkles'"
                              :size="11"
                              :class="item.flatLayStatus === 'running' ? 'animate-spin' : ''"
                            />
                            {{ item.flatLayStatus === 'running' ? '棚拍生成中…' : 'AI 棚拍平铺' }}
                          </button>
                          <template v-else-if="item.flatLayStudioUrl">
                            <span class="inline-flex items-center rounded-full bg-white border border-black/[0.08] p-0.5 text-[10px]">
                              <button
                                type="button"
                                @click="toggleVisualSource(item, 'flatlay')"
                                class="px-1.5 py-0.5 rounded-full transition"
                                :class="item.activeVisualSource === 'flatlay' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
                              >
                                棚拍图
                              </button>
                              <button
                                type="button"
                                @click="toggleVisualSource(item, 'cutout')"
                                class="px-1.5 py-0.5 rounded-full transition"
                                :class="item.activeVisualSource === 'cutout' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
                              >
                                原抠图
                              </button>
                            </span>
                            <button
                              type="button"
                              @click="reconstructFlatLay(item, detail)"
                              class="inline-flex items-center gap-1 hover:text-black transition"
                            >
                              <AppIcon name="refresh" :size="10" />
                              重绘棚拍
                            </button>
                          </template>
                        </div>
                      </div>

                      <div class="flex flex-col gap-1.5 shrink-0">
                        <button
                          v-if="item.savedToCloset"
                          type="button"
                          disabled
                          class="px-2.5 py-1 rounded-full bg-[#F0FDF4] border border-[#15803D]/20 text-[#15803D] text-[11px] font-medium"
                        >
                          已收入 ✓
                        </button>
                        <button
                          v-else
                          type="button"
                          @click="handleSavePiece(item)"
                          :disabled="addingClosetId === item.key"
                          class="px-2.5 py-1 rounded-full bg-black text-white text-[11px] font-medium hover:bg-black/85 transition disabled:opacity-50"
                        >
                          {{ addingClosetId === item.key ? '加入中…' : '+ 收入衣橱' }}
                        </button>
                        <button
                          type="button"
                          @click="expandedLinksId = expandedLinksId === item.key ? null : item.key"
                          class="px-2.5 py-1 rounded-full border border-black/15 bg-white hover:bg-[#F5F5F5] text-[11px] text-black transition"
                        >
                          {{ expandedLinksId === item.key ? '收起比价' : '搜外站同款' }}
                        </button>
                      </div>
                    </div>

                    <!-- Inline Piece Correction Editor -->
                    <div
                      v-if="editingPieceKey === item.key"
                      class="pt-2.5 border-t border-black/[0.08] bg-white rounded-xl p-3 space-y-2.5"
                    >
                      <div class="flex items-center justify-between gap-2">
                        <span class="text-[11.5px] font-semibold text-black">纠正识别属性（同步更新衣橱匹配、棚拍重建与复刻）</span>
                      </div>

                      <div class="grid grid-cols-1 sm:grid-cols-2 gap-2">
                        <div>
                          <label class="block text-[10.5px] text-[#666666] mb-1">单品名称</label>
                          <input
                            v-model="editDraft.name"
                            type="text"
                            placeholder="如：薄荷绿过膝袜、珍珠耳环"
                            class="w-full px-3 py-1.5 rounded-lg bg-[#F5F5F5] border border-black/[0.08] focus:bg-white focus:border-black outline-none text-[12px] text-black"
                          />
                        </div>
                        <div>
                          <label class="block text-[10.5px] text-[#666666] mb-1">颜色名称</label>
                          <input
                            v-model="editDraft.color"
                            type="text"
                            placeholder="如：薄荷绿、炭黑、银色"
                            class="w-full px-3 py-1.5 rounded-lg bg-[#F5F5F5] border border-black/[0.08] focus:bg-white focus:border-black outline-none text-[12px] text-black"
                          />
                        </div>
                      </div>

                      <div class="space-y-1.5">
                        <label class="block text-[10.5px] text-[#666666]">主分类</label>
                        <div class="flex flex-wrap gap-1.5">
                          <button
                            v-for="cat in CATEGORY_OPTIONS"
                            :key="cat.key"
                            type="button"
                            @click="selectEditCategory(cat.key)"
                            class="px-2.5 py-1 rounded-full text-[11px] font-medium border transition"
                            :class="
                              editDraft.category === cat.key
                                ? 'bg-black text-white border-black'
                                : 'bg-[#FAFAFA] text-[#555555] border-black/[0.08] hover:border-black/30'
                            "
                          >
                            {{ cat.label }}
                          </button>
                        </div>
                      </div>

                      <div v-if="SUB_CATEGORY_PRESETS[editDraft.category]?.length" class="space-y-1.5">
                        <label class="block text-[10.5px] text-[#666666]">二级细分（点击选择，提升 AI 棚拍与同款匹配准确度）</label>
                        <div class="flex flex-wrap gap-1.5">
                          <button
                            v-for="sub in SUB_CATEGORY_PRESETS[editDraft.category]"
                            :key="sub"
                            type="button"
                            @click="editDraft.subCategory = editDraft.subCategory === sub ? '' : sub"
                            class="px-2.5 py-0.5 rounded-full text-[11px] border transition"
                            :class="
                              editDraft.subCategory === sub
                                ? 'bg-black text-white border-black font-medium'
                                : 'bg-white text-[#555555] border-black/[0.08] hover:border-black/30'
                            "
                          >
                            {{ sub }}
                          </button>
                        </div>
                        <input
                          v-model="editDraft.subCategory"
                          type="text"
                          placeholder="或输入自定义细分（如：蕾丝过膝袜、蝴蝶结发卡）"
                          class="w-full px-3 py-1.5 rounded-lg bg-[#F5F5F5] border border-black/[0.08] focus:bg-white focus:border-black outline-none text-[11.5px] text-black"
                        />
                      </div>

                      <div class="space-y-1.5">
                        <label class="block text-[10.5px] text-[#666666]">快速选色</label>
                        <div class="flex flex-wrap items-center gap-1.5">
                          <button
                            v-for="sw in COLOR_SWATCHES"
                            :key="sw.name"
                            type="button"
                            @click="
                              editDraft.color = sw.name;
                              editDraft.colorHex = sw.hex;
                            "
                            class="w-5 h-5 rounded-full border transition"
                            :style="{ backgroundColor: sw.hex }"
                            :class="editDraft.color === sw.name ? 'border-black scale-110 ring-2 ring-black/20' : 'border-black/15'"
                            :title="sw.name"
                          />
                        </div>
                      </div>

                      <div class="flex items-center justify-end gap-2 pt-1">
                        <button
                          type="button"
                          @click="editingPieceKey = null"
                          class="px-3 py-1.5 rounded-full border border-black/15 text-[11.5px] text-[#555555] hover:text-black transition"
                        >
                          取消
                        </button>
                        <button
                          type="button"
                          @click="applyPieceCorrection(item)"
                          class="px-3.5 py-1.5 rounded-full bg-black text-white text-[11.5px] font-medium hover:bg-black/85 transition"
                        >
                          应用纠正
                        </button>
                      </div>
                    </div>

                    <div v-if="expandedLinksId === item.key" class="pt-2 border-t border-black/[0.06]">
                      <ExternalShopLinks
                        :search-query="`${item.color || ''} ${item.name}`"
                        :links="item.externalLinks"
                        :source-file="sourceFile"
                        :bbox="item.bbox"
                        :cutout-file="item.activeVisualSource === 'cutout' ? item.cutoutFile : null"
                        :cutout-url="item.activeVisualSource === 'flatlay' ? item.flatLayStudioUrl : null"
                        :budget-limit="item.price ? Number(item.price) + 80 : null"
                        :item-name="item.name"
                        compact
                      />
                    </div>
                  </div>
                </div>
              </div>

              <!-- Lazy Cutout + Breakdown Trigger Card (Zero Token Cost Until Clicked) -->
              <div v-else class="pt-2 border-t border-black/[0.06]">
                <div class="rounded-2xl bg-[#FAFAFA] border border-black/[0.08] p-4 space-y-3">
                  <div class="flex flex-wrap items-center justify-between gap-3">
                    <div class="min-w-0 flex-1">
                      <h3 class="text-[13.5px] font-semibold text-black">想抠出这套单品收入衣橱或搜同款？</h3>
                      <p class="text-[11.5px] text-[#666666] mt-0.5">本地 SegFormer 零成本抠出透明单品图，同步比对你的个人衣橱与 5 平台平替</p>
                    </div>
                    <div class="flex items-center flex-wrap gap-2 shrink-0">
                      <button
                        type="button"
                        @click="triggerBreakdown(false)"
                        :disabled="breakingDown"
                        class="px-4 py-2 rounded-full bg-black hover:bg-black/85 text-white text-[12px] font-medium inline-flex items-center gap-1.5 transition disabled:opacity-55"
                      >
                        <AppIcon v-if="breakingDown" name="loader" :size="13" class="animate-spin" />
                        <AppIcon v-else name="scissors" :size="13" />
                        {{ breakingDown ? '抠图拆解中…' : 'AI 抠图拆解同款' }}
                      </button>
                      <button
                        type="button"
                        @click="handoffToVisionStudio"
                        :disabled="handingOffStudio || breakingDown"
                        class="px-3.5 py-2 rounded-full border border-black/15 bg-white hover:bg-[#F5F5F5] text-black text-[12px] font-medium inline-flex items-center gap-1 transition disabled:opacity-50"
                      >
                        <AppIcon name="scan" :size="12" />
                        送入 AI 识别工作台 ↗
                      </button>
                    </div>
                  </div>

                  <AltaProgressBar
                    v-if="progressActive"
                    :progress="progressPercent"
                    :label="progressLabel"
                    :elapsed-sec="progressElapsed"
                    variant="inline"
                  />

                  <div class="flex items-center justify-between pt-1 border-t border-black/[0.05]">
                    <button
                      type="button"
                      @click="showDirectSearch = !showDirectSearch"
                      class="text-[11.5px] text-[#666666] hover:text-black underline underline-offset-4"
                    >
                      {{ showDirectSearch ? '收起关键词直搜' : '不想等待？直接按标题全网搜同款 ↗' }}
                    </button>
                  </div>

                  <ExternalShopLinks
                    v-if="showDirectSearch"
                    :search-query="detail.title"
                    :item-name="detail.title"
                    compact
                  />
                </div>
              </div>

              <!-- Real Persisted Comments Section -->
              <div class="space-y-3 pt-2 border-t border-black/[0.06]">
                <div class="flex items-center justify-between">
                  <h3 class="text-[13.5px] font-semibold text-black">
                    真实评价与尺码问答（<span class="font-mono">{{ detail.comments.length }}</span>）
                  </h3>
                  <a
                    :href="detail.xhsMoreUrl"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="text-[11.5px] text-[#FF2442] hover:underline inline-flex items-center gap-1"
                  >
                    去小红书看更多实拍
                    <AppIcon name="external-link" :size="11" />
                  </a>
                </div>

                <!-- Comment Input -->
                <div class="flex items-center gap-2">
                  <input
                    v-model="commentInput"
                    @keydown.enter="submitComment"
                    type="text"
                    maxlength="300"
                    placeholder="问问姐妹上身尺码、材质或显瘦效果…"
                    class="flex-1 px-3.5 py-2 rounded-full bg-[#F5F5F5] border border-black/[0.08] focus:bg-white focus:border-black outline-none text-[12.5px] text-black"
                  />
                  <button
                    type="button"
                    @click="submitComment"
                    :disabled="!commentInput.trim() || submittingComment"
                    class="px-4 py-2 rounded-full bg-black text-white text-[12px] font-medium disabled:bg-black/20 transition"
                  >
                    {{ submittingComment ? '发送中' : '发送' }}
                  </button>
                </div>

                <div v-if="detail.comments.length" class="space-y-2">
                  <div
                    v-for="c in detail.comments"
                    :key="c.id"
                    class="px-3.5 py-2.5 rounded-2xl bg-[#FAFAFA] border border-black/[0.05] flex items-start justify-between gap-2"
                  >
                    <div class="min-w-0">
                      <div class="flex items-center gap-2 text-[11.5px]">
                        <span class="font-semibold text-black">{{ c.authorName }}</span>
                        <span class="font-mono text-[#888888]">{{ c.createdAt }}</span>
                      </div>
                      <p class="text-[12.5px] text-[#333333] mt-0.5 break-words">{{ c.content }}</p>
                    </div>
                    <button
                      v-if="c.canDelete"
                      type="button"
                      @click="handleDeleteComment(c.id)"
                      title="删除评论"
                      class="text-[11px] text-[#888888] hover:text-red-600 shrink-0"
                    >
                      删除
                    </button>
                  </div>
                </div>
                <p v-else class="text-[12px] text-[#888888]">还没有评论，发一句聊聊尺码感受吧～</p>
              </div>

              <!-- Related Posts -->
              <div v-if="detail.relatedPosts?.length" class="space-y-2.5 pt-2 border-t border-black/[0.06]">
                <h3 class="text-[13px] font-semibold text-black">相近身高与场景参考</h3>
                <div class="grid grid-cols-4 gap-2">
                  <button
                    v-for="rp in detail.relatedPosts"
                    :key="rp.id"
                    type="button"
                    @click="emit('open-post', rp.id)"
                    class="group text-left space-y-1"
                  >
                    <div class="aspect-[3/4] rounded-xl overflow-hidden bg-[#F5F5F5] border border-black/[0.05]">
                      <CommunityFlatLayCover
                        v-if="rp.sourceType === 'flatlay'"
                        :cover-image-url="rp.coverImageUrl"
                        :worn-items="rp.wornItems"
                      />
                      <img
                        v-else
                        :src="rp.coverImageUrl"
                        :alt="rp.title"
                        class="w-full h-full object-cover object-top group-hover:scale-105 transition duration-300"
                      />
                    </div>
                    <p class="text-[11px] text-black truncate">
                      {{ rp.authorName }}{{ rp.heightCm ? ` · ${rp.heightCm}cm` : '' }}
                    </p>
                  </button>
                </div>
              </div>
            </div>

            <!-- Sticky Bottom Action Bar -->
            <div class="px-4 sm:px-5 py-3 border-t border-black/[0.06] bg-white flex flex-wrap items-center justify-between gap-2.5 shrink-0">
              <div class="flex items-center gap-2">
                <button
                  type="button"
                  @click="handleToggleLike"
                  class="px-3.5 py-2 rounded-full border text-[12.5px] font-medium flex items-center gap-1.5 transition"
                  :class="detail.liked ? 'bg-[#FFF0F3] border-[#FF2442]/30 text-[#FF2442]' : 'bg-white border-black/15 text-black hover:bg-[#F5F5F5]'"
                >
                  <AppIcon name="heart" :size="15" :fill="detail.liked ? '#FF2442' : 'none'" />
                  <span class="font-mono">{{ detail.likesCount }}</span>
                </button>
                <span class="text-[11.5px] font-mono text-[#666666] hidden lg:inline">
                  {{ detail.restylesCount }} 人已复刻
                </span>
              </div>

              <div class="flex items-center gap-2 flex-1 sm:flex-none justify-end">
                <button
                  type="button"
                  @click="restyleWithMyCloset"
                  :disabled="restyling || remixing"
                  class="px-4 py-2.5 rounded-full bg-white hover:bg-[#F5F5F5] border border-black/20 hover:border-black text-black text-[12.5px] font-medium flex items-center justify-center gap-1.5 transition disabled:opacity-55"
                >
                  <AppIcon v-if="restyling" name="loader" :size="13" class="animate-spin" />
                  <AppIcon v-else name="sparkles" :size="13" />
                  {{ restyling ? '匹配中…' : '用我的衣橱复刻' }}
                </button>
                <button
                  type="button"
                  @click="remixCutoutsToLookbook"
                  :disabled="remixing || breakingDown || restyling"
                  class="px-4 sm:px-5 py-2.5 rounded-full bg-black hover:bg-black/85 text-white text-[12.5px] font-medium flex items-center justify-center gap-1.5 transition disabled:opacity-55"
                >
                  <AppIcon v-if="remixing || breakingDown" name="loader" :size="13" class="animate-spin" />
                  <AppIcon v-else name="layers" :size="13" />
                  {{ remixing ? '送入画板中…' : breakingDown ? '抠图准备中…' : '抠图进画板试穿' }}
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </transition>

  <CutoutMaskEditorModal
    :open="maskEditor.open"
    :title="maskEditor.title"
    :original-url="maskEditor.originalUrl"
    :cutout-url="maskEditor.cutoutUrl"
    @close="maskEditor.open = false"
    @apply="handleApplyMask"
  />

  <ImageLightboxModal
    :open="photoLightboxOpen"
    :images="photoLightboxImages"
    @close="photoLightboxOpen = false"
  />
</template>

<style scoped>
.cutout-checker {
  background-color: #ffffff;
  background-image: repeating-conic-gradient(#f3f3f3 0% 25%, #ffffff 0% 50%);
  background-size: 12px 12px;
}
</style>
