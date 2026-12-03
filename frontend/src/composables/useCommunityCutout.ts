import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { communityApi, visionApi } from '@/api/modules';
import { useAiJobsStore } from '@/stores/aiJobs';
import { useToastStore } from '@/stores/toast';
import { useWardrobeStore } from '@/stores/wardrobe';
import { useSimulatedProgress } from '@/composables/useSimulatedProgress';
import { SEASON_OPTIONS, inferSlotLabel, resolveItemSubType } from '@/utils/constants';
import { cropImageRegion } from '@/utils/crop';
import { tryBrowserCutout } from '@/utils/cutout';
import { fetchSameOriginImageAsJpegFile } from '@/utils/outfitImageHandoff';
import {
  disposeParsedClothesMap,
  extractDiscoveredGarment,
  extractGarmentBySemanticMask,
  parseClothesSemanticMap,
  planGarmentsFromSemanticMap,
  type DiscoveredGarmentResult,
  type ParsedClothesMap,
} from '@/utils/segformer';
import type {
  AiAsyncJob,
  BoundingBox,
  CommunityPostDetail,
  CommunityWornItem,
  FlatLayReconstructResult,
  WardrobeItem,
} from '@/types';

export interface CommunityEnrichedPiece extends CommunityWornItem {
  key: string;
  cropFile: File | null;
  cropDataUrl: string | null;
  cutoutFile: File | null;
  cutoutDataUrl: string | null;
  cutoutStatus: 'none' | 'running' | 'done' | 'failed';
  cutoutEngine: 'segformer' | 'general' | 'manual' | 'ai_flatlay' | 'none';
  flatLayStatus: 'idle' | 'running' | 'done' | 'failed';
  flatLayJobId: number | null;
  flatLayStudioUrl: string | null;
  flatLayWhiteBgUrl: string | null;
  activeVisualSource: 'cutout' | 'flatlay';
  savedToCloset: boolean;
  refinedManually: boolean;
  manuallyEdited: boolean;
  flatLayRevision: number;
}

interface PostCutoutCache {
  sourceFile: File | null;
  pieces: CommunityEnrichedPiece[];
  notice: string;
  breakdownReady: boolean;
}

const MAX_CACHED_POSTS = 10;
const postCache = new Map<number, PostCutoutCache>();

function getCachedPost(postId: number): PostCutoutCache | undefined {
  const hit = postCache.get(postId);
  if (hit) {
    postCache.delete(postId);
    postCache.set(postId, hit);
  }
  return hit;
}

function setCachedPost(postId: number, entry: PostCutoutCache) {
  if (postCache.has(postId)) {
    postCache.delete(postId);
  }
  postCache.set(postId, entry);
  while (postCache.size > MAX_CACHED_POSTS) {
    const oldestKey = postCache.keys().next().value;
    if (oldestKey !== undefined) {
      postCache.delete(oldestKey);
    } else {
      break;
    }
  }
}

/**
 * Re-exported WebP-safe same-origin JPEG cover fetcher for community modal & workbench handoff.
 */
export const fetchCoverImageAsJpegFile = fetchSameOriginImageAsJpegFile;

function bboxIoU(a?: BoundingBox | null, b?: BoundingBox | null): number {
  if (!a || !b) return 0;
  const x0 = Math.max(a.x, b.x);
  const y0 = Math.max(a.y, b.y);
  const x1 = Math.min(a.x + a.w, b.x + b.w);
  const y1 = Math.min(a.y + a.h, b.y + b.h);
  const inter = Math.max(0, x1 - x0) * Math.max(0, y1 - y0);
  if (inter <= 0) return 0;
  const union = a.w * a.h + b.w * b.h - inter;
  return union > 0 ? inter / union : 0;
}

function categoriesCompatible(segCat: string, itemCat: string): boolean {
  if (segCat === itemCat) return true;
  if ((segCat === 'top' || segCat === 'outerwear') && (itemCat === 'top' || itemCat === 'outerwear')) {
    return true;
  }
  if (segCat === 'dress' && (itemCat === 'top' || itemCat === 'bottom')) {
    return true;
  }
  if ((segCat === 'bag' || segCat === 'accessory') && (itemCat === 'bag' || itemCat === 'accessory')) {
    return true;
  }
  return false;
}

function slotLabelForCategory(cat: string): string {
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
    case 'accessory':
      return '配饰';
    default:
      return '单品';
  }
}

