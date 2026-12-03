import { defineStore } from 'pinia';
import { reactive, ref, watch } from 'vue';
import type {
  AiAsyncJob,
  BoundingBox,
  FlatLayReconstructResult,
  InspirationItemMatch,
} from '@/types';
import type { CutoutEngineMode } from '@/utils/cutout';
import { useSimulatedProgress } from '@/composables/useSimulatedProgress';

export type ScanPhase = 'idle' | 'bg' | 'category' | 'cutout' | 'finalize' | 'done';

export interface ScanPiece {
  uid: string;
  selected: boolean;
  saved: boolean;
  expanded: boolean;
  moreOpen: boolean;
  corrected: boolean;
  newTag: string;
  name: string;
  category: string;
  subCategory?: string;
  color: string;
  colorHex: string;
  seasons: string[];
  styleTags: string[];
  material: string;
  price: string | number;
  svgType: string;
  originalImageUrl: string;
  processedImageUrl: string;
  aiRawResult: string;
  duplicateOf: string | null;
  cropFile: File | null;
  cropDataUrl: string | null;
  bbox: BoundingBox | null;
  cutoutFile: File | null;
  cutoutStatus: 'none' | 'pending' | 'running' | 'done' | 'failed';
  cutoutEngine: 'segformer' | 'general' | 'manual' | 'ai_flatlay' | 'none';
  flatLayStatus: 'idle' | 'running' | 'done' | 'failed';
  flatLayJobId?: number | null;
  flatLayStudioUrl: string | null;
  flatLayWhiteBgUrl: string | null;
  cutoutBackupUrl: string | null;
  activeVisualSource: 'cutout' | 'flatlay';
}

const VISION_DRAFT_KEY = 'alta_vision_draft_v1';

interface SerializedScanPiece {
  uid: string;
  selected: boolean;
  saved: boolean;
  corrected: boolean;
  name: string;
  category: string;
  subCategory?: string;
  color: string;
  colorHex: string;
  seasons: string[];
  styleTags: string[];
  material: string;
  price: string | number;
  svgType: string;
  originalImageUrl: string;
  processedImageUrl: string;
  aiRawResult: string;
  duplicateOf: string | null;
  bbox: BoundingBox | null;
  cutoutStatus: ScanPiece['cutoutStatus'];
  cutoutEngine: ScanPiece['cutoutEngine'];
  flatLayStatus: ScanPiece['flatLayStatus'];
  flatLayJobId?: number | null;
  flatLayStudioUrl: string | null;
  flatLayWhiteBgUrl: string | null;
  cutoutBackupUrl: string | null;
  activeVisualSource: 'cutout' | 'flatlay';
}

function safeImageUrlForStorage(url?: string | null): string {
  if (!url) return '';
  if (url.startsWith('data:') && url.length > 80_000) return '';
  return url;
}

