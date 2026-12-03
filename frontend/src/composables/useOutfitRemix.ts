import { ref } from 'vue';
import { useRouter } from 'vue-router';
import { visionApi } from '@/api/modules';
import { useLookbookStore } from '@/stores/lookbook';
import { useToastStore } from '@/stores/toast';
import type { OutfitPlanVo, RemixItemInput } from '@/types';

export interface RemixDraftCandidate {
  existingWardrobeItemId?: number;
  name: string;
  category: string;
  subCategory?: string;
  color?: string;
  colorHex?: string;
  seasons?: string[];
  styleTags?: string[];
  material?: string;
  svgType?: string;
  cropFile?: File | null;
  cutoutFile?: File | null;
  processedImageUrl?: string | null;
  originalImageUrl?: string | null;
  searchKeywords?: string;
  remark?: string;
}

export interface SendRemixOptions {
  themeTitle?: string;
  sceneTag?: string;
  sourceLabel?: string;
  sourceImageUrl?: string | null;
  aiReasoning?: string;
  candidates: RemixDraftCandidate[];
  targetMode?: 'collage' | 'tryon';
  fromPostId?: number;
  onBeforeNavigate?: () => void;
}

function isReusableServerImageUrl(url?: string | null): boolean {
  if (!url) return false;
  const trimmed = url.trim();
  return trimmed.startsWith('/uploads/user_') || trimmed.startsWith('/alta/');
}

/**
 * Generalized Remix pipeline shared across:
 * 1) Community / Inspo look modals
 * 2) Street-snap inspiration breakdown (/scan?mode=inspiration)
 * 3) Multi-item cutout studio (/scan?mode=item)
 * Uploads transparent cutout files to /api/vision/store-item-image (never persisting data: URLs),
 * creates a non-polluting remix_draft OutfitPlan via POST /api/outfit/remix, and opens /lookbook.
 */
export function useOutfitRemix() {
  const router = useRouter();
  const lookbookStore = useLookbookStore();
  const toast = useToastStore();
  const remixing = ref(false);

  async function sendToLookbookRemix(options: SendRemixOptions): Promise<OutfitPlanVo | null> {
    if (remixing.value) return null;
    const rawList = (options.candidates || []).slice(0, 8);
    if (!rawList.length) {
      toast.show('未检测到可用于 Remix 试穿的单品');
      return null;
    }

    remixing.value = true;
    try {
      const items: RemixItemInput[] = [];
      for (const cand of rawList) {
        if (cand.existingWardrobeItemId && cand.existingWardrobeItemId > 0) {
          items.push({ existingWardrobeItemId: cand.existingWardrobeItemId });
          continue;
        }

        let processedImageUrl: string | undefined;
        let originalImageUrl: string | undefined;

        if (isReusableServerImageUrl(cand.processedImageUrl)) {
          processedImageUrl = cand.processedImageUrl!.trim();
          if (isReusableServerImageUrl(cand.originalImageUrl)) {
            originalImageUrl = cand.originalImageUrl!.trim();
          }
        } else if (cand.cutoutFile || cand.cropFile) {
          const primaryFile = cand.cropFile || cand.cutoutFile!;
          const fd = new FormData();
          fd.append('file', primaryFile);
          if (cand.cutoutFile) {
            fd.append('cutoutFile', cand.cutoutFile);
          }
          try {
            const stored = await visionApi.storeItemImage(fd);
            processedImageUrl = stored.processedImageUrl;
            originalImageUrl = stored.originalImageUrl;
          } catch {
            // Fall back to category studio cutout if upload fails
          }
        }

        items.push({
          name: cand.name,
          category: cand.category || 'top',
          subCategory: cand.subCategory,
          color: cand.color || '米白',
          colorHex: cand.colorHex || '#EFECE6',
          seasons: cand.seasons && cand.seasons.length > 0 ? cand.seasons : ['春', '秋'],
          styleTags: cand.styleTags && cand.styleTags.length > 0 ? cand.styleTags : ['灵感 Remix'],
          material: cand.material,
          svgType: cand.svgType,
          processedImageUrl,
          originalImageUrl,
          searchKeywords: cand.searchKeywords,
          remark: cand.remark,
        });
      }

      if (!items.length) {
        toast.show('未能整理出有效的 Remix 单品');
        return null;
      }

      const safeSourceImg =
        options.sourceImageUrl && !options.sourceImageUrl.startsWith('data:')
          ? options.sourceImageUrl
          : undefined;

      const plan = await lookbookStore.createRemixPlan({
        themeTitle: options.themeTitle || '灵感 Remix · 抠图试穿',
        sceneTag: options.sceneTag || '灵感 Remix 试穿',
        sourceLabel: options.sourceLabel || '抠图进画板试穿',
        sourceImageUrl: safeSourceImg,
        aiReasoning: options.aiReasoning,
        items,
      });

      options.onBeforeNavigate?.();
      const targetMode = options.targetMode || 'collage';
      const query: Record<string, string> = { mode: targetMode, planId: String(plan.id) };
      if (options.fromPostId) {
        query.fromPostId = String(options.fromPostId);
      }
      await router.push({
        path: '/lookbook',
        query,
      });
      toast.show(`已将 ${plan.slots.length} 件抠图单品送入画板（灵感草稿不污染正式衣橱，可直接自由拼贴或 AI 试穿）`);
      return plan;
    } catch (e: any) {
      toast.show(e?.message || '送入画板 Remix 失败，请重试');
      return null;
    } finally {
      remixing.value = false;
    }
  }

  return {
    remixing,
    sendToLookbookRemix,
  };
}