function inferSeasons(category: string, name: string): string[] {
  if (/大衣|羽绒|棉服|毛呢|靴|围巾/.test(name)) return ['秋', '冬'];
  if (/短裙|百褶|连衣裙|吊带|短袖|T恤|短裤|凉鞋/i.test(name)) return ['春', '夏'];
  if (category === 'bag' || category === 'accessory') return [...SEASON_OPTIONS];
  return ['春', '秋'];
}

function colorFamilyForMatch(color?: string): string | null {
  const c = (color || '').toLowerCase();
  if (!c) return null;
  if (/黑|炭黑|墨黑/.test(c)) return 'black';
  if (/白|米白|纯白|奶白|象牙/.test(c)) return 'white';
  if (/灰|银/.test(c)) return 'gray';
  if (/薄荷|绿|青|牛油果|橄榄|军绿/.test(c)) return 'green';
  if (/蓝|牛仔|藏蓝|雾霾蓝|天蓝|湖蓝/.test(c)) return 'blue';
  if (/粉|藕粉|玫|桃/.test(c)) return 'pink';
  if (/红|酒红|砖红|枣红|橘|橙/.test(c)) return 'red';
  if (/黄|鹅黄|奶黄|金/.test(c)) return 'yellow';
  if (/紫|香芋|薰衣草/.test(c)) return 'purple';
  if (/棕|咖|焦糖|卡其|燕麦|驼|大地|杏/.test(c)) return 'brown';
  return null;
}

function colorBonusForMatch(colorA?: string, colorB?: string): number {
  const a = (colorA || '').trim();
  const b = (colorB || '').trim();
  if (!a || !b) return 0;
  if (a === b || a.includes(b) || b.includes(a)) return 14;
  const famA = colorFamilyForMatch(a);
  const famB = colorFamilyForMatch(b);
  if (famA && famA === famB) return 9;
  const distinct = new Set(['green', 'blue', 'pink', 'red', 'purple', 'yellow', 'black']);
  if (famA && famB && famA !== famB && distinct.has(famA) && distinct.has(famB)) return -10;
  return 0;
}

function hasSharedTwoChar(a?: string, b?: string): boolean {
  const ca = (a || '').replace(/\s+/g, '');
  const cb = (b || '').replace(/\s+/g, '');
  for (let i = 0; i <= ca.length - 2; i++) {
    if (cb.includes(ca.slice(i, i + 2))) return true;
  }
  return false;
}

function matchLocalWardrobe(
  wardrobe: WardrobeItem[],
  category: string,
  color: string,
  svgType: string,
  name = '',
  subCategory = ''
): { id: number; name: string; similarity: number } | null {
  let best: WardrobeItem | null = null;
  let bestScore = 0;
  const pieceSubType = resolveItemSubType(category, name, subCategory);
  for (const w of wardrobe) {
    if (w.category !== category) continue;
    const itemSubType = resolveItemSubType(w.category, w.name, w.subCategory);
    if (pieceSubType && itemSubType && pieceSubType !== itemSubType) continue;

    let score = 60;
    if (category === 'accessory') {
      if (pieceSubType && pieceSubType === itemSubType) score += 24;
      else if (hasSharedTwoChar(name, w.name)) score += 18;
    } else {
      if (w.svgType && svgType && w.svgType === svgType) score += 24;
      else if (pieceSubType && pieceSubType === itemSubType) score += 18;
    }
    score += colorBonusForMatch(color, w.color);
    score = Math.max(0, Math.min(98, score));
    if (score >= 82 && score > bestScore) {
      bestScore = score;
      best = w;
    }
  }
  return best ? { id: best.id, name: best.name, similarity: bestScore } : null;
}

function makePieceKey(raw: Partial<CommunityWornItem>, idx: number): string {
  const base = raw.id || `${raw.category || 'item'}-${idx}`;
  return String(base);
}

function createPlainPiece(raw: CommunityWornItem, idx: number): CommunityEnrichedPiece {
  return {
    ...raw,
    key: makePieceKey(raw, idx),
    cropFile: null,
    cropDataUrl: null,
    cutoutFile: null,
    cutoutDataUrl: null,
    cutoutStatus: raw.imageUrl && !raw.imageUrl.startsWith('svg://') ? 'done' : 'none',
    cutoutEngine: raw.imageUrl && !raw.imageUrl.startsWith('svg://') ? 'general' : 'none',
    flatLayStatus: 'idle',
    flatLayJobId: null,
    flatLayStudioUrl: null,
    flatLayWhiteBgUrl: null,
    activeVisualSource: 'cutout',
    savedToCloset: false,
    refinedManually: false,
    manuallyEdited: false,
    flatLayRevision: 0,
  };
}

