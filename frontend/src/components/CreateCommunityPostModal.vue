<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { communityApi } from '@/api/modules';
import { useLookbookStore } from '@/stores/lookbook';
import { useWardrobeStore } from '@/stores/wardrobe';
import { useToastStore } from '@/stores/toast';
import type { CommunityPostDetail, CommunityWornItem, OutfitPlanVo } from '@/types';
import AppIcon from './AppIcon.vue';

const props = defineProps<{
  open: boolean;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'created', post: CommunityPostDetail): void;
}>();

const lookbookStore = useLookbookStore();
const wardrobeStore = useWardrobeStore();
const toast = useToastStore();

const sourceTab = ref<'upload' | 'plan' | 'history'>('upload');
const fileInputRef = ref<HTMLInputElement | null>(null);
const selectedFile = ref<File | null>(null);
const previewUrl = ref('');
const selectedPlanId = ref<number | null>(null);
const selectedHistoryUrl = ref<string>('');
const publishing = ref(false);

const SCENE_OPTIONS = ['日常通勤', '周末', '约会', '校园', '旅行'];
const BODY_SHAPES = ['梨形曲线', 'H型直筒', '沙漏型', '苹果型', '倒三角'];
const QUICK_TAGS = ['温柔纯欲', '裙装穿搭', '过膝袜显腿长', '高跟约会', '早八通勤', '小个子显高', '梨形遮胯'];

const form = reactive({
  title: '',
  caption: '',
  heightCm: 162,
  weightKg: '' as string | number,
  bodyShape: '梨形曲线',
  colorSeason: '中性百搭',
  city: '武汉',
  weatherTemp: 20,
  sceneTag: '周末',
  budgetTotal: '' as string | number,
  hashtags: ['日常分享'] as string[],
});

watch(
  () => props.open,
  async (val) => {
    if (!val) return;
    const pref = wardrobeStore.preference;
    const weather = wardrobeStore.activeWeather;
    form.heightCm = pref?.heightCm || 162;
    form.bodyShape = pref?.bodyShape || '梨形曲线';
    form.colorSeason = pref?.colorSeason || '中性百搭';
    form.city = pref?.defaultCity || weather?.city || '武汉';
    form.weatherTemp = Number(weather?.temp ?? 20);
    selectedFile.value = null;
    previewUrl.value = '';
    selectedPlanId.value = null;
    selectedHistoryUrl.value = '';
    if (lookbookStore.favorites.length === 0 || lookbookStore.history.length === 0) {
      await lookbookStore.bootstrap().catch(() => {});
    }
  }
);

const historyWithPhotos = computed(() =>
  lookbookStore.history.filter((h) => h.ootdPhotoUrl && !h.ootdPhotoUrl.startsWith('data:'))
);

const candidatePlans = computed<OutfitPlanVo[]>(() => {
  const list: OutfitPlanVo[] = [];
  const seen = new Set<number>();
  for (const p of [
    ...(lookbookStore.currentPlan ? [lookbookStore.currentPlan] : []),
    ...lookbookStore.candidateQueue,
    ...lookbookStore.favorites,
  ]) {
    if (p && !seen.has(p.id)) {
      seen.add(p.id);
      list.push(p);
    }
  }
  return list.slice(0, 8);
});

function handleFileSelect(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  selectedFile.value = file;
  previewUrl.value = URL.createObjectURL(file);
  input.value = '';
}

function selectPlan(plan: OutfitPlanVo) {
  selectedPlanId.value = plan.id;
  if (!form.title.trim()) {
    form.title = `${form.heightCm}cm ${form.bodyShape}｜${plan.themeTitle}`;
  }
  if (!form.caption.trim() && plan.aiReasoning) {
    form.caption = plan.aiReasoning;
  }
}

function toggleTag(tag: string) {
  const idx = form.hashtags.indexOf(tag);
  if (idx > -1) form.hashtags.splice(idx, 1);
  else if (form.hashtags.length < 5) form.hashtags.push(tag);
}

