<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { communityApi } from '@/api/modules';
import { TOKEN_KEY } from '@/api/http';
import { useAuthStore } from '@/stores/auth';
import { useToastStore } from '@/stores/toast';
import { copyToClipboard } from '@/utils/clipboard';
import type { CommunityBatchIngestResult, CommunitySyncStatus } from '@/types';
import AppIcon from './AppIcon.vue';

const props = defineProps<{
  open: boolean;
  syncStatus: CommunitySyncStatus | null;
  initialImportMode?: boolean;
}>();

const emit = defineEmits<{
  (e: 'close'): void;
  (e: 'synced', result?: CommunityBatchIngestResult): void;
  (e: 'open-create'): void;
  (e: 'cleared'): void;
}>();

const authStore = useAuthStore();
const toast = useToastStore();

const mode = ref<'bookmark' | 'worker' | 'json'>('bookmark');
const batchTag = ref('对镜拍');
const jsonText = ref('');
const importing = ref(false);
const clearing = ref(false);
const showManualCreds = ref(false);

const activeToken = computed(() => {
  if (authStore.token) return authStore.token;
  if (typeof window === 'undefined') return '';
  try {
    return window.localStorage.getItem(TOKEN_KEY) || window.sessionStorage.getItem(TOKEN_KEY) || '';
  } catch {
    return '';
  }
});

watch(
  () => props.open,
  async (val) => {
    if (!val) {
      showManualCreds.value = false;
      return;
    }
    if (props.initialImportMode) {
      mode.value = 'json';
      if (typeof window !== 'undefined' && window.isSecureContext && navigator.clipboard?.readText) {
        try {
          const clip = await navigator.clipboard.readText();
          if (clip && clip.trim().startsWith('[')) {
            jsonText.value = clip.trim();
          }
        } catch {
          // User can paste manually if clipboard permission is not granted
        }
      }
    } else {
      mode.value = 'bookmark';
    }
  }
);

const apiBaseUrl = computed(() => {
  if (typeof window === 'undefined') return 'http://localhost:8080';
  if (window.location.port === '5173') return window.location.origin;
  return window.location.origin;
});

const backendDirectUrl = computed(() => {
  if (typeof window === 'undefined') return 'http://localhost:8080';
  if (window.location.hostname === 'localhost' && window.location.port === '5173') {
    return 'http://localhost:8080';
  }
  return window.location.origin;
});

const bookmarkletHref = computed(() => {
  const token = activeToken.value;
  const origin = typeof window !== 'undefined' ? window.location.origin : 'http://localhost:5173';
  const apiUrl = `${origin}/api/community/ingest`;
  const script = `(function(){
    var cards = Array.from(document.querySelectorAll('section.note-item,.note-item,[class*="note-item"]'));
    var items = [];
    for(var i=0;i<cards.length;i++){
      var el = cards[i];
      var img = el.querySelector('a.cover img,img');
      if(!img) continue;
      var src = img.getAttribute('src') || img.currentSrc || '';
      if(src.indexOf('https://') !== 0) continue;
      var t = el.querySelector('.title span,.title,a.title,.footer .title');
      var a = el.querySelector('.author .name,.author-wrapper .name,.name');
      var av = el.querySelector('.author img,img.author-avatar');
      var lk = el.querySelector('.like-wrapper .count,.count');
      var ln = el.querySelector('a.cover,a[href*="/explore/"],a[href*="/discovery/item/"]');
      var href = ln ? (ln.getAttribute('href') || '') : '';
      var m = href.match(/\\/(?:explore|discovery\\/item)\\/([a-zA-Z0-9]{12,40})/);
      var ltxt = lk ? (lk.textContent || '').trim() : '0';
      var likes = ltxt.indexOf('万')>-1 ? Math.round(parseFloat(ltxt)*10000) : (parseInt(ltxt,10)||0);
      items.push({
        externalNoteId: m ? m[1] : '',
        sourcePlatform: 'xhs',
        sourceUrl: href ? new URL(href, location.origin).href : location.href,
        title: (t && t.textContent ? t.textContent.trim() : '') || '小红书日常穿搭分享',
        authorName: (a && a.textContent ? a.textContent.trim() : '') || '小红书博主',
        authorAvatarUrl: av ? (av.getAttribute('src') || '') : '',
        coverImageUrl: src,
        imageWidth: img.naturalWidth || 640,
        imageHeight: img.naturalHeight || 853,
        likesCount: likes
      });
      if(items.length >= 25) break;
    }
    if(!items.length){ alert('当前页面未检测到穿搭卡片，请往下多滑几屏再点击书签！'); return; }
    fetch(${JSON.stringify(apiUrl)}, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + ${JSON.stringify(token)} },
      body: JSON.stringify({ sourcePlatform: 'xhs', items: items })
    }).then(function(r){ return r.json(); }).then(function(d){
      if(d && d.code === 200){
        alert('已同步到 ALTA：新增 ' + (d.data.inserted||0) + ' 条，更新 ' + (d.data.updated||0) + ' 条！');
      } else { throw new Error((d && d.message) || '同步受限'); }
    }).catch(function(){
      var payload = JSON.stringify(items);
      if(navigator.clipboard && navigator.clipboard.writeText){
        navigator.clipboard.writeText(payload).catch(function(){});
      }
      window.open(${JSON.stringify(origin + '/inspo?syncImport=1')}, '_blank');
    });
  })();`;
  return `javascript:${encodeURIComponent(script.replace(/\s+/g, ' '))}`;
});

