<script setup lang="ts">
import { computed, onActivated, onMounted, reactive, ref, watch } from 'vue';
import { storeToRefs } from 'pinia';
import { useRoute, useRouter } from 'vue-router';
import { visionApi } from '@/api/modules';
import { useAuthStore } from '@/stores/auth';
import { useWardrobeStore } from '@/stores/wardrobe';
import { useVisionStore, type ScanPiece } from '@/stores/vision';
import { useAiJobsStore } from '@/stores/aiJobs';
import { useToastStore } from '@/stores/toast';
import { useOutfitRemix, type RemixDraftCandidate } from '@/composables/useOutfitRemix';
import { tryBrowserCutout, trySmartSingleCutout, type CutoutEngineMode } from '@/utils/cutout';
import {
  disposeParsedClothesMap,
  extractDiscoveredGarment,
  extractGarmentBySemanticMask,
  parseClothesSemanticMap,
  planGarmentsFromSemanticMap,
  preloadSegFormerSession,
  type ParsedClothesMap,
} from '@/utils/segformer';
import {
  ALL_STYLE_OPTIONS,
  CATEGORY_OPTIONS,
  COLOR_SWATCHES,
  INSPIRATION_PRESETS,
  SCAN_OUTFIT_SAMPLE,
  SCAN_SAMPLES,
  SEASON_OPTIONS,
  SUB_CATEGORY_PRESETS,
  categoryLabel,
  platformBadgeClass,
} from '@/utils/constants';
import { cropImageRegion } from '@/utils/crop';
import type { BoundingBox, DetectedItem, ItemsDetectionResult } from '@/types';
import AppIcon from '@/components/AppIcon.vue';
import AltaProgressBar from '@/components/AltaProgressBar.vue';
import GarmentSvg from '@/components/GarmentSvg.vue';
import GarmentVisual from '@/components/GarmentVisual.vue';
import CutoutMaskEditorModal from '@/components/CutoutMaskEditorModal.vue';
import ExternalShopLinks from '@/components/ExternalShopLinks.vue';

defineOptions({ name: 'VisionStudioView' });

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const wardrobeStore = useWardrobeStore();
const visionStore = useVisionStore();
const aiJobsStore = useAiJobsStore();
const toast = useToastStore();
const { remixing: remixingStudio, sendToLookbookRemix } = useOutfitRemix();
const expandedOwnedShopMap = ref<Record<number, boolean>>({});
const savingInspoItemIdx = ref<number | null>(null);
const preparingInspoRemix = ref(false);

const {
  scanMode,
  selectedFile,
  savingItem,
  cutoutEngineMode,
  autoFlatLayEnabled,
  batchFlatLayRunning,
  detailViewMode,
  hasRestoredDraft,
} = storeToRefs(visionStore);
const itemScan = visionStore.itemScan;

function syncRouteScanMode() {
  const m = route.query.mode;
  if (m === 'inspiration' || m === 'item') scanMode.value = m;
}
syncRouteScanMode();

watch(
  () => route.query.mode,
  () => {
    syncRouteScanMode();
  }
);

// ==================== 模式 A：截图 / 穿搭照一键拆衣抠图分类（Acloset 风格） ====================
interface SamplePiece {
  svgType: string;
  name: string;
  category: string;
  color: string;
  colorHex: string;
  seasons: string[];
  styleTags: string[];
  price?: number;
}
interface ScanSample {
  id: string;
  shortLabel: string;
  sourceLabel: string;
  sourceType: string;
  pieces: SamplePiece[];
}

const SAMPLES: ScanSample[] = [
  SCAN_OUTFIT_SAMPLE,
  ...SCAN_SAMPLES.map((s) => ({
    id: s.id,
    shortLabel: s.shortLabel,
    sourceLabel: s.sourceLabel,
    sourceType: s.sourceType,
    pieces: [
      {
        svgType: s.svgType,
        name: s.name,
        category: s.category,
        color: s.color,
        colorHex: s.colorHex,
        seasons: s.seasons,
        styleTags: s.styleTags,
        price: s.category === 'outerwear' ? 329 : s.category === 'bottom' ? 259 : 169,
      },
    ],
  })),
];

const DEFAULT_SVG_BY_CATEGORY: Record<string, string> = {
  outerwear: 'trench',
  top: 'tshirt',
  dress: 'pleated_skirt',
  bottom: 'trousers',
  shoes: 'sneakers',
  bag: 'tote_bag',
  accessory: 'tote_bag',
};

const fileInputRef = ref<HTMLInputElement | null>(null);

const flatLayApiReady = computed(() => {
  const cfg = wardrobeStore.aiConfig;
  const vtonOk = Boolean(cfg.vtonEnabled && (cfg.hasVtonApiKey || cfg.vtonKeyReusesMain));
  const imgOk = Boolean(
    cfg.imageReady ?? (cfg.enabled && !cfg.imageUnsupportedOnMain && (cfg.hasImageApiKey || cfg.hasApiKey))
  );
  return vtonOk || imgOk;
});

const CUTOUT_ENGINE_OPTIONS: Array<{ key: CutoutEngineMode; label: string; hint: string }> = [
  { key: 'auto', label: '自动', hint: '人像/截图优先本地 SegFormer 自动拆衣抠图，平铺单品走通用抠图' },
  { key: 'segformer', label: '人像拆衣', hint: '强制使用本地 SegFormer-B2-Clothes 18 类去人像拆衣' },
  { key: 'general', label: '单品抠图', hint: '强制使用通用前景抠图，适合平铺/挂拍单品' },
];

const maskEditor = reactive({
  open: false,
  targetUid: '' as string,
  title: '',
  originalUrl: '',
  cutoutUrl: '',
});

const currentSample = computed(() =>
  itemScan.sampleId ? SAMPLES.find((s) => s.id === itemScan.sampleId) || null : null
);

const phaseBannerText = computed(() => {
  switch (itemScan.phase) {
    case 'bg':
      return '正在移除背景…';
    case 'category':
      return '正在识别类别…';
    case 'cutout':
      return '正在逐件抠图分类…';
    case 'finalize':
      return '正在准备分析结果…';
    default:
      return '';
  }
});

let pieceSeq = 0;

function makePiece(partial: Partial<ScanPiece> & Pick<ScanPiece, 'name' | 'category' | 'svgType'>): ScanPiece {
  pieceSeq += 1;
  return {
    uid: `piece-${Date.now()}-${pieceSeq}`,
    selected: !partial.duplicateOf,
    saved: false,
    expanded: false,
    moreOpen: false,
    corrected: false,
    newTag: '',
    color: '燕麦',
    colorHex: '#DFD3C3',
    seasons: ['春', '秋'],
    styleTags: ['日常百搭'],
    material: '',
    price: '',
    originalImageUrl: '',
    processedImageUrl: `svg://${partial.svgType}`,
    aiRawResult: '',
    duplicateOf: null,
    cropFile: null,
    cropDataUrl: null,
    bbox: null,
    cutoutFile: null,
    cutoutStatus: 'none',
    cutoutEngine: 'none',
    flatLayStatus: 'idle',
    flatLayStudioUrl: null,
    flatLayWhiteBgUrl: null,
    cutoutBackupUrl: null,
    activeVisualSource: 'cutout',
    ...partial,
  };
}

let scanRunId = 0;
const cutoutWaiters = new Map<string, { promise: Promise<void>; resolve: () => void }>();

function registerCutoutWaiter(uid: string) {
  let resolve: () => void = () => {};
  const promise = new Promise<void>((r) => {
    resolve = r;
  });
  cutoutWaiters.set(uid, { promise, resolve });
}

function settleCutout(uid: string) {
  cutoutWaiters.get(uid)?.resolve();
}

function bboxIoU(a: BoundingBox | null, b: BoundingBox | null): number {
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

function categoriesCompatible(segCat: string, vlmCat: string): boolean {
  if (segCat === vlmCat) return true;
  // SegFormer groups outerwear + top inside UPPER_CLOTHES
  if ((segCat === 'top' || segCat === 'outerwear') && (vlmCat === 'top' || vlmCat === 'outerwear')) {
    return true;
  }
  if ((segCat === 'bag' || segCat === 'accessory') && (vlmCat === 'bag' || vlmCat === 'accessory')) {
    return true;
  }
  return false;
}

function categoryIconName(cat: string): string {
  switch (cat) {
    case 'outerwear':
    case 'top':
    case 'dress':
      return 'shirt';
    case 'bottom':
      return 'layers';
    case 'shoes':
      return 'sparkles';
    case 'bag':
      return 'shopping-bag';
    case 'accessory':
      return 'sparkles';
    default:
      return 'tag';
  }
}

async function runPieceCutouts(runId: number, sourceFile: File | null = selectedFile.value) {
  const targets = itemScan.pieces.filter((p) => !p.saved && (p.cropFile || p.bbox));
  if (!targets.length) return;

  let parsedMap: ParsedClothesMap | null = null;
  const wantSegFormer =
    sourceFile &&
    (cutoutEngineMode.value === 'segformer' || cutoutEngineMode.value === 'auto');

  if (wantSegFormer && sourceFile) {
    targets.forEach((p) => {
      p.cutoutStatus = 'running';
    });
    try {
      parsedMap = await parseClothesSemanticMap(sourceFile, 45000);
    } catch {
      parsedMap = null;
    }
  }

  let firstGeneral = true;
  try {
    for (const p of targets) {
      if (runId !== scanRunId) break;
      p.cutoutStatus = 'running';

      let extractedBySeg = false;
      if (
        parsedMap &&
        (cutoutEngineMode.value === 'segformer' ||
          (cutoutEngineMode.value === 'auto' && parsedMap.hasHumanWearing))
      ) {
        const segRes = await extractGarmentBySemanticMask(parsedMap, {
          category: p.category,
          name: p.name,
          bbox: p.bbox,
          filePrefix: p.uid,
        });
        if (runId !== scanRunId) break;
        if (segRes) {
          p.cropFile = segRes.cropFile;
          p.cropDataUrl = segRes.cropDataUrl;
          p.cutoutFile = segRes.cutoutFile;
          if (!p.saved) p.processedImageUrl = segRes.cutoutDataUrl;
          p.cutoutStatus = 'done';
          p.cutoutEngine = 'segformer';
          extractedBySeg = true;
        }
      }

      if (!extractedBySeg && p.cropFile) {
        const res = await tryBrowserCutout(p.cropFile, firstGeneral ? 45000 : 20000);
        firstGeneral = false;
        if (runId !== scanRunId) break;
        if (res.cutoutFile && res.cutoutDataUrl) {
          p.cutoutFile = res.cutoutFile;
          if (!p.saved) p.processedImageUrl = res.cutoutDataUrl;
          p.cutoutStatus = 'done';
          p.cutoutEngine = 'general';
        } else {
          p.cutoutStatus = 'failed';
          p.cutoutEngine = 'none';
        }
      } else if (!extractedBySeg) {
        p.cutoutStatus = 'failed';
        p.cutoutEngine = 'none';
      }
      settleCutout(p.uid);
    }
  } finally {
    disposeParsedClothesMap(parsedMap);
    targets.forEach((p) => settleCutout(p.uid));
  }
}

async function switchCutoutEngine(mode: CutoutEngineMode) {
  if (cutoutEngineMode.value === mode) return;
  cutoutEngineMode.value = mode;
  if (!selectedFile.value || !itemScan.done || itemScan.isScanning) return;
  const runId = ++scanRunId;
  cutoutWaiters.forEach((w) => w.resolve());
  cutoutWaiters.clear();

  if (itemScan.pieces.length >= 2) {
    itemScan.pieces.forEach((p) => {
      if (!p.saved && (p.cropFile || p.bbox)) {
        p.cutoutStatus = 'pending';
        registerCutoutWaiter(p.uid);
      }
    });
    toast.show(`已切换为「${CUTOUT_ENGINE_OPTIONS.find((o) => o.key === mode)?.label}」，正在重新抠图…`);
    void runPieceCutouts(runId, selectedFile.value);
    return;
  }

  const p = itemScan.pieces[0];
  if (p && !p.saved) {
    p.cutoutStatus = 'running';
    toast.show(`已切换为「${CUTOUT_ENGINE_OPTIONS.find((o) => o.key === mode)?.label}」，正在重新抠图…`);
    const res = await trySmartSingleCutout(selectedFile.value, mode, p.category, p.name, 30000);
    if (runId !== scanRunId) return;
    if (res.cutoutFile && res.cutoutDataUrl) {
      p.cropFile = selectedFile.value;
      p.cropDataUrl = itemScan.uploadedOriginalDataUrl;
      p.cutoutFile = res.cutoutFile;
      p.processedImageUrl = res.cutoutDataUrl;
      p.cutoutStatus = 'done';
      p.cutoutEngine = res.engineUsed;
      itemScan.uploadedCutoutDataUrl = res.cutoutDataUrl;
      itemScan.viewMode = 'cutout';
    } else {
      p.cutoutStatus = 'failed';
      toast.show('切换引擎抠图未命中，已保留当前预览');
    }
  }
}

function openMaskEditorForPiece(p: ScanPiece) {
  if (p.saved) return;
  const isFlatLay = p.activeVisualSource === 'flatlay' && !!p.flatLayStudioUrl;
  const orig = isFlatLay
    ? p.flatLayWhiteBgUrl || p.flatLayStudioUrl || ''
    : p.cropDataUrl || itemScan.uploadedOriginalDataUrl || p.originalImageUrl;
  const cut = isFlatLay
    ? p.flatLayStudioUrl || orig
    : p.processedImageUrl.startsWith('svg://')
      ? orig
      : p.processedImageUrl;
  if (!orig && !cut) {
    toast.show('当前示例图不支持画笔精修，请上传实物照片');
    return;
  }
  maskEditor.targetUid = p.uid;
  maskEditor.title = p.name;
  maskEditor.originalUrl = orig || cut;
  maskEditor.cutoutUrl = cut || orig;
  maskEditor.open = true;
}

function handleMaskEditorApply(payload: { file: File; dataUrl: string }) {
  const p = itemScan.pieces.find((x) => x.uid === maskEditor.targetUid);
  if (p) {
    if (!p.cropFile && selectedFile.value) {
      p.cropFile = selectedFile.value;
      p.cropDataUrl = itemScan.uploadedOriginalDataUrl;
    }
    p.cutoutFile = payload.file;
    p.processedImageUrl = payload.dataUrl;
    p.cutoutStatus = 'done';
    p.cutoutEngine = 'manual';
    p.activeVisualSource = 'cutout';
    p.flatLayStatus = 'idle';
    p.flatLayStudioUrl = null;
    p.flatLayWhiteBgUrl = null;
    p.cutoutBackupUrl = payload.dataUrl;
    p.corrected = true;
    if (itemScan.pieces.length === 1) {
      itemScan.uploadedCutoutDataUrl = payload.dataUrl;
      itemScan.viewMode = 'cutout';
    }
    toast.show(`已应用「${p.name}」手动精修抠图`);
  }
  maskEditor.open = false;
}

function toggleFlatLayVisualSource(p: ScanPiece, target: 'flatlay' | 'cutout') {
  if (p.saved || p.flatLayStatus !== 'done' || !p.flatLayStudioUrl) return;
  if (target === 'flatlay') {
    if (!p.cutoutBackupUrl && !p.processedImageUrl.startsWith('/uploads/')) {
      p.cutoutBackupUrl = p.processedImageUrl;
    }
    p.processedImageUrl = p.flatLayStudioUrl;
    p.activeVisualSource = 'flatlay';
    p.cutoutEngine = 'ai_flatlay';
  } else if (p.cutoutBackupUrl) {
    p.processedImageUrl = p.cutoutBackupUrl;
    p.activeVisualSource = 'cutout';
    p.cutoutEngine = p.cutoutFile ? 'segformer' : 'none';
  }
  if (itemScan.pieces.length === 1 && !p.processedImageUrl.startsWith('svg://')) {
    itemScan.uploadedCutoutDataUrl = p.processedImageUrl;
    itemScan.viewMode = 'cutout';
  }
}

async function reconstructPieceFlatLay(p: ScanPiece, runId = scanRunId, silent = false, force = false) {
  if (p.saved || !selectedFile.value) return;
  if (!flatLayApiReady.value) {
    if (!silent) {
      toast.show('尚未配置云端生图或百炼多图编辑模型，请先配置后使用棚拍重建', '去配置', () =>
        router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })
      );
    }
    return;
  }
  if (p.flatLayStatus === 'running') return;
  if (!force && p.flatLayStatus === 'done') return;

  if (!p.cutoutBackupUrl || p.activeVisualSource !== 'flatlay') {
    p.cutoutBackupUrl = p.processedImageUrl;
  }
  p.flatLayStatus = 'running';
  try {
    await waitForPieceCutout(p);
    if (runId !== scanRunId) return;
    const fd = new FormData();
    fd.append('file', selectedFile.value);
    if (p.cutoutFile) fd.append('cutoutFile', p.cutoutFile);
    if (p.cropFile) fd.append('cropFile', p.cropFile);
    fd.append('name', p.name || '服装单品');
    fd.append('category', p.category || 'top');
    if (p.color) fd.append('color', p.color);
    if (p.material) fd.append('material', p.material);
    if (p.styleTags?.length) fd.append('styleTags', p.styleTags.join('、'));
    fd.append('removeWhiteBg', 'true');
    fd.append('clientRefKey', p.uid);

    if (!visionStore.flatLayProgress.active) {
      visionStore.flatLayProgress.start(`正在提交「${p.name}」后台棚拍重建…`);
    }
    const job = await aiJobsStore.submitFlatLayJob(fd, p.uid);
    if (runId !== scanRunId) return;
    p.flatLayJobId = job.id;
    visionStore.saveDraftToSession();

    if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
      if (!silent) {
        toast.show(`「${p.name}」已提交后台棚拍重建，切页或刷新不会中断`);
      }
      return;
    }

    if (job.status === 'SUCCEEDED') {
      if (!silent) {
        toast.show(`「${p.name}」已重建为平整棚拍图`);
      }
      return;
    }

    p.flatLayStatus = 'failed';
    if (!silent) {
      toast.show(job.errorMessage || `「${p.name}」棚拍图生成失败`);
    }
  } catch (e: any) {
    if (runId !== scanRunId) return;
    p.flatLayStatus = 'failed';
    if (itemScan.pieces.every((x) => x.flatLayStatus !== 'running')) {
      visionStore.flatLayProgress.fail();
    }
    if (!silent) {
      toast.show(e?.message || `「${p.name}」棚拍图生成失败`);
    }
  }
}

