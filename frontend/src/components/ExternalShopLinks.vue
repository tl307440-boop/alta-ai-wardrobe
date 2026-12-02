<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import type { BoundingBox, ExternalSearchLink } from '@/types';
import { cropImageRegion } from '@/utils/crop';
import { copyToClipboard } from '@/utils/clipboard';
import { useToastStore } from '@/stores/toast';
import AppIcon from './AppIcon.vue';

const props = withDefaults(
  defineProps<{
    searchQuery?: string;
    budgetLimit?: number | null;
    links?: ExternalSearchLink[];
    sourceFile?: File | null;
    bbox?: BoundingBox | null;
    cutoutFile?: File | null;
    cutoutUrl?: string | null;
    itemName?: string;
    compact?: boolean;
    editable?: boolean;
  }>(),
  {
    searchQuery: '',
    budgetLimit: null,
    links: () => [],
    sourceFile: null,
    bbox: null,
    cutoutFile: null,
    cutoutUrl: null,
    itemName: '同款单品',
    compact: false,
    editable: true,
  }
);

const toast = useToastStore();
const queryText = ref(props.searchQuery || props.itemName || '');
const exportingCrop = ref(false);

watch(
  () => props.searchQuery,
  (val) => {
    if (val && val !== queryText.value) queryText.value = val;
  }
);

const effectiveQuery = computed(() => (queryText.value || props.itemName || '日常穿搭单品').trim());

const computedLinks = computed<ExternalSearchLink[]>(() => {
  const q = effectiveQuery.value;
  const isCustomEdited = Boolean(props.searchQuery && q !== props.searchQuery.trim());
  if (!isCustomEdited && props.links && props.links.length > 0) {
    return props.links;
  }
  const encoded = encodeURIComponent(q);
  const xhsEncoded = encodeURIComponent(`${q} 穿搭`);
  const cap = props.budgetLimit && props.budgetLimit > 0 ? Math.floor(props.budgetLimit) : 0;
  const priceHint = cap > 0 ? `含 ≤ ¥${cap} 预算筛选` : '全网综合排序';
  return [
    {
      platform: 'taobao',
      label: '淘宝搜同款',
      url: `https://s.taobao.com/search?q=${encoded}${cap > 0 ? `&filter=${encodeURIComponent(`reserve_price[0,${cap}]`)}` : ''}`,
      badgeColor: '#FF5000',
      hint: priceHint,
    },
    {
      platform: 'jd',
      label: '京东搜同款',
      url: `https://search.jd.com/Search?keyword=${encoded}${cap > 0 ? `&ev=${encodeURIComponent(`exprice_0-${cap}^`)}` : ''}`,
      badgeColor: '#E1251B',
      hint: priceHint,
    },
    {
      platform: '1688',
      label: '1688 找源头平替',
      url: `https://s.1688.com/selloffer/offer_search.htm?keywords=${encoded}`,
      badgeColor: '#FF6A00',
      hint: '工厂直供 · 高性价比',
    },
    {
      platform: 'pdd',
      label: '拼多多比价',
      url: `https://mobile.yangkeduo.com/search_result.html?search_key=${encoded}`,
      badgeColor: '#E02E24',
      hint: '百亿补贴比价',
    },
    {
      platform: 'xhs',
      label: '小红书看实拍',
      url: `https://www.xiaohongshu.com/search_result?keyword=${xhsEncoded}`,
      badgeColor: '#FF2442',
      hint: '素人实拍反馈',
    },
  ];
});

function pillClasses(platform: string) {
  switch (platform) {
    case 'taobao':
      return 'bg-[#FFF3ED] text-[#FF5000] border-[#FF5000]/25 hover:bg-[#FF5000] hover:text-white';
    case 'jd':
      return 'bg-[#FEF0F0] text-[#E1251B] border-[#E1251B]/25 hover:bg-[#E1251B] hover:text-white';
    case '1688':
      return 'bg-[#FFF6EC] text-[#D95A00] border-[#FF6A00]/25 hover:bg-[#FF6A00] hover:text-white';
    case 'pdd':
      return 'bg-[#FEF2F2] text-[#D62828] border-[#E02E24]/25 hover:bg-[#E02E24] hover:text-white';
    case 'xhs':
      return 'bg-[#FFF0F3] text-[#FF2442] border-[#FF2442]/25 hover:bg-[#FF2442] hover:text-white';
    default:
      return 'bg-[#F5F5F5] text-black border-black/10 hover:bg-black hover:text-white';
  }
}

async function copyQuery() {
  const ok = await copyToClipboard(effectiveQuery.value);
  if (ok) {
    toast.show(`已复制搜同款词「${effectiveQuery.value}」`);
  } else {
    toast.show('请手动复制输入框关键词');
  }
}

