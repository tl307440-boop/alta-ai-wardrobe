import { defineStore } from 'pinia';
import { computed, reactive, ref, watch } from 'vue';
import { outfitApi } from '@/api/modules';
import type {
  CollageNode,
  CreateRemixPlanPayload,
  HistoryRecord,
  OutfitCritiqueResult,
  OutfitPlanVo,
  ReferencePieceInput,
  TryOnJob,
  TryOnResult,
} from '@/types';
import { useSimulatedProgress } from '@/composables/useSimulatedProgress';
import { useWardrobeStore } from './wardrobe';
import { useToastStore } from './toast';

const LAST_PLAN_ID_KEY = 'alta_last_lookbook_plan_id';
const ACTIVE_TRYON_JOB_KEY = 'alta_active_tryon_job_id';
const ACTIVE_TRYON_JOB_IDS_KEY = 'alta_active_tryon_job_ids';
const OOTD_DRAFT_KEY = 'alta_ootd_checkin_draft_v1';
const RESTYLE_ORIGIN_KEY = 'alta_lookbook_restyle_origin';

const RECOMMEND_STAGES = [
  { at: 0, label: '正在综合实时天气、温差与个人风格权重…' },
  { at: 32, label: '正在浏览衣橱版型、材质与色彩层次…' },
  { at: 68, label: '正在构建 3 套不撞衫候选搭配池…' },
  { at: 88, label: '正在匹配缺品导购与自动排版…' },
];

const REFINE_STAGES = [
  { at: 0, label: '正在理解当前一句话微调意图…' },
  { at: 40, label: '正在筛选替代单品并锁留核心锚点…' },
  { at: 78, label: '正在重算整套配色协调度…' },
];

const CRITIQUE_STAGES = [
  { at: 0, label: '正在分析画面色彩明暗与版型比例…' },
  { at: 45, label: '正在进行色彩 / 比例 / 场景三维评估…' },
  { at: 80, label: '正在匹配衣橱可一键替换的升级单品…' },
];

