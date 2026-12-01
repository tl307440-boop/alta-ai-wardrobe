# 《ALTA · 智搭衣橱》技术架构与答辩指南（甲方可读版）

> **系统全称**：ALTA · 智搭衣橱 —— 基于多模态大模型与个性化推荐的智能数字衣橱系统  
> **适用对象**：项目甲方 / 产品负责人 / 毕业与项目答辩汇报  
> **线上测试环境**：`http://47.111.163.151:8680`（阿里云轻量应用服务器 2 vCPU / 2GB RAM Docker 部署）

---

## 一、三分钟讲清项目：我们在解决什么问题？

传统衣橱/穿搭类产品通常卡在三个痛点：**录入太麻烦（用户拍一张照片要手动填 5 个字段）、推荐不贴地气（没大模型 Key 就瘫痪，或只看文字不懂面料版型）、种草与试穿脱节（看到好看穿搭不知道穿在自己身上什么样）**。

**ALTA · 智搭衣橱**围绕「**极简录入 → 智能搭配 → 虚拟试穿 → 资产统计与导购**」构建了完整闭环：

1. **拍照 / 截屏秒级数字化（端云协同抠图）**：上传一张全身穿搭或电商拼图，浏览器端先通过轻量视觉模型把上衣、下装、鞋履、包袋、配饰拆分成独立透明抠图；若配置了云端多模态模型（VLM），则并行识别精准名称、材质、季节与风格标签，**零 API Key 也能正常抠图录入**。
2. **听得懂温度、场景与审美的搭配引擎**：结合实时天气（Open-Meteo）、自然语言场景（如「明天互联网面试」「辣妹夜店出街」）、身材色季偏好与 7 天穿着惩罚函数推荐穿搭，并通过「**视觉拼版图（Contact Sheet）**」让大模型真正“看见”衣服颜色与廓形。
3. **1:1 虚拟试穿 + 全站泛化 Remix 试搭**：支持上传本人全身照或选用棚拍模特，通过阿里云百炼多图融合模型把最多 5 件衣服真实穿在模特身上并自动 VLM 质检打分；看到灵感广场或街拍里心仪的搭配，可一键「**抠图进画板试穿（Remix）**」，先以非污染草稿试穿混搭，满意后再跳转淘宝/京东/1688/拼多多/小红书购买或正式收入衣橱。
4. **Indyx 风格 CPW（单次穿着成本）资产管理**：记录购入价与实拍穿搭日历后，自动计算每件衣服的 **Cost-Per-Wear（CPW）** 与闲置率，帮你发现“最值回票价的主力单品”和“该被唤醒的压箱底单品”。

---

## 二、总体系统架构与技术选型

系统采用 **前后端分离 + 端云协同 AI + Docker 容器化单机微集群** 架构，兼顾高交互体验与 2GB 低配云主机的稳定运行。

```mermaid
flowchart TD
    U["用户浏览器 (Desktop / Mobile SPA)"] -->|"静态资源 & /api & /uploads 反代"| NG["Nginx 反向代理容器 (web :8680)"]

    subgraph Frontend["前端渲染与浏览器边缘 AI (Vue 3.5 + TypeScript + Vite 5)"]
        UI["UI 画廊层 (Tailwind CSS + Pinia + Vue Router 4)"]
        ORT["边缘分割引擎 (onnxruntime-web 1.21.0 + SegFormer-B2-Clothes WASM)"]
        CUT["单品兜底抠图 (@imgly/background-removal 1.5.5)"]
        CANVAS["无限空间平铺拼贴引擎 (HTML5 Canvas + 磁吸对齐)"]
    end

    U --- Frontend
    NG -->|"转发 /api/** 请求"| BE["Spring Boot 3.2.12 后端容器 (Java 17/21 + MyBatis-Plus 3.5.7)"]

    subgraph Backend["核心业务与服务端安全架构"]
        SEC["安全拦截层 (JJWT 0.12.6 + BCrypt + AES-256-GCM 密钥库)"]
        REC["推荐与试穿编排 (OutfitRecommendationService + ContactSheet + TryOnJobService)"]
        VIS["视觉识图与导购 (VisionRecognitionService + CommerceMatchService)"]
        MEDIA["按需缩略图与存储 (MediaThumbnailController + StorageService 魔数校验)"]
    end

    BE --- Backend
    BE -->|"JDBC 连接池"| DB[("MySQL 8.0 持久化库 (本地开发支持 H2)")]
    BE -->|"本地卷挂载 ./uploads"| FS[("本地媒体存储 (原图 / 抠图 / 试穿图 / .thumbs 缓存)")]
    BE -->|"天气与坐标缓存"| WX["Open-Meteo 实时天气 API"]
    BE -->|"OpenAI 兼容接口 (Chat / Vision / Image)"| LLM["多供应商大模型路由 (DashScope / DeepSeek / OpenAI / 中转站)"]
    BE -->|"多图融合 VTON 接口"| VTON["阿里云百炼 VTON (qwen-image-2.1 / 3.0-pro / wan2.7)"]
    SYNC["tools/ 小红书实拍同步与跨环境回放脚本 (Node.js)"] -->|"POST /api/community/ingest"| NG
```

