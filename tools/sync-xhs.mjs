#!/usr/bin/env node
/**
 * ALTA · 智搭衣橱 — 小红书真人穿搭动态同步 Worker (Node.js 22+ 零外部依赖)
 *
 * 使用方法：
 *   node tools/sync-xhs.mjs                 # 按配置关键词通过本地已登录 Chrome 同步一轮
 *   node tools/sync-xhs.mjs --current-tab   # 仅抓当前浏览器已打开的小红书/Rednote标签页
 *   node tools/sync-xhs.mjs --watch         # 定时后台循环同步（默认每 120 分钟一轮）
 *   node tools/sync-xhs.mjs --queries="对镜拍,黑丝高跟" --max=10
 */

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const CONFIG_PATH = path.join(__dirname, 'xhs-sync.config.json');

function loadConfig() {
  if (!fs.existsSync(CONFIG_PATH)) {
    throw new Error(`找不到配置文件：${CONFIG_PATH}`);
  }
  return JSON.parse(fs.readFileSync(CONFIG_PATH, 'utf8'));
}

function parseArgs(argv) {
  const flags = {
    currentTab: argv.includes('--current-tab'),
    watch: argv.includes('--watch'),
    port: null,
    queries: null,
    max: null,
  };
  for (const arg of argv) {
    if (arg.startsWith('--port=')) flags.port = Number(arg.slice(7));
    else if (arg.startsWith('--queries=')) {
      flags.queries = arg.slice(10).split(',').map((s) => s.trim()).filter(Boolean);
    } else if (arg.startsWith('--max=')) {
      flags.max = Number(arg.slice(6));
    }
  }
  return flags;
}

function discoverCdpTarget(overridePort) {
  let port = (overridePort && Number.isFinite(overridePort)) ? overridePort : null;
  let browserWsPath = null;
  const localAppData = process.env.LOCALAPPDATA;
  if (localAppData) {
    const devToolsFile = path.join(localAppData, 'Google', 'Chrome', 'User Data', 'DevToolsActivePort');
    if (fs.existsSync(devToolsFile)) {
      const lines = fs.readFileSync(devToolsFile, 'utf8')
        .split(/\r?\n/)
        .map((l) => l.trim())
        .filter(Boolean);
      const filePort = Number(lines[0]);
      if (!port && Number.isFinite(filePort) && filePort > 0) port = filePort;
      if (lines[1] && lines[1].startsWith('/devtools/')) browserWsPath = lines[1];
    }
  }
  return { port: port || 9222, browserWsPath };
}

async function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

async function loginAlta(config) {
  if (process.env.ALTA_TOKEN) return process.env.ALTA_TOKEN.trim();
  const base = config.altaBaseUrl.replace(/\/+$/, '');
  const res = await fetch(`${base}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: config.username, password: config.password }),
  });
  const json = await res.json();
  if (!res.ok || json.code !== 200 || !json.data?.token) {
    throw new Error(`登录 ALTA 后端失败：${json.message || res.statusText}`);
  }
  return json.data.token;
}

async function ingestToAlta(config, token, items, batchTag) {
  if (!items.length) return { inserted: 0, updated: 0, skipped: 0, failed: 0 };
  const base = config.altaBaseUrl.replace(/\/+$/, '');
  const res = await fetch(`${base}/api/community/ingest`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({
      sourcePlatform: 'xhs',
      batchTag: batchTag || '',
      items,
    }),
  });
  const json = await res.json();
  if (!res.ok || json.code !== 200) {
    throw new Error(`推送入库失败：${json.message || res.status}`);
  }
  return json.data;
}

async function listChromePages(port) {
  const res = await fetch(`http://127.0.0.1:${port}/json/list`, { signal: AbortSignal.timeout(2500) });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

function createCdpClient(wsUrl) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrl);
    let nextId = 1;
    const pending = new Map();

    ws.addEventListener('open', () => {
      resolve({
        call(method, params = {}, sessionId = null) {
          const id = nextId++;
          return new Promise((res, rej) => {
            pending.set(id, { res, rej });
            const frame = sessionId ? { id, sessionId, method, params } : { id, method, params };
            ws.send(JSON.stringify(frame));
          });
        },
        close() {
          try { ws.close(); } catch {}
        },
      });
    });

    ws.addEventListener('message', (ev) => {
      try {
        const msg = JSON.parse(String(ev.data));
        if (msg.id && pending.has(msg.id)) {
          const { res, rej } = pending.get(msg.id);
          pending.delete(msg.id);
          if (msg.error) rej(new Error(msg.error.message || 'CDP error'));
          else res(msg.result);
        }
      } catch {}
    });

    ws.addEventListener('error', (err) => reject(err));
  });
}

