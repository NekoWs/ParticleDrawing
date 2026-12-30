import { mountParticleEditor } from 'particle-viewer/src/editor.ts'
import { routeNavigator } from 'particle-viewer/src/ui/particle-routes.ts'
import { setLanguage } from 'particle-viewer/src/i18n/locale.ts'
import { locatedDiagnosticText } from 'particle-viewer/src/i18n/diagnostics.ts'
import { parseCommand } from 'particle-viewer/src/command/parse.ts'

const lang = document.documentElement.lang
const t = (zh, en) => lang === 'en' ? en : zh
setLanguage(lang, false)

function enhance(snippet) {
  const $ = selector => snippet.querySelector(selector)
  const code = $('pre code')
  const original = code.textContent
  const link = $('.bar a')
  const reset = $('.reset')
  const toggle = $('.toggle-preview')
  const panel = $('.preview-panel')
  const issue = $('.issue')
  const controls = $('.experiment')
  const sliders = [...snippet.querySelectorAll('.experiment input')]
  let player
  let revision = 0
  let debounce

  const editor = mountParticleEditor($('.editor'), {
    source: original,
    label: t('编辑绘图命令', 'Edit drawing command'),
    textureFrames: () => player?.catalog ?? new Map(),
    onChange: () => sync(true),
  })
  const showDiagnostics = routeNavigator(issue, ({ from, to }) => editor.selectField(from, to))
  toggle.hidden = false
  $('pre').hidden = true
  snippet.classList.add('editable')
  reset.addEventListener('click', () => {
    editor.setSource(original)
    sync()
    editor.focus()
  })
  toggle.addEventListener('click', () => {
    if (panel.hidden) sync()
    else {
      revision++
      clearTimeout(debounce)
      disclose(false)
    }
  })

  // Only update the two literal parameters. Preserve edits to the rest of the command.
  const parameter = name => new RegExp(`(\\b${name}\\s+)(\\d*\\.?\\d+)(?=\\s|$)`)
  for (const input of sliders) {
    input.addEventListener('input', () => {
      editor.setSource(editor.source.replace(parameter(input.name), (_, key) => key + input.value))
      sync()
    })
  }

  function disclose(open) {
    panel.hidden = !open
    toggle.setAttribute('aria-expanded', String(open))
    toggle.querySelector('span').textContent = open ? t('收起', 'Hide') : t('预览', 'Preview')
  }

  function diagnose(message, hints = []) {
    showDiagnostics(message, hints)
    issue.hidden = !message && !hints.length
    if (message) player?.clear()
  }

  function sync(typing = false) {
    diagnose('')
    const source = editor.source
    code.textContent = source
    reset.disabled = source === original
    const url = new URL(link.href)
    url.searchParams.set('command', source)
    link.href = url.href
    if (controls) {
      controls.hidden = !/^\/?pdraw (?:particle )?draw circle\b/.test(source) || source.includes('also ')
      for (const input of sliders) {
        const value = source.match(parameter(input.name))?.[2]
        input.value = value ?? input.defaultValue
        if (value === undefined || Number(input.value) !== Number(value)) controls.hidden = true
        input.previousElementSibling.value = input.value
      }
    }
    disclose(true)
    clearTimeout(debounce)
    const current = ++revision
    debounce = setTimeout(async () => {
      try {
        const result = parseCommand(source)
        if (result.issue) return diagnose(locatedDiagnosticText(result.issue, source))
        if (!result.command) return diagnose(t('请输入绘图命令。', 'Enter a drawing command.'))
        const { createPlayer } = await import('./player.js')
        if (current !== revision) return
        player ??= createPlayer(panel, t, diagnose)
        const hints = await player.load(result.command, () => current === revision, controls && !controls.hidden)
        if (current === revision) diagnose('', hints)
      } catch (error) {
        if (current !== revision) return
        diagnose(error?.key ? locatedDiagnosticText(error, source)
          : t('无法载入预览，请重试或在 ParticleViewer 中打开。', 'Unable to load preview. Retry or open in ParticleViewer.'))
      }
    }, typing ? 180 : 0)
  }
  reset.hidden = false
  reset.disabled = true
  if (controls) sync()
}

for (const snippet of document.querySelectorAll('[data-playground]')) enhance(snippet)
