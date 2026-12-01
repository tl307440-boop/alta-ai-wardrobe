#!/usr/bin/env node
/**
 * ALTA · 智搭衣橱 — 把本机已入库的小红书实拍帖回放到另一个环境。
 *
 * 实拍封面存在本地 backend/uploads/community/，不进 git，也不会跟着镜像部署走。
 * 本脚本从源环境的 /api/community/posts 读出 xhs_sync 帖，把封面按文件读成
 * imageBase64，再调用目标环境的 /api/community/ingest。目标端按 externalNoteId
 * 去重：已存在则只更新互动数和来源链接，不重复插图。
 *
 *   node tools/replay-community.mjs --to http://127.0.0.1:8680
 *   node tools/replay-community.mjs --from http://127.0.0.1:8080 --to http://host:8680 --upload-dir backend/uploads
 *
 * 账号默认读 tools/xhs-sync.config.json，也可用 ALTA_USERNAME / ALTA_PASSWORD。
 */

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '..');
const CONFIG_PATH = path.join(__dirname, 'xhs-sync.config.json');

function loadConfig() {
  if (!fs.existsSync(CONFIG_PATH)) return {};
  return JSON.parse(fs.readFileSync(CONFIG_PATH, 'utf8'));
}

function parseArgs(argv) {
  const flags = { from: null, to: null, uploadDir: null, batch: 4 };
  for (const arg of argv) {
    if (arg.startsWith('--from=')) flags.from = arg.slice(7);
    else if (arg.startsWith('--to=')) flags.to = arg.slice(5);
    else if (arg.startsWith('--upload-dir=')) flags.uploadDir = arg.slice(13);
    else if (arg.startsWith('--batch=')) flags.batch = Math.max(1, Math.min(8, Number(arg.slice(8)) || 4));
  }
  return flags;
}

async function login(base, username, password) {
  const res = await fetch(`${base}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok || json.code !== 200 || !json.data?.token) {
    throw new Error(`登录 ${base} 失败：${json.message || res.status}`);
  }
  return json.data.token;
}

async function listSyncedPosts(base, token) {
  const posts = [];
  let offset = 0;
  let total = Infinity;
  while (posts.length < total) {
    const url = `${base}/api/community/posts?sourceType=xhs_sync&sort=latest&limit=60&offset=${offset}`;
    const res = await fetch(url, { headers: { Authorization: `Bearer ${token}` } });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 200) {
      throw new Error(`读取源帖子失败：${json.message || res.status}`);
    }
    const page = (json.data?.posts || []).filter((p) => p.sourceType === 'xhs_sync');
    total = json.data?.total ?? page.length;
    posts.push(...page);
    if (page.length === 0) break;
    offset += page.length;
  }
  return posts;
}

function coverFile(uploadDir, coverImageUrl) {
  if (!coverImageUrl || !coverImageUrl.startsWith('/uploads/')) return null;
  const rel = coverImageUrl.replace(/^\/uploads\//, '').replace(/\//g, path.sep);
  const file = path.join(uploadDir, rel);
  return fs.existsSync(file) ? file : null;
}

function toIngestItem(post, uploadDir) {
  const file = coverFile(uploadDir, post.coverImageUrl);
  if (!file) {
    return { error: `找不到封面文件 ${post.coverImageUrl || '(空)'}` };
  }
  const bytes = fs.readFileSync(file);
  return {
    item: {
      externalNoteId: post.externalNoteId || undefined,
      sourcePlatform: post.sourcePlatform || 'xhs',
      sourceUrl: post.sourceUrl || undefined,
      title: post.title,
      caption: post.caption || '',
      authorName: post.authorName || undefined,
      imageBase64: bytes.toString('base64'),
      imageWidth: post.imageWidth || undefined,
      imageHeight: post.imageHeight || undefined,
      likesCount: post.likesCount || 0,
      hashtags: Array.isArray(post.hashtags) ? post.hashtags : [],
      sceneTag: post.sceneTag || undefined,
      heightCm: post.heightCm || undefined,
      city: post.city || undefined,
    },
  };
}

async function ingestBatch(base, token, items) {
  const res = await fetch(`${base}/api/community/ingest`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ sourcePlatform: 'xhs', batchTag: '', items }),
  });
  const json = await res.json().catch(() => ({}));
  if (!res.ok || json.code !== 200) {
    throw new Error(`入库失败 HTTP ${res.status}：${json.message || '无响应体'}`);
  }
  return json.data;
}

async function main() {
  const flags = parseArgs(process.argv.slice(2));
  const config = loadConfig();
  const from = (flags.from || process.env.ALTA_FROM || config.altaBaseUrl || 'http://127.0.0.1:8080').replace(/\/+$/, '');
  const to = (flags.to || process.env.ALTA_TO || '').replace(/\/+$/, '');
  if (!to) {
    throw new Error('缺少目标地址。示例：node tools/replay-community.mjs --to http://127.0.0.1:8680');
  }
  if (from === to) throw new Error('源和目标是同一个地址，已停止');
  const username = process.env.ALTA_USERNAME || config.username;
  const password = process.env.ALTA_PASSWORD || config.password;
  if (!username || !password) throw new Error('缺少账号。写入 tools/xhs-sync.config.json 或设置 ALTA_USERNAME / ALTA_PASSWORD');
  const uploadDir = path.resolve(repoRoot, flags.uploadDir || process.env.ALTA_UPLOAD_DIR || 'backend/uploads');

  console.log(`源 ${from}`);
  console.log(`目标 ${to}`);
  console.log(`封面目录 ${uploadDir}`);

  const sourceToken = await login(from, username, password);
  const targetToken = await login(to, username, password);
  const posts = await listSyncedPosts(from, sourceToken);
  console.log(`读到 ${posts.length} 条已发布的 xhs_sync`);

  const totals = { inserted: 0, updated: 0, skipped: 0, failed: 0, missingFile: 0 };
  const errors = [];
  const batchSize = flags.batch;

  for (let i = 0; i < posts.length; i += batchSize) {
    const slice = posts.slice(i, i + batchSize);
    const items = [];
    for (const post of slice) {
      const built = toIngestItem(post, uploadDir);
      if (built.error) {
        totals.missingFile += 1;
        totals.failed += 1;
        if (errors.length < 8) errors.push(`${post.title}: ${built.error}`);
      } else {
        items.push(built.item);
      }
    }
    if (items.length) {
      const result = await ingestBatch(to, targetToken, items);
      totals.inserted += result.inserted || 0;
      totals.updated += result.updated || 0;
      totals.skipped += result.skipped || 0;
      totals.failed += result.failed || 0;
      if (Array.isArray(result.errors)) {
        for (const err of result.errors) {
          if (errors.length < 8) errors.push(err);
        }
      }
    }
    console.log(`  ${Math.min(i + batchSize, posts.length)}/${posts.length}`);
  }

  console.log(
    `完成：新增 ${totals.inserted} · 更新 ${totals.updated} · 跳过 ${totals.skipped} · 失败 ${totals.failed}（缺封面 ${totals.missingFile}）`
  );
  if (errors.length) {
    console.log('失败样例：');
    for (const err of errors) console.log(`  - ${err}`);
  }
  if (totals.failed > 0) process.exitCode = 1;
}

main().catch((err) => {
  console.error(err.message || err);
  process.exit(1);
});
