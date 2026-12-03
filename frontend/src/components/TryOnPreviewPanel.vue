<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { useWardrobeStore } from '@/stores/wardrobe';
import { useLookbookStore } from '@/stores/lookbook';
import { useAiJobsStore } from '@/stores/aiJobs';
import { useToastStore } from '@/stores/toast';
import { computeAsymptoticProgress, resolveStageLabel } from '@/composables/useSimulatedProgress';
import { getThumbUrl } from '@/utils/mediaThumb';
import type { CustomStudioModel, OutfitPlanVo, TryOnJob, VisualPieceFeature } from '@/types';
import AppIcon from './AppIcon.vue';
import AltaProgressBar from './AltaProgressBar.vue';
import GarmentVisual from './GarmentVisual.vue';
import ImageLightboxModal, { type LightboxImageItem } from './ImageLightboxModal.vue';
import SetPlanCoverButton from './SetPlanCoverButton.vue';

const props = defineProps<{
  plan: OutfitPlanVo;
}>();

const router = useRouter();
const wardrobeStore = useWardrobeStore();
const lookbookStore = useLookbookStore();
const aiJobsStore = useAiJobsStore();
const toast = useToastStore();

const TRYON_QC_STORAGE_KEY = 'alta_tryon_qc_enabled';
function readInitialQc(): boolean {
  try {
    const raw = localStorage.getItem(TRYON_QC_STORAGE_KEY);
    return raw === null ? true : raw === 'true';
  } catch {
    return true;
  }
}

const enableQualityCheck = ref<boolean>(readInitialQc());
const stylePreset = ref<'studio_white' | 'street_shanghai' | 'window_light' | 'magazine_editorial'>('studio_white');
const generationMode = ref<'auto' | 'hd' | 'chat_stream'>('auto');
const customPrompt = ref('');
const selectedModelPreset = ref<string>(
  wardrobeStore.aiConfig.modelReferenceUrl ? 'user' : '/alta/models/female-sweet.jpg'
);
const upperGarmentPreference = ref<'outerwear' | 'top'>('outerwear');
const submitting = ref(false);
const uploadingRef = ref(false);
const applyingCoverId = ref<number | null>(null);
const deletingJobId = ref<number | null>(null);
const activePieceSlotKey = ref<string | null>(null);
const showPrompt = ref(false);
const refInput = ref<HTMLInputElement | null>(null);
const nowTick = ref(Date.now());

let ticker: number | null = null;

interface ModelShowcaseItem {
  id: string;
  label: string;
  shortTag: string;
  faceVibe: string;
  fitFor: string;
  thumb: string;
  isUserRef?: boolean;
  isCustomAi?: boolean;
  filename?: string;
}

const STANDARD_MODELS: ModelShowcaseItem[] = [
  {
    id: '/alta/models/female-sweet.jpg',
    label: '甜妹 · 初恋脸',
    shortTag: '甜美圆眼 · 162cm',
    faceVibe: '胶原幼态圆眼 · 空气刘海黑直发',
    fitFor: '适合甜美少女、学院风、软糯针织与连衣裙',
    thumb: '/alta/models/female-sweet.jpg',
  },
  {
    id: '/alta/models/female-yujie.jpg',
    label: '御姐 · 气场脸',
    shortTag: '精致浓颜 · 172cm',
    faceVibe: '立体瓜子脸 · 复古红唇波浪长发',
    fitFor: '适合大女主风衣、西装通勤、轻熟礼服与辣妹装',
    thumb: '/alta/models/female-yujie.jpg',
  },
];

const MODEL_ARCHETYPE_OPTIONS = [
  { key: 'sweet_pure', label: '纯欲甜妹', hint: '软萌杏眼 · 梨涡浅笑 · 162cm' },
  { key: 'sweet_campus', label: '元气甜妹', hint: '无辜鹿眼 · 高马尾校花 · 160cm' },
  { key: 'sweet_doll', label: '软萌幼态', hint: '圆润鹅蛋脸 · 漫画齐刘海 · 159cm' },
  { key: 'gentle_firstlove', label: '温柔初恋', hint: '弯眉浅笑 · 锁骨微卷 · 166cm' },
  { key: 'cool_minimal', label: '清冷淡颜', hint: '高智骨相 · 齐肩黑直发 · 170cm' },
  { key: 'yujie_kusa', label: '酷飒御姐', hint: '立体浓颜 · 利落短发 · 172cm' },
  { key: 'male_salt', label: '盐系男模', hint: '干净少年 · 顺毛短发 · 182cm' },
] as const;

const customModels = computed<CustomStudioModel[]>(() => aiJobsStore.customModels);
const previewOpen = ref(false);
const previewModelId = ref<string>('');
const previewZoomFace = ref(false);
const customModalOpen = ref(false);
const customArchetype = ref<string>('sweet_pure');
const customModelPrompt = ref('');
const submittingCustomModel = ref(false);
const activeCustomModelJob = computed(() =>
  aiJobsStore.activeJobs.find((j) => j.jobType === 'CUSTOM_MODEL_GEN') || null
);
const generatingCustomModel = computed(() => submittingCustomModel.value || !!activeCustomModelJob.value);
const customModelProgress = computed(() => {
  const job = activeCustomModelJob.value;
  if (!job) return submittingCustomModel.value ? 12 : 0;
  const started = job.createdAt ? new Date(job.createdAt).getTime() : nowTick.value;
  const elapsedMs = Number.isNaN(started) ? 0 : Math.max(0, nowTick.value - started);
  return Math.max(job.progressHint || 20, computeAsymptoticProgress(elapsedMs, 28000, 18));
});
const customModelElapsedSec = computed(() => {
  const job = activeCustomModelJob.value;
  if (!job?.createdAt) return 0;
  const started = new Date(job.createdAt).getTime();
  return Number.isNaN(started) ? 0 : Math.max(0, Math.floor((nowTick.value - started) / 1000));
});
const deletingModelFilename = ref<string | null>(null);

const STYLE_PRESETS = [
  { id: 'studio_white', label: '极简纯白棚拍' },
  { id: 'street_shanghai', label: '安福路自然街拍' },
  { id: 'window_light', label: '画廊柔光大片' },
  { id: 'magazine_editorial', label: '高奢杂志 Lookbook' },
] as const;

const GENERATION_MODES = [
  { id: 'auto', label: '极速 1:1（省流防超时）' },
  { id: 'hd', label: '高清 2:3 杂志' },
  { id: 'chat_stream', label: '流式对话出图（SSE）' },
] as const;

const activeJobForPlan = computed<TryOnJob | null>(
  () => lookbookStore.activeTryOnJobs.find((j) => j.planId === props.plan.id) || null
);

const otherActiveJobs = computed<TryOnJob[]>(() =>
  lookbookStore.activeTryOnJobs.filter((j) => j.planId !== props.plan.id)
);

const isGenerating = computed(() => submitting.value || !!activeJobForPlan.value);

function jumpToConcurrentPlan(planId: number) {
  void router.push({ path: '/lookbook', query: { mode: 'tryon', planId: String(planId) } });
}

function getJobElapsedSeconds(job: TryOnJob | null): number {
  if (!job?.createdAt) return 0;
  const started = new Date(job.createdAt).getTime();
  if (Number.isNaN(started)) return 0;
  return Math.max(1, Math.floor((nowTick.value - started) / 1000));
}

const elapsedSeconds = computed(() => {
  const job = activeJobForPlan.value;
  if (!job?.createdAt) return 0;
  const started = new Date(job.createdAt).getTime();
  if (Number.isNaN(started)) return 0;
  return Math.max(1, Math.floor((nowTick.value - started) / 1000));
});

const tryOnProgress = computed(() => {
  if (!isGenerating.value) return 0;
  const expected = vtonReady.value ? 38000 : 32000;
  return computeAsymptoticProgress(elapsedSeconds.value * 1000, expected, 8);
});

const tryOnStageLabel = computed(() =>
  resolveStageLabel(
    tryOnProgress.value,
    vtonReady.value
      ? [
          { at: 0, label: '正在转换模特与单品为白底高清 JPEG Base64…' },
          { at: 28, label: '正在调用百炼 VTON 1:1 融合衣橱单品…' },
          { at: 68, label: '正在运行 VLM 质检核验服饰与配饰还原度…' },
          { at: 88, label: '正在写入高清成图与解析报告并永久存档…' },
        ]
      : [
          { at: 0, label: `正在通过 VLM 解析本套 ${props.plan.slots.length} 件单品特征…` },
          { at: 35, label: '正在融合参考图与场景光影合成杂志大片…' },
          { at: 72, label: '正在运行 VLM 质检防翻车验收…' },
          { at: 90, label: '即将完成，正在永久存档…' },
        ]
  )
);

