<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { communityApi, inspoApi } from '@/api/modules';
import { useLookbookStore } from '@/stores/lookbook';
import { useWardrobeStore } from '@/stores/wardrobe';
import { useToastStore } from '@/stores/toast';
import { getThumbUrl } from '@/utils/mediaThumb';
import type {
  CommunityFilters,
  CommunityPostSummary,
  CommunitySyncStatus,
  InspoBanner,
  InspoBrandCollection,
  InspoLook,
  InspoLookPiece,
  OutfitFormula,
} from '@/types';
import AppIcon from '@/components/AppIcon.vue';
import GarmentVisual from '@/components/GarmentVisual.vue';
import CommunityFlatLayCover from '@/components/CommunityFlatLayCover.vue';
import CommunityPostModal from '@/components/CommunityPostModal.vue';
import CommunitySyncModal from '@/components/CommunitySyncModal.vue';
import CreateCommunityPostModal from '@/components/CreateCommunityPostModal.vue';
import ExternalShopLinks from '@/components/ExternalShopLinks.vue';
import InspoLookModal from '@/components/InspoLookModal.vue';
import InspoPieceModal from '@/components/InspoPieceModal.vue';

defineOptions({ name: 'InspoView' });

const route = useRoute();
const router = useRouter();
const lookbookStore = useLookbookStore();
const wardrobeStore = useWardrobeStore();
const toast = useToastStore();

// Ultra-clean 3-Tab architecture: real photos (default) | flat-lay + formulas | brands + top
const activeTab = ref<'real' | 'flatlay' | 'brands'>('real');
const searchQuery = ref('');
const likedOnly = ref(false);
const filterPopoverOpen = ref(false);

// ---- Tab 1: 真人实拍 (Masonry) state ----
const realLoading = ref(false);
const loadingMore = ref(false);
const realPosts = ref<CommunityPostSummary[]>([]);
const totalReal = ref(0);
const usingSeedFallback = ref(false);
const communityLikedCount = ref(0);
const xhsMoreUrl = ref('https://www.xiaohongshu.com/search_result?keyword=女生穿搭%20温柔%20甜妹%20御姐%20OOTD');
const filterFacets = ref<CommunityFilters | null>(null);
const syncStatus = ref<CommunitySyncStatus | null>(null);

const filters = reactive({
  heightRange: '' as '' | '<158' | '158-165' | '166-172' | '>172' | 'mine',
  bodyShape: '',
  scene: '',
  tag: '',
  useWeatherTemp: false,
  sort: 'priority' as 'priority' | 'hot7d' | 'latest',
});

const activePostId = ref<number | null>(null);
const activePostAutoCutout = ref(false);
const syncModalOpen = ref(false);
const syncInitialImport = ref(false);
const createModalOpen = ref(false);

// ---- Tab 2: 平铺灵感 (Flat-lay collages + Weather/Closet Formulas) ----
const flatlayLoading = ref(false);
const flatlayPosts = ref<CommunityPostSummary[]>([]);
const formulasLoading = ref(false);
const formulas = ref<OutfitFormula[]>([]);
const generatingFormulaId = ref<string | null>(null);
const expandedFormulaSlot = ref<string | null>(null);

// ---- Tab 3: 品牌热榜 state ----
const brandSubTab = ref<'brands' | 'top'>('brands');
const topGender = ref<'womens' | 'mens'>('womens');
const inspoLoading = ref(false);
const banners = ref<InspoBanner[]>([]);
const inspoLooks = ref<InspoLook[]>([]);
const brands = ref<InspoBrandCollection[]>([]);
const inspoLikedCount = ref(0);
const activeLook = ref<InspoLook | null>(null);
const activeLookAutoCutout = ref(false);

function openPostDetail(postId: number, autoCutout = false) {
  activePostAutoCutout.value = autoCutout;
  activePostId.value = postId;
  if (String(route.query.postId || '') !== String(postId)) {
    router.replace({ path: '/inspo', query: { ...route.query, postId: String(postId) } });
  }
}

function closePostDetail() {
  activePostId.value = null;
  activePostAutoCutout.value = false;
  if (route.query.postId) {
    const nextQuery = { ...route.query };
    delete nextQuery.postId;
    router.replace({ path: '/inspo', query: nextQuery });
  }
}
const activePiece = ref<InspoLookPiece | null>(null);
const failedImgs = ref<Record<string, boolean>>({});

const activeTemp = computed(() => Math.round(Number(wardrobeStore.activeWeather?.temp ?? 19)));
const activeCity = computed(() => wardrobeStore.activeWeather?.city || '武汉');

const REAL_TOPICS = [
  { key: '', label: '全部实拍' },
  { key: '温柔', label: '温柔日常' },
  { key: '休闲', label: '松弛休闲' },
  { key: '甜妹', label: '甜妹减龄' },
  { key: '萝莉', label: '萝莉甜系' },
  { key: '御姐', label: '气场御姐' },
  { key: '纯欲', label: '性感纯欲' },
  { key: '对镜拍', label: '对镜拍' },
];

const totalLikedCount = computed(() =>
  activeTab.value === 'brands' ? inspoLikedCount.value : communityLikedCount.value
);

const activeFilterCount = computed(() => {
  let n = 0;
  if (filters.heightRange) n++;
  if (filters.bodyShape) n++;
  if (filters.scene) n++;
  if (filters.useWeatherTemp) n++;
  if (filters.sort !== 'priority') n++;
  return n;
});

function resolveHeightBounds(): { min?: number; max?: number } {
  switch (filters.heightRange) {
    case '<158':
      return { max: 157 };
    case '158-165':
      return { min: 158, max: 165 };
    case '166-172':
      return { min: 166, max: 172 };
    case '>172':
      return { min: 173 };
    case 'mine': {
      const h = filterFacets.value?.userHeightCm || wardrobeStore.preference?.heightCm || 165;
      return { min: h - 5, max: h + 5 };
    }
    default:
      return {};
  }
}

