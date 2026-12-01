chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  if (msg?.type === 'SYNC_TO_ALTA') {
    const baseUrl = (msg.altaBaseUrl || 'http://localhost:8080').replace(/\/+$/, '');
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
      .then((res) => res.json().then((json) => ({ ok: res.ok, status: res.status, json })))
      .then(({ ok, status, json }) => {
        if (!ok || json.code !== 200) {
          sendResponse({ ok: false, error: json.message || `HTTP ${status}` });
        } else {
          sendResponse({ ok: true, data: json.data });
        }
      })
      .catch((err) => {
        sendResponse({ ok: false, error: err?.message || '无法连接 ALTA 后端' });
      });
    return true;
  }
});