const selectedJob = computed<TryOnJob | null>(() => {
  if (lookbookStore.selectedTryOnJobId) {
    const found = lookbookStore.tryOnJobs.find((j) => j.id === lookbookStore.selectedTryOnJobId);
    if (found) return found;
  }
  // Prefer the latest succeeded job for the current plan
  const planJob = lookbookStore.tryOnJobs.find(
    (j) => j.planId === props.plan.id && j.status === 'SUCCEEDED' && !!j.previewImageUrl
  );
  if (planJob) return planJob;
  return lookbookStore.tryOnJobs.find((j) => j.status === 'SUCCEEDED' && !!j.previewImageUrl) || null;
});

const activePreviewUrl = computed(() => {
  if (selectedJob.value?.previewImageUrl) return selectedJob.value.previewImageUrl;
  return props.plan.tryOnImageUrl || '';
});

const modelRefUrl = computed(() => wardrobeStore.aiConfig.modelReferenceUrl || '');
const hasImageApiReady = computed(() =>
  Boolean(
    wardrobeStore.aiConfig.imageReady ??
      (wardrobeStore.aiConfig.enabled &&
        !wardrobeStore.aiConfig.imageUnsupportedOnMain &&
        (wardrobeStore.aiConfig.hasImageApiKey || wardrobeStore.aiConfig.hasApiKey))
  )
);
const ACTIVE_VTON_MODELS = ['qwen-image-2.1-pro', 'qwen-image-2.1-turbo', 'qwen-image-3.0-pro', 'wan2.7-image-pro'] as const;
const displayVtonModel = computed(() => {
  const raw = (wardrobeStore.aiConfig.vtonModel || '').trim().toLowerCase();
  return (ACTIVE_VTON_MODELS as readonly string[]).includes(raw) ? raw : 'qwen-image-2.1-pro';
});
const vtonReady = computed(() =>
  Boolean(
    wardrobeStore.aiConfig.vtonEnabled &&
      (wardrobeStore.aiConfig.hasVtonApiKey || wardrobeStore.aiConfig.vtonKeyReusesMain)
  )
);

function toggleQualityCheck() {
  enableQualityCheck.value = !enableQualityCheck.value;
  try {
    localStorage.setItem(TRYON_QC_STORAGE_KEY, String(enableQualityCheck.value));
  } catch {
    // Ignore storage quota errors
  }
}
const isOnePiecePlan = computed(() =>
  (props.plan.slots || []).some(
    (s) =>
      !s.missing &&
      (s.item?.category === 'dress' ||
        /连衣裙|连体裤|连体衣|背带裤|背带裙|长裙套装/.test(s.item?.name || ''))
  )
);
const hasOuterwearAndTop = computed(() => {
  const slots = props.plan.slots || [];
  return (
    slots.some((s) => !s.missing && s.slotKey === 'outerwear') &&
    slots.some((s) => !s.missing && s.slotKey === 'top')
  );
});

watch(
  modelRefUrl,
  (next, prev) => {
    if (next && !prev) {
      selectedModelPreset.value = 'user';
    } else if (!next && selectedModelPreset.value === 'user') {
      selectedModelPreset.value = '/alta/models/female-sweet.jpg';
    }
  }
);

const allPreviewableModels = computed<ModelShowcaseItem[]>(() => {
  const list: ModelShowcaseItem[] = [];
  if (modelRefUrl.value) {
    list.push({
      id: 'user',
      label: '本人参考照',
      shortTag: '已上传个人照',
      faceVibe: '使用你上传的本人形象进行 1:1 虚拟试穿',
      fitFor: '全身正面自然光站姿效果最佳',
      thumb: modelRefUrl.value,
      isUserRef: true,
    });
  }
  list.push(...STANDARD_MODELS);
  for (const cm of customModels.value) {
    list.push({
      id: cm.id,
      label: cm.label,
      shortTag: cm.shortTag,
      faceVibe: cm.faceVibe,
      fitFor: cm.fitFor,
      thumb: cm.imageUrl,
      isCustomAi: true,
      filename: cm.filename,
    });
  }
  return list;
});

const activePreviewIndex = computed(() => {
  const idx = allPreviewableModels.value.findIndex((m) => m.id === previewModelId.value);
  return idx >= 0 ? idx : 0;
});

const activePreviewModel = computed<ModelShowcaseItem | null>(
  () => allPreviewableModels.value[activePreviewIndex.value] || null
);

function openModelPreview(id?: string) {
  const target = id || selectedModelPreset.value || allPreviewableModels.value[0]?.id || '';
  if (!target) return;
  previewModelId.value = target;
  previewZoomFace.value = false;
  previewOpen.value = true;
}

function closeModelPreview() {
  previewOpen.value = false;
  previewZoomFace.value = false;
}

function stepPreviewModel(delta: number) {
  const total = allPreviewableModels.value.length;
  if (total <= 1) return;
  const nextIdx = (activePreviewIndex.value + delta + total) % total;
  previewModelId.value = allPreviewableModels.value[nextIdx].id;
  previewZoomFace.value = false;
}

function selectFromPreview() {
  if (activePreviewModel.value) {
    selectedModelPreset.value = activePreviewModel.value.id;
  }
  closeModelPreview();
}

function openCustomModelGenerator() {
  if (!vtonReady.value && !hasImageApiReady.value) {
    toast.show('尚未配置生图或百炼多图模型，请先前往设置配置', '去配置', () =>
      router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })
    );
    return;
  }
  customModalOpen.value = true;
}

async function handleGenerateCustomModel() {
  if (generatingCustomModel.value) return;
  if (!vtonReady.value && !hasImageApiReady.value) {
    toast.show('请先配置百炼 VTON 或通用生图通道后再生成模特', '去配置', () =>
      router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })
    );
    return;
  }
  submittingCustomModel.value = true;
  try {
    const job = await aiJobsStore.submitCustomModelJob({
      archetype: customArchetype.value,
      customPrompt: customModelPrompt.value.trim() || undefined,
    });
    customModelPrompt.value = '';
    if (job.status === 'SUCCEEDED' && job.result?.id) {
      selectedModelPreset.value = job.result.id;
      customModalOpen.value = false;
      openModelPreview(job.result.id);
    } else {
      customModalOpen.value = false;
      toast.show('专属模特任务已入后台队列，可切页浏览其他页面，完成后自动通知并收入模特库');
    }
  } catch (e: any) {
    toast.show(e?.message || 'AI 生成专属模特失败');
  } finally {
    submittingCustomModel.value = false;
  }
}

async function handleDeleteCustomModel(item: ModelShowcaseItem) {
  if (!item.filename || deletingModelFilename.value) return;
  deletingModelFilename.value = item.filename;
  try {
    await aiJobsStore.deleteCustomModel(item.filename);
    if (selectedModelPreset.value === item.id) {
      selectedModelPreset.value = modelRefUrl.value ? 'user' : '/alta/models/female-sweet.jpg';
    }
    if (previewOpen.value && previewModelId.value === item.id) {
      if (allPreviewableModels.value.length > 0) {
        previewModelId.value = allPreviewableModels.value[0].id;
      } else {
        closeModelPreview();
      }
    }
    toast.show('已移除该定制模特');
  } catch (e: any) {
    toast.show(e?.message || '删除模特失败');
  } finally {
    deletingModelFilename.value = null;
  }
}

function onLightboxKeydown(e: KeyboardEvent) {
  if (previewOpen.value) {
    if (e.key === 'Escape') closeModelPreview();
    else if (e.key === 'ArrowLeft') stepPreviewModel(-1);
    else if (e.key === 'ArrowRight') stepPreviewModel(1);
    return;
  }
  if (customModalOpen.value && e.key === 'Escape' && !generatingCustomModel.value) {
    customModalOpen.value = false;
  }
}

const isCrossPlanPreview = computed(
  () => Boolean(selectedJob.value && selectedJob.value.planId && selectedJob.value.planId !== props.plan.id)
);

const hdLightboxOpen = ref(false);
const hdLightboxIndex = ref(0);

const succeededTryOnJobs = computed(() =>
  lookbookStore.tryOnJobs.filter((j) => j.status === 'SUCCEEDED' && Boolean(j.previewImageUrl))
);

const hdLightboxImages = computed<LightboxImageItem[]>(() => {
  const list: LightboxImageItem[] = succeededTryOnJobs.value.map((job) => ({
    src: job.previewImageUrl!,
    thumbSrc: getThumbUrl(job.previewImageUrl!, 360),
    title: `${job.planThemeTitle || `方案 #${job.planId}`} · #${job.id}`,
    subtitle: [job.modelUsed, formatShortTime(job.createdAt)].filter(Boolean).join(' · '),
    downloadName: `alta-tryon-${job.planId}-job-${job.id}.png`,
  }));
  if (activePreviewUrl.value && !list.some((item) => item.src === activePreviewUrl.value)) {
    list.unshift({
      src: activePreviewUrl.value,
      thumbSrc: getThumbUrl(activePreviewUrl.value, 360),
      title: props.plan.themeTitle,
      downloadName: `alta-tryon-${props.plan.id}.png`,
    });
  }
  return list;
});