async function runBatchFlatLayReconstruct(runId = scanRunId) {
  if (!selectedFile.value || batchFlatLayRunning.value) return;
  if (!flatLayApiReady.value) {
    toast.show('尚未配置云端生图或百炼多图编辑模型，请先配置后使用棚拍重建', '去配置', () =>
      router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })
    );
    return;
  }
  const targets = selectablePieces.value.filter(
    (p) => !p.saved && p.flatLayStatus !== 'running' && p.flatLayStatus !== 'done'
  );
  if (!targets.length) return;
  batchFlatLayRunning.value = true;
  visionStore.flatLayProgress.start(`正在批量提交 ${targets.length} 件单品 AI 棚拍重建…`);
  try {
    await Promise.all(targets.map((p) => reconstructPieceFlatLay(p, runId, true)));
    if (runId === scanRunId) {
      const stillRunning = itemScan.pieces.some((p) => p.flatLayStatus === 'running');
      if (stillRunning) {
        toast.show(`已提交 ${targets.length} 件棚拍重建至后台队列，切页不中断`);
      } else {
        batchFlatLayRunning.value = false;
        const doneCount = targets.filter((p) => p.flatLayStatus === 'done').length;
        if (doneCount > 0) {
          void visionStore.flatLayProgress.finish();
          toast.show(`已完成 ${doneCount} 件单品的 AI 平整棚拍重建`);
        } else {
          visionStore.flatLayProgress.fail();
          toast.show('棚拍重建未返回有效图片，已保留本地抠图');
        }
      }
    }
  } catch {
    if (runId === scanRunId && itemScan.pieces.every((p) => p.flatLayStatus !== 'running')) {
      batchFlatLayRunning.value = false;
      visionStore.flatLayProgress.fail();
    }
  }
}

function toggleAutoFlatLay() {
  if (!autoFlatLayEnabled.value && !flatLayApiReady.value) {
    toast.show('请先配置百炼 VTON 或通用生图模型后再开启自动棚拍重建', '去配置', () =>
      router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })
    );
    return;
  }
  autoFlatLayEnabled.value = !autoFlatLayEnabled.value;
}

async function waitForPieceCutout(p: ScanPiece) {
  if (p.cutoutStatus !== 'pending' && p.cutoutStatus !== 'running') return;
  await cutoutWaiters.get(p.uid)?.promise;
}

const hasSource = computed(() => !!(currentSample.value || itemScan.uploadedOriginalDataUrl));
const selectablePieces = computed(() => itemScan.pieces.filter((p) => !p.saved));
const selectedCount = computed(() => selectablePieces.value.filter((p) => p.selected).length);
const allSelected = computed(
  () => selectablePieces.value.length > 0 && selectedCount.value === selectablePieces.value.length
);
const allSaved = computed(() => itemScan.pieces.length > 0 && itemScan.pieces.every((p) => p.saved));

function resetScanResult() {
  scanRunId += 1;
  cutoutWaiters.forEach((w) => w.resolve());
  cutoutWaiters.clear();
  itemScan.done = false;
  itemScan.phase = 'idle';
  itemScan.pieces = [];
  itemScan.notice = '';
  itemScan.usedRealLlm = false;
  itemScan.uploadedCutoutDataUrl = null;
  itemScan.viewMode = 'original';
  batchFlatLayRunning.value = false;
  visionStore.clearDraft();
}

function triggerFileUpload() {
  fileInputRef.value?.click();
}

function handleFileUpload(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  if (!file.type.startsWith('image/')) {
    toast.show('格式校验失败：仅支持上传 JPG / PNG / WEBP 图片文件');
    return;
  }
  if (file.size > 10 * 1024 * 1024) {
    toast.show('图片体积超过 10MB 上限，请压缩后重试');
    return;
  }
  selectedFile.value = file;
  itemScan.sampleId = null;
  resetScanResult();
  const reader = new FileReader();
  reader.onload = (ev) => {
    itemScan.uploadedOriginalDataUrl = String(ev.target?.result || '');
    void startItemScan();
  };
  reader.readAsDataURL(file);
  input.value = '';
}

function selectScanSample(sample: ScanSample) {
  if (itemScan.isScanning) return;
  selectedFile.value = null;
  itemScan.sampleId = sample.id;
  itemScan.uploadedOriginalDataUrl = null;
  resetScanResult();
  void startItemScan();
}

function inferSeasons(category: string, name: string): string[] {
  if (/羽绒|棉服|大衣|毛衣|马甲|加绒|靴/.test(name)) return ['秋', '冬'];
  if (/短袖|t恤|背心|短裤|半裙|凉鞋|吊带/i.test(name)) return ['春', '夏'];
  if (category === 'bag' || category === 'accessory') return [...SEASON_OPTIONS];
  return ['春', '秋'];
}

function pieceFromDetected(d: DetectedItem, sourceUrl: string): ScanPiece {
  const category = d.category || 'top';
  const svgType = d.svgType || DEFAULT_SVG_BY_CATEGORY[category] || 'tshirt';
  return makePiece({
    name: d.name || '识别单品',
    category,
    color: d.color || '燕麦',
    colorHex: d.colorHex || '#DFD3C3',
    seasons: d.seasons?.length ? [...d.seasons] : inferSeasons(category, d.name || ''),
    styleTags: d.styleTags?.length ? [...d.styleTags] : ['日常百搭'],
    material: d.material || '',
    svgType,
    originalImageUrl: sourceUrl,
    processedImageUrl: `svg://${svgType}`,
    aiRawResult: d.aiRawResult || '',
    duplicateOf: (d.similarity ?? 0) >= 92 ? (d.similarWardrobeName ?? null) : null,
    bbox: d.bbox ?? null,
  });
}

function removeSelectedPieces() {
  const toRemove = selectablePieces.value.filter((p) => p.selected);
  if (!toRemove.length) return;
  const removeIds = new Set(toRemove.map((p) => p.uid));
  itemScan.pieces = itemScan.pieces.filter((p) => !removeIds.has(p.uid));
  toast.show(`已移除 ${toRemove.length} 件单品`);
}

/**
 * SegFormer-First + Parallel Cloud VLM Hybrid Pipeline (Acloset-style):
 * 1) Runs local SegFormer-B2-Clothes immediately so ANY street-snap / phone screenshot splits into
 *    independent cutout garments (top, pants/skirt, shoes, bag, hat, scarf) even with ZERO API Key!
 * 2) Runs cloud VLM `detect-items` in parallel when configured; merges fine-grained names, outerwear/top
 *    distinction, seasons, style tags, and any layered extras seamlessly onto the local cutouts.
 * 3) Flat-lay single-garment photos (no human wearing & <= 1 semantic region) gracefully route through
 *    @imgly general foreground cutout + single-item recognition.
 */
