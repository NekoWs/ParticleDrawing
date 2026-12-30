const repository = 'https://github.com/NekoWs/ParticleDrawing'
const viewer = 'https://nekows.github.io/ParticleViewer/'
const escape = text => text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;')
const paths = {
  search: '<circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/>',
  previous: '<path d="M20 12H4m7-7-7 7 7 7"/>',
  next: '<path d="M4 12h16m-7-7 7 7-7 7"/>',
  external: '<path d="M5 19 19 5M6 5h13v13"/>',
  copy: '<rect x="8" y="8" width="13" height="13" rx="2"/><path d="M15 4V3H3v12h1"/>',
  reset: '<path d="M3 11a9 9 0 1 1 2 7M3 4v7h7"/>',
  play: '<path d="M6 4v16l13-8Z"/>',
  menu: '<path d="M3 6h18M3 12h18M3 18h18"/>',
  close: '<path d="m5 5 14 14M19 5 5 19"/>',
  edit: '<path d="m3 21 5-1L21 7l-4-4L4 16Zm11-15 4 4"/>',
  translate: '<path d="M2 5h13M8 2v3M4 8q2 6 8 8M12 5q-1 7-10 12m10 4 5-13 5 13m-8-4h6"/>',
}
const icon = id => `<svg aria-hidden="true" viewBox="0 0 24 24">${paths[id]}</svg>`

