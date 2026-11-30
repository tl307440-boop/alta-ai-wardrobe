import { defineStore } from 'pinia';
import { computed, ref } from 'vue';
import { aiConfigApi, aiJobsApi, visionApi } from '@/api/modules';
import type { AiAsyncJob, CustomStudioModel, FlatLayReconstructResult } from '@/types';
import { useToastStore } from './toast';
import { useVisionStore } from './vision';

const ACTIVE_AI_JOB_IDS_KEY = 'alta_active_ai_job_ids';

export const useAiJobsStore = defineStore('aiJobs', () => {
  const jobs = ref<AiAsyncJob[]>([]);
  const customModels = ref<CustomStudioModel[]>([]);
  const modelsLoaded = ref(false);

  let pollTimer: number | null = null;
  let pollAttempt = 0;
  let visibilityBound = false;

  const activeJobs = computed(() =>
    jobs.value.filter((j) => j.status === 'QUEUED' || j.status === 'PROCESSING')
  );

  function upsertJob(job: AiAsyncJob) {
    const idx = jobs.value.findIndex((item) => item.id === job.id);
    if (idx >= 0) {
      const next = [...jobs.value];
      next[idx] = job;
      jobs.value = next;
    } else {
      jobs.value = [job, ...jobs.value].slice(0, 30);
    }
  }

  function syncActiveIdsStorage() {
    try {
      const ids = activeJobs.value.map((j) => j.id);
      if (ids.length > 0) {
        sessionStorage.setItem(ACTIVE_AI_JOB_IDS_KEY, JSON.stringify(ids));
      } else {
        sessionStorage.removeItem(ACTIVE_AI_JOB_IDS_KEY);
      }
    } catch {
      // Ignore storage quota errors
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
    } else if (activeJobs.value.length > 0) {
      pollAttempt = 0;
      void pollActiveJobs();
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
    if (activeJobs.value.length === 0) {
      syncActiveIdsStorage();
      return;
    }
    if (typeof document !== 'undefined' && document.hidden) {
      return;
    }
    const delay = pollAttempt < 4 ? 1400 : pollAttempt < 12 ? 2200 : 3200;
    pollTimer = window.setTimeout(() => {
      void pollActiveJobs();
    }, delay);
  }

  async function applyJobOutcome(latest: AiAsyncJob) {
    const toast = useToastStore();
    if (latest.status === 'SUCCEEDED') {
      if (latest.jobType === 'CUSTOM_MODEL_GEN') {
        const res = latest.result as CustomStudioModel | null | undefined;
        if (res && res.filename) {
          customModels.value = [res, ...customModels.value.filter((m) => m.filename !== res.filename)];
        } else {
          void refreshCustomModels();
        }
        toast.show('专属棚拍模特已生成并保存');
      } else if (latest.jobType === 'FLATLAY_RECONSTRUCT') {
        const visionStore = useVisionStore();
        visionStore.applyCompletedFlatLayJob(latest as AiAsyncJob<FlatLayReconstructResult>);
        toast.show(latest.title ? `${latest.title} 已完成` : 'AI 棚拍图重建完成');
      }
    } else if (latest.status === 'FAILED') {
      if (latest.jobType === 'FLATLAY_RECONSTRUCT') {
        useVisionStore().applyFailedFlatLayJob(latest);
      }
      toast.show(latest.errorMessage || latest.stageLabel || '后台 AI 任务执行失败');
    }
  }

  async function pollActiveJobs() {
    const activeList = [...activeJobs.value];
    if (activeList.length === 0) {
      clearPollTimer();
      syncActiveIdsStorage();
      return;
    }
    pollAttempt += 1;

    for (const prev of activeList) {
      try {
        const latest = await aiJobsApi.get(prev.id);
        const wasActive = prev.status === 'QUEUED' || prev.status === 'PROCESSING';
        upsertJob(latest);
        if (wasActive && (latest.status === 'SUCCEEDED' || latest.status === 'FAILED')) {
          await applyJobOutcome(latest);
        }
      } catch {
        // Keep polling gracefully on transient hiccups
      }
    }

    syncActiveIdsStorage();
    scheduleNextPoll();
  }

  function startPolling() {
    ensureVisibilityListener();
    pollAttempt = 0;
    scheduleNextPoll();
  }

  async function refreshCustomModels() {
    try {
      const list = await aiConfigApi.listCustomModels();
      customModels.value = list || [];
      modelsLoaded.value = true;
    } catch {
      // Non-fatal
    }
  }

  async function refreshJobs() {
    try {
      const list = await aiJobsApi.list(undefined, 20);
      jobs.value = list || [];

      // Reconcile any newly finished flatlay jobs with restored vision draft
      const visionStore = useVisionStore();
      for (const job of jobs.value) {
        if (job.jobType === 'FLATLAY_RECONSTRUCT' && job.status === 'SUCCEEDED') {
          visionStore.applyCompletedFlatLayJob(job as AiAsyncJob<FlatLayReconstructResult>, true);
        }
      }

      // Check stored active IDs in case refresh happened right after submit
      try {
        const raw = sessionStorage.getItem(ACTIVE_AI_JOB_IDS_KEY);
        if (raw) {
          const ids: number[] = JSON.parse(raw);
          for (const id of ids) {
            if (typeof id === 'number' && !jobs.value.some((j) => j.id === id)) {
              const single = await aiJobsApi.get(id);
              upsertJob(single);
              if (single.status === 'SUCCEEDED' || single.status === 'FAILED') {
                await applyJobOutcome(single);
              }
            }
          }
        }
      } catch {
        // Ignore
      }

      syncActiveIdsStorage();
      if (activeJobs.value.length > 0) {
        startPolling();
      }
    } catch {
      // Non-fatal
    }
  }

  async function bootstrap() {
    await Promise.all([refreshJobs(), refreshCustomModels()]);
  }

  async function submitFlatLayJob(formData: FormData, pieceUid?: string): Promise<AiAsyncJob<FlatLayReconstructResult>> {
    if (pieceUid && !formData.has('clientRefKey')) {
      formData.append('clientRefKey', pieceUid);
    }
    const job = await visionApi.submitFlatLayJob(formData);
    upsertJob(job);
    syncActiveIdsStorage();
    if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
      startPolling();
    } else if (job.status === 'SUCCEEDED') {
      await applyJobOutcome(job);
    }
    return job;
  }

  async function submitCustomModelJob(payload: { archetype: string; customPrompt?: string }): Promise<AiAsyncJob<CustomStudioModel>> {
    const job = await aiConfigApi.submitCustomModelJob(payload);
    upsertJob(job);
    syncActiveIdsStorage();
    if (job.status === 'QUEUED' || job.status === 'PROCESSING') {
      startPolling();
    } else if (job.status === 'SUCCEEDED') {
      await applyJobOutcome(job);
    }
    return job;
  }

  async function deleteCustomModel(filename: string) {
    await aiConfigApi.deleteCustomModel(filename);
    customModels.value = customModels.value.filter((m) => m.filename !== filename);
  }

  function reset() {
    clearPollTimer();
    jobs.value = [];
    customModels.value = [];
    modelsLoaded.value = false;
    try {
      sessionStorage.removeItem(ACTIVE_AI_JOB_IDS_KEY);
    } catch {
      // Ignore
    }
  }

  return {
    jobs,
    activeJobs,
    customModels,
    modelsLoaded,
    bootstrap,
    refreshJobs,
    refreshCustomModels,
    submitFlatLayJob,
    submitCustomModelJob,
    deleteCustomModel,
    reset,
  };
});