### 核心技术栈清单（答辩对照表）

| 层级 | 核心技术与版本号 | 在本系统中的职责与选型理由 |
| :--- | :--- | :--- |
| **前端框架** | **Vue 3.5.13** (`<script setup>`) + **TypeScript 5.6** + **Vite 5.4** | 强类型保障复杂状态（画板坐标、多件抠图、异步任务）不出错；Vite 5 构建体积小，配合路由懒加载首屏加载快 |
| **状态与样式** | **Pinia 2.2** + **Vue Router 4.4** + **Tailwind CSS 3.4** | 精确控制极简黑白画廊视觉 Token（`#FFFFFF` 纯白画布 + 液态毛玻璃 Dock），跨标签页保留任务状态 |
| **浏览器边缘 AI** | **ONNX Runtime Web 1.21.0** + **SegFormer-B2-Clothes** (`@imgly/background-removal` 1.5.5) | 把 18 类人体服饰语义分割直接放到用户浏览器 WASM 运行：**省去服务器 GPU 成本、零 API Key 可用、隐私不出端** |
| **后端核心** | **Spring Boot 3.2.12** (Java 17/21) + **MyBatis-Plus 3.5.7** | 成熟的 MVC 分层与条件构造器；支持 **MySQL 8.0（生产）** 与 **H2 MySQL 模式（本地免装库开发）** 无缝切换 |
| **鉴权与加密** | **JJWT 0.12.6** + Spring Security Crypto (**BCrypt**) + JDK **AES-256-GCM** | 无状态 JWT 认证；用户自定义大模型 API Key 在服务端用随机 IV 的 AES-GCM 密文落库，前端永远只拿脱敏掩码 |
| **图像处理** | Pure-JDK **`BufferedImage` / `Graphics2D`** + **TwelveMonkeys `imageio-webp` 3.12.0** | 无需在服务器安装 Python/OpenCV 等重型原生库，纯 Java 完成 WebP 解码、白底转化、12 宫格 Contact Sheet 与缩略图缓存 |
| **容器部署** | **Docker + Docker Compose**（MySQL 384M + Java `-Xmx224m` 384M + Nginx 64M） | 专门针对 2 vCPU / 2GB 轻量服务器做过 JVM `SerialGC` 与 InnoDB 缓冲池调优，稳定 coexistence 不 OOM |

---

## 三、五大核心技术亮点详解（答辩重点）

### 亮点 1：端云协同的「一图多拆 + 局部精修」视觉流水线

这是区别于普通“单件拍图识别”项目的核心工程亮点。用户上传一张包含全身穿搭或小红书长截图的照片后，系统不是简单调一次接口了事，而是执行 **本地前端语义分割 + 云端 VLM 并行识别** 的混合流水线：

```mermaid
sequenceDiagram
    actor User as 用户
    participant Web as 前端工作台 (VisionStudioView)
    participant Edge as 本地 WASM (SegFormer-B2-Clothes)
    participant API as 后端服务 (VisionController)
    participant VLM as 云端多模态大模型

    User->>Web: 上传穿搭全身照 / 拼图截图
    par 并行双通道处理
        Web->>Edge: 运行 18 类服装语义分割
        Edge-->>Web: 输出连通域 Mask + 边缘柔化透明 PNG 抠图 + 主色提取
    and
        Web->>API: POST /api/vision/detect-items (若已配置模型 Key)
        API->>VLM: 识别单品名称 / 品类 / 季节 / 风格 / 归一化 BBox (0..1)
        VLM-->>API: 返回结构化 JSON + 与用户个人衣橱去重比对
        API-->>Web: 返回 ItemsDetectionVo
    end
    Web->>Web: IoU 与品类融合匹配 (本地真抠图 + 云端语义标签)
    User->>Web: 点击「魔法棒精修」或「添加到衣橱 / 先去画板试穿」
    Web->>API: POST /api/vision/store-item-image (魔数校验落盘)
    API-->>User: 返回 /uploads/user_{id}/cutout_*.png
```

