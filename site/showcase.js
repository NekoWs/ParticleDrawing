// Equal particle counts and matching end poses let the player join any two loops.
const field = formula =>
  `/pdraw draw field at ^ ^2 ^6 count 1920 look size .045 emission .3 life 200 then expression local 200 "${formula}"`

export const commands = {
  wing: field('u=TAU*6*sample.u;d=exp(cos(u))-2*cos(4*u)+.8*sin(u/6);v=.9*sin(PI*time.s);pos=polar(d*sin(u),v*sin(u),d*cos(u)-.5);color=hsv(.6+.14*sin(u/6+v),.67,1)'),
  orbit: field('u=2*sample.u;k=TAU*time.s/10;v=u*30-k;pos=u<1?spherical(1.5,u*97+k,asin(2*u-1)):polar(2.6+.32*cos(9*u),v,.6*cos(v));color=hsv(u<1?.52+.09*u:.09,.66,1)'),
  wave: field('u=sample.index/96;v=floor(u)/19;w=TAU*(u%1-.5);k=PI*time.s/5;pos=vec3(1.35*w,sin(1.4*w-2*k+4*v)+.6*cos(w+k),3*v-1.5);color=hsv(.46+.32*v,.68,1)'),
  lotus: field('u=TAU*5*sample.u;k=PI*time.s/5;v=6*u;d=1.6+.86*cos(v)+.4*sin(u/5);w=u+.33*sin(v+k);pos=vec3(d*cos(w),d*sin(w),sin(v));color=hsv(.02+.1*cos(v),.7,1)'),
}

export function viewerScene() {
  const host = document.querySelector('#preview')
  const stage = host.closest('.stage')
  const editor = document.querySelector('#viewer-link')
  const buttons = [...stage.querySelectorAll('[data-shape]')]
  let selected = buttons[0]
  let paused = matchMedia('(prefers-reduced-motion: reduce)').matches
  let visible = false
  let player, frame, previous
  let tick = 0

  function select(button, morph = false) {
    selected.setAttribute('aria-pressed', 'false')
    selected = button
    selected.setAttribute('aria-pressed', 'true')
    const name = selected.dataset.shape
    const link = new URL(editor.href)
    link.search = new URLSearchParams({ command: commands[name] })
    editor.href = link.href
    tick = 0
    selected.style.setProperty('--progress', 0)
    player?.show(name, morph)
  }

  function render(now) {
    const dt = Math.max(0, Math.min((now - previous) / 1000, .1))
    previous = now
    if (!paused && !host.matches(':active')) {
      tick += dt * 20
      if (tick >= player.duration) select(buttons[(buttons.indexOf(selected) + 1) % buttons.length], true)
      selected.style.setProperty('--progress', (tick / player.duration).toFixed(3))
    }
    player.render(tick, dt)
    frame = requestAnimationFrame(render)
  }

  function sync() {
    cancelAnimationFrame(frame)
    if (!visible || document.hidden || !player) return
    previous = performance.now()
    frame = requestAnimationFrame(render)
  }

  async function connect() {
    stage.dataset.state = 'loading'
    try {
      const { createShowcase } = await import('./docs/pv/showcase-player.js')
      player = createShowcase(host, commands)
      select(selected)
      player.render(0, 0)
      stage.dataset.state = 'loaded'
      sync()
    } catch (error) {
      console.error(error)
      stage.dataset.state = 'error'
    }
  }

  for (const button of buttons) {
    button.addEventListener('click', () => select(button))
  }
  document.querySelector('#retry').addEventListener('click', connect)
  document.addEventListener('visibilitychange', sync)
  new IntersectionObserver(([entry], observer) => {
    if (entry.isIntersecting) {
      observer.disconnect()
      connect()
    }
  }, { rootMargin: '400px' }).observe(stage)
  new IntersectionObserver(([entry]) => {
    visible = entry.isIntersecting
    sync()
  }).observe(stage)
  select(selected)

  return {
    get paused() { return paused },
    get command() { return commands[selected.dataset.shape] },
    setPaused(value) { paused = value }
  }
}
