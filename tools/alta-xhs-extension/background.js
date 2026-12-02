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

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (msg?.type === 'SYNC_TO_ALTA') {
    const baseUrl = normalizeAltaOrigin(msg.altaBaseUrl);
    if (!baseUrl) {
      sendResponse({
        ok: false,
        error: '请填写有效的 ALTA 目标网页地址（如 http://47.111.163.151:8680）',
      });
      return false;
    }
    const token = (msg.token || '').trim();
    fetch(`${baseUrl}/api/community/ingest`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: JSON.stringify({
        sourcePlatform: 'xhs',
        batchTag: msg.batchTag || '',
        items: msg.items || [],
      }),
    })
      .then(async (res) => {
        const text = await res.text();
        let json = null;
        if (text) {
          try {
            json = JSON.parse(text);
          } catch {
            json = null;
          }
        }
        return { ok: res.ok, status: res.status, json, rawText: text };
      })
      .then(({ ok, status, json, rawText }) => {
        if (!ok || !json || json.code !== 200) {
          const detail =
            (json && json.message) ||
            (status ? `HTTP ${status}` : '') ||
            (rawText ? rawText.slice(0, 80) : '');
          sendResponse({
            ok: false,
            targetOrigin: baseUrl,
            error: detail ? `${detail}（${baseUrl}）` : `请求失败（${baseUrl}）`,
          });
        } else {
          sendResponse({ ok: true, targetOrigin: baseUrl, data: json.data });
        }
      })
      .catch((err) => {
        sendResponse({
          ok: false,
          targetOrigin: baseUrl,
          error: (err?.message || '无法连接 ALTA 目标站点') + `（${baseUrl}）`,
        });
      });
    return true;
  }
});