> [!TIP]
> **答辩加分点**：为什么一定要做 **SegFormer 本地优先**？
> 1. **成本与容错**：即使系统没有配置任何外部视觉模型 API Key，本地 ONNX 仍能独立完成上衣/裙装/裤装/鞋/包的抠图分割，**核心功能永不空转**；
> 2. **坐标对齐与交互精修**：BBox 采用归一化坐标，配合 `CutoutMaskEditorModal` 画笔擦除/恢复蒙版，解决了大模型给框不准导致抠图残缺的行业常见痛点；
> 3. **禁止落库 `data:` Base64**：所有确认保存或送去试穿的抠图都会经 `POST /api/vision/store-item-image` 做魔数校验后存为静态文件，不撑爆数据库字段。

---

### 亮点 2：可解释推荐算法 +「Visual Contact Sheet（视觉索引单）」

很多基于 LLM 的推荐系统直接把几百件衣服的 JSON 文字列表丢给大模型，不仅费 Token，而且大模型根本看不出两件衣服的色调、材质和印花到底搭不搭。

ALTA 采用了 **「规则评分粗排 + 纯 JDK 拼图看片 + 风格聚类防混搭 + 确定性引擎兜底」** 四重机制：

1. **五维可解释推荐公式（初筛候选池）**：
   $$S(i) = 0.30 \cdot \text{TempMatch}(i, T) + 0.25 \cdot \text{StylePref}(i, P) + 0.15 \cdot \text{ColorPref}(i, P) + 0.30 \cdot \text{SceneMatch}(i, C) - 0.15 \cdot \text{RecentWearPenalty}(i, H)$$
   - **TempMatch (30%)**：根据实时气温 $T$ 与单品厚度、季节匹配；
   - **StylePref (25%) & ColorPref (15%)**：结合用户长期偏好与换衣反馈学习到的色彩/搭配权重（`learned_color_scores`、`learned_pair_scores`）；
   - **SceneMatch (30%)**：与自然语言需求/场景关键词契合度；
   - **RecentWearPenalty (-15%)**：近 7 天穿过的单品自动降权，避免天天推同一件（开启「盘活闲置」模式则会给低穿着次数单品加权）。
