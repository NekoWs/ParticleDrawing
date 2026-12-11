// TODO 下次发版时改用新版本支持的 hsv() 等公式，复验 ParticleViewer 和发布版客户端。
export const commands = {
  cube: '/pdraw draw cuboid at ^ ^2 ^6 size 3 density 40 edges look color expr vec3(0.7+0.3*cos(u*6),0.7+0.3*cos(u*6-2),0.7+0.3*cos(u*6-4)) size 0.065 glow additive emission 1.4 life 240 then spin 0.16 1 0.08 1.5',
  knot: '/pdraw draw expr at ^ ^2 ^6 count 480 "vec3((1.4+0.6*cos(6*PI*u))*cos(4*PI*u),(1.4+0.6*cos(6*PI*u))*sin(4*PI*u),0.8*sin(6*PI*u))" look gradient #ff84cb #66efff size 0.08 glow additive emission 1.4 life 240 then spin 0 1 0 1.5',
  helix: '/pdraw draw expr at ^ ^2 ^6 count 640 "vec3(5*u-2.5,0.9*cos(8*PI*u+PI*i),0.9*sin(8*PI*u+PI*i))" look color expr vec3(0.4+0.6*(i%2),1-0.6*(i%2),0.95) size 0.065 glow additive emission 1.4 life 240 then spin 1 0 0 3',
}

export function viewerScene() {
  const frame = document.querySelector('#preview')
  const stage = frame.closest('.stage')
  const editor = document.querySelector('#viewer-link')
  const viewer = new URL(editor.href)
  const shapes = document.querySelectorAll('[data-shape]')
  let command = commands.cube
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