function cardAspectRatio(post: CommunityPostSummary): string {
  const w = post.imageWidth;
  const h = post.imageHeight;
  if (w && h && w > 0 && h > 0) {
    const ratio = Math.min(1.15, Math.max(0.62, w / h));
    return ratio.toFixed(3);
  }
  return '0.75'; // clean 3:4 portrait default
}

async function fetchSyncStatus() {
  try {
    syncStatus.value = await communityApi.syncStatus();
  } catch {
    syncStatus.value = null;
  }
}

async function fetchRealFeed(append = false) {
  if (append) loadingMore.value = true;
  else realLoading.value = true;

  try {
    const hb = resolveHeightBounds();
    const res = await communityApi.posts({
      heightMin: hb.min,
      heightMax: hb.max,
      bodyShape: filters.bodyShape || undefined,
      scene: filters.scene || undefined,
      sourceType: 'real',
      temp: filters.useWeatherTemp ? activeTemp.value : undefined,
      tag: filters.tag || undefined,
      q: searchQuery.value.trim() || undefined,
      likedOnly: likedOnly.value,
      sort: filters.sort,
      offset: append ? realPosts.value.length : 0,
      limit: 24,
    });
    const incoming = res.posts || [];
    realPosts.value = append ? [...realPosts.value, ...incoming] : incoming;
    totalReal.value = res.total || 0;
    usingSeedFallback.value = Boolean(res.usingSeedFallback);
    communityLikedCount.value = res.likedCount || 0;
    if (res.xhsMoreUrl) xhsMoreUrl.value = res.xhsMoreUrl;
  } catch (e: any) {
    toast.show(e?.message || '加载真人实拍失败');
  } finally {
    realLoading.value = false;
    loadingMore.value = false;
  }
}

async function fetchFlatLayAndFormulas() {
  flatlayLoading.value = true;
  formulasLoading.value = true;
  try {
    const [flRes, fmRes] = await Promise.all([
      communityApi.posts({
        sourceType: 'flatlay',
        q: searchQuery.value.trim() || undefined,
        likedOnly: likedOnly.value,
        limit: 24,
      }),
      communityApi.formulas(activeTemp.value),
    ]);
    flatlayPosts.value = flRes.posts || [];
    communityLikedCount.value = flRes.likedCount || communityLikedCount.value;
    formulas.value = fmRes || [];
  } catch (e: any) {
    toast.show(e?.message || '加载平铺灵感失败');
  } finally {
    flatlayLoading.value = false;
    formulasLoading.value = false;
  }
}

async function fetchFilters() {
  try {
    filterFacets.value = await communityApi.filters();
  } catch {
    filterFacets.value = null;
  }
}

async function fetchBrandsAndTop() {
  inspoLoading.value = true;
  try {
    const res = await inspoApi.feed({
      tab: brandSubTab.value === 'top' ? 'top' : 'for_you',
      gender: brandSubTab.value === 'top' ? topGender.value : 'all',
      q: searchQuery.value.trim() || undefined,
      likedOnly: likedOnly.value,
    });
    banners.value = res.banners || [];
    inspoLooks.value = res.looks || [];
    brands.value = res.brands || [];
    inspoLikedCount.value = res.likedCount || 0;
  } catch (e: any) {
    toast.show(e?.message || '加载品牌与热榜失败');
  } finally {
    inspoLoading.value = false;
  }
}

onMounted(() => {
  fetchFilters();
  fetchSyncStatus();
  fetchRealFeed();
  fetchBrandsAndTop();
  const qPostId = Number(route.query.postId);
  if (qPostId > 0) {
    activePostAutoCutout.value = false;
    activePostId.value = qPostId;
  }
  if (route.query.syncImport === '1') {
    syncInitialImport.value = true;
    syncModalOpen.value = true;
    router.replace({ path: '/inspo' });
  }
});

watch(
  () => route.query.postId,
  (val) => {
    const qPostId = Number(val);
    if (qPostId > 0 && activePostId.value !== qPostId) {
      activePostAutoCutout.value = false;
      activePostId.value = qPostId;
    } else if (!val && activePostId.value !== null) {
      activePostId.value = null;
      activePostAutoCutout.value = false;
    }
  }
);

let debounceTimer: ReturnType<typeof setTimeout> | null = null;
watch(searchQuery, () => {
  if (debounceTimer) clearTimeout(debounceTimer);
  debounceTimer = setTimeout(() => {
    if (activeTab.value === 'real') fetchRealFeed();
    else if (activeTab.value === 'flatlay') fetchFlatLayAndFormulas();
    else fetchBrandsAndTop();
  }, 220);
});

watch(
  [
    () => filters.heightRange,
    () => filters.bodyShape,
    () => filters.scene,
    () => filters.tag,
    () => filters.useWeatherTemp,
    () => filters.sort,
    likedOnly,
  ],
  () => {
    if (activeTab.value === 'real') fetchRealFeed();
    else if (activeTab.value === 'flatlay') fetchFlatLayAndFormulas();
    else fetchBrandsAndTop();
  }
);

watch(activeTab, (tab) => {
  filterPopoverOpen.value = false;
  if (tab === 'real' && realPosts.value.length === 0) fetchRealFeed();
  if (tab === 'flatlay') fetchFlatLayAndFormulas();
  if (tab === 'brands') fetchBrandsAndTop();
});

watch([brandSubTab, topGender], () => {
  if (activeTab.value === 'brands') fetchBrandsAndTop();
});

function clearDailyFilters() {
  searchQuery.value = '';
  likedOnly.value = false;
  filters.heightRange = '';
  filters.bodyShape = '';
  filters.scene = '';
  filters.tag = '';
  filters.useWeatherTemp = false;
  filters.sort = 'priority';
}

async function togglePostLike(post: CommunityPostSummary, ev?: Event) {
  ev?.stopPropagation();
  try {
    const res = await communityApi.toggleLike(post.id);
    post.liked = res.liked;
    post.likesCount = res.likesCount;
    communityLikedCount.value = Math.max(0, communityLikedCount.value + (res.liked ? 1 : -1));
  } catch (e: any) {
    toast.show(e?.message || '点赞失败');
  }
}