async function scanUploadedPhoto(file: File) {
  const runId = scanRunId;
  const cfg = wardrobeStore.aiConfig;
  const llmReady = Boolean(
    cfg.visionReady ?? (cfg.enabled && (cfg.hasVisionApiKey || cfg.hasApiKey || cfg.serverDefaultAvailable))
  );

  // Kick off cloud multi-garment VLM detection in parallel if active (never blocks local SegFormer!)
  const vlmPromise: Promise<ItemsDetectionResult | null> = llmReady
    ? (async () => {
        try {
          const fd = new FormData();
          fd.append('file', file);
          fd.append('sourceType', 'photo');
          return await visionApi.detectItems(fd);
        } catch {
          return null;
        }
      })()
    : Promise.resolve(null);

  // Phase 1: Local SegFormer semantic discovery (skip only if user explicitly forced 'general')
  itemScan.phase = 'bg';
  let parsed: ParsedClothesMap | null = null;
  try {
    if (cutoutEngineMode.value !== 'general') {
      try {
        parsed = await parseClothesSemanticMap(file, 90000);
      } catch {
        parsed = null;
      }
      if (runId !== scanRunId) return;

      if (parsed) {
        itemScan.phase = 'category';
        const specs = planGarmentsFromSemanticMap(parsed);
        const shouldUseSegMulti =
          specs.length >= 2 ||
          (specs.length === 1 && (parsed.hasHumanWearing || cutoutEngineMode.value === 'segformer'));

        if (shouldUseSegMulti) {
          // Immediately populate rows with cropped previews + diagonal shimmer sweep (like 2.mp4 00:07)
          itemScan.phase = 'cutout';
          const initialPieces: ScanPiece[] = [];
          for (let i = 0; i < specs.length; i++) {
            const spec = specs[i];
            let cropPreviewUrl = `svg://${spec.svgType}`;
            let cropFile: File | null = null;
            let cropDataUrl: string | null = null;
            try {
              const c = await cropImageRegion(file, spec.bbox, { name: `pre-${spec.id}` });
              cropPreviewUrl = c.dataUrl;
              cropFile = c.file;
              cropDataUrl = c.dataUrl;
            } catch {
              // Keep svg fallback while extracting
            }
            const piece = makePiece({
              name: spec.baseName,
              category: spec.category,
              svgType: spec.svgType,
              seasons: [...spec.defaultSeasons],
              cropFile,
              cropDataUrl,
              processedImageUrl: cropPreviewUrl,
              bbox: spec.bbox,
              cutoutStatus: 'running',
            });
            registerCutoutWaiter(piece.uid);
            initialPieces.push(piece);
          }

          if (runId !== scanRunId) return;
          itemScan.pieces = initialPieces;

          // Sequentially finalize each transparent cutout + real pixel dominant color
          for (let i = 0; i < specs.length; i++) {
            if (runId !== scanRunId) return;
            const piece = initialPieces[i];
            const extracted = await extractDiscoveredGarment(parsed, specs[i], piece.uid);
            if (runId !== scanRunId) return;
            if (extracted) {
              piece.name = extracted.name;
              piece.category = extracted.category;
              piece.color = extracted.color;
              piece.colorHex = extracted.colorHex;
              piece.seasons = extracted.seasons;
              piece.svgType = extracted.svgType;
              piece.bbox = extracted.bbox;
              piece.cropFile = extracted.cropFile;
              piece.cropDataUrl = extracted.cropDataUrl;
              piece.cutoutFile = extracted.cutoutFile;
              piece.processedImageUrl = extracted.cutoutDataUrl;
              piece.cutoutStatus = 'done';
              piece.cutoutEngine = 'segformer';
            } else {
              piece.cutoutStatus = 'failed';
            }
            settleCutout(piece.uid);
          }

          // Phase 3: Merge parallel VLM semantic enrichment (finer names, outerwear vs top, style tags, layered pieces)
          if (llmReady) {
            itemScan.phase = 'finalize';
            const vlmRes = await vlmPromise;
            if (runId !== scanRunId) return;
            const vlmItems = vlmRes?.usedRealLlm ? vlmRes.items || [] : [];
            if (vlmItems.length > 0) {
              const matchedPieceUids = new Set<string>();
              const unmatchedVlm: DetectedItem[] = [];

              for (const d of vlmItems) {
                let bestPiece: ScanPiece | null = null;
                let bestScore = -1;
                for (const p of initialPieces) {
                  if (matchedPieceUids.has(p.uid)) continue;
                  const compat = categoriesCompatible(p.category, d.category);
                  const iou = bboxIoU(p.bbox, d.bbox);
                  const score = (compat ? 1.0 : 0.0) + iou * 2.0;
                  if ((compat || iou > 0.25) && score > bestScore) {
                    bestScore = score;
                    bestPiece = p;
                  }
                }
                if (bestPiece) {
                  matchedPieceUids.add(bestPiece.uid);
                  bestPiece.name = d.name || bestPiece.name;
                  bestPiece.category = d.category || bestPiece.category;
                  bestPiece.color = d.color || bestPiece.color;
                  bestPiece.colorHex = d.colorHex || bestPiece.colorHex;
                  bestPiece.seasons = d.seasons?.length ? [...d.seasons] : bestPiece.seasons;
                  bestPiece.styleTags = d.styleTags?.length ? [...d.styleTags] : bestPiece.styleTags;
                  bestPiece.material = d.material || bestPiece.material;
                  bestPiece.svgType = d.svgType || bestPiece.svgType;
                  bestPiece.aiRawResult = d.aiRawResult || '';
                  bestPiece.originalImageUrl = vlmRes?.originalImageUrl || bestPiece.originalImageUrl;
                  bestPiece.duplicateOf = (d.similarity ?? 0) >= 92 ? (d.similarWardrobeName ?? null) : null;
                  if (bestPiece.duplicateOf) bestPiece.selected = false;
                } else {
                  unmatchedVlm.push(d);
                }
              }

              // Add extra layered/accessory pieces detected by VLM (e.g. jacket over shirt)
              for (const extra of unmatchedVlm) {
                if (!extra.bbox) continue;
                const extraPiece = pieceFromDetected(extra, vlmRes?.originalImageUrl || '');
                try {
                  const c = await cropImageRegion(file, extra.bbox, { name: `vlm-${extraPiece.uid}` });
                  extraPiece.cropFile = c.file;
                  extraPiece.cropDataUrl = c.dataUrl;
                  extraPiece.processedImageUrl = c.dataUrl;
                  extraPiece.cutoutStatus = 'running';
                  registerCutoutWaiter(extraPiece.uid);
                  itemScan.pieces.push(extraPiece);

                  const segExtra = await extractGarmentBySemanticMask(parsed, {
                    category: extraPiece.category,
                    name: extraPiece.name,
                    bbox: extraPiece.bbox,
                    filePrefix: extraPiece.uid,
                  });
                  if (segExtra) {
                    extraPiece.cutoutFile = segExtra.cutoutFile;
                    extraPiece.processedImageUrl = segExtra.cutoutDataUrl;
                    extraPiece.cutoutStatus = 'done';
                    extraPiece.cutoutEngine = 'segformer';
                  } else {
                    const gen = await tryBrowserCutout(c.file, 20000);
                    if (gen.cutoutFile && gen.cutoutDataUrl) {
                      extraPiece.cutoutFile = gen.cutoutFile;
                      extraPiece.processedImageUrl = gen.cutoutDataUrl;
                      extraPiece.cutoutStatus = 'done';
                      extraPiece.cutoutEngine = 'general';
                    } else {
                      extraPiece.cutoutStatus = 'failed';
                    }
                  }
                  settleCutout(extraPiece.uid);
                } catch {
                  settleCutout(extraPiece.uid);
                }
              }

              itemScan.usedRealLlm = true;
              itemScan.notice = `已自动拆分抠图并精准识别 ${itemScan.pieces.length} 件单品`;
            } else {
              itemScan.usedRealLlm = false;
              itemScan.notice = `已通过本地视觉分割自动拆出 ${itemScan.pieces.length} 件单品并完成抠图`;
            }
          } else {
            itemScan.usedRealLlm = false;
            itemScan.notice = `已通过本地视觉分割自动拆出 ${itemScan.pieces.length} 件单品并完成抠图`;
          }

          if (itemScan.pieces.length === 1 && itemScan.pieces[0].cutoutFile) {
            itemScan.uploadedCutoutDataUrl = itemScan.pieces[0].processedImageUrl;
            itemScan.viewMode = 'cutout';
          }
          itemScan.phase = 'done';
          itemScan.done = true;
          if (autoFlatLayEnabled.value && flatLayApiReady.value) {
            void runBatchFlatLayReconstruct(runId);
          }
          return;
        }
      }
    }
  } finally {
    disposeParsedClothesMap(parsed);
  }

  // Fallback Path A: Cloud VLM detected >= 2 items (e.g. collage/flat-lay grid of multiple clothes without human)
  if (llmReady) {
    itemScan.phase = 'category';
    const vlmRes = await vlmPromise;
    if (runId !== scanRunId) return;
    const detected = vlmRes?.usedRealLlm ? vlmRes.items || [] : [];
    if (detected.length >= 2) {
      itemScan.phase = 'cutout';
      const pieces = detected.map((d) => pieceFromDetected(d, vlmRes?.originalImageUrl || ''));
      await Promise.all(
        detected.map(async (d, i) => {
          if (!d.bbox) return;
          try {
            const crop = await cropImageRegion(file, d.bbox, { name: `piece-${i + 1}` });
            pieces[i].cropFile = crop.file;
            pieces[i].cropDataUrl = crop.dataUrl;
            pieces[i].processedImageUrl = crop.dataUrl;
            pieces[i].cutoutStatus = 'pending';
            registerCutoutWaiter(pieces[i].uid);
          } catch {
            // Keep placeholder
          }
        })
      );
      if (runId !== scanRunId) return;
      itemScan.usedRealLlm = true;
      itemScan.notice = `已自动识别出 ${detected.length} 件单品`;
      itemScan.pieces = pieces;
      itemScan.phase = 'done';
      itemScan.done = true;
      void runPieceCutouts(runId, file).then(() => {
        if (runId === scanRunId && autoFlatLayEnabled.value && flatLayApiReady.value) {
          void runBatchFlatLayReconstruct(runId);
        }
      });
      return;
    }
  }

  // Fallback Path B: Single flat-lay / hanging garment (@imgly general cutout + recognize-item)
  itemScan.phase = 'bg';
  const cutoutRes = await trySmartSingleCutout(file, cutoutEngineMode.value, 'top', '', 24000);
  if (runId !== scanRunId) return;
  itemScan.uploadedCutoutDataUrl = cutoutRes.cutoutDataUrl;

  itemScan.phase = 'finalize';
  const fd = new FormData();
  fd.append('file', file);
  if (cutoutRes.cutoutFile) fd.append('cutoutFile', cutoutRes.cutoutFile);
  fd.append('sourceType', 'photo');
  const result = await visionApi.recognizeItem(fd);
  if (runId !== scanRunId) return;

  itemScan.usedRealLlm = result.usedRealLlm;
  itemScan.notice = result.usedRealLlm ? result.notice || '' : '单件已自动抠图（未配置模型 API Key，可手动微调名称）';
  itemScan.pieces = [
    makePiece({
      name: result.name,
      category: result.category,
      color: result.color,
      colorHex: result.colorHex || '#EFECE6',
      seasons: result.seasons?.length ? [...result.seasons] : ['春', '秋'],
      styleTags: result.styleTags?.length ? [...result.styleTags] : ['极简通勤'],
      material: result.material || '',
      svgType: result.svgType || 'tshirt',
      originalImageUrl: result.originalImageUrl,
      processedImageUrl: result.processedImageUrl,
      cropDataUrl: itemScan.uploadedOriginalDataUrl,
      cutoutStatus: cutoutRes.cutoutFile ? 'done' : 'failed',
      cutoutEngine: cutoutRes.engineUsed,
      aiRawResult: result.aiRawResult || '',
    }),
  ];
  itemScan.phase = 'done';
  itemScan.done = true;
  itemScan.viewMode = result.cutoutFallback || !cutoutRes.cutoutDataUrl ? 'original' : 'cutout';
  if (autoFlatLayEnabled.value && flatLayApiReady.value && itemScan.pieces[0]) {
    void reconstructPieceFlatLay(itemScan.pieces[0], runId, true);
  }
}

async function scanSample(sample: ScanSample) {
  itemScan.phase = 'bg';
  await sleep(280);
  itemScan.phase = 'category';
  await sleep(280);
  itemScan.phase = 'finalize';
  await sleep(280);
  itemScan.usedRealLlm = false;
  itemScan.notice = sample.pieces.length > 1 ? `内置演示 · 已拆出 ${sample.pieces.length} 件单品` : '内置演示';
  itemScan.pieces = sample.pieces.map((p) =>
    makePiece({
      name: p.name,
      category: p.category,
      color: p.color,
      colorHex: p.colorHex,
      seasons: [...p.seasons],
      styleTags: [...p.styleTags],
      material: '精选混纺',
      price: p.price ?? '',
      svgType: p.svgType,
      processedImageUrl: `svg://${p.svgType}`,
      cutoutStatus: 'done',
    })
  );
  itemScan.phase = 'done';
  itemScan.done = true;
}

async function startItemScan() {
  if (itemScan.isScanning || !hasSource.value) return;
  itemScan.isScanning = true;
  itemScan.done = false;
  itemScan.pieces = [];
  itemScan.phase = 'bg';
  visionStore.scanProgress.start('正在初始化 SegFormer 分割与 VLM 识别…');

  try {
    if (selectedFile.value) await scanUploadedPhoto(selectedFile.value);
    else if (currentSample.value) await scanSample(currentSample.value);
    await visionStore.scanProgress.finish();
  } catch (e: any) {
    visionStore.scanProgress.fail();
    toast.show(e.message || '识别失败，请检查图片格式或 API Key 配置');
    itemScan.phase = 'idle';
  } finally {
    itemScan.isScanning = false;
  }
}

function toggleAll() {
  const next = !allSelected.value;
  selectablePieces.value.forEach((p) => {
    p.selected = next;
  });
}

