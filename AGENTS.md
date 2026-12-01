# AGENTS.md — ALTA · 智搭衣橱 (AI Wardrobe) Engineering & UI/UX Constitution

> **Purpose**: This document is the binding engineering and design guide for **ALTA · 智搭衣橱 (基于多模态大模型与个性化推荐的智能衣橱系统)**.
> **Design Identity**: **Alta Monochrome Editorial Gallery（极简纯白画廊 + 液态毛玻璃悬浮 Dock + 中国本土灵感导购闭环）**. Reverse-engineered and adapted from Alta Daily's high-fashion minimalist web aesthetics, combined with Indyx Cost-Per-Wear (CPW) asset analytics and China e-commerce (Taobao / JD) shopping flows.

---

## 1. Project Architecture Overview

- **Repository Layout**:
  - `backend/`: Spring Boot 3.2 (Java 17/21) + MyBatis-Plus + MySQL 8.0 (with `dev` H2 MySQL-mode file DB fallback) + JJWT + BCrypt + AES-256-GCM encrypted user AI config + OpenAI-compatible Multimodal LLM Client + Open-Meteo Weather Client + China Inspo Catalog & Multi-Tenant Like Persistence.
  - `frontend/`: Vue 3 (`<script setup lang="ts">`) + Vite 5 + TypeScript + Tailwind CSS + Pinia + Vue Router 4 + Axios + `@imgly/background-removal` (browser-side AI cutout with graceful fallback).
  - `docker-compose.yml`: One-command MySQL 8.0 service pre-configured with `ai_wardrobe` schema.
  - `tools/`: Xiaohongshu sync worker (`sync-xhs.mjs`) and the cross-environment real-photo replay (`replay-community.mjs`). See §6.

---

## 2. UI/UX Design System Invariants (Alta Monochrome Gallery)

When adding features, refactoring components, or fixing bugs, preserve the established **Alta Monochrome Editorial Gallery** aesthetic:

### 2.1 Color Palette (`frontend/tailwind.config.js`)
Avoid generic admin blue templates, heavy colored shadows, or cluttered dark neon panels. Stick to crisp monochrome contrast with surgical platform badges:

| Token | Hex / Value | Usage |
| :--- | :--- | :--- |
| `alta-bg` (`body`) | `#FFFFFF` | Pure white editorial page canvas |
| `alta-surface` / `oat-100` | `#F5F5F5` | Garment image wells, Shop Similar item frames, secondary cards |
| `alta-pill` | `#F2F2F2` | Rounded pill search bar, segmented pill tracks |
| `oat-50` | `#FAFAFA` | Subtle elevated metrics strips & dot-grid flat-lay background |
| `oat-300` / `alta-border` | `#E5E5E5` / `rgba(0,0,0,0.08)` | Hairline `1px` borders and dividers |
| `charcoal` / `alta-ink` | `#000000` | Primary ink, solid pill CTAs, active tabs, `+` circular dock trigger |
| `warmgray` / `alta-muted` | `#666666` | Secondary metadata, subtitles, city captions, view counts |
| `alta-taobao` | `#FF5000` | Taobao platform badge & direct shopping CTA only |
| `alta-jd` | `#E1251B` | JD platform badge & direct shopping CTA only |
| `.alta-glass-dock` | `rgba(255,255,255,0.65)` + `blur(12px) saturate(180%)` | Signature floating Liquid Glass bottom navigation pill |
| `.alta-rank-stroke` | `color: transparent; -webkit-text-stroke: 1.6px #000` | Oversized outlined leaderboard ranking numbers on Inspo Top tab |

### 2.2 Typography Hierarchy
- **Primary Editorial Sans (`font-sans` / `font-serif`)**: `'Inter', 'Noto Sans SC', 'Helvetica Neue', system-ui, sans-serif` — Clean low-weight (`300 / 400 / 500 / 600`) fashion-gallery typography inspired by `NBInternationalPro`.
- **Data Mono (`font-mono`)**: `'JetBrains Mono', monospace` — Prices (`¥299`), CPW (`CPW ¥37.4`), match scores (`96%`), temperatures (`18°C`), view counts (`14.2w`), wear counts, calendar dates.

### 2.3 Navigation Shell & Core Views (`AppLayout.vue`)
Design direction: **minimal, Acloset-style** — few controls per screen, categories laid out flat, details tucked behind a tap. Do not re-introduce dense metric strips, per-card badges or multi-row toolbars.