function syncLikedFromModal(payload: { postId: number; liked: boolean; likesCount: number }) {
  for (const list of [realPosts.value, flatlayPosts.value]) {
    const target = list.find((p) => p.id === payload.postId);
    if (target) {
      if (target.liked !== payload.liked) {
        communityLikedCount.value = Math.max(0, communityLikedCount.value + (payload.liked ? 1 : -1));
      }
      target.liked = payload.liked;
      target.likesCount = payload.likesCount;
    }
  }
}

function handlePostDeleted(postId: number) {
  realPosts.value = realPosts.value.filter((p) => p.id !== postId);
  flatlayPosts.value = flatlayPosts.value.filter((p) => p.id !== postId);
  totalReal.value = Math.max(0, totalReal.value - 1);
  fetchFilters();
  fetchSyncStatus();
}

function handlePostCreated(created: CommunityPostSummary) {
  if (created.sourceType === 'flatlay') {
    flatlayPosts.value.unshift(created);
    activeTab.value = 'flatlay';
  } else {
    activeTab.value = 'real';
    fetchRealFeed();
  }
  fetchFilters();
  fetchSyncStatus();
}

function handleSyncedRefresh() {
  activeTab.value = 'real';
  fetchSyncStatus();
  fetchFilters();
  fetchRealFeed();
}

async function generateFromFormula(formula: OutfitFormula) {
  if (generatingFormulaId.value) return;
  generatingFormulaId.value = formula.id;
  toast.show(`正在用你的衣橱套用「${formula.title}」…`);
  lookbookStore.triggerMode = 'nl';
  lookbookStore.nlQuery = formula.restyleQuery;
  try {
    await lookbookStore.generateRecommendation({
      triggerType: 'nl_query',
      userQuery: formula.restyleQuery,
    });
    router.push('/lookbook');
    toast.show('已按日常公式为你生成专属方案');
  } catch (e: any) {
    toast.show(e?.message || '生成方案失败');
  } finally {
    generatingFormulaId.value = null;
  }
}

async function handleToggleInspoLike(lookId: string) {
  try {
    const res = await inspoApi.toggleLike(lookId);
    const target = inspoLooks.value.find((l) => l.id === lookId);
    if (target) {
      target.liked = res.liked;
      target.likesCount = res.likesCount;
    }
    if (activeLook.value?.id === lookId) {
      activeLook.value = { ...activeLook.value, liked: res.liked, likesCount: res.likesCount };
    }
    inspoLikedCount.value = Math.max(0, inspoLikedCount.value + (res.liked ? 1 : -1));
  } catch (e: any) {
    toast.show(e?.message || '操作失败');
  }
}

function openBrandLooks(brand: InspoBrandCollection) {
  brandSubTab.value = 'top';
  topGender.value = brand.id === 'br-semir-hla' ? 'mens' : 'womens';
}

function applyBannerFilter(b: InspoBanner) {
  activeTab.value = 'real';
  filters.tag = '';
  searchQuery.value = b.brandFilter === '约会' ? '高跟约会' : b.brandFilter;
}

function markFailed(key: string) {
  failedImgs.value = { ...failedImgs.value, [key]: true };
}
</script>

