const baseInput = document.getElementById('baseUrl');
const tokenInput = document.getElementById('token');
const tagInput = document.getElementById('batchTag');
const syncBtn = document.getElementById('syncBtn');
const statusEl = document.getElementById('status');

chrome.storage.local.get(['altaBaseUrl', 'altaToken', 'altaBatchTag'], (cfg) => {
  baseInput.value = cfg.altaBaseUrl || 'http://localhost:8080';
  tokenInput.value = cfg.altaToken || '';
  tagInput.value = cfg.altaBatchTag || '';
});

function saveCfg() {
  chrome.storage.local.set({
    altaBaseUrl: baseInput.value.trim() || 'http://localhost:8080',
    altaToken: tokenInput.value.trim(),
    altaBatchTag: tagInput.value.trim(),
  });
}

syncBtn.addEventListener('click', async () => {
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
    statusEl.textContent = `已提取 ${items.length} 条实拍，正在转存高清图到 ALTA 本地库…`;

    chrome.runtime.sendMessage(
      {
        type: 'SYNC_TO_ALTA',
        altaBaseUrl: baseInput.value.trim() || 'http://localhost:8080',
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
          statusEl.textContent = '同步失败：' + (res?.error || '未知错误');
          return;
        }
        const d = res.data || {};
        statusEl.textContent = `同步完成！新增 ${d.inserted || 0} 条，更新 ${d.updated || 0} 条，跳过 ${d.skipped || 0} 条，失败 ${d.failed || 0} 条。刷新 ALTA 真人实拍即可看到！`;
      }
    );
  } catch (err) {
    syncBtn.disabled = false;
    statusEl.textContent = '提取失败（请刷新当前小红书页面后重试）：' + (err?.message || '');
  }
});