function openHdLightbox(targetUrl?: string | null) {
  const url = targetUrl || activePreviewUrl.value;
  if (!url) return;
  const idx = hdLightboxImages.value.findIndex((item) => item.src === url);
  hdLightboxIndex.value = idx >= 0 ? idx : 0;
  hdLightboxOpen.value = true;
}

const displayPieces = computed<VisualPieceFeature[]>(() => {
  const reportPieces = selectedJob.value?.visualReport?.pieces;
  if (reportPieces && reportPieces.length > 0) {
    return reportPieces;
  }
  return (props.plan.slots || []).map((slot) => {
    const color = slot.item.color || '';
    const material = slot.item.material || '';
    const tags = (slot.item.styleTags || []).slice(0, 2).join(' · ');
    const parts = [color ? `${color}色调` : '', material ? `${material}质感` : '', tags].filter(Boolean);
    return {
      slotKey: slot.slotKey,
      slotLabel: slot.slotLabel,
      itemId: slot.item.id,
      name: slot.item.name,
      imageUrl: slot.item.processedImageUrl,
      colorHex: slot.item.colorHex,
      svgType: slot.item.svgType,
      zhSummary: parts.length ? parts.join(' · ') : slot.item.name,
      enPrompt: '',
      visualGrounded: false,
    };
  });
});

function getPieceKey(piece: VisualPieceFeature): string {
  return piece.itemId ? `${piece.slotKey}#${piece.itemId}` : piece.slotKey;
}

const activePiece = computed(
  () =>
    displayPieces.value.find(
      (p) => getPieceKey(p) === activePieceSlotKey.value || p.slotKey === activePieceSlotKey.value
    ) || null
);

const LEGWEAR_RE = /(丝袜|连裤袜|打底袜|打底裤袜|过膝袜|吊带袜|渔网袜|渔网丝袜|长筒袜|大腿袜|堆堆袜|中筒袜|小腿袜|袜套|长袜|短袜|袜子|黑丝(?!绒)|白丝(?!绒)|肉丝(?!绒)|stocking|tights|pantyhose|garter|socks)/i;
const OMISSION_CLAUSE_RE = /(缺失|未见|未呈现|未穿|没穿|漏画|遗漏|缺少|未佩戴|未背|未提|未携带|光腿|裸腿|腿部裸露|腿部落裸|未出现)/;

function isPieceFlaggedMissingInLegacyQc(piece: VisualPieceFeature): boolean {
  const report = selectedJob.value?.visualReport;
  if (!report?.qualityCheckExecuted) return false;
  const sources = [...(report.qualityIssues || []), report.qualitySummary || ''].filter(Boolean);
  if (!sources.length) return false;
  const slotKey = (piece.slotKey || '').toLowerCase();
  const nonClothing = ['top', 'outerwear', 'dress', 'shoes', 'bag'].includes(slotKey);
  const pieceText = `${piece.name || ''} ${piece.slotLabel || ''}`.toLowerCase();
  const isLegwear = !nonClothing && LEGWEAR_RE.test(pieceText);
  for (const src of sources) {
    for (const rawClause of src.split(/[,，。；;]+/)) {
      const clause = rawClause.trim();
      if (!clause || !OMISSION_CLAUSE_RE.test(clause)) continue;
      if (isLegwear && (LEGWEAR_RE.test(clause) || /(光腿|裸腿|腿部裸露|腿部落裸)/.test(clause))) {
        return true;
      }
      if (slotKey === 'bag' && /(包袋|手提包|单肩包|斜挎包|腋下包|托特包|背包|爱心包|马鞍包|水桶包|链条包|拎包|小包|包包|未背|未提)/.test(clause)) {
        return true;
      }
      if (piece.name && clause.toLowerCase().includes(piece.name.toLowerCase())) {
        return true;
      }
      if (slotKey !== 'accessory' && piece.slotLabel && clause.includes(piece.slotLabel)) {
        return true;
      }
    }
  }
  return false;
}

function resolvePieceBadge(piece: VisualPieceFeature): { label: string; cls: string; note: string } | null {
  const missingSlots = selectedJob.value?.visualReport?.qualityMissingSlots || [];
  const pKey = getPieceKey(piece);
  if (
    piece.vtonStatus === 'missing' ||
    missingSlots.includes(pKey) ||
    missingSlots.includes(piece.slotKey) ||
    (!piece.vtonStatus && isPieceFlaggedMissingInLegacyQc(piece))
  ) {
    return {
      label: '未呈现',
      cls: 'bg-amber-50 text-amber-800 border border-amber-200',
      note: piece.vtonStatusNote || 'VLM 质检报告已提示本次成图未能呈现该单品',
    };
  }
  if (piece.vtonStatus === 'applied' || (piece.vtonApplied && piece.vtonStatus !== 'text_reference')) {
    return {
      label: '1:1 实穿',
      cls: 'bg-black text-white',
      note: '已作为 1:1 参考原图融入本次试穿',
    };
  }
  if (piece.vtonStatus === 'text_reference') {
    return {
      label: '文字融入',
      cls: 'bg-[#EDEDED] text-[#555555]',
      note: piece.vtonStatusNote || '超出 5 件参考图上限，已通过文字描述融入画面',
    };
  }
  if (selectedJob.value?.visualReport?.engineType === 'dashscope_vton') {
    return {
      label: '搭配参考',
      cls: 'bg-[#EDEDED] text-[#666666]',
      note: piece.vtonStatusNote || '未参与本次 1:1 参考图融合，仅作搭配参考',
    };
  }
  return null;
}

const bodyZonePosition = computed(() => {
  const piece = activePiece.value;
  if (!piece) return null;
  switch (piece.slotKey) {
    case 'outerwear':
    case 'top':
      return { top: '28%', left: '50%', label: '上身区域' };
    case 'dress':
      return { top: '48%', left: '50%', label: '连衣裙主体' };
    case 'bottom':
      return { top: '60%', left: '50%', label: '下装区域' };
    case 'shoes':
      return { top: '87%', left: '50%', label: '足部鞋履' };
    case 'bag':
      return { top: '46%', left: '68%', label: '包袋配搭' };
    case 'accessory': {
      const txt = `${piece.name || ''} ${piece.zhSummary || ''}`;
      if (/(发饰|发夹|兔耳|发箍|头饰|帽)/.test(txt)) return { top: '12%', left: '50%', label: '头部配饰' };
      if (/(耳环|耳饰|耳钉|耳夹)/.test(txt)) return { top: '18%', left: '53%', label: '耳饰细节' };
      if (/(领结|领带|项链|choker|围巾|丝巾)/.test(txt)) return { top: '23%', left: '50%', label: '颈肩配饰' };
      if (/(袖口|袖饰|手链|手镯|腕表|手套)/.test(txt)) return { top: '45%', left: '36%', label: '腕部配饰' };
      if (LEGWEAR_RE.test(txt)) return { top: '68%', left: '50%', label: '腿部袜饰' };
      return { top: '54%', left: '54%', label: '配饰细节' };
    }
    default:
      return null;
  }
});

watch(
  () => props.plan.id,
  () => {
    showPrompt.value = false;
    activePieceSlotKey.value = null;
  }
);

onMounted(() => {
  void lookbookStore.refreshTryOnJobs();
  if (!aiJobsStore.modelsLoaded) {
    void aiJobsStore.refreshCustomModels();
  }
  window.addEventListener('keydown', onLightboxKeydown);
  ticker = window.setInterval(() => {
    nowTick.value = Date.now();
  }, 1000);
});

onUnmounted(() => {
  window.removeEventListener('keydown', onLightboxKeydown);
  if (ticker !== null) {
    window.clearInterval(ticker);
    ticker = null;
  }
});

async function handleUploadRef(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  uploadingRef.value = true;
  try {
    await wardrobeStore.uploadModelReference(file);
    selectedModelPreset.value = 'user';
    toast.show('本人 / 模特参考图已上传，生成试穿图时将自动携带该参考形象');
  } catch (err: any) {
    toast.show(err.message || '参考图上传失败');
  } finally {
    uploadingRef.value = false;
    input.value = '';
  }
}

async function handleGenerate() {
  if (isGenerating.value) return;
  submitting.value = true;
  try {
    const useUserPhoto = selectedModelPreset.value === 'user' && !!modelRefUrl.value;
    const job = await lookbookStore.submitTryOnJob({
      stylePreset: stylePreset.value,
      customPrompt: customPrompt.value.trim() || undefined,
      useReferencePhoto: useUserPhoto,
      generationMode: generationMode.value,
      modelPreset: selectedModelPreset.value,
      upperGarmentPreference: upperGarmentPreference.value,
      clientOrigin: typeof window !== 'undefined' ? window.location.origin : undefined,
      enableQualityCheck: enableQualityCheck.value,
    });
    if (job) {
      toast.show('生图任务已提交后台队列，刷新或切换页面都会自动保留进度与成图');
    }
  } catch (e: any) {
    toast.show(e.message || '提交生图任务失败');
  } finally {
    submitting.value = false;
  }
}

