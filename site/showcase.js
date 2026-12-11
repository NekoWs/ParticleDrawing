// TODO 下次发版时改用新版本支持的 hsv() 等公式，复验 ParticleViewer 和发布版客户端。
// Each command fits in chat. At tick 240 the phases, spin and pulse all return to their start.
export const commands = {
  ring: '/pdraw draw field at ^ ^2 ^6 count 960 look size .07 emission 2 life 240 then expression local 240 "u=TAU*5*sample.u;k=PI*time.s;v=5.2*u+k;d=2+.5*cos(v);pos=vec3(d*cos(u),d*sin(u),.6*sin(v));u+=k/3;color=color(.6+.4*cos(u),.6+.4*cos(u+2),.6+.4*cos(u-2),1)"',
  star: '/pdraw draw hexagram at ^ ^2 ^6 segments 32 axis xy look gradient #ff58bb gold size .07 emission 2 life 240 also circle at ^ ^2 ^6 radius 1.8 count 96 axis xy look gradient aqua #a178ff size .07 emission 2 life 240 then spin 0 0 1 1.5 then pulse 1.15 30',
  sphere: '/pdraw draw field at ^ ^2 ^6 count 960 look size .07 emission 1.5 life 240 then expression local 240 "u=TAU*sample.u;k=PI*time.s/2;v=13*u+k+sin(4*u+k);pos=vec3(2*cos(v)*sin(u),2*cos(u),2*sin(v)*sin(u));color=color(.55+.45*cos(v),.55+.45*sin(3*u+k),1,1)"',
}

export function viewerScene() {
  const frame = document.querySelector('#preview')
  const stage = frame.closest('.stage')
  const editor = document.querySelector('#viewer-link')
  const viewer = new URL(editor.href)
  const shapes = document.querySelectorAll('[data-shape]')
  let command = commands.ring
  let paused = matchMedia('(prefers-reduced-motion: reduce)').matches
  let ready = false
  let visible = false
  let timeout
  const playing = () => visible && !document.hidden && !paused

  function send(action, params = {}) {
    frame.contentWindow.postMessage({ type: 'particleviewer:' + action, ...params }, viewer.origin)
  }

  function sync() {
    if (ready) send(playing() ? 'play' : 'pause')
  }

  function status(state) {
    clearTimeout(timeout)
    stage.dataset.state = state
    if (state === 'loading') timeout = setTimeout(() => status('error'), 60000)
  }

  function load() {
    viewer.search = new URLSearchParams({ command })
    editor.href = viewer.href
    if (ready) {
      status('loading')
      send('load', { command, playing: playing() })
    }
  }

  function connect() {
    ready = false
    status('loading')
    const options = new URLSearchParams({
      preview: '1', timeline: '0', autoplay: '0', background: 'black', controller: location.origin, command: ''
    })
    frame.src = new URL('draw.html?' + options, viewer).href
  }

  window.addEventListener('message', event => {
    if (event.origin !== viewer.origin || event.source !== frame.contentWindow) return
    switch (event.data?.type) {
      case 'particleviewer:ready':
        ready = true
        load()
        break
      case 'particleviewer:loaded': status('loaded'); break
      case 'particleviewer:error': status('error'); break
    }
  })

  for (const button of shapes) {
    button.addEventListener('click', () => {
      if (command === commands[button.dataset.shape]) return
      command = commands[button.dataset.shape]
      for (const option of shapes) option.setAttribute('aria-pressed', String(option === button))
      load()
    })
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
  load()

  return {
    get paused() { return paused },
    get command() { return command },
    setPaused(value) { paused = value; sync() }
  }
}
