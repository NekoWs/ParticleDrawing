# ParticleDrawing 网站

首页和文档一起发布到 [GitHub Pages](https://nekows.github.io/ParticleDrawing/)。文档由 Markdown 生成静态 HTML。正文、目录、示例与翻页链接在关闭 JavaScript 时仍可阅读。

## 本地预览

在 `site/` 中使用 Node.js 22.18 或更新版本。

```sh
npm ci --ignore-scripts
npm run build
npm run preview
```

打开终端显示的地址。中文入口是 `/docs/`，英文入口是 `/docs/en/`。改完源文件后重新构建并刷新。`build/` 是生成目录，构建时会重建，勿在其中编辑。

## 改文档

- 每个主题在 `content/zh/` 和 `content/en/` 各有一个同名 Markdown 文件。首行一级标题，随后一段简介。二级标题生成页内目录、搜索条目和语言切换时共用的锚点。
- 两份译文的二级标题要按同一顺序排列，代码块保持一致。站内链接写成 `[组动作](motion.md)`，构建时自动定位到对应语言。外链用完整 HTTPS 地址。
- 新增主题时将文件名去掉 `.md`，加入 `build.mjs` 的 `chapters`。侧栏、上一篇、下一篇和搜索索引由同一份顺序生成。首页入口使用 `docs/` 开头的链接，`site.js` 会随语言切换。
- `guide/layout.mjs` 管页面结构，`guide/guide.css` 管外观，`guide/guide.js` 管目录、搜索和复制。搜索在浏览器本地执行，第一次打开时按语言读取索引。

| Markdown 代码块标记 | 用途 |
| --- | --- |
| `pdraw` | 带斜杠、最多 256 字符的单行命令，启用 PV 编辑和预览 |
| `pdraw-function` | 不带斜杠、可独立运行的一组函数命令，启用 PV 编辑和预览 |
| `ring` | 入门圆环，自动展开并联动 `radius` 和 `count` |
| `chat`、`mcfunction` | 需要真实世界、素材或前置状态的命令，保留高亮和复制 |
| `kotlin`、`java`、`json`、`text` 等 | 普通可复制代码 |

`datapacks.md` 中的 `{{ring-packs}}` 展开为版本表。`guide/packs.mjs` 读取页面里的两段 `mcfunction`，按播放、清理的顺序打包。支持新游戏版本时更新 `formats`，同时核对安装说明。

## ParticleViewer

首页和文档通过 `package.json` 和锁文件固定 [ParticleViewer](https://github.com/NekoWs/ParticleViewer) 的提交。`guide/playground.js` 挂载 PV 的独立编辑器，`guide/player.js` 按需加载视口、时间轴及绘制或场景运行时。编辑、预览、复制和打开完整编辑器共用同一份命令。

首页展示区接近视口时才加载 `showcase-player.js`。四组特效按 `index.html` 中的按钮顺序轮播，每组 10 秒。切换时，网页按粒子序号在两组之间做形变。复制到游戏的单条指令只播放所选特效。修改 `showcase.js` 中的公式时，保持各组粒子数相同、首尾姿态一致，取景参数在 `showcase-player.js` 的 `shots` 中。

升级时先确认 PV 提交已推送，再在本目录更新依赖，将 `<commit>` 换成完整提交号。`.npmrc` 允许 npm 12 获取这里直接声明的源码包。锁文件应包含公开下载地址和完整性校验值。

```sh
npm install --save-dev --save-exact --ignore-scripts "particle-viewer@https://codeload.github.com/NekoWs/ParticleViewer/tar.gz/<commit>"
npm run build
npx playwright install chromium webkit
npm test
```

构建会核对两种语言的页面、链接、章节数量和示例，调用 PV 检查交互命令和首页命令。浏览器测试覆盖桌面和窄屏的编辑、预览、搜索及切换语言。修改命令后还要在对应版本的游戏中验证，特别是涉及实体、资源包或权限的示例。

## 发布

推送 `master` 中的 `site/` 或 `.github/workflows/pages.yml` 变更会触发 Pages 工作流，仅上传 `site/build/`。部署后可把环境变量 `SITE_URL` 设为以斜杠结尾的线上首页地址再执行 `npm test`。
