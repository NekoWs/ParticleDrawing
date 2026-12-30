import { heroScene } from './particles.js'
import { viewerScene } from './showcase.js'

const menu = document.querySelector('#menu')
const nav = document.querySelector('#nav')
const language = document.querySelector('#language')
const hero = heroScene(document.querySelector('#particles'))
const preview = viewerScene()
const reduceMotion = matchMedia('(prefers-reduced-motion: reduce)')
const motion = [
  [document.querySelector('#motion'), hero],
  [document.querySelector('#preview-motion'), preview]
]
let english = false

function toggleMenu(open) {
  nav.classList.toggle('open', open)
  menu.setAttribute('aria-expanded', String(open))
}

menu.addEventListener('click', () => toggleMenu(!nav.classList.contains('open')))
document.addEventListener('click', event => {
  if (!menu.contains(event.target)) toggleMenu(false)
})
document.addEventListener('keydown', event => {
  if (event.key === 'Escape' && nav.classList.contains('open')) {
    toggleMenu(false)
    menu.focus()
  }
})

const sections = [...document.querySelectorAll('main section')]
function markSection() {
  const atEnd = document.documentElement.scrollHeight - innerHeight - scrollY < 3
  const current = atEnd ? sections.at(-1) :
    sections.findLast(section => section.getBoundingClientRect().top <= innerHeight * .38)
  nav.querySelector('[aria-current]')?.removeAttribute('aria-current')
  nav.querySelector(`[href="#${current?.id || 'home'}"]`).setAttribute('aria-current', 'location')
}
window.addEventListener('scroll', markSection, { passive: true })
window.addEventListener('resize', markSection)
markSection()

function describeMotion(button, animation) {
  const label = animation.paused ? ['播放粒子动画', 'Play particles'] : ['暂停粒子动画', 'Pause particles']
  button.setAttribute('aria-label', label[Number(english)])
  button.title = button.getAttribute('aria-label')
  button.querySelector('use').setAttribute('href', animation.paused ? '#play' : '#pause')
}

for (const [button, animation] of motion) {
  button.addEventListener('click', () => {
    animation.setPaused(!animation.paused)
    describeMotion(button, animation)
  })
}

reduceMotion.addEventListener('change', event => {
  for (const [button, animation] of motion) {
    animation.setPaused(event.matches)
    describeMotion(button, animation)
  }
})

for (const element of document.querySelectorAll('.primary, .feature')) {
  element.addEventListener('pointermove', event => {
    if (event.pointerType === 'touch' || reduceMotion.matches) return
    const bounds = element.getBoundingClientRect()
    element.style.setProperty('--light-x', (event.clientX - bounds.left) + 'px')
    element.style.setProperty('--light-y', (event.clientY - bounds.top) + 'px')
  })
}

const translations = [...document.querySelectorAll('[data-en]')]
const description = document.querySelector('meta[name="description"]')
const zhDescription = description.content
const shareDescription = document.querySelector('meta[property="og:description"]')
const guides = [...document.querySelectorAll('a[href^="docs/"]')]
for (const link of guides) link.dataset.guide = link.getAttribute('href').slice('docs/'.length)
const labels = [...document.querySelectorAll('[data-label]')]
for (const el of translations) el.dataset.zh = el.textContent
for (const el of labels) el.dataset.zhLabel = el.getAttribute('aria-label')

function setEnglish(value) {
  english = value
  document.documentElement.lang = english ? 'en' : 'zh-CN'
  document.title = english ? 'ParticleDrawing · Minecraft Particle Mod' : 'ParticleDrawing · Minecraft 粒子特效模组'
  description.content = english && description.dataset.enContent ? description.dataset.enContent : zhDescription
  if (shareDescription) shareDescription.content = description.content
  language.textContent = english ? '中' : 'EN'
  language.lang = english ? 'zh-CN' : 'en'
  language.setAttribute('aria-label', english ? '简体中文' : 'English')
  for (const link of guides) link.href = (english ? 'docs/en/' : 'docs/') + link.dataset.guide
  for (const el of translations) el.textContent = english ? el.dataset.en : el.dataset.zh
  for (const el of labels) el.setAttribute('aria-label', english ? el.dataset.label : el.dataset.zhLabel)
  for (const pair of motion) describeMotion(...pair)
  markSection()
}

language.addEventListener('click', () => {
  setEnglish(!english)
  try { localStorage.setItem('particledrawing.language', document.documentElement.lang) } catch {}
})
let saved
try { saved = localStorage.getItem('particledrawing.language') } catch {}
setEnglish(saved === 'en')

function copyButton(button, getText) {
  let timer
  const status = button.querySelector('span')
  button.addEventListener('click', async () => {
    const text = getText()
    try {
      await navigator.clipboard.writeText(text)
      status.textContent = english ? 'Copied' : '已复制'
    } catch {
      window.prompt(english ? 'Copy this command' : '请手动复制指令', text)
    }
    clearTimeout(timer)
    timer = setTimeout(() => { status.textContent = english ? status.dataset.en : status.dataset.zh }, 1800)
  })
}
copyButton(document.querySelector('#copy-command'), () => document.querySelector('.command code').textContent)
copyButton(document.querySelector('#copy-scene'), () => preview.command)
