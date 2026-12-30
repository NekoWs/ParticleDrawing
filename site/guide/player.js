import { ParticleAssets } from 'particle-viewer/src/assets/particle-assets.ts'
import { drawing } from 'particle-viewer/src/preview/drawing.ts'
import { EMPTY_FRAME } from 'particle-viewer/src/preview/model.ts'
import { Viewport } from 'particle-viewer/src/preview/viewport.ts'
import { Timeline } from 'particle-viewer/src/ui/timeline.ts'

export function createPlayer(panel, t, diagnose) {
  const host = panel.querySelector('.viewport')
  const playback = panel.querySelector('.playback')
  const seek = panel.querySelector('.seek')
  const time = panel.querySelector('.time')
  const timeline = new Timeline()
  const assets = new ParticleAssets(updateFrame)
  const viewport = new Viewport(host, undefined, assets, { orbitOnly: true })
  let model
  let fixed = false
  let visible = false
  let raf
  let previous

  function updateFrame() {
    viewport.setFrame(model?.frame(timeline.frame) ?? EMPTY_FRAME)
    seek.value = timeline.frame
    const label = Math.floor(timeline.frame) + ' / ' + Math.ceil(timeline.duration)
    if (time.textContent !== label) time.textContent = label
  }

  function buttons() {
    seek.disabled = playback.disabled = !timeline.duration
    playback.textContent = timeline.playing ? t('暂停', 'Pause') : t('播放', 'Play')
  }

  function render(now) {
    const dt = (now - previous) / 1000
    previous = now
    try {
      if (timeline.playing) {
        timeline.advance(dt, true)
        updateFrame()
      }
      viewport.render(dt)
      raf = requestAnimationFrame(render)
    } catch {
      diagnose(t('此帧无法渲染，请检查公式。', 'Cannot render this frame. Check the formula.'))
    }
  }

  function schedule() {
    cancelAnimationFrame(raf)
    if (model && visible && !document.hidden && !panel.hidden) {
      previous = performance.now()
      raf = requestAnimationFrame(render)
    }
  }

  new IntersectionObserver(([entry]) => {
    visible = entry.isIntersecting
    schedule()
  }).observe(host)
  document.addEventListener('visibilitychange', schedule)
  playback.addEventListener('click', () => {
    timeline.toggle()
    buttons()
  })
  seek.addEventListener('input', () => {
    timeline.seek(Number(seek.value))
    buttons()
    updateFrame()
  })

  return {
    get catalog() { return assets.catalog },
    clear() {
      model = undefined
      timeline.replace(0, true)
      viewport.setPreview(undefined)
      updateFrame()
      viewport.render(0)
      buttons()
      schedule()
    },
    async load(command, current, ring) {
      // As in PV's draw player, plain drawings need no compose font or emitter runtime.
      const next = command.kind === 'draw' ? drawing(command)
        : (await import('particle-viewer/src/preview/create-preview.ts')).createPreview(command)
      if (!current()) return
      const first = next.frame(0)
      // Keep the introductory camera steady so a larger radius really looks larger.
      const camera = ring && !fixed ? [4, 6.7, 5.5, 0, 0, 0, 38] : undefined
      viewport.setPreview(next, !ring || !fixed, first, camera)
      fixed = ring
      model = next
      timeline.replace(model.duration, true)
      seek.max = timeline.duration
      assets.setActive(model.textures ?? [])
      if (!matchMedia('(prefers-reduced-motion: reduce)').matches) timeline.replay()
      buttons()
      updateFrame()
      schedule()
      return next.routeHints
    },
  }
}