<template>
  <section class="space-y-4">
    <!-- ==================== SLIM 2-ROW EDITORIAL HEADER ==================== -->
    <div class="space-y-3 relative">
      <!-- Row 1: Pill Search + Filter Drawer Trigger + Sync CTA + Liked -->
      <div class="flex items-center gap-2 sm:gap-2.5">
        <div class="relative flex-1">
          <AppIcon name="search" :size="15" class="absolute left-3.5 top-1/2 -translate-y-1/2 text-[#666666]" />
          <input
            v-model="searchQuery"
            type="text"
            placeholder="搜对镜拍 / 黑丝高跟 / 160 / 百褶裙…"
            class="w-full h-10 pl-10 pr-8 rounded-full bg-[#F2F2F2] focus:bg-[#EBEBEB]/85 text-[13px] text-black placeholder:text-[#777777] outline-none transition"
          />
          <button
            v-if="searchQuery"
            @click="searchQuery = ''"
            class="absolute right-3 top-1/2 -translate-y-1/2 w-5 h-5 rounded-full bg-black/15 hover:bg-black/25 text-black flex items-center justify-center"
          >
            <AppIcon name="x" :size="11" />
          </button>
        </div>

        <!-- Filter Drawer Toggle (Only on Real Photos Tab) -->
        <button
          v-if="activeTab === 'real'"
          type="button"
          @click="filterPopoverOpen = !filterPopoverOpen"
          title="筛选身高 / 体型 / 场景 / 排序"
          class="relative w-10 h-10 rounded-full border flex items-center justify-center transition shrink-0"
          :class="
            filterPopoverOpen || activeFilterCount > 0
              ? 'bg-black text-white border-black'
              : 'bg-white border-black/[0.1] text-black hover:bg-[#F5F5F5]'
          "
        >
          <AppIcon name="sliders" :size="16" />
          <span
            v-if="activeFilterCount > 0"
            class="absolute -top-1 -right-1 min-w-[16px] h-[16px] px-1 rounded-full bg-black text-white border border-white font-mono text-[10px] flex items-center justify-center"
          >
            {{ activeFilterCount }}
          </span>
        </button>

        <!-- Primary Sync / Share Pill -->
        <button
          type="button"
          @click="
            syncInitialImport = false;
            syncModalOpen = true;
          "
          class="h-10 px-3.5 sm:px-4 rounded-full bg-black hover:bg-[#262626] text-white text-[12.5px] font-medium flex items-center gap-1.5 shrink-0 transition"
        >
          <AppIcon name="plus" :size="14" />
          <span>同步</span>
        </button>

        <!-- Liked Filter Toggle -->
        <button
          @click="likedOnly = !likedOnly"
          :title="likedOnly ? '查看全部' : '只看点赞收藏'"
          class="relative w-10 h-10 rounded-full flex items-center justify-center transition shrink-0"
          :class="likedOnly ? 'bg-black text-white' : 'hover:bg-[#F2F2F2] text-black'"
        >
          <AppIcon name="heart" :size="18" :fill="likedOnly ? '#FFFFFF' : 'none'" />
          <span
            v-if="totalLikedCount > 0"
            class="absolute -top-0.5 -right-0.5 min-w-[17px] h-[17px] px-1 rounded-full text-[10px] font-mono font-semibold flex items-center justify-center"
            :class="likedOnly ? 'bg-white text-black border border-black' : 'bg-black text-white'"
          >
            {{ totalLikedCount }}
          </span>
        </button>
      </div>

      <!-- Compact Popover Filter Sheet (Replaces 4 Ugly Dropdown Rows) -->
      <div
        v-if="filterPopoverOpen && activeTab === 'real'"
        class="rounded-2xl bg-white border border-black/[0.1] shadow-float p-4 space-y-3 z-30"
      >
        <div class="flex items-center justify-between">
          <span class="text-[12.5px] font-semibold text-black">精细筛选与排序</span>
          <div class="flex items-center gap-3 text-[12px]">
            <button
              v-if="activeFilterCount > 0"
              type="button"
              @click="clearDailyFilters"
              class="text-[#666666] hover:text-black underline"
            >
              重置筛选
            </button>
            <button type="button" @click="filterPopoverOpen = false" class="text-black font-medium">
              完成
            </button>
          </div>
        </div>

        <div class="grid grid-cols-2 sm:grid-cols-4 gap-2.5 text-[12px]">
          <select
            v-model="filters.heightRange"
            aria-label="按身高筛选"
            class="px-3 py-2 rounded-xl bg-[#F5F5F5] text-black outline-none cursor-pointer"
          >
            <option value="">身高：全部</option>
            <option value="mine">和我相近 (±5cm)</option>
            <option value="<158">158cm 以下</option>
            <option value="158-165">158 - 165cm</option>
            <option value="166-172">166 - 172cm</option>
            <option value=">172">172cm 以上</option>
          </select>

          <select
            v-model="filters.bodyShape"
            aria-label="按体型筛选"
            class="px-3 py-2 rounded-xl bg-[#F5F5F5] text-black outline-none cursor-pointer"
          >
            <option value="">体型：全部</option>
            <option v-for="b in filterFacets?.bodyShapes || []" :key="b.key" :value="b.key">
              {{ b.label }} ({{ b.count }})
            </option>
          </select>

          <select
            v-model="filters.scene"
            aria-label="按场景筛选"
            class="px-3 py-2 rounded-xl bg-[#F5F5F5] text-black outline-none cursor-pointer"
          >
            <option value="">场景：全部</option>
            <option v-for="s in filterFacets?.scenes || []" :key="s.key" :value="s.key">
              {{ s.label }} ({{ s.count }})
            </option>
          </select>

          <select
            v-model="filters.sort"
            aria-label="排序方式"
            class="px-3 py-2 rounded-xl bg-[#F5F5F5] text-black font-medium outline-none cursor-pointer"
          >
            <option value="priority">综合推荐</option>
            <option value="hot7d">近期最热</option>
            <option value="latest">最新同步</option>
          </select>
        </div>

        <div class="flex items-center justify-between pt-1 border-t border-black/[0.06] text-[12px]">
          <button
            type="button"
            @click="filters.useWeatherTemp = !filters.useWeatherTemp"
            class="px-3 py-1 rounded-full border transition"
            :class="
              filters.useWeatherTemp
                ? 'bg-black text-white border-black'
                : 'bg-white border-black/15 text-[#444444] hover:border-black'
            "
          >
            仅看 {{ activeCity }} {{ activeTemp }}°C 适穿
          </button>
          <span class="font-mono text-[#666666]">共 {{ totalReal }} 条</span>
        </div>
      </div>

      <!-- Row 2: Centered 3 Clean Underline Tabs -->
      <div class="flex items-center justify-center border-b border-black/[0.06]">
        <div class="flex items-center gap-8 sm:gap-14">
          <button
            @click="activeTab = 'real'"
            class="relative pb-2.5 text-[14px] transition"
            :class="activeTab === 'real' ? 'font-semibold text-black' : 'font-normal text-[#666666] hover:text-black'"
          >
            真人实拍
            <span v-if="activeTab === 'real'" class="absolute bottom-0 inset-x-0 h-[2px] bg-black rounded-full" />
          </button>

          <button
            @click="activeTab = 'flatlay'"
            class="relative pb-2.5 text-[14px] transition"
            :class="activeTab === 'flatlay' ? 'font-semibold text-black' : 'font-normal text-[#666666] hover:text-black'"
          >
            平铺灵感
            <span v-if="activeTab === 'flatlay'" class="absolute bottom-0 inset-x-0 h-[2px] bg-black rounded-full" />
          </button>

          <button
            @click="activeTab = 'brands'"
            class="relative pb-2.5 text-[14px] transition"
            :class="activeTab === 'brands' ? 'font-semibold text-black' : 'font-normal text-[#666666] hover:text-black'"
          >
            品牌热榜
            <span v-if="activeTab === 'brands'" class="absolute bottom-0 inset-x-0 h-[2px] bg-black rounded-full" />
          </button>
        </div>
      </div>
    </div>

    <!-- ==================== TAB 1: 真人实拍 (Pure Masonry Real Photos, Zero Overlay Stickers) ==================== -->
    <div v-if="activeTab === 'real'" class="space-y-4">
      <!-- Single Lightweight Topic Strip + Subtle Sync Status -->
      <div class="flex items-center justify-between gap-3">
        <div class="flex items-center gap-1.5 overflow-x-auto no-scrollbar py-0.5">
          <button
            v-for="tp in REAL_TOPICS"
            :key="tp.key || 'all'"
            type="button"
            @click="filters.tag = tp.key"
            class="px-3 py-1 rounded-full text-[12px] whitespace-nowrap transition shrink-0"
            :class="
              filters.tag === tp.key
                ? 'bg-black text-white font-medium'
                : 'bg-[#F5F5F5] text-[#555555] hover:text-black hover:bg-[#EBEBEB]'
            "
          >
            {{ tp.label }}
          </button>
        </div>

        <button
          type="button"
          @click="
            fetchSyncStatus();
            fetchRealFeed();
          "
          class="hidden sm:inline-flex items-center gap-1.5 text-[11.5px] text-[#666666] hover:text-black shrink-0 transition"
          title="刷新实拍瀑布流"
        >
          <AppIcon name="refresh" :size="12" :class="realLoading ? 'animate-spin' : ''" />
          <span v-if="syncStatus?.syncedCount" class="font-mono">已同步 {{ syncStatus.syncedCount }} 条</span>
          <span v-else>刷新</span>
        </button>
      </div>

      <!-- Subtle Guide Strip ONLY when zero real XHS/uploaded photos exist yet -->
      <div
        v-if="usingSeedFallback && !realLoading"
        class="px-4 py-2.5 rounded-2xl bg-[#FAFAFA] border border-black/[0.06] flex flex-wrap items-center justify-between gap-2 text-[12px]"
      >
        <span class="text-[#555555]">
          当前展示示例实穿图 · 连接你在 Chrome 已登录的小红书即可动态同步真实「对镜拍 / 黑丝高跟 / 短裙」美图
        </span>
        <button
          type="button"
          @click="
            syncInitialImport = false;
            syncModalOpen = true;
          "
          class="px-3 py-1 rounded-full bg-black text-white text-[11.5px] font-medium hover:bg-black/85 transition shrink-0"
        >
          立即同步小红书实拍 →
        </button>
      </div>

      <!-- Loading Skeleton -->
      <div v-if="realLoading && realPosts.length === 0" class="columns-2 sm:columns-3 lg:columns-4 gap-3.5">
        <div v-for="n in 8" :key="n" class="break-inside-avoid mb-4 space-y-2 animate-pulse">
          <div class="rounded-2xl bg-[#F5F5F5]" :style="{ aspectRatio: n % 2 === 0 ? '3/4' : '2/3' }" />
          <div class="h-3.5 bg-[#F2F2F2] rounded w-4/5" />
          <div class="h-3 bg-[#F2F2F2] rounded w-1/2" />
        </div>
      </div>

      <!-- True Xiaohongshu-Style Masonry Waterfall (ZERO stickers stamped onto cover images) -->
      <div v-else-if="realPosts.length > 0" class="columns-2 sm:columns-3 lg:columns-4 gap-3.5">
        <article
          v-for="post in realPosts"
          :key="post.id"
          @click="openPostDetail(post.id, false)"
          class="break-inside-avoid mb-5 group cursor-pointer"
        >
          <!-- Clean Pure Photo Frame: Natural Aspect Ratio, Zero Corner Badges at Rest -->
          <div
            class="relative w-full rounded-2xl overflow-hidden bg-[#F5F5F5] border border-black/[0.04]"
            :style="{ aspectRatio: cardAspectRatio(post) }"
          >
            <img
              v-if="!failedImgs[`p-${post.id}`]"
              :src="getThumbUrl(post.coverImageUrl, 480)"
              :alt="post.title"
              loading="lazy"
              decoding="async"
              @error="markFailed(`p-${post.id}`)"
              class="w-full h-full object-cover object-top transition-transform duration-500 group-hover:scale-[1.03]"
            />
            <div v-else class="w-full h-full flex items-center justify-center p-6">
              <GarmentVisual svg-type="tshirt" color-hex="#E5E5E5" class="w-20 h-20" />
            </div>
            <button
              type="button"
              @click.stop="openPostDetail(post.id, true)"
              class="opacity-0 group-hover:opacity-100 focus:opacity-100 absolute right-2.5 bottom-2.5 z-10 px-2.5 py-1 rounded-full bg-black/80 hover:bg-black text-white backdrop-blur-sm text-[11px] font-medium inline-flex items-center gap-1 transition"
              title="一键抠出上身单品"
            >
              <AppIcon name="scissors" :size="11" />
              抠图拆解
            </button>
          </div>

          <!-- Minimal 2-Part Editorial Caption Footer -->
          <div class="mt-2 px-0.5 space-y-1.5">
            <h3 class="text-[13px] font-medium text-black leading-snug line-clamp-2 group-hover:underline decoration-black/25 underline-offset-2">
              {{ post.title }}
            </h3>
            <div class="flex items-center justify-between gap-2 text-[11.5px] text-[#666666]">
              <div class="flex items-center gap-1.5 min-w-0">
                <div class="w-[18px] h-[18px] rounded-full overflow-hidden bg-[#EBEBEB] shrink-0 flex items-center justify-center text-[9.5px] font-semibold text-black">
                  <img
                    v-if="post.authorAvatar && !post.authorAvatar.startsWith('svg://')"
                    :src="post.authorAvatar"
                    :alt="post.authorName"
                    class="w-full h-full object-cover object-top"
                  />
                  <span v-else>{{ (post.authorName || '姐').slice(0, 1) }}</span>
                </div>
                <span class="truncate text-[#555555]">{{ post.authorName }}</span>
              </div>

              <button
                type="button"
                @click="togglePostLike(post, $event)"
                class="flex items-center gap-1 shrink-0 transition"
                :class="post.liked ? 'text-[#FF2442]' : 'text-[#666666] hover:text-black'"
              >
                <AppIcon name="heart" :size="13" :fill="post.liked ? '#FF2442' : 'none'" />
                <span class="font-mono text-[11px]">{{ post.likesCount }}</span>
              </button>
            </div>
          </div>
        </article>
      </div>

      <!-- Empty State -->
      <div v-else class="py-16 text-center space-y-2.5 bg-[#FAFAFA] rounded-3xl border border-black/[0.05]">
        <p class="text-[15px] font-medium text-black">暂无匹配的真人实拍穿搭</p>
        <p class="text-[12.5px] text-[#666666]">试试切换话题标签，或从你的小红书首页同步一批最新美图进来</p>
        <div class="pt-1 flex items-center justify-center gap-2.5">
          <button
            type="button"
            @click="clearDailyFilters"
            class="px-4 py-1.5 rounded-full border border-black/15 bg-white text-[12px] text-black hover:bg-[#F5F5F5]"
          >
            恢复全部推荐
          </button>
          <a
            :href="xhsMoreUrl"
            target="_blank"
            rel="noopener noreferrer"
            class="px-4 py-1.5 rounded-full bg-[#FF2442] text-white text-[12px] font-medium inline-flex items-center gap-1"
          >
            去小红书实时逛逛
            <AppIcon name="external-link" :size="12" />
          </a>
        </div>
      </div>

      <!-- Load More -->
      <div v-if="realPosts.length < totalReal" class="flex justify-center pt-1">
        <button
          type="button"
          @click="fetchRealFeed(true)"
          :disabled="loadingMore"
          class="px-5 py-2 rounded-full border border-black/15 bg-white hover:bg-[#F5F5F5] text-[12.5px] font-medium text-black transition disabled:opacity-50"
        >
          {{ loadingMore ? '加载中…' : `加载更多 (${realPosts.length}/${totalReal})` }}
        </button>
      </div>
    </div>

    <!-- ==================== TAB 2: 平铺灵感 (Strict Pure Flat-Lay Collages + Weather Formulas) ==================== -->
    <div v-else-if="activeTab === 'flatlay'" class="space-y-8">
      <!-- Part A: Pure Flat-Lay 4-Piece Collages -->
      <div class="space-y-3.5">
        <div class="flex items-baseline justify-between gap-2">
          <div>
            <h2 class="text-[15.5px] font-semibold text-black">单品平铺搭配参考</h2>
            <p class="text-[12px] text-[#666666] mt-0.5">只看干净单品配色与版型结构，点击任意卡片即可查看每件同款链接</p>
          </div>
          <span class="text-[11.5px] font-mono text-[#666666]">共 {{ flatlayPosts.length }} 套</span>
        </div>

        <div v-if="flatlayLoading && flatlayPosts.length === 0" class="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-4 gap-3.5">
          <div v-for="n in 4" :key="n" class="aspect-[3/4] rounded-2xl bg-[#F5F5F5] animate-pulse" />
        </div>

        <div v-else class="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-4 gap-x-3.5 gap-y-6">
          <article
            v-for="post in flatlayPosts"
            :key="post.id"
            @click="activePostId = post.id"
            class="group cursor-pointer flex flex-col"
          >
            <div class="w-full aspect-[3/4] rounded-2xl overflow-hidden bg-[#FAFAFA] border border-black/[0.06]">
              <CommunityFlatLayCover :cover-image-url="post.coverImageUrl" :worn-items="post.wornItems" />
            </div>
            <div class="mt-2 px-0.5 space-y-1">
              <h3 class="text-[13px] font-medium text-black leading-snug line-clamp-2 group-hover:underline decoration-black/25 underline-offset-2">
                {{ post.title }}
              </h3>
              <div class="flex items-center justify-between text-[11.5px] text-[#666666]">
                <span class="truncate">{{ post.authorName }}</span>
                <button
                  type="button"
                  @click="togglePostLike(post, $event)"
                  class="flex items-center gap-1 shrink-0 transition"
                  :class="post.liked ? 'text-[#FF2442]' : 'text-[#666666] hover:text-black'"
                >
                  <AppIcon name="heart" :size="13" :fill="post.liked ? '#FF2442' : 'none'" />
                  <span class="font-mono text-[11px]">{{ post.likesCount }}</span>
                </button>
              </div>
            </div>
          </article>
        </div>
      </div>

      <!-- Part B: Weather & Wardrobe Coverage Outfit Formulas -->
      <div class="space-y-3.5 pt-2 border-t border-black/[0.06]">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 class="text-[15.5px] font-semibold text-black">
              照穿不出错的穿搭公式 · 按「{{ activeCity }} <span class="font-mono">{{ activeTemp }}°C</span>」排序
            </h2>
            <p class="text-[12px] text-[#666666] mt-0.5">实时比对个人衣橱缺哪件，一键外站补齐或复刻上身</p>
          </div>
          <button
            type="button"
            @click="fetchFlatLayAndFormulas"
            class="px-3.5 py-1.5 rounded-full border border-black/[0.1] hover:bg-[#F5F5F5] text-[12px] text-black flex items-center gap-1 transition"
          >
            <AppIcon name="refresh" :size="13" />
            刷新匹配度
          </button>
        </div>

        <div v-if="formulasLoading && formulas.length === 0" class="grid grid-cols-1 md:grid-cols-2 gap-4">
          <div v-for="n in 4" :key="n" class="h-64 rounded-3xl bg-[#F5F5F5] animate-pulse" />
        </div>

        <div v-else class="grid grid-cols-1 md:grid-cols-2 gap-4">
          <div
            v-for="f in formulas"
            :key="f.id"
            class="rounded-3xl bg-white border border-black/[0.08] p-5 flex flex-col justify-between gap-4 hover:border-black/25 transition"
          >
            <div class="space-y-3">
              <div class="flex items-start justify-between gap-3">
                <div class="min-w-0">
                  <div class="flex items-center gap-1.5 flex-wrap mb-1">
                    <span class="px-2 py-0.5 rounded-full bg-[#F5F5F5] font-mono text-[10.5px] font-semibold text-black">
                      {{ f.tempLabel }}
                    </span>
                    <span class="px-2 py-0.5 rounded-full border border-black/10 text-[10.5px] text-[#666666]">
                      {{ f.sceneTag }}
                    </span>
                  </div>
                  <h3 class="text-[15px] font-semibold text-black leading-snug">{{ f.title }}</h3>
                  <p class="text-[12px] text-[#666666] mt-0.5">{{ f.subtitle }}</p>
                </div>

                <span
                  class="shrink-0 inline-flex items-center px-2.5 py-1 rounded-full text-[11px] font-mono font-semibold"
                  :class="f.ownedCount === f.totalCount ? 'bg-black text-white' : 'bg-[#F5F5F5] text-black border border-black/[0.06]'"
                >
                  已有 {{ f.ownedCount }}/{{ f.totalCount }} 件
                </span>
              </div>

              <p class="text-[12px] text-[#444444] bg-[#FAFAFA] rounded-xl px-3 py-2 border border-black/[0.04]">
                {{ f.bodyTip }}
              </p>

              <div class="space-y-2">
                <div
                  v-for="sl in f.slots"
                  :key="f.id + sl.slotLabel"
                  class="rounded-2xl border border-black/[0.06] p-2.5 bg-white space-y-2"
                >
                  <div class="flex items-center gap-2.5">
                    <div class="w-11 h-11 rounded-xl bg-[#F5F5F5] p-1 shrink-0 flex items-center justify-center overflow-hidden">
                      <GarmentVisual
                        :image-url="sl.matchedItem?.processedImageUrl"
                        :svg-type="sl.matchedItem?.svgType || sl.svgType"
                        :color-hex="sl.matchedItem?.colorHex || sl.colorHex"
                        :alt="sl.itemTitle"
                      />
                    </div>
                    <div class="min-w-0 flex-1">
                      <div class="flex items-center gap-1.5">
                        <span class="text-[10.5px] text-[#666666]">{{ sl.slotLabel }}</span>
                        <span
                          class="text-[10px] px-1.5 py-0.2 rounded-full font-medium"
                          :class="sl.owned ? 'bg-[#F0FDF4] text-[#15803D]' : 'bg-[#F5F5F5] text-[#666666]'"
                        >
                          {{ sl.owned ? '衣橱已有' : '缺这件' }}
                        </span>
                      </div>
                      <p class="text-[12.5px] font-medium text-black truncate">
                        {{ sl.owned && sl.matchedItem ? sl.matchedItem.name : sl.itemTitle }}
                      </p>
                    </div>
                    <button
                      v-if="!sl.owned"
                      type="button"
                      @click="
                        expandedFormulaSlot =
                          expandedFormulaSlot === `${f.id}:${sl.slotLabel}` ? null : `${f.id}:${sl.slotLabel}`
                      "
                      class="px-2.5 py-1 rounded-full border border-black/15 hover:bg-black hover:text-white text-[11px] text-black transition shrink-0"
                    >
                      {{ expandedFormulaSlot === `${f.id}:${sl.slotLabel}` ? '收起' : '找平替↗' }}
                    </button>
                  </div>

                  <div v-if="!sl.owned && expandedFormulaSlot === `${f.id}:${sl.slotLabel}`" class="pt-1.5 border-t border-black/[0.06]">
                    <ExternalShopLinks
                      :search-query="sl.searchQuery"
                      :links="sl.externalLinks"
                      :item-name="sl.itemTitle"
                      compact
                    />
                  </div>
                </div>
              </div>
            </div>

            <div class="flex items-center gap-2 pt-1">
              <button
                type="button"
                @click="generateFromFormula(f)"
                :disabled="generatingFormulaId === f.id"
                class="flex-1 py-2.5 rounded-full bg-black hover:bg-black/85 text-white text-[12.5px] font-medium flex items-center justify-center gap-1.5 transition disabled:opacity-55"
              >
                <AppIcon name="sparkles" :size="14" />
                {{ generatingFormulaId === f.id ? '生成搭配中…' : '用我的衣橱生成这套' }}
              </button>
              <a
                :href="f.xhsMoreUrl"
                target="_blank"
                rel="noopener noreferrer"
                class="px-3.5 py-2.5 rounded-full border border-black/10 hover:border-black/30 text-[12px] text-[#666666] hover:text-black transition shrink-0"
              >
                小红书示例↗
              </a>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- ==================== TAB 3: 品牌热榜 ==================== -->
    <div v-else class="space-y-5">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="inline-flex items-center rounded-full bg-[#F2F2F2] p-0.5 text-[12.5px]">
          <button
            @click="brandSubTab = 'brands'"
            class="px-4 py-1.5 rounded-full font-medium transition"
            :class="brandSubTab === 'brands' ? 'bg-black text-white shadow-sm' : 'text-[#666666] hover:text-black'"
          >
            国民日常品牌
          </button>
          <button
            @click="brandSubTab = 'top'"
            class="px-4 py-1.5 rounded-full font-medium transition"
            :class="brandSubTab === 'top' ? 'bg-black text-white shadow-sm' : 'text-[#666666] hover:text-black'"
          >
            实穿热度榜 TOP
          </button>
        </div>

        <div v-if="brandSubTab === 'top'" class="inline-flex items-center rounded-full bg-[#F2F2F2] p-0.5">
          <button
            @click="topGender = 'womens'"
            class="px-4 py-1.5 rounded-full text-[12.5px] font-medium transition"
            :class="topGender === 'womens' ? 'bg-black text-white shadow-sm' : 'text-black/70 hover:text-black'"
          >
            女装
          </button>
          <button
            @click="topGender = 'mens'"
            class="px-4 py-1.5 rounded-full text-[12.5px] font-medium transition"
            :class="topGender === 'mens' ? 'bg-black text-white shadow-sm' : 'text-black/70 hover:text-black'"
          >
            男装
          </button>
        </div>
      </div>

      <!-- Sub-view A: 国民日常品牌 -->
      <div v-if="brandSubTab === 'brands'" class="space-y-5">
        <div v-if="banners.length" class="grid grid-cols-1 sm:grid-cols-2 gap-3.5">
          <button
            v-for="bn in banners"
            :key="bn.id"
            @click="applyBannerFilter(bn)"
            :style="{ background: bn.bgStyle }"
            class="relative h-[160px] rounded-2xl overflow-hidden text-left p-5 flex items-center justify-between group transition hover:shadow-editorial"
          >
            <div class="z-10 max-w-[62%] flex flex-col justify-between h-full">
              <div>
                <div class="text-[10px] font-mono tracking-wider uppercase text-black/55">{{ bn.eyebrow }}</div>
                <div class="text-[20px] font-semibold tracking-tight text-black leading-tight mt-1">{{ bn.title }}</div>
                <p class="text-[11.5px] text-black/65 mt-1 line-clamp-2">{{ bn.subtitle }}</p>
              </div>
              <div>
                <span class="inline-flex items-center gap-1 px-3.5 py-1 rounded-full bg-black text-white text-[11px] font-medium">
                  {{ bn.ctaLabel }}
                  <AppIcon name="arrow-right" :size="12" />
                </span>
              </div>
            </div>
            <div class="w-[34%] h-[92%] rounded-xl overflow-hidden shadow-sm">
              <img :src="bn.imageUrl" :alt="bn.title" class="h-full w-full object-cover object-top group-hover:scale-105 transition duration-500" />
            </div>
          </button>
        </div>

        <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
          <div
            v-for="br in brands"
            :key="br.id"
            class="rounded-3xl bg-white border border-black/[0.08] hover:border-black/30 overflow-hidden transition group flex flex-col justify-between"
          >
            <div>
              <div @click="openBrandLooks(br)" class="h-52 bg-[#F8F8F8] overflow-hidden cursor-pointer relative">
                <img
                  :src="br.coverImageUrl"
                  :alt="br.name"
                  class="w-full h-full object-cover object-top group-hover:scale-105 transition duration-500"
                />
                <span class="absolute top-3 left-3 px-2.5 py-1 rounded-full bg-white/95 border border-black/[0.06] text-[11px] font-medium text-black">
                  {{ br.origin }}
                </span>
              </div>

              <div class="p-4 space-y-1.5">
                <div class="flex items-baseline justify-between gap-2">
                  <h3 class="text-[16px] font-semibold tracking-tight text-black">{{ br.name }}</h3>
                  <span class="text-[12px] text-[#666666]">{{ br.cnName }}</span>
                </div>
                <p class="text-[12.5px] text-[#666666] leading-relaxed">{{ br.tagline }}</p>
                <div class="font-mono text-[11.5px] text-black/70 pt-1">参考价位：{{ br.priceBand }}</div>
              </div>
            </div>

            <div class="px-4 pb-4 pt-2 flex items-center gap-2">
              <button
                @click="openBrandLooks(br)"
                class="flex-1 py-2 rounded-full bg-black hover:bg-[#262626] text-white text-[12px] font-medium transition"
              >
                看推荐造型
              </button>
              <a
                :href="br.taobaoFlagshipUrl"
                target="_blank"
                rel="noopener noreferrer"
                class="px-3 py-2 rounded-full bg-[#FFF3ED] hover:bg-[#FF5000] text-[#FF5000] hover:text-white text-[11.5px] font-medium transition"
              >
                淘宝↗
              </a>
              <a
                :href="br.jdFlagshipUrl"
                target="_blank"
                rel="noopener noreferrer"
                class="px-3 py-2 rounded-full bg-[#FEF0F0] hover:bg-[#E1251B] text-[#E1251B] hover:text-white text-[11.5px] font-medium transition"
              >
                京东↗
              </a>
            </div>
          </div>
        </div>
      </div>

      <!-- Sub-view B: 实穿热度榜 TOP -->
      <div v-else class="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-6 gap-x-3 gap-y-8">
        <div
          v-for="(look, idx) in inspoLooks"
          :key="look.id"
          @click="activeLook = look"
          class="group cursor-pointer flex flex-col items-center"
        >
          <div class="relative w-full aspect-[3/4] bg-[#F5F5F5] rounded-xl overflow-hidden">
            <span
              class="alta-rank-stroke absolute bottom-0 left-1 z-20 text-[52px] sm:text-[64px] leading-none pointer-events-none select-none drop-shadow-[0_1px_2px_rgba(255,255,255,0.9)]"
            >
              {{ look.rank || idx + 1 }}
            </span>
            <img
              v-if="!failedImgs[look.id]"
              :src="getThumbUrl(look.modelImageUrl, 480)"
              :alt="look.title"
              loading="lazy"
              decoding="async"
              @error="markFailed(look.id)"
              class="relative z-10 w-full h-full object-cover object-top transition-transform duration-500 group-hover:scale-[1.04]"
            />
            <div v-else class="w-full h-full flex items-center justify-center p-4">
              <GarmentVisual :svg-type="look.fallbackSvgType" color-hex="#E5E5E5" class="w-24 h-24" />
            </div>
          </div>

          <div class="mt-2 flex w-full flex-col px-0.5 leading-tight">
            <div class="flex w-full items-center justify-between gap-1">
              <p class="truncate text-[12px] font-medium text-black">{{ look.creatorName }}</p>
              <div class="flex items-center gap-0.5 text-black/45 shrink-0">
                <AppIcon name="eye" :size="12" />
                <span class="text-[11px] font-mono">{{ look.viewsText }}</span>
              </div>
            </div>
            <div class="flex items-center gap-0.5 text-black/55 mt-0.5">
              <AppIcon name="map-pin" :size="11" />
              <p class="truncate text-[10px]">{{ look.city }}</p>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- Community Post Detail Modal (Lazy Breakdown + External Links + Comments + Restyle) -->
    <CommunityPostModal
      :post-id="activePostId"
      :auto-cutout="activePostAutoCutout"
      @close="closePostDetail"
      @liked-updated="syncLikedFromModal"
      @deleted="handlePostDeleted"
      @open-post="(id) => openPostDetail(id, false)"
    />

    <!-- Dynamic Xiaohongshu Sync Modal -->
    <CommunitySyncModal
      :open="syncModalOpen"
      :sync-status="syncStatus"
      :initial-import-mode="syncInitialImport"
      @close="syncModalOpen = false"
      @synced="handleSyncedRefresh"
      @cleared="handleSyncedRefresh"
      @open-create="createModalOpen = true"
    />

    <!-- Share / Create Post Modal -->
    <CreateCommunityPostModal
      :open="createModalOpen"
      @close="createModalOpen = false"
      @created="handlePostCreated"
    />

    <!-- Original Editorial Look & Piece Modals for Tab 3 TOP Ranking -->
    <InspoLookModal
      :look="activeLook"
      :auto-cutout="activeLookAutoCutout"
      @close="
        activeLook = null;
        activeLookAutoCutout = false;
      "
      @toggle-like="handleToggleInspoLike"
      @select-piece="(p) => (activePiece = p)"
    />

    <InspoPieceModal
      :piece="activePiece"
      :creator-name="activeLook?.creatorName || '达人'"
      @back="activePiece = null"
      @close="
        activePiece = null;
        activeLook = null;
      "
    />
  </section>
</template>