function highlight(code) {
  return code.split(/("[^"\n]*"|#[a-f0-9]{6,8}\b|\/?pdraw\b|\b(?:draw|particle|at|as|also|then|look|life|color|count|radius|size|from|to|enter|axis|emitter|compose|delay|stagger)\b|-?(?:\b\d+|\.\d+)(?:\.\d+)?)/gi)
    .map((word, i) => i % 2 ? `<span class="${word.match(/^["#]/) ? 'str' : word.match(/^[\d.-]/) ? 'num' : 'kw'}">${escape(word)}</span>` : escape(word))
    .join('')
}

function previewPanel(t, ring) {
  const slider = (key, label, min, max, step, value) => `<label>${label}<output>${value}</output>
    <input type="range" name="${key}" min="${min}" max="${max}" step="${step}" value="${value}"></label>`
  return `<div class="preview-panel" hidden>
    <div class="viewport" role="img" aria-label="${t('粒子预览，可拖动旋转','Particle preview. Drag to orbit.')}"></div>
    <div class="player">
      <button type="button" class="playback"></button>
      <input type="range" class="seek" min="0" step="0.1" value="0" aria-label="${t('播放位置','Playhead')}">
      <output class="time"></output>
    </div>
    ${ring ? `<div class="experiment">
      ${slider('radius', t('半径', 'Radius'), .5, 3, .5, 1.5)}
      ${slider('count', t('粒子数', 'Particles'), 12, 96, 12, 48)}
    </div>` : ''}
  </div>`
}

export const canPreview = kind => ['pdraw', 'pdraw-function', 'ring'].includes(kind)

export function codeBlock(kind, code, t) {
  const preview = canPreview(kind)
  if (kind === 'pdraw-function') kind = 'mcfunction'
  const command = preview || kind === 'chat' || kind === 'mcfunction'
  const label = kind === 'mcfunction' ? kind : preview || kind === 'chat' ? t('聊天栏', 'Chat') : kind
  const panel = preview ? previewPanel(t, kind === 'ring') : ''
  return `<div class="snippet"${preview ? ' data-playground' : ''}>
    ${kind === 'ring' ? panel : ''}
    <div class="bar"><span>${escape(label)}</span>
      ${preview ? `<button type="button" hidden class="toggle-preview" aria-expanded="false">${icon('play')}<span>${t('预览','Preview')}</span></button>
        <button type="button" hidden class="reset" title="${t('恢复原命令','Reset command')}" aria-label="${t('恢复原命令','Reset command')}">${icon('reset')}</button>
        <a href="${viewer}?command=${encodeURIComponent(code)}" target="_blank" rel="noopener">ParticleViewer ${icon('external')}</a>` : ''}
      <button type="button" class="copy" hidden>${icon('copy')}<span>${t('复制', 'Copy')}</span></button>
    </div>
    <pre tabindex="0"><code>${command ? highlight(code) : escape(code)}</code></pre>
    ${preview ? '<div class="editor"></div><div class="diagnostics" role="status"><div class="issue" hidden></div></div>' : ''}
    ${kind !== 'ring' ? panel : ''}
  </div>`
}

export function layout({ page, group, book, article, t, link, lang, previous, next, base, root }) {
  const title = escape(page.title)
  const alt = t('en', 'zh')
  const search = t('搜索文档', 'Search docs')
  const neighbor = (target, direction, label) => target ? `<a class="${direction}" href="${link(target.id)}">
    <span>${label}</span>${icon(direction)}<strong>${escape(target.title)}</strong></a>` : ''
  const toc = page.sections.map(({ label, hash }) => `<a href="#${hash}">${escape(label)}</a>`).join('')
  return `<!doctype html>
<html lang="${t('zh-CN','en')}">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="theme-color" content="#0c0c12">
  <title>${title} · ParticleDrawing ${t('文档','Docs')}</title>
  <meta name="description" content="${escape(page.description)}">
  <link rel="alternate" hreflang="${t('en','zh-CN')}" href="${link(page.id, alt)}">
  <link rel="icon" href="${root}assets/cube.svg" type="image/svg+xml">
  <link rel="stylesheet" href="${base}guide.css">
  <script type="module" src="${base}guide.js"></script>
  ${page.interactive ? `<link rel="stylesheet" href="${base}pv/editor.css">
  <script type="module" src="${base}pv/playground.js"></script>` : ''}
</head>
<body data-base="${base}" data-book="${link('start')}">
  <a class="skip" href="#article">${t('跳到正文','Skip to content')}</a>
  <header>
    <div class="top">
      <a class="brand" href="${root}"><img src="${root}assets/cube.svg" alt="" width="32" height="34">ParticleDrawing</a>
      <a class="docs" href="${link('start')}">${t('文档','Docs')}</a>
      <button type="button" class="find" hidden aria-label="${search}">${icon('search')}<span>${search}</span><kbd>Ctrl K</kbd></button>
      <a class="viewer" href="${viewer}">ParticleViewer ${icon('external')}</a>
      <a class="language" href="${link(page.id, alt)}" hreflang="${alt}" aria-label="${t('English','简体中文')}">${icon('translate')}${t('EN','中文')}</a>
    </div>
  </header>
  <div class="shell">
    <aside>
      <details id="menu" open>
        <summary>${icon('menu')}${t('文档目录','Browse docs')}<span>${group.label}</span></summary>
        <nav aria-label="${t('文档目录','Documentation')}">
          ${book.map((chapter, i) => `<div class="chapter">
            <h2><i>0${i+1}</i>${chapter.label}</h2>
            ${chapter.pages.map(p => `<a href="${p.href}"${p.id === page.id ? ' aria-current="page"' : ''}>${escape(p.title)}</a>`).join('')}
          </div>`).join('')}
          <a class="compact-viewer" href="${viewer}">ParticleViewer ${icon('external')}</a>
        </nav>
      </details>
    </aside>
    <main id="article">
      <div class="crumb"><a href="${link('start')}">${t('文档','Docs')}</a> / <span>${group.label}</span></div>
      <details class="local"><summary>${t('本页内容','On this page')}</summary>${toc}</details>
      <article>${article}</article>
      <div class="end"><a href="${repository}/edit/master/site/${page.source}">${icon('edit')}${t('在 GitHub 上编辑此页','Edit on GitHub')}</a>
        ${page.interactive ? `<a class="credits" href="${base}pv/NOTICE.txt">ParticleViewer · ${t('源码和许可','Source & licenses')}</a>` : ''}
        <a href="#article">${t('回到顶部','Back to top')} ↑</a></div>
      <nav class="neighbors" aria-label="${t('继续阅读','Keep reading')}">${neighbor(previous, 'previous', t('上一篇', 'Previous'))}${neighbor(next, 'next', t('下一篇', 'Next'))}</nav>
    </main>
    <nav class="toc" aria-label="${t('本页内容','On this page')}">
      <strong>${t('本页内容','On this page')}</strong>${toc}
      <a class="download" href="${root}#download">${t('下载模组', 'Download mod')} ${icon('external')}</a>
    </nav>
  </div>
  <dialog aria-label="${search}">
    <form method="dialog">${icon('search')}<input type="search" autocomplete="off" autofocus aria-label="${search}" placeholder="${search}…">
      <button type="submit" aria-label="${t('关闭','Close')}">${icon('close')}</button></form>
    <div class="results"></div>
  </dialog>
  <div role="status" class="sr"></div>
</body>
</html>`
}