- **No Left Sidebar**: Keep the centered full-canvas gallery layout (`max-w-[920px]` on `/inspo`, `max-w-[1080px]` on workspace views) with generous bottom breathing room (`pb-28`) for the floating dock.
- **Minimal Sticky Top Header (`h-14`)**: `ALTA · 智搭` wordmark + current route title (e.g. `AI 识别`, `我的`) on the left; on the right only the interactive Weather Capsule and, while a try-on job is running, a black `AI 试穿生成中` pill. There are **no center pill shortcuts** and **no logout button** in the header (logout lives in `我的` → `偏好与设置`).
- **Unified Floating Liquid Glass Bottom Dock (`#alta-floating-dock`)**:
  - Centered `max-w-[540px]` pill with sliding translucent highlight capsule (`20%` width per tab, pure icons with no text labels underneath):
    1. **首页 (`/`)** — Hero = **Today's Look** (date + weather pill + warm daily greeting sentence, no debug `themeTitle`; main visual shows full-body AI virtual model try-on image or composed full-outfit flat-lay with quick `AI 上身试穿` trigger, individual piece strip directly underneath, 3-level lightbulb match indicator, and `换一换` / `就穿这套` actions) → **`穿搭灵感`** (single horizontal peek-scroll row on mobile, 6-col row on desktop, opening `InspoLookModal` directly) → `近期收藏搭配方案`. No CPW card on the home page.
    2. **衣橱 (`/wardrobe`)** — One-line summary (`共 N 件单品 · …`, link to `/profile?tab=stats`) + flat category pills (`全部 / 外套 / 上衣 / 下装 / 鞋履 / 包配`) + search + a single `筛选与排序` button that opens a bottom filter sheet (color / season / **CPW sort**: `CPW 最低` / `CPW 最高` / `穿着最多`). Cards are plain `4:5` image + name (CPW only appears once a price is recorded); hover/touch shows a small "以此单品为核心搭配" action. `ItemDetailDrawer` keeps editable `price`, live CPW insight and reverse calendar lookup.
    3. **搭配画板 (`/lookbook`)** — Streamlined 1-row command strip (`按天气 / 说场景 / 单品搭` + collapsible `偏好与模拟` settings) + pure collage/grid/AI try-on stage + deduplicated right sidebar (`本套单品` interactive slot swapper / `缺品同款` tabs + AI reasoning & refinement bar).
    4. **灵感发现 🔍 (`/inspo`)** — China-adapted Alta Inspo experience:
       - Top pill search bar + liked-only heart filter (`POST /api/inspo/looks/{id}/like`).
       - Three underline tabs: `为你推荐` (dual editorial banners + 6-col borderless model wall with China cities), `热度榜` (`女装 / 男装` pill toggle + `.alta-rank-stroke` outlined rank numbers), `品牌精选` (China designer & urban brands with Taobao/JD flagship links).
       - **Layer 2 (`InspoLookModal.vue`)**: Full-height white showcase with top-left `<`, top-right `...`, **left floating vertical piece rail** (click any clothing/jewelry piece), centered full-body model photo, bottom-right vertical social actions (like, comment drawer, one-click restyle into `/lookbook`).
       - **Layer 3 (`InspoPieceModal.vue`)**: `来自 XX 的衣橱` piece hero + direct **Taobao (`s.taobao.com/search`) & JD (`search.jd.com/Search`)** links + `收入我的衣橱` (records `price` for CPW) + 4-column `选购相似同款` grid with Taobao/JD filtering.
    5. **我的 (`/profile`)** — Three underline tabs driven by the URL (`/profile?tab=stats|calendar|settings`, default `stats`; `settings` also accepts `panel=ai` to open the model config):
       - `衣橱统计` — Indyx CPW asset summary, category donut, style affinity, wardrobe palette.
       - `穿搭与收藏` — Calendar overview (this-month / total record counts, latest record) with an entry into the full `/calendar` page, plus favorited outfit plans.
       - `偏好与设置` — Style/color/city/budget preferences, Server AI Model & API Key config card (`AiModelConfigCard.vue`), logout.
  - **Independent `56×56` Black Circular `+` Button**: Toggles a compact floating Action Sheet (no title bar, no × button, no description lines; `role="dialog"` `aria-label="新建"`) with three focused creation actions: `AI 拍照 / 截图录入衣物` (`/scan?mode=item`), `AI 街拍拆解找同款` (`/scan?mode=inspiration`), and `记录今日实拍 OOTD` (`/calendar`).

