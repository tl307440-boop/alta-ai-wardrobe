<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { getThumbUrl, type ThumbWidth } from '@/utils/mediaThumb';
import GarmentSvg from './GarmentSvg.vue';

const props = withDefaults(
  defineProps<{
    imageUrl?: string | null;
    svgType?: string | null;
    colorHex?: string | null;
    alt?: string;
    thumbWidth?: ThumbWidth | 0;
  }>(),
  {
    thumbWidth: 360,
  }
);

const imgFailed = ref(false);
const thumbFailed = ref(false);

watch(
  () => props.imageUrl,
  () => {
    imgFailed.value = false;
    thumbFailed.value = false;
  }
);

const useRealImage = computed(() => {
  if (imgFailed.value || !props.imageUrl) return false;
  const u = props.imageUrl.trim();
  if (u.startsWith('svg://')) return false;
  return (
    u.startsWith('/alta/') ||
    u.startsWith('/uploads/') ||
    u.startsWith('data:image/') ||
    u.startsWith('http://') ||
    u.startsWith('https://')
  );
});

const displaySrc = computed(() => {
  if (!props.imageUrl) return '';
  return props.thumbWidth && !thumbFailed.value
    ? getThumbUrl(props.imageUrl, props.thumbWidth)
    : props.imageUrl;
});

function handleImgError() {
  if (props.thumbWidth && !thumbFailed.value && props.imageUrl && displaySrc.value !== props.imageUrl) {
    thumbFailed.value = true;
    return;
  }
  imgFailed.value = true;
}
</script>

<template>
  <img
    v-if="useRealImage"
    :src="displaySrc"
    :alt="alt || '衣物图片'"
    loading="lazy"
    decoding="async"
    class="w-full h-full object-contain rounded-xl drop-shadow-sm select-none"
    @error="handleImgError"
  />
  <GarmentSvg
    v-else
    :type="svgType || 'tshirt'"
    :color="colorHex || '#EFECE6'"
    class="w-full h-full"
  />
</template>
