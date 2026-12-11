// Bake the glow once per color. Canvas coordinates below are in CSS pixels.
const colors = ['#ff91bf', '#ffb39e', '#ffe9a3', '#b2ffc5', '#80ffea', '#80d6ff', '#a9adff', '#d9a7ff']
const sprites = colors.map(color => {
  const image = document.createElement('canvas')
  image.width = image.height = 64
  const ctx = image.getContext('2d')
  const glow = ctx.createRadialGradient(32, 32, 0, 32, 32, 32)
  glow.addColorStop(0, color + 'ac')
  glow.addColorStop(.28, color + '38')
  glow.addColorStop(1, color + '00')
  ctx.fillStyle = glow
  ctx.fillRect(0, 0, 64, 64)
  ctx.fillStyle = color
  ctx.fillRect(26, 26, 12, 12)
  return image
})

function dot(ctx, x, y, size, color, alpha) {
  ctx.globalAlpha = alpha
  const radius = size * 2.65
  ctx.drawImage(sprites[color], x - radius, y - radius, radius * 2, radius * 2)
}

const tau = 2 * Math.PI
const dust = Array.from({ length: 220 }, () => ({
  x: Math.random(), y: Math.random(), z: Math.random(), phase: tau * Math.random(),
  color: Math.floor(Math.random() * colors.length)
}))

const stream = Array.from({ length: 500 }, () => ({
  t: Math.random(), radius: Math.random() ** 2, phase: tau * Math.random(),
  size: .8 + Math.random() ** 2 * 4, speed: .025 + Math.random() * .02
}))

function drawHero(ctx, w, h, time) {
  const scale = Math.max(.68, Math.min(w / 1300, 1.35))
  for (const p of dust) {
    const x = p.x * w + Math.sin(p.phase + time * .28) * 15
    const y = ((p.y + 1 - time * (.004 + .014 * p.z) % 1) % 1) * h
    const light = .62 + .38 * Math.sin(p.phase + time * .87)
    const edge = Math.min(1, Math.abs(x / w - .5) * 2.6 + .1)
    const size = (1.3 + 6 * p.z ** 4) * scale
    dot(ctx, x, y, size, p.color, light * edge * Math.min(1, y / 50, (h - y) / 50))
    if (p.z > .925 && edge > .8) {
      ctx.fillStyle = colors[p.color]
      ctx.fillRect(x - size * 1.2, y - size * .14, size * 2.4, size * .28)
      ctx.fillRect(x - size * .14, y - size * 1.2, size * .28, size * 2.4)
    }
  }
  // Two loose, twisting streams drift up from the crystals on either bank.
  for (const side of [0, 1]) {
    const count = w < 700 ? 210 : stream.length
    for (let i = 0; i < count; i++) {
      const p = stream[i]
      const t = (p.t + time * p.speed) % 1
      const angle = 12 * t - time * .54 + 2 * side
      const depth = p.radius * Math.sin(p.phase + angle)
      const wave = Math.sin(t * 6.2 + time * .18 + side * 1.4)
      const u = t * .39 - .045
      const v = .84 - .24 * t - .16 * Math.sin(t * 5 + .47 + side * .6) + .029 * wave
      const width = .018 + .07 * (1 - t) + .035 * Math.sin(7 * t) ** 2
      const x = w * (side ? 1 - u : u)
      const y = h * (v + width * (Math.cos(angle) * .3 + p.radius * Math.cos(angle + p.phase)))
      const size = scale * p.size * (1.15 + depth * .4 - .66 * t)
      const tint = Math.floor(t * 2.8 + p.radius * .8)
      const color = side ? 6 - tint : (7 + tint) % colors.length
      dot(ctx, x, y, size, color, (.74 + depth * .25) * Math.min(1, 3 * (1 - t)))
    }
  }
}

// Freeze the current frame when offscreen, paused, or in a background tab.
export function heroScene(canvas) {
  const ctx = canvas.getContext('2d')
  const reduced = matchMedia('(prefers-reduced-motion: reduce)')
  let paused = reduced.matches
  let visible = true
  let frame, last, elapsed = 0
  let w, h

  function paint() {
    ctx.clearRect(0, 0, w, h)
    ctx.globalCompositeOperation = 'lighter'
    drawHero(ctx, w, h, elapsed)
  }

  function step(now) {
    if (now - last >= 1000 / 40) {
      elapsed += Math.min((now - last) / 1000, .08)
      last = now
      paint()
    }
    frame = requestAnimationFrame(step)
  }

  function sync() {
    cancelAnimationFrame(frame)
    if (!visible || document.hidden) return
    paint()
    if (!paused) {
      last = performance.now()
      frame = requestAnimationFrame(step)
    }
  }

  function resize() {
    const ratio = Math.min(window.devicePixelRatio, 1.5)
    w = canvas.clientWidth
    h = canvas.clientHeight
    canvas.width = Math.round(w * ratio)
    canvas.height = Math.round(h * ratio)
    ctx.setTransform(ratio, 0, 0, ratio, 0, 0)
    sync()
  }
  resize()
  new ResizeObserver(resize).observe(canvas)
  new IntersectionObserver(([entry]) => {
    visible = entry.isIntersecting
    sync()
  }).observe(canvas)
  document.addEventListener('visibilitychange', sync)

  return {
    get paused() { return paused },
    setPaused(value) { paused = value; sync() }
  }
}