export const useLookbookStore = defineStore('lookbook', () => {
  const currentPlan = ref<OutfitPlanVo | null>(null);
  const candidateQueue = ref<OutfitPlanVo[]>([]);
  const candidatePoolMeta = ref<{ total: number; index: number; contextKey: string }>({
    total: 0,
    index: 0,
    contextKey: '',
  });
  const favorites = ref<OutfitPlanVo[]>([]);
  const history = ref<HistoryRecord[]>([]);
  const tryOnJobs = ref<TryOnJob[]>([]);
  const selectedTryOnJobId = ref<number | null>(null);
  const loading = ref(false);

  const triggerMode = ref<'weather' | 'nl' | 'anchor'>('weather');
  const weatherMood = ref<string>('');
  const recentDrawnItemIds = ref<number[]>([]);
  const reviveIdle = ref<boolean>(false);
  const budget = ref<number>(300);
  const nlQuery = ref<string>('');
  const anchorItemId = ref<number | null>(null);
  const selectedCalendarDate = ref<string>('');
  const refineInput = ref<string>('');

  function restoreRestyleOrigin(): { postId: number; title?: string; coverImageUrl?: string } | null {
    try {
      const raw = sessionStorage.getItem(RESTYLE_ORIGIN_KEY);
      if (!raw) return null;
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed.postId === 'number' && parsed.postId > 0) {
        return parsed;
      }
    } catch {
      // Ignore storage error
    }
    return null;
  }

  const restyleOrigin = ref<{ postId: number; title?: string; coverImageUrl?: string } | null>(
    restoreRestyleOrigin()
  );

  function setRestyleOrigin(origin: { postId: number; title?: string; coverImageUrl?: string } | null) {
    restyleOrigin.value = origin;
    try {
      if (origin && origin.postId > 0) {
        sessionStorage.setItem(RESTYLE_ORIGIN_KEY, JSON.stringify(origin));
      } else {
        sessionStorage.removeItem(RESTYLE_ORIGIN_KEY);
      }
    } catch {
      // Ignore storage error
    }
  }

  function clearRestyleOrigin() {
    setRestyleOrigin(null);
  }

  const generatingStage = useSimulatedProgress(RECOMMEND_STAGES, 10000);
  const critiqueProgress = useSimulatedProgress(CRITIQUE_STAGES, 12000);

  const critiqueByPlanId = ref<Record<number, OutfitCritiqueResult>>({});
  const critiqueByHistoryId = ref<Record<number, OutfitCritiqueResult>>({});
  const critiquingPlanId = ref<number | null>(null);
  const critiquingHistoryId = ref<number | null>(null);

  const ootdCheckinDraft = reactive({
    file: null as File | null,
    previewUrl: '',
    themeTitle: '',
    sceneTag: '日常实拍',
    notes: '',
    feedbackScore: 5,
    selectedItemIds: [] as number[],
    detecting: false,
    submitting: false,
  });

  function restoreOotdDraftText() {
    try {
      const raw = sessionStorage.getItem(OOTD_DRAFT_KEY);
      if (!raw) return;
      const d = JSON.parse(raw);
      if (d && typeof d === 'object') {
        if (typeof d.themeTitle === 'string') ootdCheckinDraft.themeTitle = d.themeTitle;
        if (typeof d.sceneTag === 'string' && d.sceneTag) ootdCheckinDraft.sceneTag = d.sceneTag;
        if (typeof d.notes === 'string') ootdCheckinDraft.notes = d.notes;
        if (typeof d.feedbackScore === 'number') ootdCheckinDraft.feedbackScore = d.feedbackScore;
        if (Array.isArray(d.selectedItemIds)) ootdCheckinDraft.selectedItemIds = d.selectedItemIds;
      }
    } catch {
      // Ignore
    }
  }

  function resetOotdCheckinDraft() {
    if (ootdCheckinDraft.previewUrl) {
      try {
        URL.revokeObjectURL(ootdCheckinDraft.previewUrl);
      } catch {
        // Ignore
      }
    }
    ootdCheckinDraft.file = null;
    ootdCheckinDraft.previewUrl = '';
    ootdCheckinDraft.themeTitle = '';
    ootdCheckinDraft.sceneTag = '日常实拍';
    ootdCheckinDraft.notes = '';
    ootdCheckinDraft.feedbackScore = 5;
    ootdCheckinDraft.selectedItemIds = [];
    ootdCheckinDraft.detecting = false;
    ootdCheckinDraft.submitting = false;
    try {
      sessionStorage.removeItem(OOTD_DRAFT_KEY);
    } catch {
      // Ignore
    }
  }

  restoreOotdDraftText();
  watch(
    () => [
      ootdCheckinDraft.themeTitle,
      ootdCheckinDraft.sceneTag,
      ootdCheckinDraft.notes,
      ootdCheckinDraft.feedbackScore,
      ootdCheckinDraft.selectedItemIds,
    ],
    () => {
      try {
        sessionStorage.setItem(
          OOTD_DRAFT_KEY,
          JSON.stringify({
            themeTitle: ootdCheckinDraft.themeTitle,
            sceneTag: ootdCheckinDraft.sceneTag,
            notes: ootdCheckinDraft.notes,
            feedbackScore: ootdCheckinDraft.feedbackScore,
            selectedItemIds: ootdCheckinDraft.selectedItemIds,
          })
        );
      } catch {
        // Ignore
      }
    },
    { deep: true }
  );

  let pollTimer: number | null = null;
  let pollAttempt = 0;
  let visibilityBound = false;

  const activeTryOnJobs = computed(() =>
    tryOnJobs.value.filter((j) => j.status === 'QUEUED' || j.status === 'PROCESSING')
  );

  function isPlanGenerating(planId?: number | null) {
    if (!planId) return false;
    return activeTryOnJobs.value.some((j) => j.planId === planId);
  }

  function rememberPlan(plan: OutfitPlanVo | null) {
    currentPlan.value = plan;
    if (plan?.id) {
      try {
        localStorage.setItem(LAST_PLAN_ID_KEY, String(plan.id));
      } catch {
        // Ignore storage quota errors
      }
    }
  }

  function upsertJob(job: TryOnJob) {
    const idx = tryOnJobs.value.findIndex((item) => item.id === job.id);
    if (idx >= 0) {
      const next = [...tryOnJobs.value];
      next[idx] = job;
      tryOnJobs.value = next;
    } else {
      tryOnJobs.value = [job, ...tryOnJobs.value].slice(0, 24);
    }
  }

  function syncActiveJobStorage() {
    try {
      const ids = activeTryOnJobs.value.map((j) => j.id);
      if (ids.length > 0) {
        localStorage.setItem(ACTIVE_TRYON_JOB_IDS_KEY, JSON.stringify(ids));
        localStorage.setItem(ACTIVE_TRYON_JOB_KEY, String(ids[0]));
      } else {
        localStorage.removeItem(ACTIVE_TRYON_JOB_IDS_KEY);
        localStorage.removeItem(ACTIVE_TRYON_JOB_KEY);
      }
    } catch {
      // Ignore storage errors
    }
  }

  function clearPollTimer() {
    if (pollTimer !== null) {
      window.clearTimeout(pollTimer);
      pollTimer = null;
    }
  }

  function handleVisibilityChange() {
    if (typeof document === 'undefined') return;
    if (document.hidden) {
      clearPollTimer();
    } else if (activeTryOnJobs.value.length > 0) {
      pollAttempt = 0;
      void pollActiveTryOnJobs();
    }
  }

  function ensureVisibilityListener() {
    if (!visibilityBound && typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', handleVisibilityChange);
      visibilityBound = true;
    }
  }

  function scheduleNextPoll() {
    clearPollTimer();
    if (activeTryOnJobs.value.length === 0) {
      syncActiveJobStorage();
      return;
    }
    if (typeof document !== 'undefined' && document.hidden) {
      return;
    }
    const delay = pollAttempt < 4 ? 1500 : pollAttempt < 10 ? 2500 : 3500;
    pollTimer = window.setTimeout(() => {
      void pollActiveTryOnJobs();
    }, delay);
  }

  async function pollActiveTryOnJobs() {
    const activeList = [...activeTryOnJobs.value];
    if (activeList.length === 0) {
      clearPollTimer();
      syncActiveJobStorage();
      return;
    }
    pollAttempt++;
    const toast = useToastStore();

    for (const prev of activeList) {
      try {
        const latest = await outfitApi.getTryOnJob(prev.id);
        upsertJob(latest);

        if (latest.status === 'SUCCEEDED') {
          if (currentPlan.value && currentPlan.value.id === latest.planId) {
            if (latest.previewImageUrl) {
              currentPlan.value = { ...currentPlan.value, tryOnImageUrl: latest.previewImageUrl };
            }
            selectedTryOnJobId.value = latest.id;
            toast.show(
              latest.usedRealImageModel
                ? 'AI 上身杂志预览图已生成并自动存档'
                : '上身示意预览图已生成并自动存档（刷新不丢失）'
            );
          } else {
            const label = latest.planThemeTitle ? `「${latest.planThemeTitle}」` : `搭配 #${latest.planId}`;
            toast.show(`${label} AI 试穿已生成完成`, '去查看', async () => {
              await restorePlanById(latest.planId);
              selectedTryOnJobId.value = latest.id;
            });
          }
        } else if (latest.status === 'FAILED') {
          const prefix =
            currentPlan.value?.id !== latest.planId && latest.planThemeTitle
              ? `「${latest.planThemeTitle}」`
              : '';
          toast.show(`${prefix}${latest.errorMessage || latest.notice || 'AI 上身预览生成失败'}`);
        }
      } catch {
        // Keep polling gracefully on transient network hiccup
      }
    }

    syncActiveJobStorage();
    scheduleNextPoll();
  }

  function startTryOnPolling() {
    ensureVisibilityListener();
    pollAttempt = 0;
    scheduleNextPoll();
  }

  async function refreshTryOnJobs() {
    try {
      const jobs = await outfitApi.listTryOnJobs(undefined, 20);
      tryOnJobs.value = jobs;

      // Also check localStorage pointers in case concurrent jobs were submitted right before refresh
      const storedJobIds = new Set<number>();
      try {
        const rawIds = localStorage.getItem(ACTIVE_TRYON_JOB_IDS_KEY);
        if (rawIds) {
          const parsed = JSON.parse(rawIds);
          if (Array.isArray(parsed)) {
            for (const id of parsed) {
              if (typeof id === 'number' && id > 0) storedJobIds.add(id);
            }
          }
        }
        const rawSingle = localStorage.getItem(ACTIVE_TRYON_JOB_KEY);
        if (rawSingle && Number(rawSingle) > 0) {
          storedJobIds.add(Number(rawSingle));
        }
      } catch {
        // Ignore storage errors
      }
      for (const storedId of storedJobIds) {
        if (!jobs.some((j) => j.id === storedId)) {
          try {
            const single = await outfitApi.getTryOnJob(storedId);
            upsertJob(single);
          } catch {
            // Stale pointer
          }
        }
      }

      syncActiveJobStorage();
      if (activeTryOnJobs.value.length > 0) {
        startTryOnPolling();
      }
    } catch {
      // Non-fatal
    }
  }

  async function restorePlanById(planId: number) {
    try {
      const plan = await outfitApi.getPlan(planId);
      rememberPlan(plan);
      return plan;
    } catch {
      return null;
    }
  }

  async function bootstrap() {
    const wardrobeStore = useWardrobeStore();
    budget.value = Number(wardrobeStore.preference.budgetLimit) || 300;
    const [favs, hist, allPlans] = await Promise.all([
      outfitApi.listPlans(true),
      outfitApi.listHistory(),
      outfitApi.listPlans(false),
    ]);
    favorites.value = favs;
    history.value = hist;
    if (hist.length > 0 && !selectedCalendarDate.value) {
      selectedCalendarDate.value = hist[0].wearDate;
    }

    await refreshTryOnJobs();

    if (!currentPlan.value) {
      // 1. Prefer URL ?planId=XX if present
      let urlPlanId: number | null = null;
      if (typeof window !== 'undefined') {
        const params = new URLSearchParams(window.location.search);
        const p = Number(params.get('planId'));
        if (p > 0) urlPlanId = p;
      }

      // 2. Otherwise prefer active generating job's plan or last visited plan from localStorage
      let preferredPlanId = urlPlanId || activeTryOnJobs.value[0]?.planId || null;
      if (!preferredPlanId && typeof window !== 'undefined') {
        try {
          const saved = Number(localStorage.getItem(LAST_PLAN_ID_KEY));
          if (saved > 0) preferredPlanId = saved;
        } catch {
          preferredPlanId = null;
        }
      }

      const matched = preferredPlanId ? allPlans.find((p) => p.id === preferredPlanId) : null;
      if (matched) {
        rememberPlan(matched);
      } else if (preferredPlanId) {
        const fetched = await restorePlanById(preferredPlanId);
        if (!fetched && allPlans.length > 0) {
          rememberPlan(allPlans[0]);
        }
      } else if (allPlans.length > 0) {
        // Restore user's latest persisted plan instead of overwriting with a brand-new empty plan
        rememberPlan(allPlans[0]);
      } else {
        await generateRecommendation({ triggerType: 'daily_weather' });
      }
    }
  }

  async function generateRecommendation(overrides?: {
    triggerType?: 'daily_weather' | 'nl_query' | 'anchor_item' | 'inspiration_restyle';
    sceneTag?: string;
    userQuery?: string;
    anchorItemId?: number | null;
    refineInstruction?: string;
    basePlanId?: number;
    reviveIdle?: boolean;
    excludeItemIds?: number[];
    sourcePostId?: number;
    inspirationImageUrl?: string;
    referencePieces?: ReferencePieceInput[];
  }) {
    const wardrobeStore = useWardrobeStore();
    const isRefine = Boolean(overrides?.refineInstruction);
    loading.value = true;
    generatingStage.start(isRefine ? REFINE_STAGES : RECOMMEND_STAGES, isRefine ? 9000 : 10000);
    try {
      const w = wardrobeStore.activeWeather;
      const effectiveTriggerType =
        overrides?.triggerType ||
        (triggerMode.value === 'nl' ? 'nl_query' : triggerMode.value === 'anchor' ? 'anchor_item' : 'daily_weather');

      let resolvedAnchorId: number | undefined;
      if (overrides && 'anchorItemId' in overrides) {
        resolvedAnchorId = overrides.anchorItemId ?? undefined;
      } else if (effectiveTriggerType === 'anchor_item') {
        resolvedAnchorId = anchorItemId.value ?? undefined;
      } else if (isRefine) {
        const currentLocked = currentPlan.value?.slots.find((s) => !s.missing && s.anchor)?.item?.id;
        resolvedAnchorId = currentLocked && currentLocked > 0 ? currentLocked : undefined;
      } else {
        resolvedAnchorId = undefined;
      }

      const wardrobeCount = wardrobeStore.items.length;
      let autoExcludes = overrides?.excludeItemIds;
      if (
        !autoExcludes &&
        effectiveTriggerType === 'daily_weather' &&
        !isRefine &&
        wardrobeCount >= 8 &&
        recentDrawnItemIds.value.length > 0
      ) {
        const cap = Math.max(1, Math.floor(wardrobeCount * 0.45));
        autoExcludes = recentDrawnItemIds.value.slice(-cap);
      }

      const payload = {
        triggerType: effectiveTriggerType,
        sceneTag: overrides?.sceneTag,
        userQuery: overrides?.userQuery ?? nlQuery.value,
        anchorItemId: resolvedAnchorId,
        budgetLimit: budget.value,
        refineInstruction: overrides?.refineInstruction,
        basePlanId: overrides?.basePlanId,
        weatherTemp: w.temp,
        weatherCondition: w.condition,
        weatherIcon: w.icon,
        weatherCity: w.city,
        reviveIdle: overrides?.reviveIdle ?? reviveIdle.value,
        excludeItemIds: autoExcludes,
        sourcePostId: overrides?.sourcePostId,
        inspirationImageUrl: overrides?.inspirationImageUrl,
        referencePieces: overrides?.referencePieces,
      };

      if (isRefine) {
        const plan = await outfitApi.recommend(payload);
        candidateQueue.value = [];
        candidatePoolMeta.value = { total: 1, index: 1, contextKey: '' };
        rememberPlan(plan);
        selectedTryOnJobId.value = null;
        await generatingStage.finish();
        return plan;
      }

      const contextKey = [
        effectiveTriggerType,
        overrides?.sceneTag || '',
        overrides?.userQuery ?? nlQuery.value,
        resolvedAnchorId || '',
        w.temp,
      ].join('|');

      const batch = await outfitApi.recommendBatch({ ...payload, candidateCount: 3 });
      const firstPlan = batch[0] || (await outfitApi.recommend(payload));
      candidateQueue.value = batch.slice(1);
      candidatePoolMeta.value = { total: batch.length || 1, index: 1, contextKey };
      rememberPlan(firstPlan);
      recordDrawnPlan(firstPlan);
      selectedTryOnJobId.value = null;
      await generatingStage.finish();
      return firstPlan;
    } catch (e) {
      generatingStage.fail();
      throw e;
    } finally {
      loading.value = false;
    }
  }

  function recordDrawnPlan(plan: OutfitPlanVo | null | undefined) {
    if (!plan?.slots) return;
    const heroIds = plan.slots
      .filter((s) => !s.missing && s.item?.id > 0 && ['top', 'dress', 'bottom', 'outerwear'].includes(s.slotKey))
      .map((s) => s.item.id);
    if (heroIds.length === 0) return;
    const merged = [...recentDrawnItemIds.value.filter((id) => !heroIds.includes(id)), ...heroIds];
    recentDrawnItemIds.value = merged.slice(-10);
  }

  /**
   * Non-penalizing "换一换": pops instantaneously from pre-fetched 3-plan candidate pool
   * with a smooth 0.3s progress pulse, and fetches the next 3-plan batch only when exhausted.
   */
  async function shuffleOutfit() {
    if (candidateQueue.value.length > 0) {
      loading.value = true;
      try {
        await generatingStage.quickPulse('正在从候选池为你切换下一套不重样搭配…', 280);
        const nextPlan = candidateQueue.value.shift()!;
        candidateQueue.value = [...candidateQueue.value];
        candidatePoolMeta.value = {
          ...candidatePoolMeta.value,
          index: Math.min(candidatePoolMeta.value.total, (candidatePoolMeta.value.index || 1) + 1),
        };
        rememberPlan(nextPlan);
        recordDrawnPlan(nextPlan);
        selectedTryOnJobId.value = null;
        return nextPlan;
      } finally {
        loading.value = false;
      }
    }
    const excludeIds = (currentPlan.value?.slots || [])
      .filter((s) => !s.missing && s.item?.id > 0)
      .map((s) => s.item.id);
    return generateRecommendation({
      triggerType: 'daily_weather',
      sceneTag: weatherMood.value || undefined,
      anchorItemId: null,
      excludeItemIds: excludeIds.length > 0 ? excludeIds : undefined,
    });
  }

  /**
   * Toggle interactive lock/unlock for a garment slot inside the active plan.
   */
  function toggleSlotLock(itemId: number): boolean {
    if (!currentPlan.value || !itemId || itemId <= 0) return false;
    const target = currentPlan.value.slots.find((s) => !s.missing && s.item?.id === itemId);
    if (!target) return false;
    const nextLocked = !target.anchor;
    currentPlan.value = {
      ...currentPlan.value,
      slots: currentPlan.value.slots.map((s) => ({
        ...s,
        anchor: !s.missing && s.item?.id === itemId ? nextLocked : false,
      })),
    };
    anchorItemId.value = nextLocked ? itemId : null;
    return nextLocked;
  }

  async function swapSlot(category: string, excludeItemIds: number[] = []) {
    if (!currentPlan.value) return null;
    loading.value = true;
    try {
      const updated = await outfitApi.swapSlot(currentPlan.value.id, { category, excludeItemIds });
      rememberPlan(updated);
      return updated;
    } finally {
      loading.value = false;
    }
  }

  async function addPlanItem(itemId: number) {
    if (!currentPlan.value) return null;
    const updated = await outfitApi.addPlanItem(currentPlan.value.id, itemId);
    rememberPlan(updated);
    favorites.value = favorites.value.map((f) => (f.id === updated.id ? updated : f));
    return updated;
  }

  async function removePlanItem(itemId: number) {
    if (!currentPlan.value) return null;
    const updated = await outfitApi.removePlanItem(currentPlan.value.id, itemId);
    if (anchorItemId.value === itemId) {
      anchorItemId.value = null;
    }
    rememberPlan(updated);
    favorites.value = favorites.value.map((f) => (f.id === updated.id ? updated : f));
    return updated;
  }

  async function saveCollageLayout(nodes: CollageNode[]) {
    if (!currentPlan.value) return null;
    const updated = await outfitApi.saveCollageLayout(currentPlan.value.id, nodes);
    rememberPlan(updated);
    favorites.value = favorites.value.map((f) => (f.id === updated.id ? updated : f));
    return updated;
  }

  async function submitTryOnJob(payload?: {
    stylePreset?: string;
    customPrompt?: string;
    useReferencePhoto?: boolean;
    generationMode?: 'auto' | 'hd' | 'chat_stream';
    modelPreset?: string;
    upperGarmentPreference?: 'auto' | 'outerwear' | 'top';
    clientOrigin?: string;
    enableQualityCheck?: boolean;
  }): Promise<TryOnJob | null> {
    if (!currentPlan.value) return null;
    const job = await outfitApi.submitTryOnJob(currentPlan.value.id, payload);
    upsertJob(job);
    selectedTryOnJobId.value = job.id;
    syncActiveJobStorage();
    if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
      startTryOnPolling();
    } else if (job.status === 'SUCCEEDED' && job.previewImageUrl) {
      currentPlan.value = { ...currentPlan.value, tryOnImageUrl: job.previewImageUrl };
    }
    return job;
  }

  async function applyTryOnJobAsCover(jobId: number, targetPlanId?: number) {
    const planId = targetPlanId ?? currentPlan.value?.id;
    if (!planId) return null;
    const updated = await outfitApi.applyTryOnJobCover(jobId, planId);
    rememberPlan(updated);
    candidateQueue.value = candidateQueue.value.map((p) => (p.id === updated.id ? updated : p));
    favorites.value = favorites.value.map((f) => (f.id === updated.id ? updated : f));
    return updated;
  }

  async function deleteTryOnJob(jobId: number) {
    await outfitApi.deleteTryOnJob(jobId);
    tryOnJobs.value = tryOnJobs.value.filter((j) => j.id !== jobId);
    if (selectedTryOnJobId.value === jobId) {
      selectedTryOnJobId.value = null;
    }
    syncActiveJobStorage();
  }

  async function generateTryOn(payload?: {
    stylePreset?: string;
    customPrompt?: string;
    useReferencePhoto?: boolean;
    generationMode?: 'auto' | 'hd' | 'chat_stream';
  }): Promise<TryOnResult | null> {
    if (!currentPlan.value) return null;
    const res = await outfitApi.generateTryOn(currentPlan.value.id, payload);
    if (currentPlan.value && res.previewImageUrl) {
      currentPlan.value = { ...currentPlan.value, tryOnImageUrl: res.previewImageUrl };
    }
    return res;
  }

  async function toggleFavorite(planId?: number) {
    const targetId = planId ?? currentPlan.value?.id;
    if (!targetId) return null;
    const updated = await outfitApi.toggleFavorite(targetId);
    if (currentPlan.value?.id === targetId) {
      rememberPlan(updated);
    }
    favorites.value = await outfitApi.listPlans(true);
    const wardrobeStore = useWardrobeStore();
    await wardrobeStore.refreshItems();
    return updated;
  }

  async function dislikePlan(planId?: number) {
    const targetId = planId ?? currentPlan.value?.id;
    if (!targetId) return null;
    if (candidateQueue.value.length > 0) {
      loading.value = true;
      try {
        void outfitApi.dislikeFeedback(targetId).catch(() => {});
        await generatingStage.quickPulse('已记录偏好并为你瞬切备选搭配…', 300);
        const nextPlan = candidateQueue.value.shift()!;
        candidateQueue.value = [...candidateQueue.value];
        candidatePoolMeta.value = {
          ...candidatePoolMeta.value,
          index: Math.min(candidatePoolMeta.value.total, (candidatePoolMeta.value.index || 1) + 1),
        };
        rememberPlan(nextPlan);
        selectedTryOnJobId.value = null;
        return nextPlan;
      } finally {
        loading.value = false;
      }
    }

    const wardrobeStore = useWardrobeStore();
    const rejectedIds = (currentPlan.value?.slots || [])
      .filter((s) => !s.missing && s.item?.id > 0)
      .map((s) => s.item.id);
    void outfitApi.dislikeFeedback(targetId).catch(() => {});
    const trigger =
      currentPlan.value?.triggerType === 'nl_query' || currentPlan.value?.triggerType === 'anchor_item'
        ? currentPlan.value.triggerType
        : 'daily_weather';
    const replacement = await generateRecommendation({
      triggerType: trigger,
      sceneTag: currentPlan.value?.sceneTag,
      userQuery: currentPlan.value?.userQuery || undefined,
      excludeItemIds: rejectedIds.length > 0 ? rejectedIds : undefined,
    });
    await wardrobeStore.refreshItems();
    return replacement;
  }

  async function runPlanCritique(planId: number, formData: FormData) {
    critiquingPlanId.value = planId;
    critiqueProgress.start(CRITIQUE_STAGES, 12000);
    try {
      const res = await outfitApi.critique(formData);
      critiqueByPlanId.value = { ...critiqueByPlanId.value, [planId]: res };
      await critiqueProgress.finish();
      return res;
    } catch (e) {
      critiqueProgress.fail();
      throw e;
    } finally {
      if (critiquingPlanId.value === planId) {
        critiquingPlanId.value = null;
      }
    }
  }

  async function runOotdCritique(historyId: number, formData: FormData) {
    critiquingHistoryId.value = historyId;
    critiqueProgress.start(CRITIQUE_STAGES, 12000);
    try {
      const res = await outfitApi.critique(formData);
      critiqueByHistoryId.value = { ...critiqueByHistoryId.value, [historyId]: res };
      await critiqueProgress.finish();
      return res;
    } catch (e) {
      critiqueProgress.fail();
      throw e;
    } finally {
      if (critiquingHistoryId.value === historyId) {
        critiquingHistoryId.value = null;
      }
    }
  }

  async function recordToday() {
    if (!currentPlan.value) return null;
    const wardrobeStore = useWardrobeStore();
    const w = wardrobeStore.activeWeather;
    const ownedIds = currentPlan.value.slots
      .filter((s) => !s.missing && s.item?.id > 0)
      .map((s) => s.item.id);
    const today = new Date();
    const yyyy = today.getFullYear();
    const mm = String(today.getMonth() + 1).padStart(2, '0');
    const dd = String(today.getDate()).padStart(2, '0');
    const wearDate = `${yyyy}-${mm}-${dd}`;

    const rec = await outfitApi.recordHistory({
      planId: currentPlan.value.id,
      themeTitle: currentPlan.value.themeTitle,
      wearDate,
      sceneTag: currentPlan.value.sceneTag,
      weatherInfo: `${w.condition} ${w.temp}℃`,
      weatherTemp: w.temp,
      weatherIcon: w.icon,
      itemIds: ownedIds,
      aiReasoning: currentPlan.value.aiReasoning,
      feedbackScore: 5,
      notes: '今日通过 AI 智能搭配画板一键采用。',
    });
    history.value = await outfitApi.listHistory();
    selectedCalendarDate.value = wearDate;
    await wardrobeStore.refreshItems();
    return rec;
  }

  async function updateHistoryRecord(id: number, payload: { feedbackScore?: number; notes?: string }) {
    const updated = await outfitApi.updateHistory(id, payload);
    const idx = history.value.findIndex((h) => h.id === id);
    if (idx > -1) history.value[idx] = updated;
    return updated;
  }

  async function uploadHistoryPhoto(id: number, file: File) {
    const updated = await outfitApi.uploadHistoryPhoto(id, file);
    const idx = history.value.findIndex((h) => h.id === id);
    if (idx > -1) history.value[idx] = updated;
    return updated;
  }

  async function deleteHistoryPhoto(id: number) {
    const updated = await outfitApi.deleteHistoryPhoto(id);
    const idx = history.value.findIndex((h) => h.id === id);
    if (idx > -1) history.value[idx] = updated;
    return updated;
  }

  async function checkinOotd(formData: FormData) {
    const wardrobeStore = useWardrobeStore();
    const rec = await outfitApi.checkinOotd(formData);
    history.value = await outfitApi.listHistory();
    selectedCalendarDate.value = rec.wearDate;
    await wardrobeStore.refreshItems();
    return rec;
  }

  function loadPlan(plan: OutfitPlanVo) {
    rememberPlan(JSON.parse(JSON.stringify(plan)));
    selectedTryOnJobId.value = null;
  }

  async function createRemixPlan(payload: CreateRemixPlanPayload) {
    loading.value = true;
    try {
      const plan = await outfitApi.createRemix(payload);
      candidateQueue.value = [];
      candidatePoolMeta.value = { total: 1, index: 1, contextKey: `remix:${plan.id}` };
      rememberPlan(plan);
      selectedTryOnJobId.value = null;
      return plan;
    } finally {
      loading.value = false;
    }
  }

  function reset() {
    clearPollTimer();
    generatingStage.fail();
    critiqueProgress.fail();
    currentPlan.value = null;
    candidateQueue.value = [];
    candidatePoolMeta.value = { total: 0, index: 0, contextKey: '' };
    favorites.value = [];
    history.value = [];
    tryOnJobs.value = [];
    selectedTryOnJobId.value = null;
    selectedCalendarDate.value = '';
    refineInput.value = '';
    critiqueByPlanId.value = {};
    critiqueByHistoryId.value = {};
    critiquingPlanId.value = null;
    critiquingHistoryId.value = null;
    resetOotdCheckinDraft();
    try {
      localStorage.removeItem(LAST_PLAN_ID_KEY);
      localStorage.removeItem(ACTIVE_TRYON_JOB_KEY);
    } catch {
      // Ignore
    }
  }

  return {
    currentPlan,
    candidateQueue,
    candidatePoolMeta,
    favorites,
    history,
    tryOnJobs,
    activeTryOnJobs,
    selectedTryOnJobId,
    loading,
    generatingStage,
    critiqueProgress,
    triggerMode,
    weatherMood,
    recentDrawnItemIds,
    reviveIdle,
    budget,
    nlQuery,
    anchorItemId,
    selectedCalendarDate,
    refineInput,
    restyleOrigin,
    setRestyleOrigin,
    clearRestyleOrigin,
    critiqueByPlanId,
    critiqueByHistoryId,
    critiquingPlanId,
    critiquingHistoryId,
    ootdCheckinDraft,
    isPlanGenerating,
    bootstrap,
    restorePlanById,
    refreshTryOnJobs,
    generateRecommendation,
    shuffleOutfit,
    toggleSlotLock,
    swapSlot,
    addPlanItem,
    removePlanItem,
    saveCollageLayout,
    submitTryOnJob,
    applyTryOnJobAsCover,
    deleteTryOnJob,
    generateTryOn,
    toggleFavorite,
    dislikePlan,
    runPlanCritique,
    runOotdCritique,
    resetOotdCheckinDraft,
    recordToday,
    updateHistoryRecord,
    uploadHistoryPhoto,
    deleteHistoryPhoto,
    checkinOotd,
    loadPlan,
    createRemixPlan,
    reset,
  };
});