function togglePieceSeason(p: ScanPiece, s: string) {
  const idx = p.seasons.indexOf(s);
  if (idx > -1) p.seasons.splice(idx, 1);
  else p.seasons.push(s);
  p.seasons.sort((a, b) => SEASON_OPTIONS.indexOf(a) - SEASON_OPTIONS.indexOf(b));
  p.corrected = true;
}

function removeTag(p: ScanPiece, index: number) {
  p.styleTags.splice(index, 1);
  p.corrected = true;
}

function addTag(p: ScanPiece, raw?: string) {
  const v = (raw ?? p.newTag).trim();
  if (v && !p.styleTags.includes(v)) {
    p.styleTags.push(v);
    p.corrected = true;
  }
  p.newTag = '';
}

function onTagEnter(e: KeyboardEvent, p: ScanPiece) {
  if (e.isComposing) return;
  addTag(p);
}

function tagSuggestions(p: ScanPiece) {
  return ALL_STYLE_OPTIONS.filter((t) => !p.styleTags.includes(t)).slice(0, 5);
}

function setPieceColor(p: ScanPiece, sw: (typeof COLOR_SWATCHES)[number]) {
  p.color = sw.name;
  p.colorHex = sw.hex;
  p.corrected = true;
}

function summaryLine(p: ScanPiece) {
  if (p.saved) return '已添加到衣橱';
  if (p.duplicateOf) return `衣橱已有相似「${p.duplicateOf}」，已默认不勾选`;
  const seasonText = p.seasons.map((s) => `${s}季`).join('、');
  const tags = p.styleTags.filter((t) => t !== '日常百搭').slice(0, 2);
  return [seasonText, ...tags].filter(Boolean).join(' · ') || '点击补充季节与风格';
}

async function saveSelectedPieces() {
  const targets = selectablePieces.value.filter((p) => p.selected);
  if (!targets.length || savingItem.value) return;
  savingItem.value = true;
  let ok = 0;
  let failed = 0;
  let lastError = '';
  let imageFallbacks = 0;
  for (const p of targets) {
    try {
      let originalUrl = p.originalImageUrl;
      let processedUrl = p.processedImageUrl;
      const usingAiFlatLay =
        p.activeVisualSource === 'flatlay' &&
        !!p.flatLayStudioUrl &&
        p.cutoutEngine === 'ai_flatlay';
      if (usingAiFlatLay && p.flatLayStudioUrl) {
        processedUrl = p.flatLayStudioUrl;
        originalUrl = p.flatLayWhiteBgUrl || p.originalImageUrl || p.flatLayStudioUrl;
      } else if (p.cropFile) {
        await waitForPieceCutout(p);
        processedUrl = `svg://${p.svgType}`;
        try {
          const fd = new FormData();
          fd.append('file', p.cropFile);
          if (p.cutoutFile) fd.append('cutoutFile', p.cutoutFile);
          const stored = await visionApi.storeItemImage(fd);
          originalUrl = stored.originalImageUrl;
          processedUrl = stored.processedImageUrl;
        } catch {
          imageFallbacks += 1;
        }
      }
      if (processedUrl.startsWith('data:')) processedUrl = `svg://${p.svgType}`;
      await wardrobeStore.createItem({
        name: p.name.trim() || '未命名衣物',
        category: p.category,
        subCategory: p.subCategory?.trim() || undefined,
        color: p.color,
        colorHex: p.colorHex,
        seasons: p.seasons.length ? [...p.seasons] : ['春', '秋'],
        styleTags: p.styleTags.length ? [...p.styleTags] : ['日常百搭'],
        material: p.material || undefined,
        price: p.price !== '' && Number(p.price) >= 0 ? Number(p.price) : undefined,
        svgType: p.svgType,
        originalImageUrl: originalUrl || undefined,
        processedImageUrl: processedUrl || `svg://${p.svgType}`,
        sourceType: currentSample.value?.sourceType || 'photo',
        isManuallyCorrected: p.corrected,
        aiRawResult: p.aiRawResult || undefined,
      });
      p.saved = true;
      p.selected = false;
      p.expanded = false;
      ok += 1;
    } catch (e: any) {
      failed += 1;
      lastError = e?.message || '入库失败';
    }
  }
  savingItem.value = false;
  visionStore.saveDraftToSession();
  if (ok > 0) {
    toast.show(
      `已添加 ${ok} 件到衣橱${failed ? `，${failed} 件失败` : ''}${imageFallbacks ? `（${imageFallbacks} 件图片上传失败，已用占位图）` : ''}`,
      '去衣橱查看',
      () => router.push('/wardrobe')
    );
  } else {
    toast.show(lastError || '入库失败');
  }
}

function toggleExpand(p: ScanPiece) {
  if (detailViewMode.value) {
    p.moreOpen = !p.moreOpen;
    return;
  }
  const next = !p.expanded;
  itemScan.pieces.forEach((x) => {
    x.expanded = false;
  });
  p.expanded = next;
}

function restartScan() {
  selectedFile.value = null;
  itemScan.sampleId = null;
  itemScan.uploadedOriginalDataUrl = null;
  resetScanResult();
}

// ==================== 模式 B：穿搭灵感街拍拆解 ====================
const inspFileInputRef = ref<HTMLInputElement | null>(null);
const inspirationState = visionStore.inspoState;
if (!inspirationState.userQuery) {
  inspirationState.userQuery = INSPIRATION_PRESETS[0].defaultQuery;
}
if (!inspirationState.budget || inspirationState.budget === 300) {
  inspirationState.budget = Number(wardrobeStore.preference.budgetLimit) || 300;
}

const inspUploadedPreview = computed(() => inspirationState.previewUrl);
const currentPreset = computed(() => INSPIRATION_PRESETS[inspirationState.presetIdx]);

function triggerInspUpload() {
  inspFileInputRef.value?.click();
}

function handleInspFileUpload(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  if (!file.type.startsWith('image/')) {
    toast.show('仅支持上传 JPG / PNG / WEBP 街拍图片');
    return;
  }
  inspirationState.file = file;
  const reader = new FileReader();
  reader.onload = (ev) => {
    inspirationState.previewUrl = String(ev.target?.result || '');
  };
  reader.readAsDataURL(file);
  input.value = '';
  runInspirationAnalysis();
}

function selectInspirationPreset(idx: number) {
  inspirationState.file = null;
  inspirationState.previewUrl = null;
  inspirationState.presetIdx = idx;
  inspirationState.activeHotspot = 0;
  inspirationState.userQuery = INSPIRATION_PRESETS[idx].defaultQuery;
  runInspirationAnalysis();
}

async function runInspirationAnalysis() {
  inspirationState.isAnalyzing = true;
  inspirationState.loaded = true;
  visionStore.inspoProgress.start('正在解析街拍造型与单品类别…');
  try {
    const fd = new FormData();
    if (inspirationState.file) {
      fd.append('file', inspirationState.file);
    } else {
      fd.append('presetId', currentPreset.value.id);
    }
    fd.append('userQuery', inspirationState.userQuery || '');
    fd.append('budgetLimit', String(inspirationState.budget || 300));
    const res = await visionApi.analyzeInspiration(fd);
    inspirationState.overallStyle = res.overallStyle;
    inspirationState.items = res.items || [];
    inspirationState.notice = res.notice || '';
    inspirationState.activeHotspot = 0;
    inspirationState.done = true;
    expandedOwnedShopMap.value = {};
    await visionStore.inspoProgress.finish();
  } catch (e: any) {
    visionStore.inspoProgress.fail();
    toast.show(e.message || '街拍灵感拆解失败');
  } finally {
    inspirationState.isAnalyzing = false;
  }
}

function ensureInspirationLoaded() {
  if (inspirationState.loaded) return;
  inspirationState.loaded = true;
  runInspirationAnalysis();
}

function consumeIncomingHandoff() {
  const file = visionStore.consumePendingIncomingFile();
  if (!file) return;
  scanMode.value = 'item';
  selectedFile.value = file;
  itemScan.sampleId = null;
  resetScanResult();
  const reader = new FileReader();
  reader.onload = (ev) => {
    itemScan.uploadedOriginalDataUrl = String(ev.target?.result || '');
    void startItemScan();
  };
  reader.readAsDataURL(file);
}

onMounted(() => {
  syncRouteScanMode();
  if (scanMode.value === 'inspiration') ensureInspirationLoaded();
  preloadSegFormerSession();
  consumeIncomingHandoff();
});

onActivated(() => {
  syncRouteScanMode();
  if (scanMode.value === 'inspiration') ensureInspirationLoaded();
  if (itemScan.pieces.some((p) => p.flatLayStatus === 'running')) {
    void aiJobsStore.refreshJobs();
  }
  consumeIncomingHandoff();
});

watch(
  () => visionStore.pendingIncomingFile,
  (f) => {
    if (f) consumeIncomingHandoff();
  }
);

watch(scanMode, (m) => {
  if (m === 'inspiration') ensureInspirationLoaded();
  if (m === 'item') preloadSegFormerSession();
});

function toggleOwnedShopLinks(idx: number) {
  expandedOwnedShopMap.value = {
    ...expandedOwnedShopMap.value,
    [idx]: !expandedOwnedShopMap.value[idx],
  };
}

async function extractStreetSnapPieceFiles(
  file: File,
  bbox?: BoundingBox | null,
  slug = 'street-piece'
): Promise<{ cropFile: File | null; cutoutFile: File | null }> {
  try {
    let cropFile: File | null = null;
    if (bbox && bbox.w > 0.03 && bbox.h > 0.03) {
      const cropped = await cropImageRegion(file, bbox, { padding: 0.06, name: slug });
      cropFile = cropped.file;
    } else {
      cropFile = file;
    }
    const cutout = await tryBrowserCutout(cropFile, 16000);
    return { cropFile, cutoutFile: cutout?.cutoutFile || null };
  } catch {
    return { cropFile: null, cutoutFile: null };
  }
}

async function saveInspirationItemToCloset(item: any, idx: number) {
  if (savingInspoItemIdx.value !== null) return;
  savingInspoItemIdx.value = idx;
  try {
    let processedImageUrl = `svg://${item.svgType || 'tshirt'}`;
    let originalImageUrl: string | undefined;
    if (inspirationState.file) {
      toast.show(`正在为「${item.name}」生成透明抠图并收入衣橱…`);
      const { cropFile, cutoutFile } = await extractStreetSnapPieceFiles(
        inspirationState.file,
        item.bbox,
        `street-${idx + 1}`
      );
      if (cropFile || cutoutFile) {
        try {
          const fd = new FormData();
          fd.append('file', cropFile || cutoutFile!);
          if (cutoutFile) fd.append('cutoutFile', cutoutFile);
          const stored = await visionApi.storeItemImage(fd);
          processedImageUrl = stored.processedImageUrl;
          originalImageUrl = stored.originalImageUrl;
        } catch {
          // Graceful fallback to studio illustration
        }
      }
    }
    await wardrobeStore.createItem({
      name: item.name,
      category: item.category || 'top',
      color: item.color || '米白',
      colorHex: item.colorHex || '#EFECE6',
      seasons: ['春', '秋'],
      styleTags: item.styleTags?.length ? item.styleTags : ['街拍灵感'],
      svgType: item.svgType || 'tshirt',
      processedImageUrl,
      originalImageUrl,
      sourceType: 'screenshot',
    });
    toast.show(
      processedImageUrl.startsWith('/uploads/')
        ? `已将「${item.name}」的实拍抠图收入衣橱`
        : `已将「${item.name}」收入衣橱`
    );
  } catch (e: any) {
    toast.show(e?.message || '收入衣橱失败');
  } finally {
    savingInspoItemIdx.value = null;
  }
}

async function remixSelectedPiecesToLookbook() {
  const chosen = itemScan.pieces.filter((p) => p.selected && !p.saved);
  if (!chosen.length || remixingStudio.value) return;
  const candidates: RemixDraftCandidate[] = chosen.slice(0, 8).map((p) => {
    const useFlatLay = p.activeVisualSource === 'flatlay' && Boolean(p.flatLayStudioUrl);
    return {
      name: p.name,
      category: p.category || 'top',
      color: p.color || '米白',
      colorHex: p.colorHex || '#EFECE6',
      seasons: p.seasons?.length ? [...p.seasons] : ['春', '秋'],
      styleTags: p.styleTags?.length ? [...p.styleTags] : ['灵感 Remix'],
      material: p.material,
      svgType: p.svgType,
      cropFile: useFlatLay ? null : p.cropFile,
      cutoutFile: useFlatLay ? null : p.cutoutFile,
      processedImageUrl: useFlatLay
        ? p.flatLayStudioUrl
        : p.processedImageUrl && !p.processedImageUrl.startsWith('data:') && !p.processedImageUrl.startsWith('svg://')
          ? p.processedImageUrl
          : undefined,
      searchKeywords: `${p.color || ''} ${p.name}`.trim(),
    };
  });
  await sendToLookbookRemix({
    themeTitle: `抠图 Remix · ${chosen[0]?.name || '多件试穿'}`.slice(0, 28),
    sceneTag: '抠图画板试穿',
    sourceLabel: '来自 AI 抠图工作台',
    candidates,
    targetMode: 'collage',
  });
}