async function copyText(text: string, label: string) {
  if (!text) {
    toast.show(`当前没有可用的${label}，请先登录`);
    return;
  }
  const ok = await copyToClipboard(text);
  if (ok) {
    toast.show(`已复制${label}`);
  } else {
    showManualCreds.value = true;
    toast.show(`浏览器限制自动剪贴板，请在下方明文框点击全选并 Ctrl+C 复制${label}`);
  }
}

function selectInputText(event: Event) {
  const input = event.target as HTMLInputElement | null;
  input?.select();
}

async function submitJsonImport() {
  const raw = jsonText.value.trim();
  if (!raw) {
    toast.show('请先粘贴小红书卡片 JSON 数据');
    return;
  }
  let parsed: any;
  try {
    parsed = JSON.parse(raw);
  } catch {
    toast.show('JSON 格式不正确，请检查是否完整粘贴');
    return;
  }
  const items = Array.isArray(parsed) ? parsed : Array.isArray(parsed?.items) ? parsed.items : null;
  if (!items || !items.length) {
    toast.show('未在 JSON 中找到穿搭条目的数组');
    return;
  }
  importing.value = true;
  try {
    const res = await communityApi.ingest({
      sourcePlatform: 'xhs',
      batchTag: batchTag.value.trim() || undefined,
      items: items.slice(0, 50),
    });
    toast.show(`同步成功：新增 ${res.inserted} 条，更新 ${res.updated} 条`);
    jsonText.value = '';
    emit('synced', res);
    emit('close');
  } catch (e: any) {
    toast.show(e?.message || '同步入库失败');
  } finally {
    importing.value = false;
  }
}

async function handleClearSynced() {
  if (clearing.value) return;
  clearing.value = true;
  try {
    const res = await communityApi.clearSynced();
    toast.show(`已清理 ${res.removed || 0} 条同步缓存`);
    emit('cleared');
    emit('close');
  } catch (e: any) {
    toast.show(e?.message || '清理失败');
  } finally {
    clearing.value = false;
  }
}
</script>