#### 2.3.1 AI 识别 (`/scan`, `VisionStudioView.vue`)
- Two segmented modes: `录入衣物` (`mode=item`) and `街拍找同款` (`mode=inspiration`, lazily loaded).
- **录入衣物 is an Acloset-style multi-item screenshot auto-cutout & classification list**: uploading a photo or screenshot starts immediately with progressive phases (`正在移除背景…` → `正在识别类别…` → `正在逐件抠图分类…` → `正在准备分析结果…`), diagonal shimmer sweep on thumbnails, `详细视图 / 简洁视图` toggle, `全选 / 删除` controls, and per-item magic-wand trigger into `CutoutMaskEditorModal.vue`.
- **SegFormer-First + Parallel Cloud VLM Hybrid Pipeline (`utils/segformer.ts`)**: self-hosted `SegFormer-B2-Clothes` 18-class ONNX semantic segmentation (`/models/segformer_b2_clothes/model_quantized.onnx` + `/ort/` WASM served raw in both dev and prod via `vite.config.ts`) runs locally first with softmax continuous-probability smooth edges, 4-connected component denoising, and real pixel dominant color extraction — automatically splitting outfits/screenshots into independent transparent cutouts (top/dress, pants/skirt, shoes, bag, hat, scarf) even without an API key. When an active VLM key is configured, `POST /api/vision/detect-items` runs in parallel to enrich exact names, `outerwear` vs `top`, seasons, style tags, and layered pieces. Flat-lay single garments degrade cleanly to `@imgly/background-removal` + `POST /api/vision/recognize-item`. On save, crops and cutouts upload via `POST /api/vision/store-item-image`; never persist `data:` URLs to the wardrobe.
- Pieces whose `similarWardrobeName` is set with strong match (`similarity >= 92`, matching silhouette + color) are unchecked by default with an explanatory line.

### 2.4 Advanced Lookbook Studio, Visual Styling & Real-Photo OOTD Calendar (Implemented)
- **Infinite Spatial Flat-Lay Studio (`FlatLayStudioModal.vue` + `FlatLayCollageCanvas.vue` inside `/lookbook`)**:
  - Toggleable `网格平铺` / `自由拼贴` / `AI 上身预览` stage switcher; full-bleed infinite spatial canvas with cursor-anchored zoom, pan, unbounded world coordinates, magnetic snap guides, optional `16:9 / 4:5 / 1:1` viewfinder frames, transparent/opaque 2x PNG export, persistent layout save (`PUT /api/outfit/plans/{id}/collage-layout`), and **"AI 搭配体检"** (`POST /api/outfit/critique`, scoring Color / Proportion / Scene with one-click closet swap insertion).
- **VLM Visual Contact-Sheet Styling (`OutfitContactSheetService.java`)**:
  - When recommending outfits with an active API key, the backend stitches up to 16 top-scored candidate garments into a single `1024×1024` numbered JPEG Contact Sheet (`#1..#N`) using pure JDK `BufferedImage`/`Graphics2D` and passes it to `visionModel` (`curateOutfitPlanWithContactSheet`) so the AI inspects actual fabrics, colors, prints, and silhouettes (with automatic fallback to text `chatModel` → deterministic engine).
- **Real-Photo OOTD Calendar (`CalendarView.vue`)**:
  - Toggleable `实拍 OOTD 墙 / 色卡日程` view; clicking any empty date opens inline real-photo OOTD check-in (`POST /api/outfit/history/ootd-checkin`) with optional AI garment auto-matching (`POST /api/vision/detect-items`), wardrobe item tagging (updating `wearCount` & CPW), photo replace/delete (`POST/DELETE /api/outfit/history/{id}/photo`), and inline **"AI 体检这套实拍"** (`POST /api/outfit/critique`).
- **AI Modeled Editorial Try-On Preview (`TryOnPreviewPanel.vue` + `AiModelConfigCard.vue`)**:
  - Users can configure `imageModel` (default `gpt-image-1`) and upload a personal/model reference photo (`POST /api/ai-config/model-reference`, magic-byte validated).
  - `POST /api/outfit/plans/{id}/try-on` tries OpenAI-compatible `/v1/images/edits` (multipart with user reference photo + real uploaded garment cutouts) and falls back cleanly to `/v1/images/generations` JSON; when no image API key is configured or upstream fails, it degrades gracefully to a color/style-matched editorial studio preview while exposing the exact constructed prompt.