async function connectToXhsTab(cdpInfo) {
  // 1. Classic --remote-debugging-port HTTP /json/list discovery
  try {
    const pages = await listChromePages(cdpInfo.port);
    const xhsPage = pages.find((p) => p.type === 'page' && /rednote\.com|xiaohongshu\.com/i.test(p.url));
    if (xhsPage?.webSocketDebuggerUrl) {
      const cdp = await createCdpClient(xhsPage.webSocketDebuggerUrl);
      return { cdp, sessionId: null, found: true };
    }
    return { cdp: null, sessionId: null, found: false };
  } catch {
    // Fall through to Chrome 144+ DevToolsActivePort browser WebSocket path
  }

  if (cdpInfo.browserWsPath) {
    console.log('检测到 Chrome 144+ 调试通道，如 Chrome 弹出「允许远程调试」提示，请在 60 秒内点击允许...');
    const browserWsUrl = `ws://127.0.0.1:${cdpInfo.port}${cdpInfo.browserWsPath}`;
    const cdp = await createCdpClient(browserWsUrl);
    try {
      const { targetInfos } = await cdp.call('Target.getTargets');
      const target = (targetInfos || []).find(
        (t) => t.type === 'page' && /rednote\.com|xiaohongshu\.com/i.test(t.url || '')
      );
      if (!target) {
        cdp.close();
        return { cdp: null, sessionId: null, found: false };
      }
      const { sessionId } = await cdp.call('Target.attachToTarget', {
        targetId: target.targetId,
        flatten: true,
      });
      return { cdp, sessionId, found: true };
    } catch (err) {
      cdp.close();
      throw err;
    }
  }

  throw new Error(`无法连接 Chrome CDP (127.0.0.1:${cdpInfo.port})，请确认已在 chrome://inspect/#remote-debugging 开启远程调试`);
}

async function evalInPage(cdp, expression, sessionId = null) {
  const out = await cdp.call('Runtime.evaluate', {
    expression: `(${expression})()`,
    awaitPromise: true,
    returnByValue: true,
  }, sessionId);
  if (out.exceptionDetails) {
    throw new Error(out.exceptionDetails.text || '页面脚本执行异常');
  }
  return out.result?.value;
}

const SCRAPE_PAGE_FN = () => {
  const bodyText = document.body?.innerText || '';
  const loginModal = Boolean(document.querySelector('.login-container, .qrcode-img, [class*="login-modal"]'));
  const captchaDetected = /请完成安全验证|滑动验证|访问异常|verify/i.test(bodyText);
  const loginBtn = document.querySelector('.login-btn, button[class*="login"]');
  const userLink = document.querySelector('a[href*="/user/profile/"].side-bar-component, .user .channel');
  const notLoggedInText = Boolean(loginBtn && loginBtn.textContent?.includes('登录') && !document.cookie.includes('web_session'));

  const sections = Array.from(document.querySelectorAll('section.note-item, .note-item, [class*="note-item"]'));
  const cards = [];
  for (const el of sections) {
    const img = el.querySelector('a.cover img, img');
    if (!img) continue;
    const src = img.getAttribute('src') || img.currentSrc || '';
    if (!src.startsWith('https://')) continue;
    const w = img.naturalWidth || img.clientWidth || 0;
    const h = img.naturalHeight || img.clientHeight || 0;
    if (w > 0 && h > 0 && (w < 200 || h < w * 0.85)) continue;

    const titleEl = el.querySelector('.title span, .title, a.title, .footer .title');
    const authorEl = el.querySelector('.author .name, .author-wrapper .name, .name');
    const avatarEl = el.querySelector('.author img, img.author-avatar');
    const likeEl = el.querySelector('.like-wrapper .count, .count');
    const linkEl = el.querySelector('a.cover, a[href*="/explore/"], a[href*="/discovery/item/"]');

    const rawHref = linkEl?.getAttribute('href') || '';
    const idMatch = rawHref.match(/\/(?:explore|discovery\/item)\/([a-zA-Z0-9]{12,40})/);
    const noteId = idMatch ? idMatch[1] : '';
    const sourceUrl = rawHref ? new URL(rawHref, location.origin).href : '';
    const likeRaw = (likeEl?.textContent || '').trim();
    let likesCount = 0;
    if (/^\d+(\.\d+)?万$/.test(likeRaw)) likesCount = Math.round(parseFloat(likeRaw) * 10000);
    else if (/^\d+$/.test(likeRaw)) likesCount = parseInt(likeRaw, 10);

    cards.push({
      externalNoteId: noteId,
      sourcePlatform: 'xhs',
      sourceUrl,
      title: (titleEl?.textContent || '').trim() || '小红书女生穿搭分享',
      authorName: (authorEl?.textContent || '').trim() || '小红书博主',
      authorAvatarUrl: avatarEl?.getAttribute('src') || '',
      coverImageUrl: src,
      imageWidth: w || 640,
      imageHeight: h || 853,
      likesCount,
    });
  }

  return {
    url: location.href,
    loggedInLikely: !notLoggedInText && !loginModal,
    captchaDetected,
    cards,
  };
};

