<script setup lang="ts">
withDefaults(
  defineProps<{
    progress: number;
    label: string;
    elapsedSec?: number;
    sublabel?: string;
    variant?: 'card' | 'inline' | 'compact';
  }>(),
  {
    elapsedSec: 0,
    sublabel: '',
    variant: 'card',
  }
);
</script>

<template>
  <div
    :class="
      variant === 'card'
        ? 'rounded-2xl bg-[#FAFAFA] border border-black/[0.08] px-4 py-3 space-y-2'
        : variant === 'inline'
          ? 'rounded-xl bg-[#F5F5F5] border border-black/[0.06] px-3 py-2 space-y-1.5'
          : 'space-y-1'
    "
  >
    <div class="flex items-center justify-between gap-2">
      <span
        class="font-medium text-black truncate"
        :class="variant === 'compact' ? 'text-[11px]' : 'text-[12px]'"
      >
        {{ label }}
      </span>
      <span class="shrink-0 font-mono text-[11px] text-[#555555]">
        {{ Math.max(0, Math.min(100, Math.round(progress))) }}%<template v-if="elapsedSec && elapsedSec > 0"> · {{ elapsedSec }}s</template>
      </span>
    </div>
    <div
      class="w-full rounded-full bg-black/[0.08] overflow-hidden"
      :class="variant === 'compact' ? 'h-1' : 'h-1.5'"
    >
      <div
        class="h-full rounded-full bg-black transition-[width] duration-300 ease-out"
        :style="{ width: `${Math.max(4, Math.min(100, progress))}%` }"
      />
    </div>
    <p v-if="sublabel" class="text-[11px] text-[#666666] leading-snug">
      {{ sublabel }}
    </p>
  </div>
</template>
