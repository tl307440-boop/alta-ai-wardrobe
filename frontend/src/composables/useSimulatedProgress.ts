import { getCurrentInstance, onUnmounted, ref } from 'vue';

export interface ProgressStage {
  at: number; // 0..100 threshold
  label: string;
}

export function computeAsymptoticProgress(elapsedMs: number, expectedMs: number, floorPercent = 0): number {
  const safeExpected = Math.max(800, expectedMs);
  const t = Math.max(0, elapsedMs);
  let raw: number;
  if (t <= safeExpected * 0.4) {
    const ratio = t / (safeExpected * 0.4);
    raw = 65 * (1 - Math.pow(1 - ratio, 2));
  } else if (t <= safeExpected * 0.9) {
    const ratio = (t - safeExpected * 0.4) / (safeExpected * 0.5);
    raw = 65 + 23 * ratio;
  } else {
    const extra = t - safeExpected * 0.9;
    raw = 88 + 8 * (1 - Math.exp(-extra / (safeExpected * 0.6)));
  }
  return Math.max(floorPercent, Math.min(96, Math.round(raw)));
}

export function resolveStageLabel(percent: number, stages: ProgressStage[]): string {
  if (!stages || stages.length === 0) return '处理中…';
  let current = stages[0].label;
  for (const s of stages) {
    if (percent >= s.at) {
      current = s.label;
    }
  }
  return current;
}

export function useSimulatedProgress(
  defaultStages: ProgressStage[] = [{ at: 0, label: '正在处理…' }],
  defaultExpectedMs = 12000
) {
  const active = ref(false);
  const progress = ref(0);
  const label = ref(defaultStages[0]?.label || '正在处理…');
  const elapsedSec = ref(0);

  let stagesRef = defaultStages;
  let expectedRef = defaultExpectedMs;
  let startedAt = 0;
  let intervalId: number | null = null;
  let finishTimer: number | null = null;
  let pulseTimer: number | null = null;

  function clearTimers() {
    if (intervalId !== null) {
      window.clearInterval(intervalId);
      intervalId = null;
    }
    if (finishTimer !== null) {
      window.clearTimeout(finishTimer);
      finishTimer = null;
    }
    if (pulseTimer !== null) {
      window.clearTimeout(pulseTimer);
      pulseTimer = null;
    }
  }

  function start(customStages?: ProgressStage[] | string, customExpectedMs?: number) {
    clearTimers();
    if (typeof customStages === 'string') {
      const trimmed = customStages.trim();
      stagesRef = trimmed
        ? [{ at: 0, label: trimmed }, ...defaultStages.slice(1)]
        : defaultStages;
    } else if (Array.isArray(customStages) && customStages.length > 0) {
      stagesRef = customStages;
    } else {
      stagesRef = defaultStages;
    }
    expectedRef = customExpectedMs ?? defaultExpectedMs;
    startedAt = Date.now();
    progress.value = 6;
    elapsedSec.value = 0;
    label.value = resolveStageLabel(6, stagesRef);
    active.value = true;

    intervalId = window.setInterval(() => {
      const elapsed = Date.now() - startedAt;
      elapsedSec.value = Math.max(0, Math.floor(elapsed / 1000));
      const p = computeAsymptoticProgress(elapsed, expectedRef, 6);
      progress.value = p;
      label.value = resolveStageLabel(p, stagesRef);
    }, 180);
  }

  function finish(): Promise<void> {
    clearTimers();
    if (!active.value) {
      progress.value = 0;
      return Promise.resolve();
    }
    progress.value = 100;
    return new Promise((resolve) => {
      finishTimer = window.setTimeout(() => {
        active.value = false;
        progress.value = 0;
        elapsedSec.value = 0;
        resolve();
      }, 220);
    });
  }

  function fail() {
    clearTimers();
    active.value = false;
    progress.value = 0;
    elapsedSec.value = 0;
  }

  function quickPulse(pulseLabel: string, durationMs = 280): Promise<void> {
    clearTimers();
    active.value = true;
    elapsedSec.value = 0;
    label.value = pulseLabel;
    progress.value = 42;
    return new Promise((resolve) => {
      pulseTimer = window.setTimeout(() => {
        progress.value = 100;
        finishTimer = window.setTimeout(() => {
          active.value = false;
          progress.value = 0;
          resolve();
        }, Math.max(120, Math.round(durationMs * 0.45)));
      }, Math.max(100, Math.round(durationMs * 0.55)));
    });
  }

  if (getCurrentInstance()) {
    onUnmounted(() => {
      clearTimers();
    });
  }

  return {
    active,
    progress,
    label,
    elapsedSec,
    start,
    finish,
    fail,
    quickPulse,
  };
}