---

## 3. Backend & Security Engineering Invariants

### 3.1 Multi-Tenant Isolation & Auth
- Every `/api/**` endpoint except `/api/auth/login`, `/api/auth/register`, `/api/health`, and static `/uploads/**` MUST pass through `JwtAuthInterceptor`.
- Extract current `userId` exclusively from `UserContextHolder.getUserId()` (never trust client-supplied `userId`).
- Every DB query, update, and delete on `wardrobe_item`, `outfit_plan`, `outfit_history`, `user_preference`, `user_ai_config`, and `inspo_like` MUST enforce `user_id = currentUserId`. Cross-user IDOR attempts MUST return business code `40301` (HTTP `403`).
- Passwords MUST be hashed with `BCryptPasswordEncoder` (`strength >= 10`).

### 3.2 Dynamic Model API Key (Frontend-Editable, Server-Enforced)
- Users configure OpenAI-compatible credentials (`providerName`, `baseUrl`, `apiKey`, `visionModel`, `chatModel`, `enabled`) via `PUT /api/ai-config`.
- Encrypt `apiKey` at rest with AES-256-GCM (`AiKeyCryptoService`); `GET /api/ai-config` MUST only return `apiKeyMasked` and `hasApiKey: boolean`.
- All LLM/VLM HTTP calls run strictly on the backend (`MultimodalLlmClient`), preserving stored keys when `apiKey` is left blank and degrading gracefully to the local engine on missing key or timeout.

### 3.3 Unified Response & Error Codes (`Result<T>`)
All REST responses follow `{ "code": 200, "message": "success", "data": ..., "timestamp": ... }`:
- `40001` (HTTP 400): Parameter validation failure
- `40002` (HTTP 400): Invalid image format / magic-byte mismatch / size > 10MB
- `40003` (HTTP 400): Duplicate username on registration
- `40101` (HTTP 401): Missing, expired, or invalid JWT
- `40102` (HTTP 401): Wrong username or password
- `40301` (HTTP 403): Cross-user unauthorized access (IDOR attempt)
- `42201` (HTTP 422): Multimodal model classified image as non-clothing (`isClothing=false`)
- `50201` (HTTP 502): Upstream multimodal LLM timeout or unparseable output

### 3.4 Image Validation, CPW Metrics & Recommendation Formula
- Validate uploaded files by **magic bytes** (JPEG / PNG / WEBP) and size (`<= 10MB`) with UUID filenames under per-user upload folders.
- **CPW (Cost-Per-Wear)**: `wardrobe_item.price` is nullable `DECIMAL(10,2)`. Item CPW is `price / wearCount` (when `wearCount > 0`) or `price` (when unworn); `GET /api/preferences` computes `totalWardrobeValue`, `avgCostPerWear`, `pricedItemCount`, `bestValueItemName/Cpw`, and `highestCpwItemName/Cpw`.
- **Vision endpoints (`VisionController`, all behind `JwtAuthInterceptor`, userId from `UserContextHolder`)**:
  - `POST /api/vision/recognize-item` — single garment (original + optional browser cutout, LLM attributes or local filename fallback).
  - `POST /api/vision/detect-items` — multi-garment detection for wardrobe ingestion (`file`, `sourceType`). Response `ItemsDetectionVo`: `originalImageUrl`, `items[]` (≤ 8; name / category / seasons / styleTags / material / `svgType` / `bbox` / `similarWardrobeName`), `usedRealLlm`, `notice`. `bbox` is `{x, y, w, h}` as **fractions of the image (0..1, top-left origin)**; `VisionRecognitionService.normalizeBoundingBox` accepts fractions, 0–100 percentages, 0–1000 grids and corner boxes, clamps to the image, and returns `null` for unusable boxes (client then keeps an illustration for that piece). Without an active model key nothing is stored and `items` is `[]` (the file is still magic-byte validated). `isClothing=false` or an empty list → `42201`.
  - `POST /api/vision/store-item-image` — persists one client-side crop (`file`) and optional browser cutout (`cutoutFile`) into the caller's `/uploads/user_{id}/` folder; a broken cutout degrades to the crop (`cutoutFallback=true`), a broken crop is rejected with `40002`.
  - `POST /api/vision/analyze-inspiration` — street-snap breakdown with shopping matches (mode `街拍找同款`).