async function remixStreetSnapToLookbook() {
  if (!inspirationState.items.length || preparingInspoRemix.value || remixingStudio.value) return;
  preparingInspoRemix.value = true;
  let parsed: ParsedClothesMap | null = null;
  try {
    const segByCat = new Map<string, { cropFile: File; cutoutFile: File }>();
    if (inspirationState.file) {
      toast.show('正在为街拍单品生成透明抠图并送入画板试穿…');
      try {
        parsed = await parseClothesSemanticMap(inspirationState.file, 45000);
        const specs = planGarmentsFromSemanticMap(parsed);
        for (const spec of specs) {
          const disc = await extractDiscoveredGarment(parsed, spec, 'street-remix');
          if (disc && !segByCat.has(disc.category)) {
            segByCat.set(disc.category, { cropFile: disc.cropFile, cutoutFile: disc.cutoutFile });
          }
        }
      } catch {
        // Fallback to per-bbox crop cutout below
      }
    }

    const candidates: RemixDraftCandidate[] = [];
    for (let i = 0; i < Math.min(inspirationState.items.length, 6); i++) {
      const item = inspirationState.items[i];
      let cropFile: File | null = null;
      let cutoutFile: File | null = null;

      if (inspirationState.file) {
        const segHit = segByCat.get(item.category);
        if (segHit) {
          cropFile = segHit.cropFile;
          cutoutFile = segHit.cutoutFile;
          segByCat.delete(item.category);
        } else if (item.bbox) {
          const extracted = await extractStreetSnapPieceFiles(inspirationState.file, item.bbox, `snap-${i + 1}`);
          cropFile = extracted.cropFile;
          cutoutFile = extracted.cutoutFile;
        }
      }

      candidates.push({
        name: item.name,
        category: item.category || 'top',
        color: item.color || '米白',
        colorHex: item.colorHex || '#EFECE6',
        svgType: item.svgType,
        cropFile,
        cutoutFile,
        searchKeywords: item.searchQuery || `${item.color || ''} ${item.name}`.trim(),
        styleTags: item.styleTags?.length ? item.styleTags : ['街拍 Remix'],
      });
    }

    await sendToLookbookRemix({
      themeTitle: `街拍 Remix · ${(inspirationState.overallStyle || '灵感造型').slice(0, 18)}`,
      sceneTag: '街拍抠图试穿',
      sourceLabel: '来自街拍找同款拆解',
      candidates,
      targetMode: 'collage',
    });
  } finally {
    disposeParsedClothesMap(parsed);
    preparingInspoRemix.value = false;
  }
}

function sleep(ms: number) {
  return new Promise((r) => setTimeout(r, ms));
}
</script>

