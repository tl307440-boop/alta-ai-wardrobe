<script setup lang="ts">
import { computed } from 'vue';
import type { CommunityWornItem } from '@/types';
import GarmentVisual from './GarmentVisual.vue';

const props = defineProps<{
  coverImageUrl?: string;
  wornItems: CommunityWornItem[];
}>();

const displayPieces = computed(() => {
  const valid = (props.wornItems || []).filter((i) => i.imageUrl || i.svgType);
  if (valid.length > 0) return valid.slice(0, 4);
  if (props.coverImageUrl) {
    return [
      {
        id: 'fallback',
        name: '穿搭单品',
        category: 'top',
        slotLabel: '单品',
        color: '米白',
        colorHex: '#DFD3C3',
        imageUrl: props.coverImageUrl,
        svgType: 'tshirt',
      } as CommunityWornItem,
    ];
  }
  return [];
});
</script>

<template>
  <div class="relative w-full h-full flatlay-canvas p-3.5 sm:p-4 flex items-center justify-center overflow-hidden">
    <div
      class="w-full h-full grid gap-2"
      :class="displayPieces.length <= 1 ? 'grid-cols-1' : 'grid-cols-2 grid-rows-2'"
    >
      <div
        v-for="item in displayPieces"
        :key="item.id || item.name"
        class="rounded-xl bg-white/85 border border-black/[0.05] p-2 flex items-center justify-center overflow-hidden shadow-[0_1px_4px_rgba(0,0,0,0.03)]"
      >
        <GarmentVisual
          :image-url="item.imageUrl"
          :svg-type="item.svgType || 'tshirt'"
          :color-hex="item.colorHex || '#DFD3C3'"
          :alt="item.name"
          class="w-full h-full object-contain"
        />
      </div>
    </div>
  </div>
</template>