async function submitPost() {
  if (publishing.value) return;
  if (!form.title.trim()) {
    toast.show('请先写一句吸引同身材姐妹的标题');
    return;
  }

  let coverImageUrl: string | undefined;
  let sourceType = 'ootd_photo';
  let wornItems: CommunityWornItem[] | undefined;

  if (sourceTab.value === 'upload') {
    if (!selectedFile.value) {
      toast.show('请先选择一张本地实拍照片');
      return;
    }
  } else if (sourceTab.value === 'plan') {
    if (!selectedPlanId.value) {
      toast.show('请先选择一个搭配方案');
      return;
    }
    const plan = candidatePlans.value.find((p) => p.id === selectedPlanId.value);
    if (plan) {
      coverImageUrl = plan.tryOnImageUrl || plan.slots[0]?.item.processedImageUrl || '/alta/pieces/cream-blazer.webp';
      sourceType = plan.tryOnImageUrl ? 'tryon' : 'flatlay';
      wornItems = plan.slots.map((s) => ({
        id: `plan-slot-${s.item.id}`,
        slotLabel: s.slotLabel,
        category: s.item.category,
        name: s.item.name,
        color: s.item.color,
        colorHex: s.item.colorHex,
        size: '均码',
        price: s.item.price ?? undefined,
        brand: '我的衣橱',
        imageUrl: s.item.processedImageUrl,
        svgType: s.item.svgType,
      }));
    }
  } else if (sourceTab.value === 'history') {
    if (!selectedHistoryUrl.value) {
      toast.show('请先选择一条带实拍图的日历 OOTD 记录');
      return;
    }
    coverImageUrl = selectedHistoryUrl.value;
    sourceType = 'ootd_photo';
  }

  publishing.value = true;
  try {
    const payload = {
      title: form.title.trim(),
      caption: form.caption.trim(),
      sourceType,
      coverImageUrl,
      planId: sourceTab.value === 'plan' ? selectedPlanId.value ?? undefined : undefined,
      gender: 'womens',
      heightCm: Number(form.heightCm) || 162,
      weightKg: form.weightKg ? Number(form.weightKg) : undefined,
      bodyShape: form.bodyShape,
      colorSeason: form.colorSeason,
      city: form.city,
      weatherTemp: Number(form.weatherTemp) || 20,
      sceneTag: form.sceneTag,
      budgetTotal: form.budgetTotal ? Number(form.budgetTotal) : undefined,
      hashtags: form.hashtags.length ? form.hashtags : ['日常穿搭'],
      wornItems,
    };

    const created =
      sourceTab.value === 'upload'
        ? await communityApi.createMultipart(selectedFile.value, payload)
        : await communityApi.createFromSource(payload);

    toast.show('发布成功！已同步到日常广场');
    emit('created', created);
    emit('close');
  } catch (e: any) {
    toast.show(e?.message || '发布失败，请检查表单内容');
  } finally {
    publishing.value = false;
  }
}
</script>