export const useVisionStore = defineStore('vision', () => {
  const scanMode = ref<'item' | 'inspiration'>('item');
  const selectedFile = ref<File | null>(null);
  const pendingIncomingFile = ref<File | null>(null);
  const savingItem = ref(false);
  const cutoutEngineMode = ref<CutoutEngineMode>('auto');
  const autoFlatLayEnabled = ref(false);
  const batchFlatLayRunning = ref(false);
  const detailViewMode = ref(false);
  const hasRestoredDraft = ref(false);

  const itemScan = reactive({
    sampleId: null as string | null,
    uploadedOriginalDataUrl: null as string | null,
    uploadedCutoutDataUrl: null as string | null,
    isScanning: false,
    phase: 'idle' as ScanPhase,
    done: false,
    viewMode: 'original' as 'original' | 'cutout',
    usedRealLlm: false,
    notice: '',
    pieces: [] as ScanPiece[],
  });

  // Mode B (街拍找同款) state
  const inspoState = reactive({
    presetIdx: 0,
    activeHotspot: 0,
    budget: 300,
    loaded: false,
    file: null as File | null,
    previewUrl: null as string | null,
    userQuery: '',
    isAnalyzing: false,
    done: false,
    notice: '',
    overallStyle: '韩系松弛通勤',
    items: [] as InspirationItemMatch[],
    usedRealLlm: false,
  });

  const scanProgress = useSimulatedProgress(
    [
      { at: 0, label: '正在初始化本地 SegFormer 语义分割…' },
      { at: 32, label: '正在识别单品轮廓与颜色材质…' },
      { at: 65, label: '正在逐件生成透明贴纸抠图…' },
      { at: 86, label: '正在对齐名称与重复入库校验…' },
    ],
    9500
  );

  const flatLayProgress = useSimulatedProgress(
    [
      { at: 0, label: '正在提取服装视觉锚点…' },
      { at: 35, label: '正在调用 AI 重绘平整棚拍图…' },
      { at: 78, label: '正在执行棚拍去白底与存档…' },
    ],
    22000
  );

  const inspoProgress = useSimulatedProgress(
    [
      { at: 0, label: '正在解析街拍造型层次与轮廓…' },
      { at: 40, label: '正在拆解同款品类与材质特征…' },
      { at: 75, label: '正在匹配衣橱相似款与导购链接…' },
    ],
    14000
  );

  function saveDraftToSession() {
    try {
      const unsavedPieces = itemScan.pieces.filter((p) => !p.saved);
      if (!itemScan.done && unsavedPieces.length === 0) {
        sessionStorage.removeItem(VISION_DRAFT_KEY);
        return;
      }
      if (unsavedPieces.length === 0) {
        sessionStorage.removeItem(VISION_DRAFT_KEY);
        return;
      }
      const serialized: SerializedScanPiece[] = unsavedPieces.map((p) => ({
        uid: p.uid,
        selected: p.selected,
        saved: p.saved,
        corrected: p.corrected,
        name: p.name,
        category: p.category,
        subCategory: p.subCategory || '',
        color: p.color,
        colorHex: p.colorHex,
        seasons: [...p.seasons],
        styleTags: [...p.styleTags],
        material: p.material,
        price: p.price,
        svgType: p.svgType,
        originalImageUrl: safeImageUrlForStorage(p.originalImageUrl),
        processedImageUrl: safeImageUrlForStorage(p.processedImageUrl) || `svg://${p.svgType || 'tshirt'}`,
        aiRawResult: p.aiRawResult,
        duplicateOf: p.duplicateOf,
        bbox: p.bbox,
        cutoutStatus: p.cutoutStatus === 'running' ? 'failed' : p.cutoutStatus,
        cutoutEngine: p.cutoutEngine,
        flatLayStatus: p.flatLayStatus,
        flatLayJobId: p.flatLayJobId ?? null,
        flatLayStudioUrl: safeImageUrlForStorage(p.flatLayStudioUrl) || null,
        flatLayWhiteBgUrl: safeImageUrlForStorage(p.flatLayWhiteBgUrl) || null,
        cutoutBackupUrl: safeImageUrlForStorage(p.cutoutBackupUrl) || null,
        activeVisualSource: p.activeVisualSource,
      }));
      sessionStorage.setItem(
        VISION_DRAFT_KEY,
        JSON.stringify({
          done: itemScan.done,
          usedRealLlm: itemScan.usedRealLlm,
          notice: itemScan.notice,
          sampleId: itemScan.sampleId,
          pieces: serialized,
        })
      );
    } catch {
      // Ignore quota errors cleanly
    }
  }

  function restoreDraftFromSession() {
    if (itemScan.pieces.length > 0 || itemScan.isScanning) return;
    try {
      const raw = sessionStorage.getItem(VISION_DRAFT_KEY);
      if (!raw) return;
      const parsed = JSON.parse(raw);
      if (!parsed || !Array.isArray(parsed.pieces) || parsed.pieces.length === 0) return;
      itemScan.done = Boolean(parsed.done);
      itemScan.usedRealLlm = Boolean(parsed.usedRealLlm);
      itemScan.notice = parsed.notice || '已从草稿恢复未入库单品';
      itemScan.sampleId = parsed.sampleId || null;
      itemScan.pieces = parsed.pieces.map((sp: SerializedScanPiece) => ({
        uid: sp.uid,
        selected: sp.selected,
        saved: Boolean(sp.saved),
        expanded: false,
        moreOpen: false,
        corrected: Boolean(sp.corrected),
        newTag: '',
        name: sp.name,
        category: sp.category,
        subCategory: sp.subCategory || '',
        color: sp.color,
        colorHex: sp.colorHex,
        seasons: sp.seasons || ['春', '秋'],
        styleTags: sp.styleTags || ['日常百搭'],
        material: sp.material || '',
        price: sp.price ?? '',
        svgType: sp.svgType || 'tshirt',
        originalImageUrl: sp.originalImageUrl || '',
        processedImageUrl: sp.processedImageUrl || `svg://${sp.svgType || 'tshirt'}`,
        aiRawResult: sp.aiRawResult || '',
        duplicateOf: sp.duplicateOf || null,
        cropFile: null,
        cropDataUrl: null,
        bbox: sp.bbox || null,
        cutoutFile: null,
        cutoutStatus: sp.cutoutStatus || 'done',
        cutoutEngine: sp.cutoutEngine || 'none',
        flatLayStatus: sp.flatLayStatus || 'idle',
        flatLayJobId: sp.flatLayJobId ?? null,
        flatLayStudioUrl: sp.flatLayStudioUrl || null,
        flatLayWhiteBgUrl: sp.flatLayWhiteBgUrl || null,
        cutoutBackupUrl: sp.cutoutBackupUrl || null,
        activeVisualSource: sp.activeVisualSource || 'cutout',
      }));
      hasRestoredDraft.value = true;
    } catch {
      // Ignore corrupt draft
    }
  }

  function handoffFileForItemScan(file: File) {
    pendingIncomingFile.value = file;
    scanMode.value = 'item';
  }

  function consumePendingIncomingFile(): File | null {
    const f = pendingIncomingFile.value;
    pendingIncomingFile.value = null;
    return f;
  }

  function clearDraft() {
    hasRestoredDraft.value = false;
    try {
      sessionStorage.removeItem(VISION_DRAFT_KEY);
    } catch {
      // Ignore
    }
  }

  function applyCompletedFlatLayJob(job: AiAsyncJob<FlatLayReconstructResult>, silentIfMissing = false) {
    const res = job.result;
    if (!res || !res.studioImageUrl) return;
    const piece = itemScan.pieces.find(
      (p) =>
        (job.clientRefKey && p.uid === job.clientRefKey) ||
        (p.flatLayJobId != null && p.flatLayJobId === job.id)
    );
    if (!piece) {
      if (!silentIfMissing) {
        saveDraftToSession();
      }
      return;
    }
    if (!piece.cutoutBackupUrl && piece.processedImageUrl && !piece.processedImageUrl.startsWith('svg://')) {
      piece.cutoutBackupUrl = piece.processedImageUrl;
    }
    piece.flatLayJobId = job.id;
    piece.flatLayStudioUrl = res.studioImageUrl;
    piece.flatLayWhiteBgUrl = res.whiteBgImageUrl || res.studioImageUrl;
    piece.processedImageUrl = res.studioImageUrl;
    piece.flatLayStatus = 'done';
    piece.activeVisualSource = 'flatlay';
    piece.cutoutEngine = 'ai_flatlay';
    piece.cutoutStatus = 'done';
    piece.cutoutFile = null;
    if (itemScan.pieces.length === 1) {
      itemScan.uploadedCutoutDataUrl = res.studioImageUrl;
      itemScan.viewMode = 'cutout';
    }
    if (itemScan.pieces.every((p) => p.flatLayStatus !== 'running')) {
      batchFlatLayRunning.value = false;
      void flatLayProgress.finish();
    }
    saveDraftToSession();
  }

  function applyFailedFlatLayJob(job: AiAsyncJob) {
    const piece = itemScan.pieces.find(
      (p) =>
        (job.clientRefKey && p.uid === job.clientRefKey) ||
        (p.flatLayJobId != null && p.flatLayJobId === job.id)
    );
    if (piece && piece.flatLayStatus === 'running') {
      piece.flatLayStatus = 'failed';
    }
    if (itemScan.pieces.every((p) => p.flatLayStatus !== 'running')) {
      batchFlatLayRunning.value = false;
      flatLayProgress.fail();
    }
    saveDraftToSession();
  }

  let draftTimer: number | null = null;
  watch(
    () => [itemScan.done, itemScan.pieces],
    () => {
      if (draftTimer !== null) window.clearTimeout(draftTimer);
      draftTimer = window.setTimeout(() => {
        saveDraftToSession();
      }, 350);
    },
    { deep: true }
  );

  function resetAll() {
    scanProgress.fail();
    flatLayProgress.fail();
    inspoProgress.fail();
    selectedFile.value = null;
    itemScan.sampleId = null;
    itemScan.uploadedOriginalDataUrl = null;
    itemScan.uploadedCutoutDataUrl = null;
    itemScan.isScanning = false;
    itemScan.phase = 'idle';
    itemScan.done = false;
    itemScan.pieces = [];
    inspoState.file = null;
    if (inspoState.previewUrl) {
      try {
        URL.revokeObjectURL(inspoState.previewUrl);
      } catch {
        // Ignore
      }
    }
    inspoState.previewUrl = null;
    inspoState.items = [];
    inspoState.done = false;
    inspoState.loaded = false;
    inspoState.activeHotspot = 0;
    inspoState.presetIdx = 0;
    clearDraft();
  }

  restoreDraftFromSession();

  return {
    scanMode,
    selectedFile,
    pendingIncomingFile,
    savingItem,
    cutoutEngineMode,
    autoFlatLayEnabled,
    batchFlatLayRunning,
    detailViewMode,
    hasRestoredDraft,
    itemScan,
    inspoState,
    scanProgress,
    flatLayProgress,
    inspoProgress,
    handoffFileForItemScan,
    consumePendingIncomingFile,
    saveDraftToSession,
    restoreDraftFromSession,
    clearDraft,
    applyCompletedFlatLayJob,
    applyFailedFlatLayJob,
    resetAll,
  };
});
