import { cpSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, posix } from 'node:path'
import { fileURLToPath } from 'node:url'
import assert from 'node:assert/strict'
import { build, runnerImport } from 'vite'
import MarkdownIt from 'markdown-it'
import { packTable, packLinks, writePacks } from './guide/packs.mjs'
import { commands } from './showcase.js'
import { layout, codeBlock, canPreview } from './guide/layout.mjs'

process.chdir(dirname(fileURLToPath(import.meta.url)))

// The order here also controls previous/next and search ranking.
const chapters = [
  ['快速上手', 'Getting started', ['start', 'install', 'viewer', 'commands', 'geometry', 'appearance']],
  ['进阶创作', 'Building effects', ['motion', 'morph', 'emitters', 'datapacks', 'assets', 'lighting', 'camera']],
  ['高阶用法', 'Advanced techniques', ['formulas', 'compose', 'recipes', 'bindings', 'runtime', 'animation']],
  ['模组开发', 'Mod development', ['api', 'groups', 'effects']],
  ['参考与排错', 'Reference', ['reference', 'performance', 'troubleshooting']],
]
const ids = chapters.flatMap(c => c[2])
const locales = ['zh', 'en']
const directory = (lang, id) => posix.join('docs', lang === 'en' ? 'en' : '', id === 'start' ? '' : id)
const pathTo = (from, to) => (posix.relative(from, to) || '.') + '/'
const md = new MarkdownIt({ html: false })
const signature = new Map()
const { module: { checkPreview } } = await runnerImport('./guide/verify.mjs', {
  configFile: false, ssr: { noExternal: true },
})
let members
for (const [name, code] of Object.entries(commands)) {
  assert(code.length <= 256, `showcase: ${name} exceeds chat limit`)
  const model = checkPreview(code, name)
  const first = model.frame(0).points
  members ??= first.length
  assert(members > 0 && first.length === members, `showcase: ${name} cannot morph by index`)
  for (let tick = 1; tick < model.duration; tick++) {
    const frame = model.frame(tick)
    assert(frame.points.length === members && !frame.nonFinite, `showcase: ${name} breaks at tick ${tick}`)
  }
  // The player interpolates the final tick back to the first.
  const last = model.frame(model.duration - 1e-6).points
  for (const [i, p] of first.entries()) {
    for (const key of ['position', 'color']) {
      assert(p[key].every((v, j) => Math.abs(v - last[i][key][j]) < 1e-5), `showcase: ${name} jumps at loop`)
    }
  }
}