<template>
  <transition name="modal-fade">
    <div
      v-if="open"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/40 backdrop-blur-[3px] p-3 sm:p-5"
      @click.self="emit('close')"
    >
      <div class="modal-sheet bg-white rounded-3xl border border-black/10 shadow-float w-full max-w-2xl max-h-[90vh] flex flex-col overflow-hidden">
        <!-- Header -->
        <div class="h-14 px-5 border-b border-black/[0.06] flex items-center justify-between shrink-0">
          <div>
            <h3 class="text-[15.5px] font-semibold text-black">分享我的日常穿搭</h3>
          </div>
          <button
            @click="emit('close')"
            class="w-8 h-8 rounded-full bg-[#F5F5F5] hover:bg-[#EBEBEB] flex items-center justify-center text-black transition"
          >
            <AppIcon name="x" :size="15" />
          </button>
        </div>

        <!-- Body -->
        <div class="flex-1 overflow-y-auto p-5 space-y-5">
          <!-- Source Tabs -->
          <div class="flex p-1 rounded-full bg-[#F2F2F2] text-[12px]">
            <button
              type="button"
              @click="sourceTab = 'upload'"
              class="flex-1 py-1.5 rounded-full font-medium transition"
              :class="sourceTab === 'upload' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
            >
              上传实拍照片
            </button>
            <button
              type="button"
              @click="sourceTab = 'plan'"
              class="flex-1 py-1.5 rounded-full font-medium transition"
              :class="sourceTab === 'plan' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
            >
              从我的搭配方案选
            </button>
            <button
              type="button"
              @click="sourceTab = 'history'"
              class="flex-1 py-1.5 rounded-full font-medium transition"
              :class="sourceTab === 'history' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
            >
              从日历实拍选
            </button>
          </div>

          <!-- Source Panel 1: Upload Photo -->
          <div v-if="sourceTab === 'upload'">
            <input ref="fileInputRef" type="file" accept="image/*" class="hidden" @change="handleFileSelect" />
            <div
              @click="fileInputRef?.click()"
              class="rounded-2xl border-2 border-dashed border-black/15 hover:border-black/40 bg-[#FAFAFA] p-4 flex flex-col items-center justify-center cursor-pointer transition min-h-[170px]"
            >
              <img
                v-if="previewUrl"
                :src="previewUrl"
                alt="穿搭预览"
                class="max-h-56 rounded-xl object-contain"
              />
              <div v-else class="text-center space-y-1.5">
                <div class="w-10 h-10 rounded-full bg-black text-white mx-auto flex items-center justify-center">
                  <AppIcon name="upload" :size="17" />
                </div>
                <p class="text-[13px] font-medium text-black">点击上传对镜拍 / 街拍 / 平铺图</p>
                <p class="text-[11.5px] text-[#666666]">支持 JPG / PNG / WEBP，已启用 Magic-Byte 安全校验</p>
              </div>
            </div>
          </div>

          <!-- Source Panel 2: Existing Outfit Plan -->
          <div v-else-if="sourceTab === 'plan'" class="space-y-2">
            <div v-if="candidatePlans.length" class="grid grid-cols-2 sm:grid-cols-4 gap-2.5">
              <button
                v-for="plan in candidatePlans"
                :key="plan.id"
                type="button"
                @click="selectPlan(plan)"
                class="rounded-2xl border p-2 text-left transition"
                :class="selectedPlanId === plan.id ? 'border-black bg-[#FAFAFA] ring-1 ring-black' : 'border-black/[0.08] hover:border-black/30'"
              >
                <div class="aspect-[3/4] rounded-xl overflow-hidden bg-[#F5F5F5] flex items-center justify-center">
                  <img
                    :src="plan.tryOnImageUrl || plan.slots[0]?.item.processedImageUrl || '/alta/pieces/cream-blazer.webp'"
                    :alt="plan.themeTitle"
                    class="w-full h-full object-cover object-top"
                  />
                </div>
                <p class="text-[11.5px] font-medium text-black truncate mt-1.5">{{ plan.themeTitle }}</p>
              </button>
            </div>
            <p v-else class="text-[12.5px] text-[#666666] py-6 text-center bg-[#FAFAFA] rounded-2xl">
              你还没有保存搭配方案，可以先去「搭配画板」生成一套～
            </p>
          </div>

          <!-- Source Panel 3: Calendar OOTD -->
          <div v-else class="space-y-2">
            <div v-if="historyWithPhotos.length" class="grid grid-cols-3 sm:grid-cols-4 gap-2.5">
              <button
                v-for="h in historyWithPhotos"
                :key="h.id"
                type="button"
                @click="selectedHistoryUrl = h.ootdPhotoUrl || ''"
                class="rounded-2xl border p-2 text-left transition"
                :class="selectedHistoryUrl === h.ootdPhotoUrl ? 'border-black bg-[#FAFAFA] ring-1 ring-black' : 'border-black/[0.08] hover:border-black/30'"
              >
                <div class="aspect-[3/4] rounded-xl overflow-hidden bg-[#F5F5F5]">
                  <img :src="h.ootdPhotoUrl || ''" :alt="h.themeTitle" class="w-full h-full object-cover" />
                </div>
                <p class="text-[11px] font-mono text-[#666666] mt-1">{{ h.wearDate }}</p>
              </button>
            </div>
            <p v-else class="text-[12.5px] text-[#666666] py-6 text-center bg-[#FAFAFA] rounded-2xl">
              日历里暂无带实拍照片的记录，可直接上传本地照片分享～
            </p>
          </div>

          <!-- Form Inputs -->
          <div class="space-y-3.5">
            <div>
              <label class="block text-[12px] font-medium text-black mb-1">一句话真实标题 *</label>
              <input
                v-model="form.title"
                type="text"
                maxlength="100"
                placeholder="如：160cm 梨形周末穿去咖啡店｜百褶裙配过膝黑丝巨显腿长"
                class="w-full px-3.5 py-2 rounded-xl bg-[#FAFAFA] border border-black/[0.08] focus:bg-white focus:border-black outline-none text-[13px] text-black"
              />
            </div>

            <div>
              <label class="block text-[12px] font-medium text-black mb-1">上身尺码与版型心得</label>
              <textarea
                v-model="form.caption"
                rows="3"
                placeholder="聊聊这身尺码偏大还是正好、显不显胖、穿一天舒不舒服…"
                class="w-full px-3.5 py-2 rounded-xl bg-[#FAFAFA] border border-black/[0.08] focus:bg-white focus:border-black outline-none text-[13px] text-black resize-none"
              />
            </div>

            <div class="grid grid-cols-2 sm:grid-cols-4 gap-2.5">
              <div>
                <label class="block text-[11.5px] text-[#666666] mb-1">身高 (cm)</label>
                <input
                  v-model.number="form.heightCm"
                  type="number"
                  min="135"
                  max="205"
                  class="w-full px-3 py-1.5 rounded-xl bg-[#FAFAFA] border border-black/[0.08] font-mono text-[12.5px] text-black outline-none focus:border-black"
                />
              </div>
              <div>
                <label class="block text-[11.5px] text-[#666666] mb-1">体重 kg（选填）</label>
                <input
                  v-model="form.weightKg"
                  type="number"
                  min="30"
                  max="150"
                  placeholder="如 49"
                  class="w-full px-3 py-1.5 rounded-xl bg-[#FAFAFA] border border-black/[0.08] font-mono text-[12.5px] text-black outline-none focus:border-black"
                />
              </div>
              <div>
                <label class="block text-[11.5px] text-[#666666] mb-1">体型</label>
                <select
                  v-model="form.bodyShape"
                  class="w-full px-2.5 py-1.5 rounded-xl bg-[#FAFAFA] border border-black/[0.08] text-[12.5px] text-black outline-none focus:border-black"
                >
                  <option v-for="b in BODY_SHAPES" :key="b" :value="b">{{ b }}</option>
                </select>
              </div>
              <div>
                <label class="block text-[11.5px] text-[#666666] mb-1">场景</label>
                <select
                  v-model="form.sceneTag"
                  class="w-full px-2.5 py-1.5 rounded-xl bg-[#FAFAFA] border border-black/[0.08] text-[12.5px] text-black outline-none focus:border-black"
                >
                  <option v-for="s in SCENE_OPTIONS" :key="s" :value="s">{{ s }}</option>
                </select>
              </div>
            </div>

            <div>
              <span class="block text-[11.5px] text-[#666666] mb-1.5">选择话题标签（最多 5 个）</span>
              <div class="flex flex-wrap gap-1.5">
                <button
                  v-for="t in QUICK_TAGS"
                  :key="t"
                  type="button"
                  @click="toggleTag(t)"
                  class="px-2.5 py-1 rounded-full text-[11.5px] border transition"
                  :class="form.hashtags.includes(t) ? 'bg-black text-white border-black' : 'bg-white text-[#666666] border-black/10 hover:border-black/30'"
                >
                  #{{ t }}
                </button>
              </div>
            </div>
          </div>
        </div>

        <!-- Footer -->
        <div class="px-5 py-3.5 border-t border-black/[0.06] flex items-center justify-end gap-2.5 shrink-0 bg-white">
          <button
            type="button"
            @click="emit('close')"
            class="px-4 py-2 rounded-full border border-black/15 text-[13px] text-[#666666] hover:text-black"
          >
            取消
          </button>
          <button
            type="button"
            @click="submitPost"
            :disabled="publishing"
            class="px-6 py-2 rounded-full bg-black hover:bg-black/85 text-white text-[13px] font-medium transition disabled:opacity-55"
          >
            {{ publishing ? '发布中…' : '发布到日常广场' }}
          </button>
        </div>
      </div>
    </div>
  </transition>
</template>