2. **Visual Contact Sheet 视觉拼版（[OutfitContactSheetService.java](file:///d:/tl/backend/src/main/java/com/wardrobe/service/OutfitContactSheetService.java)）**：
   - 将高分候选单品（最多 12 件，配额涵盖外套/上衣/连衣裙/下装/鞋/包/配饰）用纯 Java `Graphics2D` 拼成一张带 `[#1]..[#12]` 编号标签的白底网格大图（`data:image/jpeg`）；
   - 仅用 **1 次多模态 VLM 请求**，让大模型同时“看到”实物抠图，从而输出真正和谐的色彩与质感组合；若无实物图则自动退化为精确的 `colorHex` 色块渲染。
3. **风格聚类互斥与一穿式校验（`STYLE_CLUSTERS`）**：
   - 内置 7 大风格簇（如甜美少女/萝莉、暗黑哥特、高街甜酷、JK 制服、职场通勤等）正负向关键词拦截，防止“职场西装硬配萝莉蓬蓬裙”；连衣裙（`dress`）与上下装（`top`/`bottom`）自动互斥，穿长裤时默认不乱搭丝袜，保障搭配常识正确。

---

### 亮点 3：异步持久化 VTON 虚拟试穿 + VLM 质检自修复

AI 试穿生图通常耗时 20–90 秒，如果做成普通同步 HTTP 请求，用户一旦切换页面或刷新浏览器就会丢失进度并重复扣费。

- **后台任务持久化与幂等防重（[TryOnJobService.java](file:///d:/tl/backend/src/main/java/com/wardrobe/service/TryOnJobService.java)）**：
  - 提交生图立即落库 `try_on_job`（状态 `PROCESSING`），同一 `(userId, planId)` 若已有进行中任务直接复用，**防止连点导致双倍扣费**；
  - 由 `Executors.newFixedThreadPool(4)` 异步执行，前端通过全局悬浮胶囊与进度条跨页面追踪；若服务重启导致任务中断，启动监听器（`ApplicationReadyEvent`）自动回收为 `FAILED`；超过 6 分钟无响应自动超时回收。
- **白底 JPEG Base64 直传（破解内网/Localhost 不可回源难题）**：
  - 本地开发或内网环境下，第三方云厂商无法从 `http://localhost:8080/uploads/...` 拉取图片。系统在服务端调用 TwelveMonkeys WebP 解码与 `StorageService` 将模特照和最多 5 件单品自动缩放、填充纯白背景并转为 JPEG Base64 直传百炼（`DashScopeVtonClient`），本地与线上无需公网域名即可 1:1 实穿。
- **VLM 自动质检与缺件重绘闭环**：
  - 生成成图后，可选调用视觉模型对照原单品逐件打分（`qualityScore`），如果发现“手提包漏画”或“丝袜变成光腿”，自动提取 `missingSlots` 并拼接针对性修复指令 `correctionHint` 自动重画一次，并生成逐件穿着状态报告（`1:1 实穿 / 文字融入 / 未呈现`）。
- **封面与单品双向同步**：
  - 在「近期生成记录」查看任何历史试穿图时，下方单品对照区同步切换为该记录真实所穿单品；点击「**设为本套封面**」时，后端 `applyJobAsCover` 同步更新目标方案的 `itemIds`、`collageLayout` 与 `themeTitle`，保证画板与首页「今日穿搭」图货 100% 一致。

---

### 亮点 4：全站泛化的「抠图进画板试穿（Remix）」双轨模式

为了实现 **“Try Before You Buy（先试穿后购买）”**，系统将「纯衣橱复刻」与「全站泛化 Remix」做了清晰解耦：

- **双轨按钮设计**：
  - 「**用我的衣橱复刻**」：从用户现有衣橱中挑选最接近的单品还原灵感造型；
  - 「**抠图进画板试穿（Remix）**」：在 **灵感实拍弹窗、品牌造型弹窗、街拍找同款、抠图录入工作台** 4 个入口均接入同一套流水线，直接把原图抠出的衣服送入 `/lookbook` 画板。
- **非污染草稿机制（`sourceType = 'remix_draft'`）**：
  - 送入画板的抠图单品虽然具有完整实体 ID（可以直接拖进自由拼贴画布、参加 VTON 1:1 上身试穿），但在数据库查询上通过 `source_type != 'remix_draft'` **自动隔离于正式衣橱、CPW 资产统计与日常推荐池之外**；
  - 在画板侧边栏可随时用衣橱已有单品局部「换一件」混搭，也可以点「**买原同款 · 5 平台比价**」（淘宝 / 京东含预算筛选、1688、拼多多、小红书 + 白底图导出拍立淘），试穿满意后点「**正式收入衣橱**」（`POST /api/wardrobe/items/{id}/promote`）转为正式资产。

---

### 亮点 5：高并发友好架构 —— 按需缩略图缓存、多主站配置库与多租户安全

1. **按需缩略图压缩 + 高清原图按需加载（[MediaThumbnailController.java](file:///d:/tl/backend/src/main/java/com/wardrobe/controller/MediaThumbnailController.java) + [ImageLightboxModal.vue](file:///d:/tl/frontend/src/components/ImageLightboxModal.vue)）**：
   - 试穿成图与原图往往高达 1.5–3 MB，若 20 多条历史条与瀑布流直接加载原图会导致浏览器卡顿并拖垮小带宽服务器；
   - 新增 `GET /api/media/thumb?path=...&w=240|360|480|720&q=78`：首次请求由 JDK 缩放并缓存至 `uploads/.thumbs/`（命中 `Cache-Control: immutable` + `ETag`），**智能检测透明通道**（照片压缩为 ~25KB JPEG，透明衣物抠图保留 Alpha 通道输出轻量 PNG，WebP 原样透传）；点击任意大图再弹出支持滚轮缩放、拖拽、切换与下载的原图 Lightbox。
2. **多通道 AI 路由 & 多供应商加密存档 Vault（[AiConfigService.java](file:///d:/tl/backend/src/main/java/com/wardrobe/service/AiConfigService.java)）**：
   - 将「搭配推理（Chat）」「视觉识图（Vision）」「通用生图（Image）」「专业试衣（VTON）」拆成 4 条可独立覆盖的通道（例如推理用 DeepSeek 官方，识图和生图走中转站或百炼）；
   - 通过 `provider_profiles_json` 为每个站点独立保存 `AES-256-GCM` 加密 Key 与模型名，切换预设自动回填历史配置，**且不同 Host 之间 Key 严格隔离绝不跨站透传**。
3. **企业级基础安全底线**：
   - **认证与防越权（IDOR）**：全部业务 `/api/**` 受 `JwtAuthInterceptor` 保护，所有增删改查强制绑定 `UserContextHolder.getUserId()`，越权访问统一拦截并返回业务码 `40301`（HTTP 403）；
   - **密码与上传校验**：`BCryptPasswordEncoder` 哈希加盐存储密码；文件上传强制校验 **JPEG / PNG / WEBP 真实文件魔数**与 `<= 10MB` 限制，防止改后缀伪装脚本上传（返回 `40002`）。

---

## 四、数据库核心设计（13 张表 E-R 结构）

系统核心围绕用户、衣橱资产、搭配生成与试穿任务、灵感社区四大域建模（支持 MySQL 8.0 与 H2 并在 `SeedDataInitializer` 中内置启动幂等列迁移）：

```mermaid
erDiagram
    SYS_USER ||--|| USER_PREFERENCE : "1:1 个性化偏好与学习权重"
    SYS_USER ||--|| USER_AI_CONFIG : "1:1 加密模型路由与多主站配置库"
    SYS_USER ||--o{ WARDROBE_ITEM : "1:N 拥有衣物单品 (含价格/CPW/草稿隔离)"
    SYS_USER ||--o{ OUTFIT_PLAN : "1:N 搭配方案与拼贴坐标"
    SYS_USER ||--o{ OUTFIT_HISTORY : "1:N 穿搭日历与实拍OOTD"
    SYS_USER ||--o{ TRY_ON_JOB : "1:N 异步VTON试穿任务记录"
    SYS_USER ||--o{ AI_ASYNC_JOB : "1:N 棚拍重建/模特生成异步任务"
    SYS_USER ||--o{ COMMUNITY_POST : "1:N 实拍穿搭分享帖"
    OUTFIT_PLAN ||--o{ TRY_ON_JOB : "生成多版本试穿图与质检报告"
    OUTFIT_PLAN ||--o{ OUTFIT_HISTORY : "打卡记录每日穿着"
    COMMUNITY_POST ||--o{ COMMUNITY_LIKE : "用户点赞隔离"
    COMMUNITY_POST ||--o{ COMMUNITY_COMMENT : "尺码与穿搭评价"
    MOCK_PRODUCT }o..o{ OUTFIT_PLAN : "缺品平替与预算匹配"
```

| 业务域 | 核心数据表 | 关键字段说明 |
| :--- | :--- | :--- |
| **用户与配置** | `sys_user`、`user_preference`、`user_ai_config` | `user_preference` 记录身高、体型、色季、预算及交互学习到的 `learned_color_scores` / `learned_pair_scores`；`user_ai_config` 用 `provider_profiles_json` 分站加密存储密钥 |
| **衣橱与资产** | `wardrobe_item` | 记录品类、颜色、色号、季节、厚度、风格标签、原图/抠图 URL、`price`、`wear_count`、`last_worn_date` 及区分正式衣橱与画板草稿的 `source_type` |
| **搭配与试穿** | `outfit_plan`、`outfit_history`、`try_on_job`、`ai_async_job` | `outfit_plan` 保存 `item_ids`、自由拼贴 JSON `collage_layout` 与封面图；`try_on_job` 保存 VTON 生成记录与 `visual_report` 质检结果；`outfit_history` 按 `(user_id, wear_date)` 唯一打卡实拍 OOTD |
| **灵感与导购** | `community_post`、`community_like`、`community_comment`、`inspo_like`、`mock_product` | 支持小红书实拍同步去重（`external_note_id`）、穿搭拆解 JSON `worn_items_json` 及站内外 5 平台比价 |

---

## 五、质量保障与工程运维体系

1. **自动化测试验证**：后端 `mvn test` 包含 **33 个自动化集成与单元测试**（覆盖 JWT 鉴权、跨用户 IDOR `40301` 拦截、文件魔数校验 `40002`、AES-GCM 加解密与多主站 Vault 隔离、推荐公式打分、CPW 指标、VTON 分通道路由、按需缩略图与路径穿越拦截、`Remix` 草稿隔离与转正、跨方案封面单品同步）；前端 `vue-tsc --noEmit && vite build` 严格类型检查零错误通过。
2. **2GB 低配云主机优化经验（`docker-compose.prod.yml`）**：
   - **零远端构建压力**：在本地构建前后端 Docker 镜像后，通过 gzip 流式传输至服务器加载，避免 Maven / Vite 编译把 2GB ECS 内存打满宕机；
   - **精确内存配额**：MySQL 关闭 `performance_schema`、`innodb_buffer_pool_size=48M` 限制在 `384m`；Spring Boot JVM 使用 `-XX:+UseSerialGC -Xms64m -Xmx224m` 限制在 `384m`；Nginx 限制在 `64m`，整套系统与主机其余服务稳定共存。
3. **实拍素材跨环境同步**：小红书实时同步的真实女生穿搭图（`community_post.source_type = xhs_sync`）不写入 Git 仓库，而是通过 [replay-community.mjs](file:///d:/tl/tools/replay-community.mjs) 基于 `externalNoteId` 幂等回放到线上测试机。

---

## 六、答辩高频问题与参考回答（可直接照着讲）

**Q1：你们和淘宝拍照识图、或者直接让 ChatGPT 推荐穿搭有什么本质区别？**
> **答**：区别在三点：**第一是私有衣橱闭环**，外部工具不知道你柜子里有什么，我们先用本地 SegFormer + 云端 VLM 盘点你的数字衣橱，优先基于你的真实衣服搭配并计算每件衣服的 CPW 性价比；**第二是视觉拼版推理（Contact Sheet）**，我们把你衣橱里的候选照片拼成编号大图给多模态模型看，让 AI 真正结合颜色面料做搭配而不是盲猜文字；**第三是“先试穿再买”的 Remix 流程**，看到别人街拍好看可以直接抠图放进画板、用百炼 VTON 穿在自己模特身上看看合不合适，再决定去淘宝/京东购买。

**Q2：如果不配置付费大模型 API Key，系统是不是就废了？**
> **答**：**完全不会，系统做了全链路双层降级。** 录入抠图阶段，浏览器内置了本地 ONNX SegFormer-B2 服装分割与 `@imgly` 去背模型，断网/无 Key 也能一图拆多件并出透明抠图；推荐引擎在无外部 Key 时自动无缝降级到后端五维加权与风格聚类引擎；试穿与重构也具备预设样片降级路径。有 Key 时则全面激活 VLM 语义理解与 1:1 VTON 真实生图。

**Q3：用户把自己的大模型 API Key 填在网页上，会不会被别人盗用或泄露？**
> **答**：**我们在服务端做了三道防线。** 首先所有 Key 仅在保存时经 HTTPS/HTTP 提交到后端，后端使用随机 12 字节 IV 的 `AES-256-GCM` 算法加密后落库，查询接口永远只返回 `sk-W****W3jU` 这种掩码和布尔状态；其次我们做了多主站独立配置库，切换站点时绝不会把 A 站的 Key 错发给 B 站的 Base URL；最后所有数据查询强制经过 JWT 与租户 `userId` 校验，经过了跨用户 IDOR 自动化测试验证。

**Q4：在 2 核 2GB 的云服务器上跑 Java + MySQL + Nginx + 图像处理，怎么保证不卡死、不爆内存？**
> **答**：首先，**重计算的图像分割（SegFormer ONNX）全部下沉到了用户浏览器端执行**，服务器零 GPU 零重推理负载；其次，我们在服务端用**纯 Java `BufferedImage`** 处理拼图、白底转换和按需缩略图缓存（`uploads/.thumbs/`），原图动辄几 MB 的试穿照列表页只加载约 25KB 的缩略图，点开才加载高清原图；最后，在生产环境 Docker Compose 里我们为 MySQL（`innodb_buffer_pool=48M`）和 JVM（`-Xmx224m` + SerialGC）设置了严格内存上限，并在本地完成镜像编译打包后推送部署。

**Q5：看到小红书/街拍好看的衣服，只是想试着搭一下看看效果，直接存进数据库岂不是把用户衣橱弄乱了？**
> **答**：为了解决这个问题，我们在设计全站通用 `Remix` 时专门引入了 **`remix_draft` 非污染草稿状态**。抠图进画板试穿的单品拥有完整结构，可以自由拖拽拼贴和进行 AI 试穿，但在后端接口层面被衣橱列表、CPW 成本统计和日常推荐自动过滤；只有当用户试穿满意、主动点击「正式收入衣橱」按钮后，状态才会升级为正式单品。