async function runSyncOnce(config, flags) {
  const cdpInfo = discoverCdpTarget(flags.port);
  const { cdp, sessionId, found } = await connectToXhsTab(cdpInfo);

  if (!found || !cdp) {
    console.log('未在本地 Chrome 中找到已打开的小红书 / Rednote 标签页。请先在 Chrome 打开 https://www.rednote.com 或 https://www.xiaohongshu.com。');
    return;
  }

  const token = await loginAlta(config);

  try {
    const initial = await evalInPage(cdp, SCRAPE_PAGE_FN, sessionId);
    if (initial.captchaDetected) {
      console.log('检测到小红书安全验证页面，脚本已停止。请先在 Chrome 中手动完成验证后重试。');
      return;
    }

    if (flags.currentTab) {
      const unique = deduplicateCards(initial.cards).slice(0, flags.max || 24);
      const result = await ingestToAlta(config, token, unique, '对镜拍');
      console.log(`[current-tab] 抓取 ${unique.length} 条 -> 新增 ${result.inserted} · 更新 ${result.updated} · 跳过 ${result.skipped} · 失败 ${result.failed}`);
      return;
    }

    if (!initial.loggedInLikely) {
      console.log('检测到小红书未登录，请先在 Chrome 标签页中手动扫码登录后再运行关键词定时同步（或改用 --current-tab 同步当前公开推荐流）。');
      return;
    }

    const queries = flags.queries || config.queries || ['对镜拍 穿搭', '黑丝 高跟 穿搭'];
    const maxPerQuery = flags.max || config.maxPerQuery || 8;
    const siteBase = (config.siteBase || 'https://www.rednote.com').replace(/\/+$/, '');

    let totalInserted = 0;
    let totalUpdated = 0;

    for (const q of queries) {
      const searchUrl = `${siteBase}/search_result?keyword=${encodeURIComponent(q)}&source=web_search_result_notes`;
      console.log(`正在同步关键词「${q}」...`);
      await cdp.call('Page.navigate', { url: searchUrl }, sessionId);
      await sleep(2800);

      // Gentle human-like scroll to load vertical fashion notes
      for (let step = 0; step < 2; step++) {
        await evalInPage(cdp, () => { window.scrollBy(0, 900); return true; }, sessionId);
        await sleep(1800);
      }

      const snap = await evalInPage(cdp, SCRAPE_PAGE_FN, sessionId);
      if (snap.captchaDetected) {
        console.log('触发平台安全提示，已立即停止后续抓取。请稍后在浏览器确认状态。');
        break;
      }

      const batch = deduplicateCards(snap.cards).slice(0, maxPerQuery);
      const batchTag = q.split(/\s+/)[0] || '日常穿搭';
      if (batch.length > 0) {
        const res = await ingestToAlta(config, token, batch, batchTag);
        totalInserted += res.inserted || 0;
        totalUpdated += res.updated || 0;
        console.log(`  ↳ 命中 ${batch.length} 条：新增 ${res.inserted}，更新 ${res.updated}，失败 ${res.failed}`);
      } else {
        console.log('  ↳ 当前搜索结果未提取到符合比例的穿搭图');
      }
      await sleep(1600);
    }

    console.log(`同步完成！本次累计新增 ${totalInserted} 条、更新 ${totalUpdated} 条。`);
  } finally {
    cdp.close();
  }
}

function deduplicateCards(cards) {
  const seen = new Set();
  const out = [];
  for (const c of cards || []) {
    const key = c.externalNoteId || c.coverImageUrl;
    if (!key || seen.has(key)) continue;
    seen.add(key);
    out.push(c);
  }
  return out;
}

async function main() {
  const config = loadConfig();
  const flags = parseArgs(process.argv.slice(2));
  await runSyncOnce(config, flags);

  if (flags.watch) {
    const mins = Math.max(15, Number(config.intervalMinutes || 120));
    console.log(`已开启定时同步模式，每隔 ${mins} 分钟自动更新一次...`);
    setInterval(() => {
      runSyncOnce(config, flags).catch((err) => console.error('[watch error]', err.message));
    }, mins * 60 * 1000);
  }
}

main().catch((err) => {
  console.error('同步失败：', err.message);
  process.exit(1);
});
