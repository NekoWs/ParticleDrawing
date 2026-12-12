const $ = selector => document.querySelector(selector)
const lang = document.documentElement.lang === 'en' ? 'en' : 'zh'
const t = (zh, en) => lang === 'zh' ? zh : en
const { base, book } = document.body.dataset
try { localStorage.setItem('particledrawing.language', document.documentElement.lang) } catch {}

function syncLanguageLink() {
  $('.language').hash = /^#section-\d+$/.test(location.hash) ? location.hash : ''
}
syncLanguageLink()
window.addEventListener('hashchange', syncLanguageLink)

const menu = $('#menu')
const aside = $('aside')
const mobile = matchMedia('(max-width: 820px)')
function arrangeMenu() {
  menu.open = !mobile.matches
  if (menu.open) {
    const active = menu.querySelector('[aria-current]')
    if (active.offsetTop + active.offsetHeight > aside.clientHeight)
      aside.scrollTop = active.offsetTop - aside.clientHeight / 2
  }
}
arrangeMenu()
mobile.addEventListener('change', arrangeMenu)
document.addEventListener('click', e => {
  if (mobile.matches && !menu.contains(e.target)) menu.open = false
  if (e.target.closest('.local a')) $('.local').open = false
})
document.addEventListener('keydown', e => {
  if (mobile.matches && e.key === 'Escape' && menu.open) {
    menu.open = false
    menu.querySelector('summary').focus()
  }
})

const headings = [...document.querySelectorAll('article h2')]
const toc = [...document.querySelectorAll('.toc a[href^="#"]')]
function markSection() {
  const last = innerHeight + scrollY >= document.documentElement.scrollHeight - 3
  const i = last ? toc.length - 1 : Math.max(0, headings.findLastIndex(h => h.getBoundingClientRect().top < 132))
  if (!toc[i] || toc[i].hasAttribute('aria-current')) return
  $('.toc [aria-current]')?.removeAttribute('aria-current')
  toc[i].setAttribute('aria-current', 'location')
}
window.addEventListener('scroll', markSection, { passive: true })
window.addEventListener('resize', markSection)
markSection()

for (const button of document.querySelectorAll('.copy')) {
  button.hidden = false
  let timer
  const label = button.querySelector('span')
  const original = label.textContent
  button.addEventListener('click', async () => {
    const snippet = button.closest('.snippet')
    const text = snippet.querySelector('pre code').textContent
    try {
      await navigator.clipboard.writeText(text)
      label.textContent = $('.sr[role="status"]').textContent = t('已复制', 'Copied')
      clearTimeout(timer)
      timer = setTimeout(() => { label.textContent = original }, 1600)
    } catch {
      if (snippet.querySelector('.cm-content')) {
        snippet.querySelector('.cm-content').focus()
        document.execCommand('selectAll')
      } else {
        const range = document.createRange()
        range.selectNodeContents(snippet.querySelector('pre code'))
        window.getSelection().removeAllRanges()
        window.getSelection().addRange(range)
      }
      label.textContent = t('已选中', 'Selected')
      timer = setTimeout(() => { label.textContent = original }, 1800)
    }
  })
}

const dialog = $('dialog')
const input = dialog.querySelector('input')
const results = $('.results')
const find = $('.find')
let index
let selected
function message(text) {
  const p = document.createElement('p')
  p.textContent = text
  results.replaceChildren(p)
}
function choose(i) {
  const links = results.querySelectorAll('a')
  if (!links.length) return
  selected?.classList.remove('selected')
  selected = links[(i + links.length) % links.length]
  selected.classList.add('selected')
  const top = selected.offsetTop - dialog.querySelector('form').offsetHeight
  if (top < dialog.scrollTop) dialog.scrollTop = top
  else if (selected.offsetTop + selected.offsetHeight > dialog.scrollTop + dialog.clientHeight)
    selected.scrollIntoView({ block: 'nearest' })
}
function filter() {
  if (!index) return
  const query = input.value.trim().toLowerCase()
  const words = query.split(/\s+/)
  const matches = []
  for (const entry of index) {
    const title = entry.title.toLowerCase()
    const context = (entry.group + ' ' + entry.page).toLowerCase()
    const body = entry.text.toLowerCase()
    if (!query && entry.hash) continue
    if (!words.every(w => title.includes(w) || context.includes(w) || body.includes(w))) continue
    const score = (title === query ? 50 : 0) + words.reduce((n, w) => n + (title.includes(w) ? 5 : context.includes(w) ? 2 : 1), 0)
    matches.push({ entry, score, start: Math.max(0, body.indexOf(words.find(w => body.includes(w))) - 26) })
  }
  results.replaceChildren()
  selected = null
  if (!matches.length) return message(t('没有匹配项，试试形状名或命令关键字。', 'No matches. Try a shape or a command keyword.'))
  for (const { entry, start } of matches.sort((a, b) => b.score - a.score).slice(0, 35)) {
    const link = document.createElement('a')
    link.href = book + (entry.id === 'start' ? '' : entry.id + '/') + (entry.hash ? '#' + entry.hash : '')
    const label = document.createElement('strong')
    label.textContent = (entry.hash ? entry.page : entry.group) + '  /  ' + entry.title
    link.append(label)
    if (query) link.append((start ? '…' : '') + entry.text.slice(start, start + 96).trim() + (entry.text.length > start + 96 ? '…' : ''))
    results.append(link)
  }
  dialog.scrollTop = 0
  choose(0)
}
async function search() {
  if (!dialog.open) dialog.showModal()
  input.select()
  if (!index) {
    message(t('正在读取索引…', 'Loading index…'))
    try {
      const response = await fetch(base + 'search-' + lang + '.json')
      if (!response.ok) throw Error()
      index = await response.json()
    } catch {
      message(t('索引加载失败，请重新打开搜索。', 'Index unavailable. Reopen search to retry.'))
      return
    }
  }
  filter()
}
find.hidden = false
if (/Mac|iPhone|iPad/.test(navigator.platform)) find.querySelector('kbd').textContent = '⌘ K'
find.addEventListener('click', search)
input.addEventListener('input', filter)
dialog.addEventListener('click', e => {
  if (e.target === dialog || e.target.closest('a')) dialog.close()
})
document.addEventListener('keydown', e => {
  if (e.isComposing || e.defaultPrevented || e.target.isContentEditable) return
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k' || !dialog.open && e.key === '/' && !e.ctrlKey && !e.metaKey) {
    e.preventDefault()
    search()
  } else if (dialog.open && e.target === input) {
    if (e.key === 'Enter') {
      e.preventDefault()
      selected?.click()
    } else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault()
      choose([...results.children].indexOf(selected) + (e.key === 'ArrowDown' ? 1 : -1))
    }
  }
})