async function renderImageToWhiteJpeg(source: Blob | string): Promise<Blob> {
  const objectUrl = typeof source === 'string' ? null : URL.createObjectURL(source);
  try {
    const img = await new Promise<HTMLImageElement>((resolve, reject) => {
      const el = new Image();
      el.crossOrigin = 'anonymous';
      el.onload = () => resolve(el);
      el.onerror = () => reject(new Error('抠图解码失败'));
      el.src = objectUrl ?? (source as string);
    });
    const natW = Math.max(1, img.naturalWidth);
    const natH = Math.max(1, img.naturalHeight);
    const maxDraw = 1060;
    const scale = Math.min(1, maxDraw / Math.max(natW, natH));
    const drawW = Math.max(1, Math.round(natW * scale));
    const drawH = Math.max(1, Math.round(natH * scale));
    const padX = Math.max(16, Math.round(drawW * 0.06));
    const padY = Math.max(16, Math.round(drawH * 0.06));

    const canvas = document.createElement('canvas');
    canvas.width = Math.min(1200, drawW + padX * 2);
    canvas.height = Math.min(1200, drawH + padY * 2);
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('Canvas 不可用');
    ctx.fillStyle = '#FFFFFF';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    const targetW = canvas.width - padX * 2;
    const targetH = canvas.height - padY * 2;
    ctx.drawImage(img, padX, padY, targetW, targetH);

    return await new Promise<Blob>((resolve, reject) =>
      canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('图片导出失败'))), 'image/jpeg', 0.93)
    );
  } finally {
    if (objectUrl) URL.revokeObjectURL(objectUrl);
  }
}

async function exportCropForVisualSearch() {
  if (exportingCrop.value) return;
  if (!props.cutoutFile && !props.cutoutUrl && !(props.sourceFile && props.bbox)) return;
  exportingCrop.value = true;
  try {
    const safeName = (props.itemName || 'garment-crop').replace(/[^\w\u4e00-\u9fa5-]+/g, '_');
    const shortName = (props.itemName || 'same-style').slice(0, 18);
    let downloadBlob: Blob;
    let filename: string;
    let fromCutout = false;

    if (props.cutoutFile) {
      downloadBlob = await renderImageToWhiteJpeg(props.cutoutFile);
      filename = `${shortName}-cutout.jpg`;
      fromCutout = true;
    } else if (props.cutoutUrl) {
      const resp = await fetch(props.cutoutUrl, { credentials: 'same-origin' });
      if (!resp.ok) throw new Error('获取棚拍抠图失败');
      const fetchedBlob = await resp.blob();
      downloadBlob = await renderImageToWhiteJpeg(fetchedBlob);
      filename = `${shortName}-flatlay.jpg`;
      fromCutout = true;
    } else {
      const res = await cropImageRegion(props.sourceFile!, props.bbox!, { name: safeName });
      downloadBlob = res.file;
      filename = `${shortName}.jpg`;
    }

    const url = URL.createObjectURL(downloadBlob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    toast.show(
      fromCutout
        ? '单品白底抠图已下载，可直接拖入淘宝拍立淘或 1688 以图搜图'
        : '单品高清裁剪图已下载，可直接拖入淘宝拍立淘或 1688 搜同款'
    );
  } catch (e: any) {
    toast.show(e?.message || '裁剪图导出失败');
  } finally {
    exportingCrop.value = false;
  }
}
</script>

<template>
  <div :class="compact ? 'space-y-2' : 'space-y-2.5'">
    <!-- Editable Search Query + Copy + Optional Crop Export -->
    <div v-if="editable" class="flex items-center gap-1.5 flex-wrap">
      <div class="relative flex-1 min-w-[180px]">
        <AppIcon
          name="search"
          :size="12"
          class="absolute left-2.5 top-1/2 -translate-y-1/2 text-[#666666] pointer-events-none"
        />
        <input
          v-model="queryText"
          type="text"
          aria-label="外站搜同款关键词"
          placeholder="调整关键词搜外站同款..."
          class="w-full pl-7 pr-2.5 py-1.5 rounded-full bg-[#F5F5F5] border border-black/[0.08] focus:bg-white focus:border-black outline-none text-[11.5px] text-black transition"
        />
      </div>
      <button
        type="button"
        @click.stop="copyQuery"
        class="px-2.5 py-1.5 rounded-full border border-black/[0.1] bg-white hover:bg-[#F5F5F5] text-[11px] font-medium text-black flex items-center gap-1 transition"
      >
        <AppIcon name="copy" :size="11" />
        复制搜词
      </button>
      <button
        v-if="cutoutFile || cutoutUrl || (sourceFile && bbox)"
        type="button"
        @click.stop="exportCropForVisualSearch"
        :disabled="exportingCrop"
        title="下载该单品局部裁剪/白底抠图，可直接拖进淘宝拍立淘 / 1688 以图搜图"
        class="px-2.5 py-1.5 rounded-full border border-black/[0.12] bg-white hover:bg-black hover:text-white text-[11px] font-medium text-black flex items-center gap-1 transition disabled:opacity-50"
      >
        <AppIcon name="download" :size="11" />
        {{ exportingCrop ? '裁剪中…' : '导出抠图去拍立淘' }}
      </button>
    </div>

    <!-- External Platform Pills -->
    <div class="flex flex-wrap gap-1.5">
      <a
        v-for="link in computedLinks"
        :key="link.platform"
        :href="link.url"
        target="_blank"
        rel="noopener noreferrer"
        @click.stop
        :title="link.hint || link.label"
        class="inline-flex items-center gap-1 px-2.5 py-1 rounded-full border text-[11px] font-medium transition"
        :class="pillClasses(link.platform)"
      >
        <span>{{ link.label }}</span>
        <AppIcon name="external-link" :size="10" />
      </a>
    </div>
  </div>
</template>