function selectHistoryJob(job: TryOnJob) {
  lookbookStore.selectedTryOnJobId = job.id;
  showPrompt.value = false;
  activePieceSlotKey.value = null;
}

function togglePieceHighlight(slotKey: string) {
  activePieceSlotKey.value = activePieceSlotKey.value === slotKey ? null : slotKey;
}

async function handleApplyAsCover(job: TryOnJob) {
  if (!job.previewImageUrl || applyingCoverId.value !== null || job.previewImageUrl === props.plan.tryOnImageUrl) {
    return;
  }
  applyingCoverId.value = job.id;
  try {
    const crossPlan = job.planId !== props.plan.id;
    await lookbookStore.applyTryOnJobAsCover(job.id, props.plan.id);
    lookbookStore.selectedTryOnJobId = job.id;
    toast.show(
      crossPlan
        ? '已设为本套封面，并已同步更新本套搭配单品与首页展示'
        : '已将该生成图设为当前方案封面并同步单品'
    );
  } catch (e: any) {
    toast.show(e.message || '设置封面失败');
  } finally {
    applyingCoverId.value = null;
  }
}

async function handleDeleteJob(job: TryOnJob) {
  if (deletingJobId.value !== null) return;
  deletingJobId.value = job.id;
  try {
    await lookbookStore.deleteTryOnJob(job.id);
    toast.show('已删除该条生成记录');
  } catch (e: any) {
    toast.show(e.message || '删除记录失败');
  } finally {
    deletingJobId.value = null;
  }
}

function formatShortTime(ts?: string) {
  if (!ts) return '';
  const d = new Date(ts);
  if (Number.isNaN(d.getTime())) return '';
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  return `${hh}:${mm}`;
}

function downloadPreview() {
  if (!activePreviewUrl.value) return;
  const a = document.createElement('a');
  a.href = activePreviewUrl.value;
  a.target = '_blank';
  a.download = `alta-tryon-${props.plan.id}.png`;
  a.click();
}
</script>

