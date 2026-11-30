<script setup lang="ts">
import AppIcon from './AppIcon.vue';

const props = withDefaults(
  defineProps<{
    isCurrentCover: boolean;
    loading?: boolean;
    disabled?: boolean;
    size?: 'md' | 'xs';
    emphasized?: boolean;
  }>(),
  {
    loading: false,
    disabled: false,
    size: 'md',
    emphasized: false,
  }
);

const emit = defineEmits<{
  (e: 'click'): void;
}>();

function handleClick() {
  if (props.isCurrentCover || props.loading || props.disabled) return;
  emit('click');
}
</script>

<template>
  <button
    type="button"
    @click.stop="handleClick"
    :disabled="loading || disabled"
    :aria-pressed="isCurrentCover"
    :title="isCurrentCover ? '该成图已是本套搭配当前封面' : '将此成图设为当前搭配方案封面'"
    :class="
      size === 'xs'
        ? isCurrentCover
          ? 'w-full py-1 px-1.5 rounded-lg bg-black/[0.06] text-[#555555] text-[10px] font-medium inline-flex items-center justify-center gap-1 whitespace-nowrap cursor-default'
          : [
              'w-full py-1 px-1.5 rounded-lg text-[10px] font-medium inline-flex items-center justify-center gap-1 whitespace-nowrap transition disabled:opacity-55',
              emphasized
                ? 'bg-black text-white hover:bg-[#262626]'
                : 'bg-[#F5F5F5] text-black hover:bg-black hover:text-white',
            ]
        : isCurrentCover
          ? 'inline-flex items-center justify-center gap-1 px-2.5 h-8 rounded-full bg-white/92 text-black border border-black/10 text-[11px] font-medium backdrop-blur-md shadow-xs cursor-default'
          : 'inline-flex items-center justify-center gap-1 px-2.5 h-8 rounded-full bg-black/85 hover:bg-black text-white text-[11px] font-medium backdrop-blur-md transition disabled:opacity-60'
    "
  >
    <AppIcon v-if="loading" name="loader" :size="size === 'xs' ? 10 : 12" class="animate-spin" />
    <AppIcon v-else-if="isCurrentCover" name="check" :size="size === 'xs' ? 10 : 11" />
    <span>
      {{
        size === 'xs'
          ? isCurrentCover
            ? '当前封面'
            : loading
              ? '保存中…'
              : '设为本套封面'
          : isCurrentCover
            ? '已是本套封面'
            : loading
              ? '保存中...'
              : '设为本套封面'
      }}
    </span>
  </button>
</template>