<template>
  <transition name="modal-fade">
    <div
      v-if="open"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/40 backdrop-blur-[3px] p-4"
      @click.self="emit('close')"
    >
      <div class="w-full max-w-[600px] bg-white rounded-[28px] shadow-float overflow-hidden flex flex-col max-h-[88vh]">
        <!-- Top Header -->
        <div class="px-6 py-4 border-b border-black/[0.06] flex items-center justify-between">
          <div>
            <h2 class="text-[16px] font-semibold text-black">同步小红书真人穿搭</h2>
            <p class="text-[12px] text-[#666666] mt-0.5">
              已同步 <span class="font-mono text-black">{{ syncStatus?.syncedCount || 0 }}</span> 条真人实拍 · 自动转存本地不裂图
            </p>
          </div>
          <button
            type="button"
            @click="emit('close')"
            class="w-8 h-8 rounded-full bg-[#F5F5F5] hover:bg-[#EBEBEB] flex items-center justify-center text-black transition"
          >
            <AppIcon name="x" :size="16" />
          </button>
        </div>

        <!-- Mode Switcher -->
        <div class="px-6 pt-4">
          <div class="inline-flex p-1 rounded-full bg-[#F2F2F2] text-[12.5px] w-full sm:w-auto">
            <button
              type="button"
              @click="mode = 'bookmark'"
              class="flex-1 sm:flex-initial px-4 py-1.5 rounded-full font-medium transition"
              :class="mode === 'bookmark' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
            >
              插件 / 书签一键同步
            </button>
            <button
              type="button"
              @click="mode = 'worker'"
              class="flex-1 sm:flex-initial px-4 py-1.5 rounded-full font-medium transition"
              :class="mode === 'worker' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
            >
              定时自动同步
            </button>
            <button
              type="button"
              @click="mode = 'json'"
              class="flex-1 sm:flex-initial px-4 py-1.5 rounded-full font-medium transition"
              :class="mode === 'json' ? 'bg-black text-white' : 'text-[#666666] hover:text-black'"
            >
              粘贴 JSON 导入
            </button>
          </div>
        </div>

        <!-- Body -->
        <div class="p-6 space-y-5 overflow-y-auto text-[13px] text-[#333333]">
          <!-- Tab 1: Chrome Extension + Bookmarklet -->
          <div v-if="mode === 'bookmark'" class="space-y-4">
            <div class="rounded-2xl bg-[#FAFAFA] border border-black/[0.06] p-4 space-y-2.5">
              <div class="flex items-center justify-between gap-2">
                <span class="font-semibold text-black">方式 A：Chrome 扩展一键同步（最稳 · 绕过外站 CSP）</span>
                <span class="text-[11px] font-mono px-2 py-0.5 rounded-full bg-white border border-black/[0.08]">推荐</span>
              </div>
              <ol class="text-[12px] text-[#555555] space-y-1 list-decimal list-inside leading-relaxed">
                <li>打开 <code class="px-1.5 py-0.5 rounded bg-white border border-black/[0.08] font-mono text-[11px]">chrome://extensions/</code> 开启「开发者模式」，加载目录 <code class="px-1.5 py-0.5 rounded bg-white border border-black/[0.08] font-mono text-[11px]">tools/alta-xhs-extension</code>。</li>
                <li>复制下方后端地址与当前登录 Token 填入扩展弹窗。</li>
                <li>打开小红书（或 Rednote）搜「对镜拍 / 黑丝高跟 / 纯欲短裙」，点扩展图标即可同步整页实拍！</li>
              </ol>
              <div class="flex flex-wrap gap-2 pt-1">
                <button
                  type="button"
                  @click="copyText(backendDirectUrl, '后端地址')"
                  class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-white border border-black/15 hover:border-black text-[12px] text-black transition"
                >
                  <AppIcon name="copy" :size="12" />
                  复制地址 ({{ backendDirectUrl }})
                </button>
                <button
                  type="button"
                  @click="copyText(activeToken, '登录 Token')"
                  class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-black text-white text-[12px] font-medium hover:bg-black/85 transition"
                >
                  <AppIcon name="copy" :size="12" />
                  一键复制登录 Token
                </button>
                <button
                  type="button"
                  @click="showManualCreds = !showManualCreds"
                  class="inline-flex items-center gap-1 px-3 py-1.5 rounded-full bg-white border border-black/15 hover:border-black text-[12px] text-[#666666] hover:text-black transition"
                >
                  {{ showManualCreds ? '收起明文' : '显示明文手动复制' }}
                </button>
              </div>
              <div
                v-if="showManualCreds"
                class="mt-2 rounded-xl bg-white border border-black/10 p-3 space-y-2"
              >
                <div class="space-y-1">
                  <div class="text-[11px] text-[#666666]">后端地址（点击输入框自动全选，按 Ctrl+C 复制）</div>
                  <input
                    type="text"
                    readonly
                    :value="backendDirectUrl"
                    @click="selectInputText"
                    @focus="selectInputText"
                    class="w-full rounded-lg bg-[#FAFAFA] border border-black/10 px-2.5 py-1.5 text-[12px] font-mono text-black focus:outline-none focus:border-black"
                  />
                </div>
                <div class="space-y-1">
                  <div class="text-[11px] text-[#666666]">当前登录 Token</div>
                  <input
                    type="text"
                    readonly
                    :value="activeToken || '未检测到登录 Token，请重新登录后再试'"
                    @click="selectInputText"
                    @focus="selectInputText"
                    class="w-full rounded-lg bg-[#FAFAFA] border border-black/10 px-2.5 py-1.5 text-[12px] font-mono text-black focus:outline-none focus:border-black"
                  />
                </div>
              </div>
            </div>

            <div class="rounded-2xl border border-black/[0.08] p-4 space-y-2.5">
              <div class="flex items-center justify-between gap-2 flex-wrap">
                <span class="font-semibold text-black">方式 B：拖拽书签工具（Bookmarklet）</span>
                <a
                  :href="bookmarkletHref"
                  @click.prevent="toast.show('请直接按住拖到浏览器书签栏后再点击使用')"
                  class="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-[#F5F5F5] border border-black/15 hover:bg-black hover:text-white text-[12px] font-medium text-black cursor-grab transition"
                >
                  <AppIcon name="sparkles" :size="12" />
                  同步本页小红书到 ALTA
                </a>
              </div>
              <p class="text-[12px] text-[#666666] leading-relaxed">
                把上方按钮拖到 Chrome 书签栏。逛小红书时点一下它，若页面限制直接发请求，会自动复制提取的笔记并打开本页的 JSON 导入框。
              </p>
            </div>
          </div>

          <!-- Tab 2: Local Scheduled Worker -->
          <div v-else-if="mode === 'worker'" class="space-y-4">
            <div class="rounded-2xl bg-[#FAFAFA] border border-black/[0.06] p-4 space-y-3">
              <div class="flex items-center justify-between">
                <span class="font-semibold text-black">本机已登录 Chrome 定时同步脚本</span>
                <span v-if="syncStatus?.lastSyncedAt" class="text-[11px] font-mono text-[#666666]">
                  上次同步 {{ syncStatus.lastSyncedAt }}
                </span>
              </div>
              <p class="text-[12px] text-[#555555] leading-relaxed">
                使用你本机已经扫码登录的 Chrome（不单独存密码，不绕过安全验证），自动按主题关键词拉取竖屏实拍并转存至 <code class="font-mono text-[11px]">/uploads/community/</code>：
              </p>

              <div class="space-y-2">
                <div class="flex items-center justify-between gap-2 px-3 py-2 rounded-xl bg-white border border-black/[0.08]">
                  <code class="text-[11.5px] font-mono text-black truncate">node tools/sync-xhs.mjs --current-tab</code>
                  <button
                    type="button"
                    @click="copyText('node tools/sync-xhs.mjs --current-tab', '同步当前标签命令')"
                    class="text-[11px] text-[#666666] hover:text-black shrink-0"
                  >
                    复制
                  </button>
                </div>
                <div class="flex items-center justify-between gap-2 px-3 py-2 rounded-xl bg-white border border-black/[0.08]">
                  <code class="text-[11.5px] font-mono text-black truncate">node tools/sync-xhs.mjs</code>
                  <button
                    type="button"
                    @click="copyText('node tools/sync-xhs.mjs', '关键词同步命令')"
                    class="text-[11px] text-[#666666] hover:text-black shrink-0"
                  >
                    复制
                  </button>
                </div>
                <div class="flex items-center justify-between gap-2 px-3 py-2 rounded-xl bg-white border border-black/[0.08]">
                  <code class="text-[11.5px] font-mono text-black truncate">node tools/sync-xhs.mjs --watch</code>
                  <button
                    type="button"
                    @click="copyText('node tools/sync-xhs.mjs --watch', '定时后台同步命令')"
                    class="text-[11px] text-[#666666] hover:text-black shrink-0"
                  >
                    复制
                  </button>
                </div>
              </div>

              <div v-if="syncStatus?.syncedCount" class="pt-1 flex items-center justify-between">
                <span class="text-[11.5px] text-[#666666]">支持覆盖旧点赞数与去重，不会重复入库</span>
                <button
                  type="button"
                  @click="handleClearSynced"
                  :disabled="clearing"
                  class="text-[11.5px] text-red-600 hover:underline disabled:opacity-50"
                >
                  {{ clearing ? '清理中…' : '清空已同步素材' }}
                </button>
              </div>
            </div>
          </div>

          <!-- Tab 3: Direct JSON Import -->
          <div v-else class="space-y-3">
            <div class="flex items-center justify-between gap-2">
              <span class="font-semibold text-black">批量 JSON 导入（支持书签回退数据）</span>
              <input
                v-model="batchTag"
                type="text"
                placeholder="统一主题标签，如 对镜拍"
                class="w-40 px-3 py-1 rounded-full bg-[#F5F5F5] border border-black/[0.08] text-[12px] outline-none focus:border-black"
              />
            </div>
            <textarea
              v-model="jsonText"
              rows="6"
              placeholder='粘贴 [{"title":"...","coverImageUrl":"https://...","authorName":"..."}] JSON 数组'
              class="w-full p-3 rounded-2xl bg-[#FAFAFA] border border-black/[0.1] focus:border-black font-mono text-[11.5px] outline-none resize-none"
            />
            <button
              type="button"
              @click="submitJsonImport"
              :disabled="importing || !jsonText.trim()"
              class="w-full py-2.5 rounded-full bg-black text-white text-[13px] font-medium hover:bg-black/85 transition disabled:opacity-50"
            >
              {{ importing ? '正在本地转存高清图并入库…' : '确认导入到真人实拍' }}
            </button>
          </div>

          <!-- Bottom Shortcut: Publish own real photo -->
          <div class="pt-3 border-t border-black/[0.06] flex items-center justify-between gap-3">
            <span class="text-[12px] text-[#666666]">也可以上传你自己手机拍的对镜 OOTD 实穿照</span>
            <button
              type="button"
              @click="
                emit('close');
                emit('open-create');
              "
              class="px-3.5 py-1.5 rounded-full border border-black/15 hover:border-black text-[12px] font-medium text-black transition shrink-0"
            >
              + 上传我的实拍
            </button>
          </div>
        </div>
      </div>
    </div>
  </transition>
</template>
