const baseInput = document.getElementById('baseUrl');
const tokenInput = document.getElementById('token');
const tagInput = document.getElementById('batchTag');
const syncBtn = document.getElementById('syncBtn');
const statusEl = document.getElementById('status');

function normalizeAltaOrigin(raw) {
  const trimmed = String(raw || '').trim();
  if (!trimmed) return '';
  const candidate = /^https?:\/\//i.test(trimmed) ? trimmed : `http://${trimmed}`;
  try {
    const url = new URL(candidate);
    if (url.protocol !== 'http:' && url.protocol !== 'https:') return '';
    return url.origin;
  } catch {
    return '';
  }
}

chrome.storage.local.get(['altaBaseUrl', 'altaToken', 'altaBatchTag'], (cfg) => {
  baseInput.value = cfg.altaBaseUrl || '';
  tokenInput.value = cfg.altaToken || '';
  tagInput.value = cfg.altaBatchTag || '';
});

function saveCfg() {
  chrome.storage.local.set({
    altaBaseUrl: baseInput.value.trim(),
    altaToken: tokenInput.value.trim(),
    altaBatchTag: tagInput.value.trim(),
  });
}

baseInput.addEventListener('input', saveCfg);
baseInput.addEventListener('change', saveCfg);
baseInput.addEventListener('blur', () => {
  const normalized = normalizeAltaOrigin(baseInput.value);
  if (normalized) {
    baseInput.value = normalized;
  }
  saveCfg();
});
tokenInput.addEventListener('input', saveCfg);
tokenInput.addEventListener('change', saveCfg);
tagInput.addEventListener('input', saveCfg);
tagInput.addEventListener('change', saveCfg);

syncBtn.addEventListener('click', async () => {
  const targetOrigin = normalizeAltaOrigin(baseInput.value);
  if (!targetOrigin) {
    statusEl.textContent = '请先填写有效的 ALTA 目标网页地址（例如 http://47.111.163.151:8680）';
    return;
  }
  baseInput.value = targetOrigin;
  saveCfg();

  const token = tokenInput.value.trim();
  if (!token) {
    statusEl.textContent = '请先前往 ALTA「灵感发现 → + 同步」复制登录 Token 粘贴到这里。';
    return;
  }

  syncBtn.disabled = true;
  statusEl.textContent = '正在提取当前小红书页面穿搭卡片…';

  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    if (!tab?.id || !/xiaohongshu\.com|rednote\.com/i.test(tab.url || '')) {
      statusEl.textContent = '请先切换到小红书（xiaohongshu.com / rednote.com）标签页后再试。';
      syncBtn.disabled = false;
      return;
    }

    const extracted = await chrome.tabs.sendMessage(tab.id, { type: 'EXTRACT_XHS_NOTES' });
    if (!extracted?.ok || !extracted.items?.length) {
      statusEl.textContent = '当前页面未识别到符合竖屏比例的穿搭卡片，可以往下多滑几屏再试。';
      syncBtn.disabled = false;
      return;
    }

    const items = extracted.items.slice(0, 30);
    statusEl.textContent = `已提取 ${items.length} 条实拍，正在直接同步到 ${targetOrigin}…`;

    chrome.runtime.sendMessage(
      {
        type: 'SYNC_TO_ALTA',
        altaBaseUrl: targetOrigin,
        token,
        batchTag: tagInput.value.trim(),
        items,
      },
      (res) => {
        syncBtn.disabled = false;
        if (chrome.runtime.lastError) {
          statusEl.textContent = '发送失败：' + chrome.runtime.lastError.message;
          return;
        }
        if (!res?.ok) {
          statusEl.textContent = `同步到 ${targetOrigin} 失败：` + (res?.error || '未知错误');
          return;
        }
        const d = res.data || {};
        let summary = `已同步到 ${targetOrigin}！新增 ${d.inserted || 0} 条，更新 ${d.updated || 0} 条，跳过 ${d.skipped || 0} 条，失败 ${d.failed || 0} 条。刷新 ${targetOrigin}/inspo 即可看到！`;
        if ((d.failed || 0) > 0 && Array.isArray(d.errors) && d.errors.length) {
          summary += ` 失败示例：${d.errors[0]}`;
        }
        statusEl.textContent = summary;
      }
    );
  } catch (err) {
    syncBtn.disabled = false;
    statusEl.textContent = '提取失败（请刷新当前小红书页面后重试）：' + (err?.message || '');
  }
});