function read(lang, id) {
  const source = `content/${lang}/${id}.md`
  const tokens = md.parse(readFileSync(source, 'utf8').replace('{{ring-packs}}', packTable(lang)), {})
  assert(tokens[0]?.tag === 'h1' && tokens[3]?.tag === 'p', `${source}: expected a title and introduction`)
  const title = tokens[1].content
  const description = tokens[4].children.map(t => t.content).join('')
  const sections = []
  const examples = []
  let part = { title, text: '', hash: '' }
  const search = [part]
  for (const [i, token] of tokens.entries()) {
    if (token.type === 'heading_open') {
      assert(i === 0 || token.tag !== 'h1', `${source}: duplicate heading`)
      if (token.tag === 'h2') {
        const label = tokens[i + 1].content.replaceAll('`', '')
        const hash = 'section-' + (sections.length + 1)
        token.attrSet('id', hash)
        sections.push({ label, hash })
        part = { title: label, text: '', hash }
        search.push(part)
      }
    }
    if (token.type === 'inline') {
      for (const item of token.children) {
        if (item.type === 'link_open') {
          const href = item.attrGet('href')
          if (/^https:\/\//.test(href)) continue
          if (packLinks.has(href)) {
            item.attrSet('href', pathTo(directory(lang, id), 'docs/packs') + href)
            item.attrSet('download', '')
            continue
          }
          const dest = href.match(/^([a-z-]+)\.md$/)?.[1]
          assert(ids.includes(dest), `${source}: broken link ${href}`)
          item.attrSet('href', pathTo(directory(lang, id), directory(lang, dest)))
        }
        if (item.content) part.text += item.content + ' '
      }
    }
    if (token.type === 'fence') {
      const code = token.content.trimEnd()
      if (['ring', 'pdraw', 'chat'].includes(token.info)) {
        assert(code.startsWith('/') && !code.includes('\n') && code.length <= 256, `${source}: invalid chat command: ${code}`)
      }
      if (canPreview(token.info) && lang === 'zh') checkPreview(code, source)
      if (['mcfunction', 'pdraw-function'].includes(token.info)) assert(!/^\s*\//m.test(code), `${source}: remove leading slash`)
      examples.push([token.info, code])
      part.text += code + ' '
    }
  }
  if (id === 'datapacks' && lang === 'zh') writePacks(examples)
  const structure = [sections.length, examples]
  if (signature.has(id)) assert.deepEqual(structure, signature.get(id), `${source}: translations differ in examples or sections`)
  signature.set(id, structure)
  assert(sections.length, `${source}: no sections`)
  const interactive = examples.some(([kind]) => canPreview(kind))
  return { lang, id, source, title, description, sections, search, tokens, interactive }
}

md.renderer.rules.fence = (tokens, idx, options, { t }) => {
  const token = tokens[idx]
  return codeBlock(token.info, token.content.trimEnd(), t)
}
md.renderer.rules.table_open = () => '<div class="table-scroll" tabindex="0"><table>'
md.renderer.rules.table_close = () => '</table></div>'

rmSync('build', { recursive: true, force: true })
mkdirSync('build/docs', { recursive: true })
for (const file of ['index.html', 'site.js', 'style.css', 'showcase.js', 'particles.js', 'assets']) {
  cpSync(file, 'build/' + file, { recursive: true })
}
for (const file of ['guide.css', 'guide.js']) cpSync('guide/' + file, 'build/docs/' + file)

await build({
  configFile: false,
  publicDir: false,
  base: './',
  build: {
    outDir: 'build/docs/pv',
    lib: {
      entry: { playground: 'guide/playground.js', 'showcase-player': 'showcase-player.js' },
      formats: ['es'], fileName: (format, name) => name + '.js', cssFileName: 'editor',
    },
    minify: true,
    license: { fileName: 'dependencies.txt' },
  },
})
cpSync('node_modules/particle-viewer/LICENSE', 'build/docs/pv/LICENSE.txt')
cpSync('node_modules/particle-viewer/public/unifont-license.txt', 'build/docs/pv/unifont-license.txt')
const pvUrl = JSON.parse(readFileSync('package.json', 'utf8')).devDependencies['particle-viewer']
const revision = pvUrl.split('/').at(-1)
assert.match(revision, /^[0-9a-f]{40}$/, 'Use a pinned ParticleViewer commit')
writeFileSync('build/docs/pv/NOTICE.txt', [
  'ParticleViewer • GPL-3.0 • see LICENSE.txt',
  'https://github.com/NekoWs/ParticleViewer/tree/' + revision,
  'ParticleDrawing homepage and documentation integration',
  'https://github.com/NekoWs/ParticleDrawing/tree/master/site',
  'Unifont • see unifont-license.txt',
  'JetBrains Mono • see mono-license.txt',
  'Other dependencies • see dependencies.txt',
].join('\n'))
const mono = 'node_modules/@fontsource-variable/jetbrains-mono'
cpSync(mono + '/files/jetbrains-mono-latin-wght-normal.woff2', 'build/docs/pv/mono.woff2')
cpSync(mono + '/LICENSE', 'build/docs/pv/mono-license.txt')

for (const lang of locales) {
  const t = (zh, en) => lang === 'zh' ? zh : en
  assert.deepEqual(readdirSync('content/' + lang).filter(f => f.endsWith('.md')).sort(),
    ids.map(id => id + '.md').sort(), `${lang}: missing or unlisted pages`)
  const pages = ids.map(id => read(lang, id))
  const index = []
  for (const [n, page] of pages.entries()) {
    const dir = directory(lang, page.id)
    const link = (id, locale = lang) => pathTo(dir, directory(locale, id))
    const book = chapters.map(([zh, en, entries]) => ({
      label: t(zh, en),
      pages: entries.map(id => ({ id, title: pages[ids.indexOf(id)].title, href: link(id) }))
    }))
    const group = book.find(g => g.pages.some(p => p.id === page.id))
    for (const section of page.search) {
      index.push({ ...section, page: page.title, group: group.label, id: page.id })
    }
    const article = md.renderer.render(page.tokens, md.options, { t })
    const html = layout({ page, group, book, article, t, lang, link, previous: pages[n-1], next: pages[n+1],
      base: pathTo(dir, 'docs'), root: pathTo(dir, '.') })
    const output = 'build/' + dir
    mkdirSync(output, { recursive: true })
    writeFileSync(output + '/index.html', html)
  }
  writeFileSync(`build/docs/search-${lang}.json`, JSON.stringify(index))
  console.log(`${lang}: ${pages.length} pages, ${index.length} searchable sections`)
}