<template>
  <section class="space-y-5">
    <!-- 模式切换 -->
    <div class="flex justify-center">
      <div class="inline-flex p-1 rounded-full bg-[#F5F5F5]" role="tablist" aria-label="识别模式">
        <button
          role="tab"
          :aria-selected="scanMode === 'item'"
          @click="scanMode = 'item'"
          class="px-5 py-2 rounded-full text-[13px] font-medium transition"
          :class="scanMode === 'item' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
        >
          录入衣物
        </button>
        <button
          role="tab"
          :aria-selected="scanMode === 'inspiration'"
          @click="scanMode = 'inspiration'"
          class="px-5 py-2 rounded-full text-[13px] font-medium transition"
          :class="scanMode === 'inspiration' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
        >
          街拍找同款
        </button>
      </div>
    </div>

    <!-- ==================== 录入衣物：截图自动拆衣抠图分类 ==================== -->
    <div v-if="scanMode === 'item'" class="grid grid-cols-1 lg:grid-cols-12 gap-5 items-start">
      <!-- 左：原图/上传区 -->
      <div class="lg:col-span-5 bg-white rounded-3xl border border-black/[0.08] p-5 flex flex-col gap-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div
            class="inline-flex p-0.5 rounded-full bg-[#F5F5F5] text-[11.5px]"
            role="group"
            aria-label="抠图引擎切换"
          >
            <button
              v-for="eng in CUTOUT_ENGINE_OPTIONS"
              :key="eng.key"
              type="button"
              :title="eng.hint"
              @click="switchCutoutEngine(eng.key)"
              class="px-2.5 py-1 rounded-full font-medium transition"
              :class="cutoutEngineMode === eng.key ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
            >
              {{ eng.label }}
            </button>
          </div>

          <div class="flex flex-wrap items-center gap-1.5">
            <button
              type="button"
              @click="toggleAutoFlatLay"
              :title="
                flatLayApiReady
                  ? '本地秒拆后自动调用云端 AI 补全遮挡并重建纯白底平整棚拍图'
                  : '需先在设置中配置百炼 VTON 或通用生图通道'
              "
              class="inline-flex items-center gap-1 px-2.5 py-1 rounded-full border text-[11.5px] font-medium transition"
              :class="
                autoFlatLayEnabled
                  ? 'bg-black text-white border-black'
                  : 'bg-[#F5F5F5] text-[#555555] border-transparent hover:border-black/20 hover:text-black'
              "
            >
              <AppIcon name="sparkles" :size="11" />
              {{ autoFlatLayEnabled ? '自动棚拍重建' : '极速抠图' }}
            </button>

            <div v-if="itemScan.done && itemScan.uploadedCutoutDataUrl" class="inline-flex p-0.5 rounded-full bg-[#F5F5F5] text-[11.5px]">
              <button
                type="button"
                @click="itemScan.viewMode = 'original'"
                class="px-2.5 py-1 rounded-full font-medium transition"
                :class="itemScan.viewMode === 'original' ? 'bg-black text-white' : 'text-[#666666]'"
              >
                原图
              </button>
              <button
                type="button"
                @click="itemScan.viewMode = 'cutout'"
                class="px-2.5 py-1 rounded-full font-medium transition"
                :class="itemScan.viewMode === 'cutout' ? 'bg-black text-white' : 'text-[#666666]'"
              >
                抠图
              </button>
            </div>
          </div>
        </div>

        <input ref="fileInputRef" type="file" accept="image/*" class="hidden" @change="handleFileUpload" />

        <div
          class="relative rounded-2xl overflow-hidden aspect-[4/3] lg:aspect-[4/4.6] flex items-center justify-center"
          :class="
            hasSource
              ? itemScan.done && itemScan.viewMode === 'cutout'
                ? 'cutout-checker'
                : 'bg-[#F5F5F5]'
              : 'bg-[#FAFAFA] border border-dashed border-black/[0.16]'
          "
        >
          <button
            v-if="!hasSource"
            type="button"
            @click="triggerFileUpload"
            class="w-full h-full flex flex-col items-center justify-center text-center p-6 hover:bg-[#F5F5F5] transition"
          >
            <span class="w-12 h-12 rounded-full bg-white border border-black/[0.08] flex items-center justify-center mb-3 text-black">
              <AppIcon name="upload" :size="20" />
            </span>
            <span class="text-[14.5px] font-semibold text-black">上传任意穿搭截图或衣物照片</span>
            <span class="text-[12px] text-[#666666] mt-1.5 max-w-[240px] leading-relaxed">
              自动去除背景与人像，把上衣、裤子、鞋子、包袋逐件抠出并分类
            </span>
            <span class="mt-4 px-5 py-2 rounded-full bg-black text-white text-[13px] font-medium">选择照片 / 截图</span>
          </button>

          <template v-else>
            <img
              v-if="itemScan.uploadedOriginalDataUrl"
              :src="
                itemScan.viewMode === 'cutout' && itemScan.uploadedCutoutDataUrl
                  ? itemScan.uploadedCutoutDataUrl
                  : itemScan.uploadedOriginalDataUrl
              "
              alt="已上传的照片"
              class="max-w-full max-h-full object-contain"
            />
            <div
              v-else-if="currentSample"
              class="w-full px-6 flex items-center justify-center gap-3"
              :aria-label="`示例：${currentSample.shortLabel}`"
            >
              <div
                v-for="p in currentSample.pieces"
                :key="p.svgType"
                class="aspect-square"
                :class="currentSample.pieces.length > 1 ? 'w-1/3' : 'w-3/5'"
              >
                <GarmentSvg :type="p.svgType" :color="p.colorHex" class="w-full h-full" />
              </div>
            </div>

            <!-- Scanning Overlay -->
            <div v-if="itemScan.isScanning" class="absolute inset-0 z-20 bg-white/35 backdrop-blur-[1px] overflow-hidden">
              <div class="scan-beam w-full h-16 bg-gradient-to-b from-transparent via-black/10 to-black/25 border-b-2 border-black" />
              <div
                class="absolute bottom-4 left-1/2 -translate-x-1/2 px-4 py-1.5 rounded-full bg-black text-white text-[12px] font-medium whitespace-nowrap inline-flex items-center gap-1.5 shadow-float"
                role="status"
                aria-live="polite"
              >
                <AppIcon :name="itemScan.phase === 'category' ? 'tag' : 'scissors'" :size="13" />
                {{ phaseBannerText }}
              </div>
            </div>
          </template>
        </div>

        <!-- 示例：仅在未上传照片时显示 -->
        <div v-if="!itemScan.uploadedOriginalDataUrl" class="space-y-2">
          <span class="block text-[12px] text-[#666666]">试试内置示例</span>
          <div class="flex flex-wrap gap-2">
            <button
              v-for="s in SAMPLES"
              :key="s.id"
              type="button"
              @click="selectScanSample(s)"
              :disabled="itemScan.isScanning"
              class="px-3.5 py-1.5 rounded-full border text-[12px] font-medium transition disabled:opacity-50"
              :class="
                currentSample?.id === s.id
                  ? 'border-black bg-black text-white'
                  : 'border-black/[0.08] bg-white text-black hover:border-black/30'
              "
            >
              {{ s.shortLabel }}
            </button>
          </div>
        </div>

        <div v-if="hasSource && !itemScan.isScanning" class="flex items-center gap-2">
          <button
            type="button"
            @click="startItemScan"
            class="flex-1 py-2.5 rounded-full bg-[#F5F5F5] hover:bg-[#EBEBEB] text-black text-[13px] font-medium transition flex items-center justify-center gap-1.5"
          >
            <AppIcon name="refresh" :size="14" />
            重新识别
          </button>
          <button
            type="button"
            @click="triggerFileUpload"
            class="flex-1 py-2.5 rounded-full bg-[#F5F5F5] hover:bg-[#EBEBEB] text-black text-[13px] font-medium transition flex items-center justify-center gap-1.5"
          >
            <AppIcon name="upload" :size="14" />
            {{ itemScan.uploadedOriginalDataUrl ? '换一张截图' : '上传照片' }}
          </button>
        </div>
      </div>

      <!-- 右：Acloset 风格自动拆件抠图清单 -->
      <div class="lg:col-span-7 bg-white rounded-3xl border border-black/[0.08] p-5 md:p-6 flex flex-col min-h-[420px]">
        <!-- Top Header: Status or Result Count + Detail View Toggle -->
        <div class="flex items-center justify-between gap-3 pb-3 border-b border-black/[0.06]">
          <div class="flex items-center gap-2 min-w-0">
            <template v-if="itemScan.isScanning">
              <AppIcon
                :name="itemScan.phase === 'category' ? 'tag' : itemScan.phase === 'finalize' ? 'sparkles' : 'scissors'"
                :size="16"
                class="text-black shrink-0"
              />
              <h3 class="text-[15.5px] font-semibold text-black truncate">{{ phaseBannerText }}</h3>
            </template>
            <template v-else>
              <h3 class="text-[16px] font-semibold text-black">识别结果</h3>
              <span v-if="itemScan.done" class="font-mono text-[12px] text-[#666666]">
                共 {{ itemScan.pieces.length }} 件
              </span>
            </template>
          </div>

          <div class="flex items-center gap-2 shrink-0">
            <button
              v-if="itemScan.done && selectedFile && selectablePieces.length > 0"
              type="button"
              @click="runBatchFlatLayReconstruct()"
              :disabled="batchFlatLayRunning"
              :title="
                flatLayApiReady
                  ? '将全部未重建单品转为完整平整的纯白电商棚拍图（补全遮挡部位）'
                  : '点击前往配置生图/百炼模型'
              "
              class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full border text-[12px] font-medium transition disabled:opacity-60"
              :class="
                batchFlatLayRunning
                  ? 'bg-black text-white border-black'
                  : 'bg-[#FAFAFA] text-black border-black/[0.12] hover:border-black hover:bg-black hover:text-white'
              "
            >
              <AppIcon v-if="batchFlatLayRunning" name="loader" :size="12" class="animate-spin" />
              <AppIcon v-else name="sparkles" :size="12" />
              {{ batchFlatLayRunning ? '棚拍重建中…' : '✨ 全部转棚拍图' }}
            </button>
            <button
              v-if="itemScan.done && itemScan.pieces.length > 0"
              type="button"
              @click="detailViewMode = !detailViewMode"
              class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full border text-[12px] font-medium transition shrink-0"
              :class="
                detailViewMode
                  ? 'bg-black text-white border-black'
                  : 'bg-white text-black border-black/[0.12] hover:border-black'
              "
            >
              <AppIcon :name="detailViewMode ? 'list' : 'layout-grid'" :size="13" />
              {{ detailViewMode ? '简洁视图' : '详细视图' }}
            </button>
          </div>
        </div>

        <!-- Simulated Progress Bars & Draft Recovery Notice -->
        <div
          v-if="hasRestoredDraft && itemScan.pieces.length > 0 && !itemScan.isScanning"
          class="mt-3 px-3.5 py-2.5 rounded-2xl bg-[#FAFAFA] border border-black/[0.08] flex items-center justify-between gap-3 text-[12px]"
        >
          <span class="text-black">已自动恢复上次未入库的识别草稿（切页或刷新不丢失）</span>
          <button
            type="button"
            @click="restartScan"
            class="shrink-0 px-2.5 py-1 rounded-full bg-white border border-black/15 hover:border-black text-black text-[11px] font-medium transition"
          >
            清空草稿
          </button>
        </div>

        <div v-if="visionStore.scanProgress.active" class="mt-3">
          <AltaProgressBar
            :progress="visionStore.scanProgress.progress"
            :label="visionStore.scanProgress.label"
            :elapsed-sec="visionStore.scanProgress.elapsedSec"
            variant="inline"
          />
        </div>

        <div v-if="visionStore.flatLayProgress.active" class="mt-3">
          <AltaProgressBar
            :progress="visionStore.flatLayProgress.progress"
            :label="visionStore.flatLayProgress.label"
            :elapsed-sec="visionStore.flatLayProgress.elapsedSec"
            sublabel="任务已入库后台队列，切换其他页面不中断，完成后自动替换单品卡图。"
            variant="inline"
          />
        </div>

        <!-- Select All / Delete Bar (Matches 2.mp4 00:19) -->
        <div
          v-if="itemScan.done && selectablePieces.length > 0"
          class="flex items-center justify-between py-2.5 text-[12.5px] border-b border-black/[0.04]"
        >
          <button
            type="button"
            @click="toggleAll"
            class="inline-flex items-center gap-2 text-black font-medium"
          >
            <span
              class="w-4.5 h-4.5 w-[18px] h-[18px] rounded-[5px] border flex items-center justify-center transition"
              :class="allSelected ? 'bg-black border-black text-white' : 'bg-white border-black/30'"
            >
              <AppIcon v-if="allSelected" name="check" :size="11" />
            </span>
            全选
          </button>

          <button
            type="button"
            @click="removeSelectedPieces"
            :disabled="selectedCount === 0"
            class="text-[#666666] hover:text-black disabled:opacity-35 transition"
          >
            删除
          </button>
        </div>

        <!-- Subtle Notice Line -->
        <p v-if="itemScan.done && itemScan.notice" class="mt-2.5 text-[12px] leading-relaxed text-[#666666]">
          {{ itemScan.notice }}
          <button
            v-if="!itemScan.usedRealLlm && itemScan.uploadedOriginalDataUrl"
            type="button"
            @click="router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })"
            class="ml-1 font-medium text-black underline underline-offset-4"
          >
            配置 API Key 升级精细命名
          </button>
        </p>

        <!-- Empty State -->
        <div
          v-if="!itemScan.done && !itemScan.isScanning && itemScan.pieces.length === 0"
          class="mt-4 flex-1 min-h-[260px] rounded-2xl bg-[#FAFAFA] border border-dashed border-black/[0.14] flex flex-col items-center justify-center text-center px-6"
        >
          <AppIcon name="scissors" :size="24" class="text-black/30 mb-2.5" />
          <p class="text-[13.5px] font-medium text-black">上传截图后，衣服 / 裤子 / 鞋子会自动拆出在这里</p>
          <p class="text-[12px] text-[#777777] mt-1">支持直接相册截屏、小红书穿搭图或单品平铺图</p>
        </div>

        <!-- Initial Skeleton (Before SegFormer finishes discovering pieces) -->
        <ul
          v-else-if="itemScan.isScanning && itemScan.pieces.length === 0"
          class="mt-4 space-y-4"
          aria-busy="true"
        >
          <li v-for="n in 3" :key="n" class="flex items-center gap-3.5 animate-pulse">
            <span class="w-5 h-5 rounded-md bg-[#EDEDED]" />
            <span class="relative w-16 h-16 rounded-2xl bg-[#EDEDED] overflow-hidden cutout-shimmer" />
            <span class="flex-1 space-y-2">
              <span class="block h-4 w-16 rounded-md bg-[#EDEDED]" />
              <span class="block h-3.5 w-2/5 rounded bg-[#EDEDED]" />
              <span class="block h-3 w-1/3 rounded bg-[#F5F5F5]" />
            </span>
          </li>
        </ul>

        <!-- Progressive Pieces Checklist (Shows Live Shimmer Wipe While Cutting Out, Then Clean Cutout + Magic Wand) -->
        <ul v-else class="mt-1 divide-y divide-black/[0.06]">
          <li v-for="p in itemScan.pieces" :key="p.uid" class="py-3.5" :class="p.saved ? 'opacity-55' : ''">
            <div class="flex items-center gap-3.5">
              <!-- Checkbox -->
              <button
                type="button"
                role="checkbox"
                :aria-checked="p.selected || p.saved"
                :aria-label="`选择 ${p.name}`"
                :disabled="p.saved || itemScan.isScanning"
                @click="p.selected = !p.selected"
                class="w-[20px] h-[20px] rounded-[6px] border flex items-center justify-center shrink-0 transition"
                :class="
                  p.saved
                    ? 'bg-[#F5F5F5] border-black/[0.08] text-[#666666]'
                    : p.selected
                      ? 'bg-black border-black text-white'
                      : 'bg-white border-black/25 hover:border-black'
                "
              >
                <AppIcon v-if="p.selected || p.saved" name="check" :size="12" />
              </button>

              <!-- Garment Cutout Thumbnail + Shimmer Wipe + Magic Wand Edit Trigger -->
              <div
                class="relative w-16 h-16 rounded-2xl bg-[#F5F5F5] ring-1 ring-inset ring-black/[0.05] p-1.5 shrink-0 overflow-hidden"
                :class="[
                  !p.selected && !p.saved && p.duplicateOf ? 'opacity-50' : '',
                  p.cutoutStatus === 'running' || p.flatLayStatus === 'running' ? 'cutout-shimmer' : '',
                ]"
                :title="
                  p.flatLayStatus === 'running'
                    ? '正在生成平整棚拍图…'
                    : p.cutoutStatus === 'running'
                      ? '正在移除背景…'
                      : '点击右下角魔棒可精修抠图'
                "
              >
                <GarmentVisual :image-url="p.processedImageUrl" :svg-type="p.svgType" :color-hex="p.colorHex" :alt="p.name" />
                <button
                  v-if="!p.saved && p.cutoutStatus !== 'running' && p.flatLayStatus !== 'running' && !p.processedImageUrl.startsWith('svg://')"
                  type="button"
                  @click.stop="openMaskEditorForPiece(p)"
                  aria-label="精修抠图"
                  title="手动画笔精修抠图"
                  class="absolute bottom-1 right-1 w-6 h-6 rounded-full bg-black/85 hover:bg-black text-white flex items-center justify-center shadow-sm transition active:scale-95"
                >
                  <AppIcon name="wand" :size="11" />
                </button>
              </div>

              <!-- Metadata Summary -->
              <button
                type="button"
                class="min-w-0 flex-1 flex items-center gap-2 text-left"
                :class="!p.selected && !p.saved && p.duplicateOf ? 'opacity-60' : ''"
                :aria-expanded="detailViewMode || p.expanded"
                :disabled="p.saved || itemScan.isScanning"
                @click="toggleExpand(p)"
              >
                <span class="min-w-0 flex-1">
                  <template v-if="p.cutoutStatus === 'running' && (!p.name || p.name === '识别单品')">
                    <span class="block h-4 w-16 rounded bg-[#EDEDED] animate-pulse" />
                    <span class="block h-3.5 w-28 rounded bg-[#F2F2F2] mt-2 animate-pulse" />
                  </template>
                  <template v-else>
                    <span class="flex flex-wrap items-center gap-1.5">
                      <span class="inline-flex items-center gap-1 px-2 py-0.5 rounded-md bg-[#F2F2F2] text-[#333333] text-[11px] font-medium">
                        <AppIcon :name="categoryIconName(p.category)" :size="11" />
                        {{ categoryLabel(p.category) }}
                      </span>
                      <span
                        v-if="p.activeVisualSource === 'flatlay' && p.flatLayStatus === 'done'"
                        class="inline-flex items-center gap-0.5 px-1.5 py-0.5 rounded-md bg-black text-white text-[10px] font-medium"
                      >
                        AI 棚拍
                      </span>
                    </span>
                    <span class="flex items-center gap-1.5 mt-1">
                      <span
                        class="w-2.5 h-2.5 rounded-full border border-black/15 shrink-0"
                        :style="{ backgroundColor: p.colorHex }"
                      />
                      <span class="text-[14.5px] font-semibold text-black truncate">{{ p.name }}</span>
                    </span>
                    <span class="block mt-0.5 text-[12px] text-[#777777] truncate">
                      {{
                        p.flatLayStatus === 'running'
                          ? '正在生成平整棚拍图…'
                          : p.cutoutStatus === 'running'
                            ? '正在智能抠图…'
                            : summaryLine(p)
                      }}
                    </span>
                  </template>
                </span>
                <AppIcon
                  v-if="!p.saved && !itemScan.isScanning"
                  name="chevron-right"
                  :size="16"
                  class="text-[#999999] transition-transform shrink-0"
                  :class="detailViewMode || p.expanded ? 'rotate-90' : ''"
                />
              </button>

              <!-- Per-Piece 4th-Gen Try-Off Studio Flat-Lay Action -->
              <div
                v-if="!p.saved && !itemScan.isScanning && selectedFile"
                class="shrink-0 flex items-center gap-1"
              >
                <div
                  v-if="p.flatLayStatus === 'done' && p.flatLayStudioUrl"
                  class="flex items-center gap-1"
                >
                  <div
                    class="inline-flex items-center rounded-full bg-[#F5F5F5] p-0.5 border border-black/[0.06] text-[11px]"
                  >
                    <button
                      type="button"
                      @click.stop="toggleFlatLayVisualSource(p, 'flatlay')"
                      class="px-2 py-0.5 rounded-full font-medium transition"
                      :class="p.activeVisualSource === 'flatlay' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
                    >
                      棚拍图
                    </button>
                    <button
                      type="button"
                      @click.stop="toggleFlatLayVisualSource(p, 'cutout')"
                      class="px-2 py-0.5 rounded-full font-medium transition"
                      :class="p.activeVisualSource === 'cutout' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
                    >
                      原抠图
                    </button>
                  </div>
                  <button
                    type="button"
                    @click.stop="reconstructPieceFlatLay(p, scanRunId, false, true)"
                    title="重新生成棚拍图"
                    aria-label="重新生成棚拍图"
                    class="w-6 h-6 rounded-full border border-black/[0.1] bg-white text-[#666666] hover:text-black hover:border-black flex items-center justify-center transition"
                  >
                    <AppIcon name="refresh" :size="11" />
                  </button>
                </div>
                <button
                  v-else
                  type="button"
                  @click.stop="reconstructPieceFlatLay(p)"
                  :disabled="p.flatLayStatus === 'running'"
                  title="基于当前抠图调用云端 AI 展平褶皱、补全遮挡，生成纯白底棚拍商品图（可随时切回原抠图）"
                  class="inline-flex items-center gap-1 px-2.5 py-1 rounded-full border text-[11px] font-medium transition disabled:opacity-60"
                  :class="
                    p.flatLayStatus === 'running'
                      ? 'bg-black text-white border-black'
                      : 'bg-white text-black border-black/[0.14] hover:border-black hover:bg-black hover:text-white'
                  "
                >
                  <AppIcon v-if="p.flatLayStatus === 'running'" name="loader" :size="11" class="animate-spin" />
                  <AppIcon v-else name="sparkles" :size="11" />
                  <span class="hidden sm:inline">{{ p.flatLayStatus === 'running' ? '重建中…' : '转棚拍图' }}</span>
                  <span class="sm:hidden">{{ p.flatLayStatus === 'running' ? '…' : '棚拍' }}</span>
                </button>
              </div>
            </div>

            <!-- Expanded / Detail-View Editor -->
            <div v-if="(detailViewMode || p.expanded) && !p.saved && !itemScan.isScanning" class="mt-3.5 pl-8 space-y-3.5">
              <!-- Quick Category + Season Row -->
              <div class="grid grid-cols-1 sm:grid-cols-2 gap-3">
                <div>
                  <div class="text-[11.5px] text-[#666666] mb-1.5">分类</div>
                  <div class="flex flex-wrap gap-1.5">
                    <button
                      v-for="cat in CATEGORY_OPTIONS"
                      :key="cat.key"
                      type="button"
                      @click="
                        p.category = cat.key;
                        p.corrected = true;
                      "
                      class="px-2.5 py-1 rounded-full text-[11.5px] font-medium border transition"
                      :class="
                        p.category === cat.key
                          ? 'bg-black text-white border-black'
                          : 'bg-white text-[#666666] border-black/[0.08] hover:border-black/30'
                      "
                    >
                      {{ cat.label }}
                    </button>
                  </div>
                  <div v-if="SUB_CATEGORY_PRESETS[p.category]?.length" class="flex flex-wrap gap-1 mt-1.5">
                    <button
                      v-for="sub in SUB_CATEGORY_PRESETS[p.category]"
                      :key="sub"
                      type="button"
                      @click="
                        p.subCategory = p.subCategory === sub ? '' : sub;
                        p.corrected = true;
                      "
                      class="px-2 py-0.5 rounded-full text-[10.5px] border transition"
                      :class="
                        p.subCategory === sub
                          ? 'bg-black text-white border-black font-medium'
                          : 'bg-white text-[#666666] border-black/[0.08] hover:border-black/30'
                      "
                    >
                      {{ sub }}
                    </button>
                  </div>
                </div>

                <div>
                  <div class="text-[11.5px] text-[#666666] mb-1.5">季节</div>
                  <div class="flex flex-wrap gap-1.5">
                    <button
                      v-for="s in SEASON_OPTIONS"
                      :key="s"
                      type="button"
                      @click="togglePieceSeason(p, s)"
                      class="min-w-[38px] px-3 py-1 rounded-full text-[11.5px] font-medium border transition"
                      :class="
                        p.seasons.includes(s)
                          ? 'bg-black text-white border-black'
                          : 'bg-white text-[#666666] border-black/[0.08] hover:border-black/30'
                      "
                    >
                      {{ s }}
                    </button>
                  </div>
                </div>
              </div>

              <!-- Style Tags -->
              <div>
                <div class="text-[11.5px] text-[#666666] mb-1.5">风格标签</div>
                <div class="flex flex-wrap gap-1.5">
                  <span
                    v-for="(tag, i) in p.styleTags"
                    :key="tag"
                    class="inline-flex items-center gap-1 pl-2.5 pr-1.5 py-0.5 rounded-full bg-black text-white text-[11.5px]"
                  >
                    {{ tag }}
                    <button
                      type="button"
                      @click="removeTag(p, i)"
                      :aria-label="`移除标签 ${tag}`"
                      class="w-4 h-4 rounded-full flex items-center justify-center text-white/70 hover:text-white"
                    >
                      <AppIcon name="x" :size="10" />
                    </button>
                  </span>
                  <button
                    v-for="t in tagSuggestions(p)"
                    :key="t"
                    type="button"
                    @click="addTag(p, t)"
                    class="px-2.5 py-0.5 rounded-full border border-dashed border-black/25 text-[11.5px] text-[#666666] hover:border-black hover:text-black transition"
                  >
                    + {{ t }}
                  </button>
                  <input
                    v-model="p.newTag"
                    @keydown.enter="onTagEnter($event, p)"
                    type="text"
                    placeholder="+ 自定义"
                    class="w-20 px-2.5 py-0.5 rounded-full border border-dashed border-black/25 bg-white focus:border-black focus:border-solid outline-none text-[11.5px] text-black placeholder:text-[#777777]"
                  />
                </div>
              </div>

              <!-- More Metadata (Name, Color Swatches, Price) -->
              <div>
                <button
                  type="button"
                  @click="p.moreOpen = !p.moreOpen"
                  class="text-[11.5px] font-medium text-[#666666] hover:text-black inline-flex items-center gap-1"
                >
                  名称 · 颜色 · 购入价
                  <AppIcon name="chevron-right" :size="12" class="transition-transform" :class="p.moreOpen ? 'rotate-90' : ''" />
                </button>

                <div v-if="p.moreOpen" class="mt-2.5 space-y-3">
                  <div class="grid grid-cols-1 sm:grid-cols-2 gap-2.5">
                    <div>
                      <label :for="`name-${p.uid}`" class="block text-[11.5px] text-[#666666] mb-1">名称</label>
                      <input
                        :id="`name-${p.uid}`"
                        v-model="p.name"
                        @input="p.corrected = true"
                        type="text"
                        class="w-full px-3 py-1.5 rounded-xl bg-white border border-black/[0.08] focus:border-black outline-none text-[13px] text-black"
                      />
                    </div>
                    <div>
                      <label :for="`price-${p.uid}`" class="block text-[11.5px] text-[#666666] mb-1">购入价 ¥（选填）</label>
                      <input
                        :id="`price-${p.uid}`"
                        v-model="p.price"
                        @input="p.corrected = true"
                        type="number"
                        min="0"
                        step="1"
                        placeholder="如 299"
                        class="w-full px-3 py-1.5 rounded-xl bg-white border border-black/[0.08] focus:border-black outline-none font-mono text-[13px] text-black"
                      />
                    </div>
                  </div>

                  <div>
                    <div class="flex items-center justify-between mb-1.5">
                      <span class="text-[11.5px] text-[#666666]">颜色</span>
                      <span class="text-[11.5px] font-medium text-black">{{ p.color }}</span>
                    </div>
                    <div class="flex flex-wrap gap-2">
                      <button
                        v-for="sw in COLOR_SWATCHES"
                        :key="sw.name"
                        type="button"
                        @click="setPieceColor(p, sw)"
                        :aria-label="`颜色 ${sw.name}`"
                        class="w-6 h-6 rounded-full border transition flex items-center justify-center"
                        :style="{ backgroundColor: sw.hex }"
                        :class="p.color === sw.name ? 'border-black ring-2 ring-black/20 scale-110' : 'border-black/15 hover:scale-105'"
                      >
                        <AppIcon v-if="p.color === sw.name" name="check" :size="11" :class="sw.light ? 'text-black' : 'text-white'" />
                      </button>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </li>
        </ul>

        <!-- Finalizing Cloud Enrichment Indicator -->
        <div
          v-if="itemScan.isScanning && itemScan.phase === 'finalize'"
          class="mt-4 py-3 rounded-2xl bg-[#FAFAFA] flex items-center justify-center gap-2 text-[12px] text-[#666666]"
        >
          <span class="w-1.5 h-1.5 rounded-full bg-black animate-bounce" />
          <span class="w-1.5 h-1.5 rounded-full bg-black animate-bounce [animation-delay:120ms]" />
          <span class="w-1.5 h-1.5 rounded-full bg-black animate-bounce [animation-delay:240ms]" />
          <span class="ml-1">正在准备分析结果…</span>
        </div>

        <!-- Sticky Bottom Primary CTA -->
        <div v-if="itemScan.done" class="mt-auto pt-4 sticky bottom-20 lg:static bg-white">
          <div class="pt-3.5 border-t border-black/[0.06] flex items-center justify-between gap-3">
            <template v-if="allSaved">
              <button type="button" @click="restartScan" class="text-[13px] font-medium text-[#666666] hover:text-black">
                再识别一张
              </button>
              <button
                type="button"
                @click="router.push('/wardrobe')"
                class="min-w-[160px] px-8 py-3 rounded-full bg-black hover:bg-black/85 text-white text-[14px] font-medium transition"
              >
                去衣橱查看
              </button>
            </template>
            <template v-else>
              <span class="text-[12.5px] text-[#666666]">
                已选 <span class="font-mono text-black">{{ selectedCount }}</span> / {{ selectablePieces.length }}
              </span>
              <div class="flex items-center gap-2 flex-wrap justify-end">
                <button
                  type="button"
                  @click="remixSelectedPiecesToLookbook"
                  :disabled="selectedCount === 0 || savingItem || remixingStudio"
                  class="px-4 py-2.5 rounded-full bg-white hover:bg-[#F5F5F5] border border-black/20 hover:border-black disabled:opacity-40 text-black text-[13px] font-medium inline-flex items-center gap-1.5 transition"
                  title="不先入正式衣橱，直接把已选抠图送到画板自由混搭与 AI 试穿"
                >
                  <AppIcon v-if="remixingStudio" name="loader" :size="13" class="animate-spin" />
                  <AppIcon v-else name="layers" :size="13" />
                  {{ remixingStudio ? '送入画板中…' : '先去画板试穿' }}
                </button>
                <button
                  type="button"
                  @click="saveSelectedPieces"
                  :disabled="selectedCount === 0 || savingItem || remixingStudio"
                  class="min-w-[150px] px-7 py-2.5 rounded-full bg-black hover:bg-black/85 disabled:bg-black/15 disabled:text-black/40 text-white text-[13.5px] font-medium transition"
                >
                  {{ savingItem ? '正在添加…' : '添加到衣橱' }}
                </button>
              </div>
            </template>
          </div>
        </div>
      </div>
    </div>

    <!-- ==================== 街拍找同款 ==================== -->
    <div v-else class="grid grid-cols-1 lg:grid-cols-12 gap-6">
      <div class="lg:col-span-5 bg-white rounded-3xl border border-black/[0.08] p-5 md:p-6">
        <div class="flex items-center justify-between mb-4 gap-2">
          <h3 class="text-[16px] font-semibold text-black">街拍图</h3>
          <div class="flex items-center gap-1.5">
            <button
              v-for="(preset, idx) in INSPIRATION_PRESETS"
              :key="preset.id"
              @click="selectInspirationPreset(idx)"
              class="px-3 py-1 rounded-full text-[12px] font-medium border transition"
              :class="
                !inspUploadedPreview && inspirationState.presetIdx === idx
                  ? 'bg-black text-white border-black'
                  : 'bg-white text-[#666666] border-black/[0.08] hover:border-black/30'
              "
            >
              样本 {{ idx + 1 }}
            </button>
            <button
              @click="triggerInspUpload"
              class="px-3 py-1 rounded-full text-[12px] font-medium border border-black text-black hover:bg-[#F5F5F5] transition"
            >
              上传街拍
            </button>
            <input ref="inspFileInputRef" type="file" accept="image/*" class="hidden" @change="handleInspFileUpload" />
          </div>
        </div>

        <div class="relative rounded-2xl overflow-hidden border border-black/[0.08] aspect-[3/4] flatlay-canvas p-5 flex flex-col justify-between">
          <div class="flex items-center justify-between z-10">
            <span class="px-2.5 py-1 rounded-full bg-white/90 backdrop-blur-sm border border-black/[0.08] text-[11px] font-medium text-black">
              {{ inspUploadedPreview ? '自定义上传街拍' : currentPreset.sourceTag }}
            </span>
            <span class="text-[11px] text-[#666666] bg-white/80 px-2 py-0.5 rounded-md">点击编号查看拆解</span>
          </div>

          <div class="relative flex-1 my-2">
            <img
              v-if="inspUploadedPreview"
              :src="inspUploadedPreview"
              alt="上传街拍"
              class="w-full h-full object-contain rounded-xl"
            />
            <template v-else-if="inspirationState.items.length >= 4">
              <div
                class="absolute left-3 top-2 w-36 h-40 transition duration-300"
                :class="inspirationState.activeHotspot === 0 ? 'scale-105 drop-shadow-lg' : ''"
              >
                <GarmentSvg :type="inspirationState.items[0].svgType" :color="inspirationState.items[0].colorHex" class="w-full h-full" />
              </div>
              <div
                class="absolute right-4 top-6 w-28 h-28 transition duration-300"
                :class="inspirationState.activeHotspot === 1 ? 'scale-105 drop-shadow-lg' : ''"
              >
                <GarmentSvg :type="inspirationState.items[1].svgType" :color="inspirationState.items[1].colorHex" class="w-full h-full" />
              </div>
              <div
                class="absolute left-8 bottom-8 w-32 h-36 transition duration-300"
                :class="inspirationState.activeHotspot === 2 ? 'scale-105 drop-shadow-lg' : ''"
              >
                <GarmentSvg :type="inspirationState.items[2].svgType" :color="inspirationState.items[2].colorHex" class="w-full h-full" />
              </div>
              <div
                class="absolute right-4 bottom-4 w-28 h-28 transition duration-300"
                :class="inspirationState.activeHotspot === 3 ? 'scale-105 drop-shadow-lg' : ''"
              >
                <GarmentSvg :type="inspirationState.items[3].svgType" :color="inspirationState.items[3].colorHex" class="w-full h-full" />
              </div>
            </template>

            <button
              v-for="(item, idx) in inspirationState.items"
              :key="item.name + idx"
              @click="inspirationState.activeHotspot = idx"
              :aria-label="`查看拆解：${item.slotLabel} ${item.name}`"
              class="absolute z-20 -translate-x-1/2 -translate-y-1/2 group"
              :style="{ left: item.posX + '%', top: item.posY + '%' }"
            >
              <span class="hotspot-ring absolute inset-0 rounded-full bg-black/40" />
              <span
                class="relative flex items-center justify-center w-6 h-6 rounded-full text-[10px] font-mono font-semibold border-2 border-white shadow-md transition"
                :class="inspirationState.activeHotspot === idx ? 'bg-black text-white scale-110' : 'bg-white text-black'"
              >
                {{ idx + 1 }}
              </span>
              <span
                class="absolute left-7 top-1/2 -translate-y-1/2 whitespace-nowrap px-2 py-0.5 rounded-md bg-black text-white text-[10.5px] shadow-md pointer-events-none"
              >
                {{ item.slotLabel }}
              </span>
            </button>
          </div>

          <div class="z-10 bg-white/90 backdrop-blur-sm rounded-xl p-3 border border-black/[0.08]">
            <div class="font-semibold text-[14px] text-black">
              {{ inspUploadedPreview ? inspirationState.overallStyle : currentPreset.title }}
            </div>
            <div class="text-[11.5px] text-[#666666] mt-0.5">
              {{ inspUploadedPreview ? '多模态拆解 · 自动检索个人衣橱与平替' : currentPreset.subtitle }}
            </div>
          </div>

          <div v-if="inspirationState.isAnalyzing" class="absolute inset-0 z-30 bg-white/40 backdrop-blur-[1px]">
            <div class="scan-beam w-full h-20 bg-gradient-to-b from-transparent via-black/10 to-black/30 border-b-2 border-black" />
          </div>
        </div>
      </div>

      <div class="lg:col-span-7 space-y-5">
        <div class="bg-white rounded-3xl border border-black/[0.08] p-5 md:p-6">
          <h3 class="text-[16px] font-semibold text-black mb-3">拆解需求与预算</h3>
          <textarea
            v-model="inspirationState.userQuery"
            rows="2"
            aria-label="拆解需求"
            class="w-full px-4 py-3 rounded-2xl bg-[#FAFAFA] border border-black/[0.08] focus:border-black focus:bg-white outline-none text-[13.5px] text-black resize-none transition"
            placeholder="输入自然语言需求..."
          />
          <div class="mt-4 flex flex-wrap items-center justify-between gap-4">
            <div class="flex items-center gap-3">
              <label for="insp-budget" class="text-[12.5px] text-[#666666]">单品预算上限</label>
              <div class="relative flex items-center">
                <span class="absolute left-3 font-mono text-[13px] text-[#666666]">¥</span>
                <input
                  id="insp-budget"
                  v-model.number="inspirationState.budget"
                  type="number"
                  min="50"
                  max="2000"
                  step="10"
                  class="w-28 pl-7 pr-3 py-1.5 rounded-xl bg-[#FAFAFA] border border-black/[0.08] font-mono text-[13.5px] font-semibold text-black outline-none focus:border-black"
                />
              </div>
            </div>
            <button
              @click="runInspirationAnalysis"
              :disabled="inspirationState.isAnalyzing"
              class="px-5 py-2.5 rounded-full bg-black hover:bg-black/85 disabled:bg-black/15 disabled:text-black/40 text-white text-[13.5px] font-medium transition flex items-center gap-2"
            >
              <AppIcon name="sparkles" :size="15" />
              {{ inspirationState.isAnalyzing ? '正在拆解…' : '拆解并检索' }}
            </button>
          </div>
        </div>

        <div class="bg-white rounded-3xl border border-black/[0.08] p-5 md:p-6">
          <div class="mb-4 space-y-3">
            <div class="flex flex-wrap items-start justify-between gap-2.5">
              <div>
                <h3 class="text-[16px] font-semibold text-black">拆解与衣橱比对</h3>
                <p class="text-[12px] text-[#666666] mt-0.5">
                  {{ inspirationState.notice || `已识别 ${inspirationState.items.length} 件单品 · 仅检索 @${authStore.user?.username} 的个人衣橱` }}
                </p>
              </div>
              <button
                v-if="inspirationState.items.length > 0"
                type="button"
                @click="remixStreetSnapToLookbook"
                :disabled="preparingInspoRemix || remixingStudio || inspirationState.isAnalyzing"
                class="px-4 py-2 rounded-full bg-black hover:bg-[#262626] disabled:opacity-50 text-white text-[12px] font-medium inline-flex items-center gap-1.5 shrink-0 transition"
              >
                <AppIcon v-if="preparingInspoRemix || remixingStudio" name="loader" :size="13" class="animate-spin" />
                <AppIcon v-else name="layers" :size="13" />
                {{ preparingInspoRemix || remixingStudio ? '抠图送入画板中…' : '抠图进画板试穿' }}
              </button>
            </div>
            <AltaProgressBar
              v-if="visionStore.inspoProgress.active"
              :progress="visionStore.inspoProgress.progress"
              :label="visionStore.inspoProgress.label"
              :elapsed-sec="visionStore.inspoProgress.elapsedSec"
              variant="inline"
            />
          </div>

          <div class="space-y-3">
            <div
              v-for="(item, idx) in inspirationState.items"
              :key="item.name + idx"
              @click="inspirationState.activeHotspot = idx"
              class="p-4 rounded-2xl border transition cursor-pointer"
              :class="
                inspirationState.activeHotspot === idx
                  ? 'bg-[#FAFAFA] border-black'
                  : 'bg-white border-black/[0.08] hover:border-black/30'
              "
            >
              <div class="flex items-center gap-3">
                <div class="w-12 h-12 rounded-xl bg-[#F5F5F5] p-1.5 shrink-0">
                  <GarmentSvg :type="item.svgType" :color="item.colorHex" class="w-full h-full" />
                </div>
                <div class="min-w-0">
                  <div class="flex items-center gap-2 flex-wrap">
                    <span class="font-mono text-[11px] text-[#666666]">0{{ idx + 1 }} {{ item.slotLabel }}</span>
                    <h4 class="font-medium text-[14px] text-black">{{ item.name }}</h4>
                  </div>
                  <div v-if="item.matchedWardrobe" class="mt-1 flex items-center gap-2 text-[12px] flex-wrap">
                    <span class="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-[#F5F5F5] text-black font-medium text-[11px]">
                      <AppIcon name="check" :size="11" />
                      衣橱已有 · <span class="font-mono">{{ item.similarity }}%</span> 相似
                    </span>
                    <span class="text-[#666666]">
                      可直接复用「<strong class="text-black font-medium">{{ item.matchedWardrobe.name }}</strong>」
                    </span>
                  </div>
                  <div v-else class="mt-1 flex items-center gap-2 text-[12px] flex-wrap">
                    <span class="inline-flex items-center px-2 py-0.5 rounded-full border border-black text-black font-medium text-[11px]">
                      衣橱缺失 · 建议补全
                    </span>
                    <span class="text-[#666666]">已匹配预算内相似平替</span>
                  </div>
                </div>
              </div>

              <!-- Owned-item Match: Always Keep Collapsed External Purchase Entry (5 Platforms) -->
              <div v-if="item.matchedWardrobe" class="mt-3 pt-2.5 border-t border-black/[0.06] space-y-2.5">
                <div class="flex items-center justify-between gap-2 flex-wrap">
                  <button
                    type="button"
                    @click.stop="toggleOwnedShopLinks(idx)"
                    class="inline-flex items-center gap-1.5 px-3 py-1 rounded-full border text-[11.5px] font-medium transition"
                    :class="
                      expandedOwnedShopMap[idx]
                        ? 'bg-black text-white border-black'
                        : 'bg-[#FAFAFA] hover:bg-black hover:text-white border-black/15 text-black'
                    "
                  >
                    <AppIcon name="shopping-bag" :size="12" />
                    <span>也想买原同款 · 5平台比价</span>
                    <AppIcon
                      name="chevron-right"
                      :size="12"
                      class="transition-transform"
                      :class="expandedOwnedShopMap[idx] ? 'rotate-90' : ''"
                    />
                  </button>
                  <button
                    type="button"
                    @click.stop="saveInspirationItemToCloset(item, idx)"
                    :disabled="savingInspoItemIdx === idx"
                    class="text-[11px] font-medium text-[#666666] hover:text-black underline underline-offset-4 disabled:opacity-50"
                  >
                    {{ savingInspoItemIdx === idx ? '抠图入橱中…' : '+ 另存原款到衣橱' }}
                  </button>
                </div>

                <div
                  v-if="expandedOwnedShopMap[idx]"
                  class="rounded-2xl bg-[#FAFAFA] border border-black/[0.06] p-3 space-y-2.5"
                  @click.stop
                >
                  <div v-if="item.products?.length" class="grid grid-cols-1 sm:grid-cols-2 gap-2">
                    <div
                      v-for="prod in item.products"
                      :key="prod.id"
                      class="p-2 rounded-xl bg-white border border-black/[0.08] flex items-center gap-2.5"
                    >
                      <div class="w-10 h-10 rounded-lg bg-[#F5F5F5] p-1 shrink-0">
                        <GarmentVisual :image-url="prod.imageUrl" :svg-type="prod.svgType" :color-hex="prod.colorHex" :alt="prod.title" />
                      </div>
                      <div class="min-w-0 flex-1">
                        <div class="flex items-center gap-1">
                          <span class="text-[9.5px] px-1.5 py-0.5 rounded font-medium shrink-0" :class="platformBadgeClass(prod.platform)">
                            {{ prod.platformLabel }}
                          </span>
                          <span class="text-[11.5px] font-medium text-black truncate">{{ prod.title }}</span>
                        </div>
                        <div class="flex items-center justify-between mt-0.5">
                          <span class="font-mono font-semibold text-[12px] text-black">¥{{ prod.price }}</span>
                          <button
                            type="button"
                            @click.stop="wardrobeStore.activeProductModal = prod"
                            class="text-[11px] font-medium text-black underline underline-offset-4"
                          >
                            去看看 ↗
                          </button>
                        </div>
                      </div>
                    </div>
                  </div>
                  <ExternalShopLinks
                    :search-query="item.searchQuery || `${item.color} ${item.name}`"
                    :links="item.externalLinks"
                    :budget-limit="inspirationState.budget"
                    :source-file="inspirationState.file"
                    :bbox="item.bbox"
                    :item-name="item.name"
                    compact
                  />
                </div>
              </div>

              <div v-else class="mt-3 pt-3 border-t border-black/[0.06] space-y-3">
                <div v-if="item.products?.length" class="space-y-2.5">
                  <div class="grid grid-cols-1 sm:grid-cols-2 gap-2.5">
                    <div
                      v-for="prod in item.products"
                      :key="prod.id"
                      class="p-2.5 rounded-xl bg-white border border-black/[0.08] flex items-center gap-3 hover:border-black/30 transition"
                    >
                      <div class="w-11 h-11 rounded-lg bg-[#F5F5F5] p-1 shrink-0">
                        <GarmentVisual :image-url="prod.imageUrl" :svg-type="prod.svgType" :color-hex="prod.colorHex" :alt="prod.title" />
                      </div>
                      <div class="min-w-0 flex-1">
                        <div class="flex items-center gap-1.5">
                          <span class="text-[10px] px-1.5 py-0.5 rounded font-medium shrink-0" :class="platformBadgeClass(prod.platform)">
                            {{ prod.platformLabel }}
                          </span>
                          <span class="text-[12px] font-medium text-black truncate">{{ prod.title }}</span>
                        </div>
                        <div class="flex items-center justify-between mt-1">
                          <span class="font-mono font-semibold text-[13px] text-black">¥{{ prod.price }}</span>
                          <button
                            @click.stop="wardrobeStore.activeProductModal = prod"
                            class="text-[11px] font-medium text-black underline underline-offset-4"
                          >
                            去看看 ↗
                          </button>
                        </div>
                      </div>
                    </div>
                  </div>
                  <div class="pt-1">
                    <div class="flex items-center justify-between gap-2 mb-1.5">
                      <p class="text-[11px] text-[#666666]">站外更多平台搜索同款（支持调整关键词）</p>
                      <button
                        type="button"
                        @click.stop="saveInspirationItemToCloset(item, idx)"
                        :disabled="savingInspoItemIdx === idx"
                        class="text-[11px] font-medium text-black underline underline-offset-4 disabled:opacity-50"
                      >
                        {{ savingInspoItemIdx === idx ? '抠图入橱中…' : '+ 收入衣橱' }}
                      </button>
                    </div>
                    <ExternalShopLinks
                      :search-query="item.searchQuery || `${item.color} ${item.name}`"
                      :links="item.externalLinks"
                      :budget-limit="inspirationState.budget"
                      :source-file="inspirationState.file"
                      :bbox="item.bbox"
                      :item-name="item.name"
                      compact
                    />
                  </div>
                </div>
                <div v-else class="rounded-2xl bg-[#FAFAFA] border border-black/[0.06] p-3 space-y-2.5">
                  <div class="flex items-center justify-between gap-2 flex-wrap">
                    <span class="text-[12px] font-medium text-black">
                      站内样本库在 ¥{{ inspirationState.budget }} 内暂无直接匹配 · 已生成全网外站同款直达
                    </span>
                    <button
                      type="button"
                      @click.stop="saveInspirationItemToCloset(item, idx)"
                      :disabled="savingInspoItemIdx === idx"
                      class="text-[11px] font-medium text-black underline underline-offset-4 disabled:opacity-50"
                    >
                      {{ savingInspoItemIdx === idx ? '抠图入橱中…' : '+ 收入衣橱' }}
                    </button>
                  </div>
                  <ExternalShopLinks
                    :search-query="item.searchQuery || `${item.color} ${item.name}`"
                    :links="item.externalLinks"
                    :budget-limit="inspirationState.budget"
                    :source-file="inspirationState.file"
                    :bbox="item.bbox"
                    :item-name="item.name"
                    compact
                  />
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>

    <CutoutMaskEditorModal
      :open="maskEditor.open"
      :title="maskEditor.title"
      :original-url="maskEditor.originalUrl"
      :cutout-url="maskEditor.cutoutUrl"
      @close="maskEditor.open = false"
      @apply="handleMaskEditorApply"
    />
  </section>
</template>