<template>
  <div class="space-y-4">
    <!-- Top Controls: Style Preset + Model Reference Strip -->
    <div class="rounded-2xl bg-white border border-black/[0.08] p-4 space-y-3.5">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex items-center gap-2 flex-wrap">
          <span class="text-[13px] font-semibold text-black">杂志上身预览工坊</span>
          <span
            class="px-2 py-0.5 rounded-full text-[10.5px] font-mono border"
            :class="
              vtonReady || hasImageApiReady
                ? 'bg-emerald-50 text-emerald-700 border-emerald-200'
                : 'bg-[#F5F5F5] text-[#666666] border-black/10'
            "
          >
            {{
              vtonReady
                ? `百炼多图试穿已激活 · ${displayVtonModel}`
                : hasImageApiReady
                  ? `通用生图已激活 · ${wardrobeStore.aiConfig.imageModel || 'gpt-image-1'}`
                  : wardrobeStore.aiConfig.imageUnsupportedOnMain
                    ? '主站不支持生图 · 请配独立生图通道或百炼 VTON'
                    : '演示降级模式（未配置生图 Key）'
            }}
          </span>
          <span class="px-2 py-0.5 rounded-full bg-[#F5F5F5] text-[#666666] text-[10.5px]">
            异步持久化 · 刷新不丢图
          </span>
        </div>
        <button
          type="button"
          @click="router.push({ path: '/profile', query: { tab: 'settings', panel: 'ai' } })"
          class="text-[11.5px] text-[#666666] hover:text-black underline"
        >
          配置百炼 VTON / 生图模型 →
        </button>
      </div>

      <!-- Plan C: Clean multi-image VTON notice + optional 3.0-pro upper garment selector -->
      <div v-if="vtonReady" class="space-y-2">
        <div class="px-3.5 py-2.5 rounded-2xl bg-[#FAFAFA] border border-black/[0.06] text-[11.5px] text-[#444444] leading-relaxed">
          {{
            wardrobeStore.aiConfig.vtonModel === 'qwen-image-3.0-pro'
              ? '阿里云百炼 qwen-image-3.0-pro 精细试衣已开启：1:1 融合模特与核心 2 件上下装（本地与公网均可直连，失败自动回退通用生图）。'
              : '阿里云百炼多图虚拟试穿已开启：Base64 直传模特与最多 5 件衣橱单品实现全套 1:1 融合（本地与公网均可直连，支持自定义场景光影与微调指令）。'
          }}
        </div>
        <div
          v-if="wardrobeStore.aiConfig.vtonModel === 'qwen-image-3.0-pro' && hasOuterwearAndTop && !isOnePiecePlan"
          class="flex flex-wrap items-center gap-2"
        >
          <span class="text-[11.5px] font-medium text-[#555555]">3.0-pro 优先上装：</span>
          <div class="inline-flex items-center rounded-full bg-[#F2F2F2] p-0.5 border border-black/[0.06]">
            <button
              type="button"
              @click="upperGarmentPreference = 'outerwear'"
              class="px-3 py-1 rounded-full text-[11px] font-medium transition"
              :class="upperGarmentPreference === 'outerwear' ? 'bg-black text-white' : 'text-[#555555] hover:text-black'"
            >
              优先实穿外套
            </button>
            <button
              type="button"
              @click="upperGarmentPreference = 'top'"
              class="px-3 py-1 rounded-full text-[11px] font-medium transition"
              :class="upperGarmentPreference === 'top' ? 'bg-black text-white' : 'text-[#555555] hover:text-black'"
            >
              优先实穿内搭上衣
            </button>
          </div>
        </div>
      </div>

      <!-- Editorial Atmosphere Presets & Speed Mode -->
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex flex-wrap gap-1.5">
          <button
            v-for="p in STYLE_PRESETS"
            :key="p.id"
            type="button"
            @click="stylePreset = p.id"
            class="px-3 py-1 rounded-full text-[12px] font-medium transition"
            :class="stylePreset === p.id ? 'bg-black text-white' : 'bg-[#F5F5F5] text-[#333333] hover:bg-[#EBEBEB]'"
          >
            {{ p.label }}
          </button>
        </div>

        <div
          v-if="!vtonReady"
          class="inline-flex items-center rounded-full bg-[#F2F2F2] p-0.5 border border-black/[0.06]"
        >
          <button
            v-for="m in GENERATION_MODES"
            :key="m.id"
            type="button"
            @click="generationMode = m.id"
            class="px-2.5 py-1 rounded-full text-[11px] font-medium transition"
            :class="generationMode === m.id ? 'bg-white text-black shadow-xs' : 'text-[#666666] hover:text-black'"
          >
            {{ m.label }}
          </button>
        </div>
      </div>

      <!-- Post-generation VLM Quality Gate Switch -->
      <div class="flex flex-wrap items-center justify-between gap-2 px-3 py-2 rounded-2xl bg-[#FAFAFA] border border-black/[0.06] text-[11.5px]">
        <div class="flex items-center gap-1.5 text-[#333333]">
          <AppIcon name="shield-check" :size="14" class="text-black" />
          <span class="font-medium">VLM 自动质检防翻车</span>
          <span class="text-[#666666] hidden sm:inline">（核对人物与单品还原度，不达标最多自动重画 1 次）</span>
        </div>
        <button
          type="button"
          @click="toggleQualityCheck"
          class="px-3 py-1 rounded-full text-[11px] font-medium border transition"
          :class="
            enableQualityCheck
              ? 'bg-black text-white border-black'
              : 'bg-white text-[#666666] border-black/15 hover:border-black'
          "
        >
          {{ enableQualityCheck ? '已开启 · 高保真验收' : '已关闭 · 极速直出' }}
        </button>
      </div>

      <!-- Model Picker: User Reference Photo + Brand-New Chinese Models + Custom AI Models + HD Lightbox -->
      <div class="p-3 rounded-2xl bg-[#FAFAFA] border border-black/[0.06] space-y-2.5">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex items-center gap-2 flex-wrap">
            <span class="text-[12px] font-medium text-black">选择试穿模特</span>
            <span class="text-[11px] text-[#777777]">点击右上角眼睛可放大预览脸型与全身</span>
          </div>
          <div class="flex flex-wrap items-center gap-1.5">
            <button
              type="button"
              @click="openModelPreview()"
              class="inline-flex items-center gap-1 px-2.5 py-1 rounded-full bg-white hover:bg-[#F2F2F2] border border-black/15 text-[11px] font-medium text-black transition"
            >
              <AppIcon name="eye" :size="12" />
              大图浏览
            </button>
            <button
              type="button"
              @click="openCustomModelGenerator()"
              class="inline-flex items-center gap-1 px-2.5 py-1 rounded-full bg-black text-white hover:bg-[#262626] text-[11px] font-medium transition"
            >
              <AppIcon name="sparkles" :size="11" />
              AI 捏新模特
            </button>
            <input ref="refInput" type="file" accept="image/jpeg,image/png,image/webp" class="hidden" @change="handleUploadRef" />
            <button
              type="button"
              @click="refInput?.click()"
              :disabled="uploadingRef"
              class="px-2.5 py-1 rounded-full bg-white hover:bg-black hover:text-white border border-black/15 text-[11px] font-medium text-black transition"
            >
              {{ uploadingRef ? '上传中...' : modelRefUrl ? '更换本人参考照' : '+ 上传本人全身照' }}
            </button>
          </div>
        </div>

        <div class="grid grid-cols-3 sm:grid-cols-4 md:grid-cols-5 gap-2.5">
          <div
            v-for="m in allPreviewableModels"
            :key="m.id"
            role="button"
            tabindex="0"
            @click="selectedModelPreset = m.id"
            @keydown.enter.prevent="selectedModelPreset = m.id"
            class="group relative rounded-2xl border bg-white overflow-hidden cursor-pointer transition flex flex-col"
            :class="
              selectedModelPreset === m.id
                ? 'border-black ring-1 ring-black shadow-xs'
                : 'border-black/[0.08] hover:border-black/35'
            "
          >
            <div class="relative aspect-[3/4] w-full bg-white overflow-hidden">
              <img
                :src="m.thumb"
                :alt="m.label"
                class="w-full h-full object-cover object-top transition duration-300 group-hover:scale-[1.03]"
              />
              <!-- Selected Checkmark Badge -->
              <span
                v-if="selectedModelPreset === m.id"
                class="absolute top-1.5 left-1.5 w-5 h-5 rounded-full bg-black text-white flex items-center justify-center shadow-xs"
                aria-label="已选中"
              >
                <AppIcon name="check" :size="11" />
              </span>
              <!-- High-Res Preview Trigger -->
              <button
                type="button"
                @click.stop="openModelPreview(m.id)"
                title="预览模特大图与脸型"
                :aria-label="`预览 ${m.label}`"
                class="absolute top-1.5 right-1.5 w-6 h-6 rounded-full bg-white/90 hover:bg-black hover:text-white text-black border border-black/10 flex items-center justify-center shadow-xs transition"
              >
                <AppIcon name="eye" :size="12" />
              </button>
              <!-- Delete Trigger for User-Generated Custom Models -->
              <button
                v-if="m.isCustomAi && m.filename"
                type="button"
                @click.stop="handleDeleteCustomModel(m)"
                :disabled="deletingModelFilename === m.filename"
                title="删除该定制模特"
                aria-label="删除定制模特"
                class="absolute bottom-1.5 right-1.5 w-5 h-5 rounded-full bg-white/90 hover:bg-black hover:text-white text-[#666666] opacity-0 group-hover:opacity-100 flex items-center justify-center shadow-xs transition"
              >
                <AppIcon name="x" :size="10" />
              </button>
            </div>
            <div class="px-2 py-1.5 bg-white border-t border-black/[0.05]">
              <div class="text-[11.5px] font-medium text-black truncate">{{ m.label }}</div>
              <div class="text-[10px] text-[#666666] truncate">{{ m.shortTag }}</div>
            </div>
          </div>

          <!-- Dashed Card: Generate Custom Sweet/Yujie AI Model -->
          <button
            type="button"
            @click="openCustomModelGenerator()"
            class="rounded-2xl border border-dashed border-black/20 hover:border-black bg-white/70 hover:bg-white transition flex flex-col items-center justify-center text-center p-2.5 min-h-[140px]"
          >
            <span class="w-8 h-8 rounded-full bg-[#F5F5F5] flex items-center justify-center text-black mb-1.5">
              <AppIcon name="sparkles" :size="15" />
            </span>
            <span class="text-[11.5px] font-medium text-black">AI 捏新模特</span>
            <span class="text-[10px] text-[#777777] mt-0.5 leading-tight">纯欲甜妹 / 元气甜妹 / 清冷 / 盐系</span>
          </button>
        </div>
      </div>

      <!-- Concurrent Cross-Plan Background Tasks Pill Bar (Non-Blocking) -->
      <div
        v-if="otherActiveJobs.length > 0"
        class="flex flex-wrap items-center justify-between gap-2 px-3 py-2 rounded-2xl bg-[#FAFAFA] border border-black/[0.06] text-[11px]"
      >
        <div class="flex items-center gap-1.5 text-[#333333]">
          <span class="w-1.5 h-1.5 rounded-full bg-emerald-500 animate-pulse" />
          <span>后台另有 <b class="font-mono text-black">{{ otherActiveJobs.length }}</b> 套搭配正在并发试穿，可继续为当前这套提交生成：</span>
        </div>
        <div class="flex flex-wrap items-center gap-1.5">
          <button
            v-for="bg in otherActiveJobs"
            :key="'bg-' + bg.id"
            type="button"
            @click="jumpToConcurrentPlan(bg.planId)"
            class="px-2.5 py-0.5 rounded-full bg-white hover:bg-black hover:text-white border border-black/15 text-[10.5px] font-medium text-black transition inline-flex items-center gap-1"
          >
            <span class="truncate max-w-[110px]">{{ bg.planThemeTitle || `方案 #${bg.planId}` }}</span>
            <span class="font-mono opacity-75">{{ getJobElapsedSeconds(bg) }}s</span>
          </button>
        </div>
      </div>

      <!-- Optional Custom Direction + Generate CTA -->
      <div class="flex flex-col sm:flex-row gap-2">
        <input
          v-model="customPrompt"
          @keyup.enter="handleGenerate"
          :disabled="isGenerating"
          type="text"
          placeholder="可选补充氛围要求，如：自然步行抓拍 / 低饱和胶片感 / 手持咖啡..."
          class="flex-1 px-4 py-2 rounded-full bg-[#F5F5F5] focus:bg-white border border-transparent focus:border-black outline-none text-[12.5px] transition disabled:opacity-60"
        />
        <button
          type="button"
          @click="handleGenerate"
          :disabled="isGenerating"
          class="shrink-0 px-5 py-2.5 rounded-full bg-black hover:bg-[#262626] text-white text-[13px] font-medium transition flex items-center justify-center gap-1.5 disabled:opacity-60 disabled:cursor-not-allowed"
        >
          <AppIcon v-if="isGenerating" name="loader" :size="15" class="animate-spin" />
          <AppIcon v-else name="sparkles" :size="15" />
          {{
            isGenerating
              ? `后台渲染中 (${elapsedSeconds}s)...`
              : activePreviewUrl
                ? vtonReady
                  ? '重新生成 1:1 专业试穿图'
                  : '再生成一张上身图'
                : vtonReady
                  ? '一键生成 1:1 专业试穿效果图'
                  : '一键生成 AI 上身预览图'
          }}
        </button>
      </div>
    </div>

    <!-- Main Editorial Preview Stage -->
    <div class="relative min-h-[420px] rounded-3xl bg-white border border-black/[0.08] overflow-hidden flex flex-col items-center justify-center p-5">
      <!-- Persistent Async Generating Overlay (Survives Page Refresh!) -->
      <div
        v-if="isGenerating"
        class="absolute inset-0 z-20 bg-white/88 backdrop-blur-sm flex flex-col items-center justify-center gap-3 p-6 text-center"
      >
        <div class="w-40 h-56 rounded-2xl bg-[#F5F5F5] border border-black/10 relative overflow-hidden">
          <div class="scan-beam w-full h-16 bg-gradient-to-b from-transparent via-black/15 to-black/35 border-b-2 border-black" />
        </div>
        <div class="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-black text-white text-[11.5px] font-mono">
          <span class="w-1.5 h-1.5 rounded-full bg-emerald-400 animate-pulse" />
          <span>JOB #{{ activeJobForPlan?.id || '...' }} · 已耗时 {{ elapsedSeconds }}s</span>
        </div>
        <div class="w-full max-w-sm">
          <AltaProgressBar
            :progress="tryOnProgress"
            :label="tryOnStageLabel"
            :elapsed-sec="elapsedSeconds"
            sublabel="任务已持久化到数据库，现在刷新页面或去逛衣橱/灵感广场都不会中断，完成后自动落盘存档。"
          />
        </div>
      </div>

      <!-- Result Showcase -->
      <template v-if="activePreviewUrl">
        <div class="relative w-full flex flex-col items-center">
          <div class="relative max-w-[360px] w-full aspect-[3/4] rounded-2xl bg-[#FAFAFA] overflow-hidden shadow-editorial group/stage">
            <img
              :src="getThumbUrl(activePreviewUrl, 720)"
              :alt="plan.themeTitle"
              decoding="async"
              @click="openHdLightbox(activePreviewUrl)"
              class="w-full h-full object-cover object-top cursor-zoom-in"
              title="点击加载高清原图"
            />

            <!-- Body-Zone Focus Ring & Callout when user clicks a piece below -->
            <div
              v-if="bodyZonePosition && activePiece"
              class="absolute -translate-x-1/2 -translate-y-1/2 z-10 pointer-events-none flex flex-col items-center gap-1 transition-all duration-300"
              :style="{ top: bodyZonePosition.top, left: bodyZonePosition.left }"
            >
              <span class="w-8 h-8 rounded-full border-2 border-white bg-black/25 ring-2 ring-black/60 animate-pulse" />
              <span class="px-2.5 py-0.5 rounded-full bg-black/85 text-white text-[10.5px] font-medium whitespace-nowrap backdrop-blur-sm shadow-sm">
                {{
                  resolvePieceBadge(activePiece)?.label === '未呈现'
                    ? `${activePiece.slotLabel} · 未成功呈现（质检已捕获）`
                    : `${activePiece.slotLabel} · ${activePiece.name}`
                }}
              </span>
            </div>

            <div class="absolute top-3 right-3 flex items-center gap-1.5">
              <SetPlanCoverButton
                v-if="selectedJob?.previewImageUrl"
                size="md"
                :is-current-cover="selectedJob.previewImageUrl === plan.tryOnImageUrl"
                :loading="applyingCoverId === selectedJob.id"
                :disabled="applyingCoverId !== null && applyingCoverId !== selectedJob.id"
                @click="handleApplyAsCover(selectedJob)"
              />
              <button
                type="button"
                @click.stop="openHdLightbox(activePreviewUrl)"
                title="点击加载高清原图"
                class="w-8 h-8 rounded-full bg-white/90 hover:bg-black hover:text-white text-black flex items-center justify-center shadow-sm transition"
              >
                <AppIcon name="maximize" :size="14" />
              </button>
              <button
                type="button"
                @click.stop="downloadPreview"
                title="下载高清预览图"
                class="w-8 h-8 rounded-full bg-white/90 hover:bg-black hover:text-white text-black flex items-center justify-center shadow-sm transition"
              >
                <AppIcon name="download" :size="14" />
              </button>
            </div>
          </div>

          <!-- Interactive Piece Comparison Strip ("本套单品视觉对照") -->
          <div v-if="displayPieces.length > 0" class="mt-4 w-full max-w-lg space-y-2">
            <div class="flex items-center justify-between gap-2 text-[11.5px] flex-wrap">
              <div class="flex items-center gap-1.5">
                <span class="font-medium text-black">
                  {{ isCrossPlanPreview ? '该试穿记录实穿单品对照' : '本套单品视觉对照' }}
                </span>
                <span
                  v-if="isCrossPlanPreview"
                  class="px-2 py-0.5 rounded-full bg-[#F2F2F2] text-[#444444] text-[10px]"
                >
                  点「设为本套封面」将同步更新方案单品
                </span>
              </div>
              <span class="text-[#777777]">点击单品卡片可定位模特穿着区域与细节解析</span>
            </div>
            <div class="grid grid-cols-3 sm:grid-cols-5 gap-2">
              <button
                v-for="piece in displayPieces"
                :key="piece.slotKey + '-' + (piece.itemId || piece.name)"
                type="button"
                @click="togglePieceHighlight(piece.slotKey)"
                class="rounded-xl p-1.5 border text-left transition flex flex-col items-center focus:outline-none"
                :class="
                  activePieceSlotKey === piece.slotKey
                    ? 'border-black bg-[#F2F2F2] ring-1 ring-black'
                    : 'border-black/[0.08] bg-[#FAFAFA] hover:border-black/30'
                "
              >
                <div class="w-full aspect-square rounded-lg bg-white p-1 flex items-center justify-center overflow-hidden">
                  <GarmentVisual
                    :image-url="piece.imageUrl"
                    :svg-type="piece.svgType"
                    :color-hex="piece.colorHex"
                    :alt="piece.name"
                  />
                </div>
                <span class="mt-1 text-[10px] font-medium text-black truncate w-full text-center">{{ piece.slotLabel }}</span>
                <span
                  v-if="resolvePieceBadge(piece)"
                  :title="resolvePieceBadge(piece)!.note"
                  class="mt-0.5 px-1.5 py-0.2 rounded-full text-[9px] font-medium"
                  :class="resolvePieceBadge(piece)!.cls"
                >
                  {{ resolvePieceBadge(piece)!.label }}
                </span>
              </button>
            </div>
          </div>

          <!-- Plan D: Structured Chinese AI Visual Feature Analysis Report -->
          <div
            v-if="selectedJob"
            class="mt-3.5 w-full max-w-lg rounded-2xl bg-[#FAFAFA] border border-black/[0.08] p-3.5 space-y-2.5 text-left"
          >
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div class="flex items-center gap-1.5">
                <AppIcon name="sparkles" :size="13" class="text-black" />
                <span class="text-[12.5px] font-semibold text-black">AI 视觉特征解析报告</span>
              </div>
              <div class="flex flex-wrap items-center gap-1.5">
                <span
                  class="px-2 py-0.5 rounded-full text-[10px] font-medium border"
                  :class="
                    selectedJob.visualReport?.engineType === 'dashscope_vton'
                      ? 'bg-black text-white border-black'
                      : selectedJob.visualReport?.engineType === 'general_image'
                        ? 'bg-emerald-50 text-emerald-700 border-emerald-200'
                        : 'bg-white text-[#555555] border-black/10'
                  "
                >
                  {{
                    selectedJob.visualReport?.engineType === 'dashscope_vton'
                      ? '百炼 VTON 1:1 实穿'
                      : selectedJob.visualReport?.engineType === 'general_image'
                        ? '通用生图融合'
                        : selectedJob.usedRealImageModel
                          ? 'AI 试穿生图'
                          : '杂志示意样片'
                  }}
                </span>
                <span
                  class="px-2 py-0.5 rounded-full text-[10px] font-medium bg-white border border-black/10 text-[#444444]"
                >
                  {{
                    selectedJob.visualReport?.usedRealVlm
                      ? `VLM 解析 ${selectedJob.visualReport.referencedGarmentCount} 件`
                      : selectedJob.visualReport?.usedGarmentImagesInGen
                        ? '原图 1:1 融合'
                        : '衣橱属性解析'
                  }}
                </span>
                <span
                  v-if="selectedJob.visualReport?.qualityCheckExecuted"
                  class="px-2 py-0.5 rounded-full text-[10px] font-mono border"
                  :class="
                    selectedJob.visualReport.qualityCheckPassed
                      ? 'bg-emerald-50 text-emerald-700 border-emerald-200'
                      : 'bg-amber-50 text-amber-800 border-amber-200'
                  "
                >
                  {{
                    (selectedJob.visualReport.qualityRetryCount || 0) > 0
                      ? `自动重画复检 · ${selectedJob.visualReport.qualityScore}分`
                      : selectedJob.visualReport.qualityCheckPassed
                        ? `VLM 质检通过 · ${selectedJob.visualReport.qualityScore}分`
                        : `质检提示 · ${selectedJob.visualReport.qualityScore}分`
                  }}
                </span>
              </div>
            </div>

            <div
              v-if="selectedJob.visualReport?.qualityCheckExecuted && selectedJob.visualReport?.qualitySummary"
              class="px-3 py-2 rounded-xl bg-white border border-black/[0.06] text-[11px] text-[#333333] leading-relaxed flex flex-wrap items-center gap-1.5"
            >
              <AppIcon name="shield-check" :size="13" class="text-black shrink-0" />
              <span>{{ selectedJob.visualReport.qualitySummary }}</span>
              <span
                v-if="selectedJob.visualReport.qualityIssues && selectedJob.visualReport.qualityIssues.length > 0"
                class="text-[#666666]"
              >
                （{{ selectedJob.visualReport.qualityIssues.join('；') }}）
              </span>
            </div>

            <div
              v-if="selectedJob.visualReport?.vtonFallbackReason"
              class="px-3 py-2 rounded-xl bg-amber-50 border border-amber-200 text-[11px] text-amber-800 leading-relaxed"
            >
              {{ selectedJob.visualReport.vtonFallbackReason }}
            </div>

            <div
              v-if="selectedJob.visualReport"
              class="flex flex-wrap items-center gap-1.5 text-[11px] text-[#555555]"
            >
              <span class="px-2 py-0.5 rounded-full bg-white border border-black/[0.06]">
                {{ selectedJob.visualReport.bodyProfile }}
              </span>
              <span class="px-2 py-0.5 rounded-full bg-white border border-black/[0.06]">
                {{ selectedJob.visualReport.sceneLabel }}
              </span>
              <span class="text-[#333333] leading-relaxed">
                {{ selectedJob.visualReport.overallPalette }}
              </span>
            </div>

            <div v-if="displayPieces.length > 0" class="space-y-1.5 pt-1 border-t border-black/[0.06]">
              <div
                v-for="piece in displayPieces"
                :key="'rpt-' + getPieceKey(piece)"
                @click="togglePieceHighlight(getPieceKey(piece))"
                class="flex items-start gap-2 px-2.5 py-1.5 rounded-xl cursor-pointer transition"
                :class="
                  activePieceSlotKey === getPieceKey(piece)
                    ? 'bg-white border border-black/25 shadow-2xs'
                    : 'hover:bg-white/80'
                "
              >
                <span class="shrink-0 mt-0.5 px-1.5 py-0.5 rounded-md bg-black text-white text-[10px] font-medium">
                  {{ piece.slotLabel }}
                </span>
                <div class="min-w-0 flex-1 text-[11.5px] leading-relaxed">
                  <div class="flex items-center gap-1.5 flex-wrap">
                    <span class="font-medium text-black">{{ piece.name }}</span>
                    <span
                      v-if="resolvePieceBadge(piece)"
                      :title="resolvePieceBadge(piece)!.note"
                      class="px-1.5 py-0.2 rounded-full text-[9.5px] font-medium"
                      :class="resolvePieceBadge(piece)!.cls"
                    >
                      {{ resolvePieceBadge(piece)!.label }}
                    </span>
                  </div>
                  <span class="text-[#666666]">{{ piece.zhSummary }}</span>
                  <p
                    v-if="piece.vtonStatusNote && (piece.vtonStatus === 'missing' || piece.vtonStatus === 'text_reference')"
                    class="mt-0.5 text-[10.5px]"
                    :class="piece.vtonStatus === 'missing' ? 'text-[#8A5A00]' : 'text-[#777777]'"
                  >
                    {{ piece.vtonStatusNote }}
                  </p>
                </div>
              </div>
            </div>

            <div
              v-if="selectedJob.notice || selectedJob.promptUsed"
              class="pt-2 border-t border-black/[0.06] flex flex-wrap items-center justify-between gap-2 text-[11px] text-[#666666]"
            >
              <span class="flex-1 min-w-[200px]">{{ selectedJob.notice }}</span>
              <button
                v-if="selectedJob.promptUsed"
                type="button"
                @click="showPrompt = !showPrompt"
                class="text-black font-medium shrink-0 underline underline-offset-2"
              >
                {{ showPrompt ? '收起底层 Prompt' : '查看底层英文 Prompt' }}
              </button>
            </div>
          </div>

          <div
            v-if="showPrompt && selectedJob?.promptUsed"
            class="mt-2 w-full max-w-lg p-3 rounded-2xl bg-[#F5F5F5] font-mono text-[11px] text-[#333333] leading-relaxed break-words"
          >
            {{ selectedJob.promptUsed }}
          </div>
        </div>
      </template>

      <!-- Empty State Before First Generation -->
      <div v-else class="py-10 text-center space-y-3 max-w-md">
        <div class="w-14 h-14 mx-auto rounded-full bg-[#F5F5F5] flex items-center justify-center text-black">
          <AppIcon name="image" :size="24" />
        </div>
        <h4 class="text-[16px] font-semibold text-black">把这套搭配穿在模特或你自己身上看看</h4>
        <p class="text-[12.5px] text-[#666666] leading-relaxed">
          点击上方「一键生成 AI 上身预览图」：后台异步队列将自动持久保存每张成图与任务状态，无需手动点击保存，刷新页面也不会丢失。
        </p>
      </div>
    </div>

    <!-- Auto-Saved Generation History Filmstrip (Midjourney / 即梦 / Alta style) -->
    <div
      v-if="lookbookStore.tryOnJobs.length > 0"
      class="rounded-2xl bg-white border border-black/[0.08] p-4 space-y-3"
    >
      <div class="flex items-center justify-between gap-2">
        <div class="flex items-center gap-2">
          <span class="text-[12.5px] font-semibold text-black">近期生成记录（自动存档）</span>
          <span class="font-mono text-[11px] text-[#666666]">{{ lookbookStore.tryOnJobs.length }} 条</span>
        </div>
        <span class="text-[11px] text-[#666666]">未点收藏也会保留，点击缩略图随时对比</span>
      </div>

      <div class="flex gap-2.5 overflow-x-auto pb-1">
        <div
          v-for="job in lookbookStore.tryOnJobs"
          :key="job.id"
          @click="selectHistoryJob(job)"
          class="group relative w-[110px] shrink-0 rounded-xl overflow-hidden border cursor-pointer transition flex flex-col bg-white"
          :class="
            selectedJob?.id === job.id
              ? 'border-black ring-1 ring-black'
              : 'border-black/[0.08] hover:border-black/40'
          "
        >
          <div class="aspect-[3/4] bg-[#F5F5F5] relative flex items-center justify-center">
            <img
              v-if="job.previewImageUrl"
              :src="getThumbUrl(job.previewImageUrl, 240)"
              :alt="job.planThemeTitle || '试穿记录'"
              loading="lazy"
              decoding="async"
              class="w-full h-full object-cover object-top"
            />
            <div
              v-else-if="job.status === 'QUEUED' || job.status === 'PROCESSING'"
              class="flex flex-col items-center gap-1.5 px-2 text-center"
            >
              <span class="w-4 h-4 rounded-full border-2 border-black border-t-transparent animate-spin" />
              <span class="text-[10px] font-medium text-black">生成中 {{ getJobElapsedSeconds(job) }}s</span>
            </div>
            <div v-else class="px-2 text-center text-[10px] text-[#666666]">
              生成失败
            </div>

            <span
              class="absolute top-1.5 left-1.5 px-1.5 py-0.5 rounded-full text-[9px] font-mono"
              :class="
                job.status === 'PROCESSING' || job.status === 'QUEUED'
                  ? 'bg-black text-white'
                  : job.usedRealImageModel
                    ? 'bg-black/80 text-white'
                    : 'bg-white/90 text-black'
              "
            >
              {{
                job.status === 'PROCESSING' || job.status === 'QUEUED'
                  ? '进行中'
                  : job.status === 'FAILED'
                    ? '失败'
                    : job.visualReport?.engineType === 'dashscope_vton' || job.endpointUsed?.includes('vton') || job.endpointUsed?.includes('qwen-image') || job.endpointUsed?.includes('wan2.7') || job.endpointUsed?.includes('aitryon')
                      ? 'VTON'
                      : job.usedRealImageModel
                        ? 'AI'
                        : '样片'
              }}
            </span>

            <button
              v-if="job.previewImageUrl"
              type="button"
              @click.stop="openHdLightbox(job.previewImageUrl)"
              title="查看高清大图"
              class="absolute bottom-1.5 right-1.5 w-6 h-6 rounded-full bg-black/70 hover:bg-black text-white opacity-0 group-hover:opacity-100 flex items-center justify-center transition"
            >
              <AppIcon name="maximize" :size="11" />
            </button>

            <button
              v-if="job.status !== 'PROCESSING' && job.status !== 'QUEUED'"
              type="button"
              @click.stop="handleDeleteJob(job)"
              :disabled="deletingJobId === job.id"
              title="删除该条记录"
              class="absolute top-1.5 right-1.5 w-5 h-5 rounded-full bg-white/90 hover:bg-black hover:text-white text-[#666666] opacity-0 group-hover:opacity-100 flex items-center justify-center transition disabled:opacity-60"
            >
              <AppIcon v-if="deletingJobId === job.id" name="loader" :size="10" class="animate-spin" />
              <AppIcon v-else name="x" :size="11" />
            </button>
          </div>
          <div class="px-1.5 py-1.5 bg-white flex-1 flex flex-col justify-between">
            <div>
              <div class="text-[10px] text-black truncate">
                {{ job.planThemeTitle || `方案 #${job.planId}` }}
              </div>
              <div class="text-[9.5px] font-mono text-[#666666] flex items-center justify-between">
                <span>#{{ job.id }}</span>
                <span>{{ formatShortTime(job.createdAt) }}</span>
              </div>
            </div>
            <div v-if="job.previewImageUrl" class="mt-1.5">
              <SetPlanCoverButton
                size="xs"
                :is-current-cover="job.previewImageUrl === plan.tryOnImageUrl"
                :loading="applyingCoverId === job.id"
                :disabled="applyingCoverId !== null && applyingCoverId !== job.id"
                :emphasized="selectedJob?.id === job.id"
                @click="handleApplyAsCover(job)"
              />
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- High-Res Model Lightbox Preview Modal -->
    <Teleport to="body">
      <div
        v-if="previewOpen && activePreviewModel"
        role="dialog"
        aria-modal="true"
        aria-label="模特大图预览"
        @click.self="closeModelPreview()"
        class="fixed inset-0 z-[80] bg-black/65 backdrop-blur-sm flex items-center justify-center p-4"
      >
        <div class="relative w-full max-w-[780px] rounded-3xl bg-white border border-black/[0.08] shadow-2xl overflow-hidden grid grid-cols-1 md:grid-cols-12">
          <!-- Left: Large Pure-White Studio Portrait + Face Zoom Toggle -->
          <div class="md:col-span-7 relative bg-[#FAFAFA] flex items-center justify-center p-4 min-h-[380px] max-h-[76vh] overflow-hidden">
            <img
              :src="activePreviewModel.thumb"
              :alt="activePreviewModel.label"
              class="max-h-[68vh] w-auto rounded-2xl object-contain bg-white transition-transform duration-300 ease-out"
              :class="previewZoomFace ? 'scale-[1.9] origin-top' : 'scale-100 origin-center'"
            />

            <!-- Prev / Next Arrows -->
            <button
              v-if="allPreviewableModels.length > 1"
              type="button"
              @click="stepPreviewModel(-1)"
              aria-label="上一位模特"
              class="absolute left-3 top-1/2 -translate-y-1/2 w-9 h-9 rounded-full bg-white/95 hover:bg-black hover:text-white text-black border border-black/10 flex items-center justify-center shadow-sm transition"
            >
              <AppIcon name="chevron-left" :size="18" />
            </button>
            <button
              v-if="allPreviewableModels.length > 1"
              type="button"
              @click="stepPreviewModel(1)"
              aria-label="下一位模特"
              class="absolute right-3 top-1/2 -translate-y-1/2 w-9 h-9 rounded-full bg-white/95 hover:bg-black hover:text-white text-black border border-black/10 flex items-center justify-center shadow-sm transition"
            >
              <AppIcon name="chevron-right" :size="18" />
            </button>

            <!-- Zoom Face / Full Body Toggle -->
            <button
              type="button"
              @click="previewZoomFace = !previewZoomFace"
              class="absolute bottom-3 left-1/2 -translate-x-1/2 inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-black/85 hover:bg-black text-white text-[11.5px] font-medium backdrop-blur-sm shadow-sm transition"
            >
              <AppIcon :name="previewZoomFace ? 'minimize' : 'maximize'" :size="12" />
              {{ previewZoomFace ? '还原看全身' : '放大看脸型' }}
            </button>
          </div>

          <!-- Right: Archetype Specs & CTA -->
          <div class="md:col-span-5 p-5 md:p-6 flex flex-col justify-between bg-white border-t md:border-t-0 md:border-l border-black/[0.06]">
            <div class="space-y-4">
              <div class="flex items-start justify-between gap-2">
                <div>
                  <span class="font-mono text-[11px] text-[#666666]">
                    {{ activePreviewIndex + 1 }} / {{ allPreviewableModels.length }}
                  </span>
                  <h4 class="text-[19px] font-semibold text-black mt-0.5">{{ activePreviewModel.label }}</h4>
                  <p class="text-[12px] text-[#666666] mt-0.5">{{ activePreviewModel.shortTag }}</p>
                </div>
                <button
                  type="button"
                  @click="closeModelPreview()"
                  aria-label="关闭预览"
                  class="w-8 h-8 rounded-full bg-[#F5F5F5] hover:bg-black hover:text-white text-black flex items-center justify-center transition"
                >
                  <AppIcon name="x" :size="15" />
                </button>
              </div>

              <div class="space-y-2.5 pt-2 border-t border-black/[0.06]">
                <div class="p-3 rounded-2xl bg-[#FAFAFA] border border-black/[0.05]">
                  <div class="text-[11px] text-[#777777]">五官与气质特征</div>
                  <div class="text-[12.5px] font-medium text-black mt-0.5 leading-relaxed">
                    {{ activePreviewModel.faceVibe }}
                  </div>
                </div>
                <div class="p-3 rounded-2xl bg-[#FAFAFA] border border-black/[0.05]">
                  <div class="text-[11px] text-[#777777]">推荐试穿风格</div>
                  <div class="text-[12.5px] text-[#333333] mt-0.5 leading-relaxed">
                    {{ activePreviewModel.fitFor }}
                  </div>
                </div>
              </div>
            </div>

            <div class="pt-4 mt-4 border-t border-black/[0.06] space-y-2">
              <button
                type="button"
                @click="selectFromPreview()"
                class="w-full py-2.5 rounded-full text-[13.5px] font-medium transition flex items-center justify-center gap-1.5"
                :class="
                  selectedModelPreset === activePreviewModel.id
                    ? 'bg-[#F2F2F2] text-black border border-black/15'
                    : 'bg-black hover:bg-[#262626] text-white'
                "
              >
                <AppIcon v-if="selectedModelPreset === activePreviewModel.id" name="check" :size="14" />
                {{ selectedModelPreset === activePreviewModel.id ? '当前已选中' : '选用这位模特' }}
              </button>
              <button
                v-if="activePreviewModel.isCustomAi && activePreviewModel.filename"
                type="button"
                @click="handleDeleteCustomModel(activePreviewModel)"
                :disabled="deletingModelFilename === activePreviewModel.filename"
                class="w-full py-2 rounded-full text-[12px] text-[#666666] hover:text-black hover:bg-[#F5F5F5] transition"
              >
                删除这位定制模特
              </button>
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- Custom AI Sweet/Yujie Studio Model Generator Modal -->
    <Teleport to="body">
      <div
        v-if="customModalOpen"
        role="dialog"
        aria-modal="true"
        aria-label="AI 捏专属试穿模特"
        @click.self="!generatingCustomModel && (customModalOpen = false)"
        class="fixed inset-0 z-[80] bg-black/60 backdrop-blur-sm flex items-center justify-center p-4"
      >
        <div class="w-full max-w-[520px] rounded-3xl bg-white border border-black/[0.08] shadow-2xl p-5 md:p-6 space-y-4">
          <div class="flex items-start justify-between gap-3">
            <div>
              <h4 class="text-[17px] font-semibold text-black">AI 捏专属试穿模特</h4>
              <p class="text-[12px] text-[#666666] mt-0.5">
                基于你的云端生图 / 百炼通道实时生成纯白底全身棚拍模特，保存后可反复试穿全衣橱
              </p>
            </div>
            <button
              type="button"
              :disabled="generatingCustomModel"
              @click="customModalOpen = false"
              aria-label="关闭"
              class="w-8 h-8 rounded-full bg-[#F5F5F5] hover:bg-black hover:text-white text-black flex items-center justify-center transition disabled:opacity-40"
            >
              <AppIcon name="x" :size="15" />
            </button>
          </div>

          <div class="space-y-2">
            <div class="text-[12px] font-medium text-black">选择脸型与气质模板</div>
            <div class="grid grid-cols-2 sm:grid-cols-3 gap-2">
              <button
                v-for="opt in MODEL_ARCHETYPE_OPTIONS"
                :key="opt.key"
                type="button"
                @click="customArchetype = opt.key"
                class="p-2.5 rounded-2xl border text-left transition"
                :class="
                  customArchetype === opt.key
                    ? 'border-black bg-black text-white'
                    : 'border-black/[0.08] bg-[#FAFAFA] text-black hover:border-black/35'
                "
              >
                <div class="text-[12.5px] font-semibold">{{ opt.label }}</div>
                <div
                  class="text-[10.5px] mt-0.5 leading-tight"
                  :class="customArchetype === opt.key ? 'text-white/80' : 'text-[#666666]'"
                >
                  {{ opt.hint }}
                </div>
              </button>
            </div>
          </div>

          <div class="space-y-1.5">
            <label for="custom-model-prompt" class="block text-[12px] font-medium text-black">
              补充五官 / 发型 / 身高偏好（选填）
            </label>
            <input
              id="custom-model-prompt"
              v-model="customModelPrompt"
              type="text"
              :disabled="generatingCustomModel"
              placeholder="如：梨涡笑眼、空气刘海黑色锁骨发、163cm 娇小感、自然淡妆"
              class="w-full px-3.5 py-2.5 rounded-2xl bg-[#F5F5F5] focus:bg-white border border-transparent focus:border-black outline-none text-[12.5px] transition"
            />
          </div>

          <AltaProgressBar
            v-if="generatingCustomModel"
            :progress="customModelProgress"
            :label="activeCustomModelJob?.stageLabel || '正在生成 3:4 全身棚拍专属模特…'"
            :elapsed-sec="customModelElapsedSec"
            sublabel="后台持久化渲染中，关闭弹窗或切换页面均不会中断。"
            variant="inline"
          />

          <div class="flex items-center justify-end gap-2 pt-2 border-t border-black/[0.06]">
            <button
              type="button"
              @click="customModalOpen = false"
              class="px-4 py-2 rounded-full bg-[#F5F5F5] hover:bg-[#EAEAEA] text-black text-[12.5px] font-medium transition"
            >
              {{ generatingCustomModel ? '后台运行并关闭' : '取消' }}
            </button>
            <button
              type="button"
              :disabled="generatingCustomModel"
              @click="handleGenerateCustomModel()"
              class="px-5 py-2 rounded-full bg-black hover:bg-[#262626] text-white text-[12.5px] font-medium transition flex items-center gap-1.5 disabled:opacity-60"
            >
              <AppIcon v-if="generatingCustomModel" name="loader" :size="13" class="animate-spin" />
              <AppIcon v-else name="sparkles" :size="13" />
              {{ generatingCustomModel ? '后台生成中…' : '立即生成并预览' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- Site-Wide On-Demand HD Lightbox for Try-On Main Preview & History -->
    <ImageLightboxModal
      :open="hdLightboxOpen"
      :images="hdLightboxImages"
      :initial-index="hdLightboxIndex"
      @close="hdLightboxOpen = false"
    />
  </div>
</template>
