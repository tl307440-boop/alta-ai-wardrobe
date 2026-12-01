# ALTA · 小红书真人穿搭一键同步扩展（Chrome Extension）

### 安装步骤（30 秒完成）
1. 在 Chrome 地址栏打开 `chrome://extensions/`
2. 打开右上角 **「开发者模式」**
3. 点击 **「加载已解压的扩展程序」**，选择目录 `d:\tl\tools\alta-xhs-extension`
4. 在 ALTA 前端 `http://localhost:5173/inspo` 点右上角 **`+ 同步`**，点击 **「复制登录 Token」** 并粘贴到扩展弹窗即可长期使用。

### 为什么需要用浏览器扩展 / 书签 / 本地脚本？
- 小红书网页端有登录态、个性化推荐流与图片防盗链，通过你在自己已登录 Chrome 中的扩展一键同步，或使用 `node tools/sync-xhs.mjs` 连接本机浏览器，即可安全、合法地将你喜欢的小红书实拍转存到 ALTA `/uploads/community/` 目录，彻底防止外链过期裂图。