function isUsefulHeuristicColor(color?: string): boolean {
  if (!color) return false;
  return !['米白', '燕麦', '炭黑'].includes(color);
}

export function useCommunityCutout() {
  const router = useRouter();
  const wardrobeStore = useWardrobeStore();
  const aiJobsStore = useAiJobsStore();
  const toast = useToastStore();

  const currentPostId = ref<number | null>(null);
  const sourceFile = ref<File | null>(null);
  const pieces = ref<CommunityEnrichedPiece[]>([]);
  const processing = ref(false);
  const breakdownNotice = ref('');
  const addingClosetKey = ref<string | null>(null);
  const batchSavingCloset = ref(false);

  let activeRunId = 0;

  const cutoutProgress = useSimulatedProgress(
    [
      { at: 0, label: '读取实拍原图并启动本地 SegFormer 分割…' },
      { at: 30, label: '正在分离上衣、裙裤与鞋包轮廓…' },
      { at: 62, label: '正在比对个人衣橱与 5 平台同款…' },
      { at: 85, label: '正在生成高清透明单品抠图…' },
    ],
    8500
  );

  const flatLayApiReady = computed(() => {
    const cfg = wardrobeStore.aiConfig;
    const vtonOk = Boolean(cfg.vtonEnabled && (cfg.hasVtonApiKey || cfg.vtonKeyReusesMain));
    const imgOk = Boolean(
      cfg.imageReady ?? (cfg.enabled && !cfg.imageUnsupportedOnMain && (cfg.hasImageApiKey || cfg.hasApiKey))
    );
    return vtonOk || imgOk;
  });

  const cutoutCount = computed(
    () => pieces.value.filter((p) => Boolean(p.cutoutDataUrl || p.flatLayStudioUrl)).length
  );

  function saveCurrentToCache(detail?: CommunityPostDetail | null) {
    const pid = currentPostId.value;
    if (!pid) return;
    setCachedPost(pid, {
      sourceFile: sourceFile.value,
      pieces: [...pieces.value],
      notice: breakdownNotice.value,
      breakdownReady: Boolean(detail?.breakdownReady || pieces.value.length > 0),
    });
  }

  function flatLayClientRefKey(pid: number, p: CommunityEnrichedPiece): string {
    return p.flatLayRevision > 0 ? `community:${pid}:${p.key}:r${p.flatLayRevision}` : `community:${pid}:${p.key}`;
  }

  function applyFlatLayJobToList(
    list: CommunityEnrichedPiece[],
    pid: number,
    job: AiAsyncJob<FlatLayReconstructResult>
  ): boolean {
    const match = list.find(
      (p) =>
        (job.clientRefKey && job.clientRefKey === flatLayClientRefKey(pid, p)) ||
        (p.flatLayJobId != null && p.flatLayJobId === job.id)
    );
    if (!match) return false;
    if (job.status === 'SUCCEEDED' && job.result?.studioImageUrl) {
      match.flatLayJobId = job.id;
      match.flatLayStudioUrl = job.result.studioImageUrl;
      match.flatLayWhiteBgUrl = job.result.whiteBgImageUrl || job.result.studioImageUrl;
      match.flatLayStatus = 'done';
      match.activeVisualSource = 'flatlay';
      match.cutoutEngine = 'ai_flatlay';
      match.cutoutStatus = 'done';
      return true;
    }
    if (job.status === 'FAILED') {
      match.flatLayJobId = job.id;
      match.flatLayStatus = 'failed';
      return true;
    }
    if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
      match.flatLayJobId = job.id;
      match.flatLayStatus = 'running';
      return true;
    }
    return false;
  }

  function reconcileJobsWithAllState() {
    for (const rawJob of aiJobsStore.jobs) {
      if (rawJob.jobType !== 'FLATLAY_RECONSTRUCT') continue;
      const job = rawJob as AiAsyncJob<FlatLayReconstructResult>;
      if (currentPostId.value != null) {
        applyFlatLayJobToList(pieces.value, currentPostId.value, job);
      }
      for (const [pid, cached] of postCache.entries()) {
        if (pid === currentPostId.value) continue;
        applyFlatLayJobToList(cached.pieces, pid, job);
      }
    }
  }

  watch(
    () => aiJobsStore.jobs,
    () => {
      reconcileJobsWithAllState();
    },
    { deep: true }
  );

  function resetForPost(postId: number | null) {
    activeRunId += 1;
    cutoutProgress.fail();
    processing.value = false;
    addingClosetKey.value = null;
    batchSavingCloset.value = false;
    currentPostId.value = postId;
    sourceFile.value = null;
    pieces.value = [];
    breakdownNotice.value = '';
  }

  function hydrateFromDetail(detail: CommunityPostDetail) {
    currentPostId.value = detail.id;
    const cached = getCachedPost(detail.id);
    if (cached && cached.pieces.length > 0) {
      sourceFile.value = cached.sourceFile;
      pieces.value = [...cached.pieces];
      breakdownNotice.value = cached.notice;
      reconcileJobsWithAllState();
      return;
    }
    pieces.value = (detail.wornItems || []).map((item, idx) => createPlainPiece(item, idx));
    reconcileJobsWithAllState();
  }

  function scorePair(seg: DiscoveredGarmentResult, item: CommunityWornItem): number {
    const hay = `${item.name || ''} ${item.slotLabel || ''} ${item.subCategory || ''}`;
    // Hard prevent pants/stocking masks from colliding onto skirts, and vice versa
    if (seg.spec.id === 'pants' && /裙/.test(hay)) return -1;
    if (seg.spec.id === 'skirt' && /裤|丝袜|过膝袜|袜/.test(hay)) return -1;
    if (seg.spec.id === 'pants' && /丝袜|过膝袜|袜/.test(hay) && item.category === 'accessory') return 1.8;

    const compat = categoriesCompatible(seg.category, item.category || '');
    if (!compat && bboxIoU(seg.bbox, item.bbox) <= 0.25) return -1;

    let score = compat ? 1.0 : 0.0;
    score += bboxIoU(seg.bbox, item.bbox) * 2.5;

    if (seg.spec.id === 'skirt' && /裙/.test(hay)) score += 0.9;
    if (seg.spec.id === 'pants' && /裤/.test(hay)) score += 0.9;
    if (seg.spec.id === 'shoes' && /鞋|靴|高跟|乐福/.test(hay)) score += 0.8;
    if (seg.spec.id === 'bag' && /包|托特|腋下/.test(hay)) score += 0.8;
    if (seg.spec.id === 'upper' && /外套|西装|风衣|大衣|开衫|衬衫|上衣|针织|T恤/i.test(hay)) {
      score += 0.6;
    }
    if (seg.spec.id === 'dress' && /连衣裙|吊带裙|包臀裙/.test(hay)) score += 0.9;
    return score;
  }

  async function runCutoutAndBreakdown(
    detail: CommunityPostDetail,
    opts?: { forceBreakdown?: boolean; cutoutOnly?: boolean }
  ) {
    if (!detail || processing.value) return;
    const runId = ++activeRunId;
    currentPostId.value = detail.id;
    processing.value = true;
    breakdownNotice.value = '';
    cutoutProgress.start();

    let parsed: ParsedClothesMap | null = null;
    try {
      const file =
        sourceFile.value ?? (await fetchCoverImageAsJpegFile(detail.coverImageUrl, `inspo-${detail.id}`));
      if (runId !== activeRunId) return;
      sourceFile.value = file;

      // Flat-lay studio collages already carry clean garment visuals; use breakdown cleanly without human parsing
      if (detail.sourceType === 'flatlay') {
        const shouldBreakdown =
          Boolean(opts?.forceBreakdown) || !detail.wornItems || detail.wornItems.length === 0;
        if (shouldBreakdown && !opts?.cutoutOnly) {
          const bd = await communityApi.breakdown(detail.id, { force: Boolean(opts?.forceBreakdown) });
          if (runId !== activeRunId) return;
          detail.wornItems = bd.wornItems || [];
          detail.breakdownReady = detail.wornItems.length > 0;
          breakdownNotice.value = bd.notice || '';
        }
        pieces.value = (detail.wornItems || []).map((item, idx) => createPlainPiece(item, idx));
        saveCurrentToCache(detail);
        await cutoutProgress.finish();
        toast.show(
          pieces.value.length ? `已载入 ${pieces.value.length} 件平铺单品` : '暂未识别出清晰单品'
        );
        return;
      }

      const needBreakdown =
        Boolean(opts?.forceBreakdown) ||
        !opts?.cutoutOnly ||
        !detail.wornItems ||
        detail.wornItems.length === 0;

      const breakdownPromise = needBreakdown
        ? communityApi
            .breakdown(detail.id, { force: Boolean(opts?.forceBreakdown) })
            .catch(() => null)
        : Promise.resolve({
            postId: detail.id,
            wornItems: detail.wornItems || [],
            usedRealLlm: true,
            cached: true,
            notice: '',
          });

      const segTask = (async () => {
        try {
          parsed = await parseClothesSemanticMap(file, 60000);
          if (runId !== activeRunId) return [] as DiscoveredGarmentResult[];
          const specs = planGarmentsFromSemanticMap(parsed);
          const extractedList: DiscoveredGarmentResult[] = [];
          for (const spec of specs) {
            if (runId !== activeRunId) break;
            const res = await extractDiscoveredGarment(parsed, spec, `inspo-${detail.id}`);
            if (res) extractedList.push(res);
          }
          return extractedList;
        } catch {
          return [] as DiscoveredGarmentResult[];
        }
      })();

      const [segResults, bdRes] = await Promise.all([segTask, breakdownPromise]);
      if (runId !== activeRunId) return;

      const backendItems: CommunityWornItem[] = bdRes?.wornItems ? [...bdRes.wornItems] : [...(detail.wornItems || [])];
      const usedRealLlmBreakdown = Boolean(bdRes?.usedRealLlm);

      const usedSegIndices = new Set<number>();
      const fused: CommunityEnrichedPiece[] = [];

      // First pass: greedy optimal pairing between SegFormer extracted cutouts and backend WornItems
      const candidatePairs: Array<{ bIdx: number; sIdx: number; score: number }> = [];
      for (let bIdx = 0; bIdx < backendItems.length; bIdx++) {
        for (let sIdx = 0; sIdx < segResults.length; sIdx++) {
          const score = scorePair(segResults[sIdx], backendItems[bIdx]);
          if (score > 0.5) {
            candidatePairs.push({ bIdx, sIdx, score });
          }
        }
      }
      candidatePairs.sort((a, b) => b.score - a.score);

      const matchedSegByBackend = new Map<number, DiscoveredGarmentResult>();
      const matchedBackendIndices = new Set<number>();
      for (const pair of candidatePairs) {
        if (matchedBackendIndices.has(pair.bIdx) || usedSegIndices.has(pair.sIdx)) continue;
        matchedBackendIndices.add(pair.bIdx);
        usedSegIndices.add(pair.sIdx);
        matchedSegByBackend.set(pair.bIdx, segResults[pair.sIdx]);
      }

      // Build fused items preserving backend semantic metadata + real SegFormer cutouts
      for (let bIdx = 0; bIdx < backendItems.length; bIdx++) {
        const raw = backendItems[bIdx];
        const seg = matchedSegByBackend.get(bIdx);
        const piece = createPlainPiece(raw, bIdx);

        if (seg) {
          piece.cropFile = seg.cropFile;
          piece.cropDataUrl = seg.cropDataUrl;
          piece.cutoutFile = seg.cutoutFile;
          piece.cutoutDataUrl = seg.cutoutDataUrl;
          piece.bbox = seg.bbox;
          piece.cutoutStatus = 'done';
          piece.cutoutEngine = 'segformer';
          if (!usedRealLlmBreakdown || !isUsefulHeuristicColor(piece.color)) {
            piece.color = seg.color;
            piece.colorHex = seg.colorHex;
          }
          if (!piece.svgType) piece.svgType = seg.svgType;
        } else if (raw.bbox && parsed) {
          // Try targeted semantic extraction using VLM bbox, then browser cutout fallback
          try {
            const semRes = await extractGarmentBySemanticMask(parsed, {
              category: raw.category || 'top',
              name: raw.name || '',
              bbox: raw.bbox,
              filePrefix: `inspo-${detail.id}-${piece.key}`,
            });
            if (runId !== activeRunId) return;
            if (semRes) {
              piece.cropFile = semRes.cropFile;
              piece.cropDataUrl = semRes.cropDataUrl;
              piece.cutoutFile = semRes.cutoutFile;
              piece.cutoutDataUrl = semRes.cutoutDataUrl;
              piece.bbox = semRes.bbox;
              piece.cutoutStatus = 'done';
              piece.cutoutEngine = 'segformer';
            } else {
              const crop = await cropImageRegion(file, raw.bbox, { name: `crop-${piece.key}` });
              piece.cropFile = crop.file;
              piece.cropDataUrl = crop.dataUrl;
              const gen = await tryBrowserCutout(crop.file, 15000);
              if (runId !== activeRunId) return;
              if (gen.cutoutFile && gen.cutoutDataUrl) {
                piece.cutoutFile = gen.cutoutFile;
                piece.cutoutDataUrl = gen.cutoutDataUrl;
                piece.cutoutStatus = 'done';
                piece.cutoutEngine = 'general';
              }
            }
          } catch {
            // Keep clean placeholder fallback when pixel extraction yields empty
          }
        } else if (raw.bbox) {
          try {
            const crop = await cropImageRegion(file, raw.bbox, { name: `crop-${piece.key}` });
            piece.cropFile = crop.file;
            piece.cropDataUrl = crop.dataUrl;
            const gen = await tryBrowserCutout(crop.file, 15000);
            if (runId !== activeRunId) return;
            if (gen.cutoutFile && gen.cutoutDataUrl) {
              piece.cutoutFile = gen.cutoutFile;
              piece.cutoutDataUrl = gen.cutoutDataUrl;
              piece.cutoutStatus = 'done';
              piece.cutoutEngine = 'general';
            }
          } catch {
            // Keep placeholder fallback
          }
        }

        fused.push(piece);
      }

      // Append unmatched SegFormer garments detected visually in the pixels
      for (let sIdx = 0; sIdx < segResults.length; sIdx++) {
        if (usedSegIndices.has(sIdx)) continue;
        const seg = segResults[sIdx];
        const match = matchLocalWardrobe(
          wardrobeStore.items,
          seg.category,
          seg.color,
          seg.svgType,
          seg.name
        );
        const key = `seg-${seg.spec.id}-${sIdx}`;
        fused.push({
          id: key,
          key,
          slotLabel: slotLabelForCategory(seg.category),
          name: seg.name,
          category: seg.category,
          color: seg.color,
          colorHex: seg.colorHex,
          svgType: seg.svgType,
          bbox: seg.bbox,
          matchedWardrobeItemId: match?.id ?? null,
          matchedWardrobeName: match?.name ?? null,
          similarity: match?.similarity ?? undefined,
          cropFile: seg.cropFile,
          cropDataUrl: seg.cropDataUrl,
          cutoutFile: seg.cutoutFile,
          cutoutDataUrl: seg.cutoutDataUrl,
          cutoutStatus: 'done',
          cutoutEngine: 'segformer',
          flatLayStatus: 'idle',
          flatLayJobId: null,
          flatLayStudioUrl: null,
          flatLayWhiteBgUrl: null,
          activeVisualSource: 'cutout',
          savedToCloset: false,
          refinedManually: false,
          manuallyEdited: false,
          flatLayRevision: 0,
        });
      }

      if (runId !== activeRunId) return;

      pieces.value = fused;
      detail.wornItems = fused.map(({
        id, slotLabel, name, category, subCategory, color, colorHex, price, brand, imageUrl,
        svgType, bbox, matchedWardrobeItemId, matchedWardrobeName, similarity, externalLinks,
      }) => ({
        id,
        slotLabel,
        name,
        category,
        subCategory,
        color,
        colorHex,
        price,
        brand,
        imageUrl,
        svgType,
        bbox,
        matchedWardrobeItemId,
        matchedWardrobeName,
        similarity,
        externalLinks,
      }));
      detail.breakdownReady = fused.length > 0;

      const extractedCount = fused.filter((p) => Boolean(p.cutoutDataUrl)).length;
      if (bdRes?.notice) {
        breakdownNotice.value = bdRes.notice;
      } else if (extractedCount > 0) {
        breakdownNotice.value = `本地 SegFormer 已提取 ${extractedCount} 件真实透明单品抠图，可精修边缘、AI 转棚拍或直接导出搜同款`;
      }

      reconcileJobsWithAllState();
      saveCurrentToCache(detail);
      await cutoutProgress.finish();

      if (extractedCount > 0) {
        toast.show(`已抠出 ${extractedCount} 件真实单品并完成衣橱比对`);
      } else if (fused.length > 0) {
        toast.show(`已拆解出 ${fused.length} 件同款单品`);
      } else {
        toast.show('暂未识别出清晰单品，可直接按标题外站搜同款');
      }
    } catch (e: any) {
      if (runId === activeRunId) {
        cutoutProgress.fail();
        toast.show(e?.message || 'AI 抠图拆解失败，请稍后重试');
      }
    } finally {
      disposeParsedClothesMap(parsed);
      if (runId === activeRunId) {
        processing.value = false;
      }
    }
  }

  function applyManualMask(pieceKey: string, payload: { file: File; dataUrl: string }) {
    const piece = pieces.value.find((p) => p.key === pieceKey);
    if (!piece) return;
    piece.cutoutFile = payload.file;
    piece.cutoutDataUrl = payload.dataUrl;
    piece.cutoutEngine = 'manual';
    piece.cutoutStatus = 'done';
    piece.activeVisualSource = 'cutout';
    piece.refinedManually = true;
    saveCurrentToCache();
    toast.show(`已应用「${piece.name}」手动精修抠图`);
  }

  function toggleVisualSource(piece: CommunityEnrichedPiece, target: 'flatlay' | 'cutout') {
    if (target === 'flatlay' && piece.flatLayStudioUrl) {
      piece.activeVisualSource = 'flatlay';
    } else {
      piece.activeVisualSource = 'cutout';
    }
    saveCurrentToCache();
  }

  function updatePieceMetadata(
    pieceKey: string,
    patch: {
      name: string;
      category: string;
      subCategory?: string;
      color: string;
      colorHex: string;
    },
    detail?: CommunityPostDetail | null
  ) {
    const piece = pieces.value.find((p) => p.key === pieceKey);
    if (!piece) return;

    const cleanName = patch.name.trim() || piece.name;
    const cleanCat = patch.category || piece.category || 'top';
    const cleanSub = patch.subCategory?.trim() || undefined;
    const cleanColor = patch.color.trim() || piece.color || '米白';
    const cleanHex = patch.colorHex || piece.colorHex || '#DFD3C3';

    piece.name = cleanName;
    piece.category = cleanCat;
    piece.subCategory = cleanSub;
    piece.slotLabel = inferSlotLabel(cleanCat, cleanSub);
    piece.color = cleanColor;
    piece.colorHex = cleanHex;
    piece.manuallyEdited = true;

    // Invalidate any stale flat-lay generated under the wrong label/category
    piece.flatLayRevision += 1;
    piece.flatLayStatus = 'idle';
    piece.flatLayJobId = null;
    piece.flatLayStudioUrl = null;
    piece.flatLayWhiteBgUrl = null;
    piece.activeVisualSource = 'cutout';
    piece.externalLinks = undefined;

    const match = matchLocalWardrobe(
      wardrobeStore.items,
      cleanCat,
      cleanColor,
      piece.svgType || '',
      cleanName,
      cleanSub || ''
    );
    piece.matchedWardrobeItemId = match?.id ?? null;
    piece.matchedWardrobeName = match?.name ?? null;
    piece.similarity = match?.similarity ?? 0;

    if (detail) {
      detail.wornItems = pieces.value.map(({
        id, slotLabel, name, category, subCategory, color, colorHex, price, brand, imageUrl,
        svgType, bbox, matchedWardrobeItemId, matchedWardrobeName, similarity, externalLinks,
      }) => ({
        id,
        slotLabel,
        name,
        category,
        subCategory,
        color,
        colorHex,
        price,
        brand,
        imageUrl,
        svgType,
        bbox,
        matchedWardrobeItemId,
        matchedWardrobeName,
        similarity,
        externalLinks,
      }));
    }
    saveCurrentToCache(detail);
    toast.show(`已纠正为「${cleanColor} · ${cleanName}」，可点「AI 棚拍平铺」或「用我的衣柜复刻」`);
  }

  async function reconstructFlatLay(piece: CommunityEnrichedPiece, detail: CommunityPostDetail) {
    if (!flatLayApiReady.value) {
      toast.show('尚未配置云端生图或百炼多图编辑模型，请先配置后使用棚拍重建', '去配置', () =>
        router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })
      );
      return;
    }
    if (piece.flatLayStatus === 'running') return;

    piece.flatLayStatus = 'running';
    try {
      const fullPhoto =
        sourceFile.value ?? (await fetchCoverImageAsJpegFile(detail.coverImageUrl, `inspo-${detail.id}`));
      sourceFile.value = fullPhoto;

      const fd = new FormData();
      fd.append('file', fullPhoto);
      if (piece.cutoutFile) fd.append('cutoutFile', piece.cutoutFile);
      if (piece.cropFile) fd.append('cropFile', piece.cropFile);
      fd.append('name', piece.name || '穿搭单品');
      fd.append('category', piece.category || 'top');
      if (piece.subCategory) fd.append('subCategory', piece.subCategory);
      if (piece.color) fd.append('color', piece.color);
      fd.append('styleTags', [piece.subCategory || piece.slotLabel || '穿搭灵感', '极简棚拍'].join('、'));
      fd.append('removeWhiteBg', 'true');
      const clientRefKey = flatLayClientRefKey(detail.id, piece);
      fd.append('clientRefKey', clientRefKey);

      const job = await aiJobsStore.submitFlatLayJob(fd, clientRefKey);
      piece.flatLayJobId = job.id;
      applyFlatLayJobToList(pieces.value, detail.id, job);
      saveCurrentToCache(detail);

      if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
        toast.show(`「${piece.name}」已提交后台 AI 棚拍平铺重建`);
      } else if (job.status === 'SUCCEEDED') {
        toast.show(`「${piece.name}」已重建为纯白棚拍平铺图`);
      } else if (job.status === 'FAILED') {
        toast.show(job.errorMessage || `「${piece.name}」棚拍图生成失败`);
      }
    } catch (e: any) {
      piece.flatLayStatus = 'failed';
      saveCurrentToCache(detail);
      toast.show(e?.message || `「${piece.name}」棚拍图生成失败`);
    }
  }

  async function savePieceToCloset(
    piece: CommunityEnrichedPiece,
    opts?: { silent?: boolean; onClose?: () => void }
  ): Promise<boolean> {
    if (addingClosetKey.value && !opts?.silent) return false;
    if (!opts?.silent) addingClosetKey.value = piece.key;

    try {
      let processedUrl = `svg://${piece.svgType || 'tshirt'}`;
      let originalUrl: string | undefined;

      if (piece.activeVisualSource === 'flatlay' && piece.flatLayStudioUrl) {
        processedUrl = piece.flatLayStudioUrl;
        originalUrl = piece.flatLayWhiteBgUrl || piece.flatLayStudioUrl;
      } else if (piece.cropFile || piece.cutoutFile) {
        const fd = new FormData();
        const primaryFile = piece.cropFile || piece.cutoutFile!;
        fd.append('file', primaryFile);
        if (piece.cutoutFile) {
          fd.append('cutoutFile', piece.cutoutFile);
        }
        const stored = await visionApi.storeItemImage(fd);
        originalUrl = stored.originalImageUrl;
        processedUrl = stored.processedImageUrl;
      } else if (piece.imageUrl && !piece.imageUrl.startsWith('data:')) {
        processedUrl = piece.imageUrl;
      }

      if (processedUrl.startsWith('data:')) {
        processedUrl = `svg://${piece.svgType || 'tshirt'}`;
      }

      const displayName = `${piece.brand && piece.brand !== '我的衣橱' ? `${piece.brand} ` : ''}${piece.name}`.slice(0, 24);
      await wardrobeStore.createItem({
        name: displayName || '灵感实拍单品',
        category: piece.category || 'top',
        subCategory: piece.subCategory || undefined,
        color: piece.color || '米白',
        colorHex: piece.colorHex || '#DFD3C3',
        seasons: inferSeasons(piece.category || 'top', piece.name || ''),
        styleTags: ['日常分享', piece.subCategory || piece.slotLabel || '百搭'],
        svgType: piece.svgType || 'tshirt',
        originalImageUrl: originalUrl,
        processedImageUrl: processedUrl,
        sourceType: 'screenshot',
        isManuallyCorrected: piece.refinedManually || piece.manuallyEdited,
        price: piece.price ? Number(piece.price) : undefined,
      });

      piece.savedToCloset = true;
      saveCurrentToCache();

      if (!opts?.silent) {
        toast.show(`已将「${piece.name}」实物图收入个人衣橱`, '去衣橱', () => {
          opts?.onClose?.();
          router.push('/wardrobe');
        });
      }
      return true;
    } catch (e: any) {
      if (!opts?.silent) {
        toast.show(e?.message || '收入衣橱失败');
      }
      return false;
    } finally {
      if (!opts?.silent) {
        addingClosetKey.value = null;
      }
    }
  }

  async function saveAllPiecesToCloset(onClose?: () => void) {
    if (batchSavingCloset.value) return;
    const targets = pieces.value.filter((p) => !p.savedToCloset);
    if (!targets.length) {
      toast.show('本套所有单品均已收入个人衣橱');
      return;
    }
    batchSavingCloset.value = true;
    let ok = 0;
    try {
      for (const piece of targets) {
        const success = await savePieceToCloset(piece, { silent: true });
        if (success) ok += 1;
      }
      if (ok > 0) {
        toast.show(`已批量将 ${ok} 件单品收入个人衣橱`, '去衣橱', () => {
          onClose?.();
          router.push('/wardrobe');
        });
      } else {
        toast.show('批量收入衣橱失败，请稍后重试');
      }
    } finally {
      batchSavingCloset.value = false;
    }
  }

  return {
    sourceFile,
    pieces,
    processing,
    breakdownNotice,
    addingClosetKey,
    batchSavingCloset,
    cutoutProgress,
    cutoutCount,
    flatLayApiReady,
    resetForPost,
    hydrateFromDetail,
    runCutoutAndBreakdown,
    applyManualMask,
    toggleVisualSource,
    updatePieceMetadata,
    reconstructFlatLay,
    savePieceToCloset,
    saveAllPiecesToCloset,
  };
}