- **Personalized Recommendation Formula (PRD §4.3)**:
$$S(i) = 0.30 \cdot \text{TempMatch}(i, T) + 0.25 \cdot \text{StylePref}(i, P) + 0.15 \cdot \text{ColorPref}(i, P) + 0.30 \cdot \text{SceneMatch}(i, C) - 0.15 \cdot \text{RecentWearPenalty}(i, H)$$

---

## 4. Development & Verification Commands

### Backend (Spring Boot 3)
```powershell
cd backend
mvn spring-boot:run                                  # Local dev (H2 MySQL-mode file DB)
mvn spring-boot:run "-Dspring-boot.run.profiles=mysql"  # With Docker MySQL 8.0
mvn test                                             # Full integration & security test suite
```

### Frontend (Vue 3 + Vite + TS)
```powershell
cd frontend
pnpm install
pnpm dev        # http://localhost:5173 (proxies /api and /uploads to :8080)
pnpm build      # Type-check + production bundle verification
```

### Pre-Commit / Post-Optimization Checklist
1. Verify `mvn test` passes (JWT auth, `40301` IDOR isolation, `40002` magic-byte check, recommendation scoring, encrypted AI config, CPW calculation, China Inspo feed/like isolation, and `detect-items` / `store-item-image` auth, magic-byte, no-key and bbox-normalization cases).
2. Verify `pnpm build` completes cleanly with zero TypeScript or Vite bundling errors.
3. Visually verify in local Chrome (`chrome-devtools` MCP) that the Alta pure-white gallery canvas (`#FFFFFF`), centered floating Liquid Glass Dock + black `+` button, `/inspo` 3-layer flow (Grid/Top/Brands → Look Modal → Taobao/JD Piece Modal), and CPW metrics render cleanly with zero console errors or broken images.

---

## 5. Browser & Chrome DevTools MCP Workflow (Non-Isolated Local Chrome)

Whenever verifying UI/layout (`http://localhost:5173`) or inspecting live web targets:
1. Prefer globally configured `chrome-devtools` MCP (`--autoConnect` to local Chrome): start with `list_pages`, then `new_page` / `navigate_page` → `take_snapshot` / `take_screenshot` / `evaluate_script` / `list_console_messages`.
2. Only fall back to the built-in `browser` subagent when `chrome-devtools` MCP is unavailable.

---

## 6. Real-Photo Library Does Not Travel with Git

Xiaohongshu OOTD cards (`community_post.source_type = xhs_sync`) are written straight into whichever database the running backend is using, via `POST /api/community/ingest`. They are **not** in the PR, the Docker image, or the seed SQL. A fresh environment only has the built-in flat-lay seeds until someone replays the library. Covers are content-addressed files under `backend/uploads/community/` (`/uploads/community/xhs_<sha>.webp`); the H2 file is `backend/data/ai_wardrobe.mv.db`. Neither directory is committed.

The deployed stack is the Aliyun ECS from `scripts/deploy-aliyun.ps1` (SSH host `smart_campus`, host port `8680`, upload volume `/opt/alta_wardrobe/uploads`). That host is the test / online environment for this repo. Moving the local library there:

1. Local backend is up (`mvn spring-boot:run`, default `http://127.0.0.1:8080`) and `backend/uploads/community/` still has the cover files.
2. The target already has the seeded `demo_user` (credentials in `tools/xhs-sync.config.json`, overridable with `ALTA_USERNAME` / `ALTA_PASSWORD`).
3. Replay published `xhs_sync` posts only. Deleted posts are not in the public feed, so they stay deleted.

```powershell
node tools/replay-community.mjs --to http://<ecs-host>:8680
```

The script reads posts from `--from` (default `tools/xhs-sync.config.json` → `altaBaseUrl`), attaches each cover as `imageBase64`, and posts batches of 4 to the target `/api/community/ingest`. The target dedupes on `externalNoteId`: a second run updates like-counts and source links, it does not insert a second card or a second file. `sourceUrl` is kept so each card still points at the original note.

Xiaohongshu images belong to their authors. This library is a local cache plus a source link. Confirm the usage terms before a public launch. Do not commit `backend/data/` or `backend/uploads/`.
