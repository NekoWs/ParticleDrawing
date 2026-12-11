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

function drawHero(ctx, w, h, time, cursor) {
  const scale = Math.max(.68, Math.min(w / 1300, 1.35))
  for (const p of dust) {
    const x = p.x * w + Math.sin(p.phase + time * .28) * 15 + p.z * cursor.panX
    const y = ((p.y + 1 - time * (.004 + .014 * p.z) % 1) % 1) * h + p.z * cursor.panY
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
      // Part the stream near the pointer and let it settle when the pointer leaves.
      const dx = x - cursor.x, dy = y - cursor.y
      const push = cursor.strength * Math.max(0, 1 - (dx * dx + dy * dy) / 16000) ** 3
      dot(ctx, x + dx * push, y + dy * push, size * (1 + push), color,
        (.74 + depth * .25) * Math.min(1, 3 * (1 - t)))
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
  const cursor = { x: 0, y: 0, strength: 0, panX: 0, panY: 0, inside: false }
  const sparks = []
  let hue = 0

  function spark(x, y, burst) {
    const angle = Math.random() * tau
    const reach = (burst ? 105 : 25) * (.35 + Math.random() * .65)
    sparks.push({
      x, y, dx: Math.cos(angle) * reach, dy: Math.sin(angle) * reach,
      born: elapsed, life: (burst ? .8 : .4) + Math.random() * .24,
      size: 2 + Math.random() * 4, color: Math.floor(hue++ / 4) % colors.length
    })
    if (sparks.length > 120) sparks.shift()
  }

  const home = canvas.parentElement
  home.addEventListener('pointermove', event => {
    if (paused || event.pointerType === 'touch') return
    const rect = canvas.getBoundingClientRect()
    const x = event.clientX - rect.left, y = event.clientY - rect.top
    const dx = x - cursor.x, dy = y - cursor.y
    const distance = Math.hypot(dx, dy)
    if (cursor.inside && distance < 5) return
    const count = cursor.inside ? Math.min(12, Math.ceil(distance / 8)) : 1
    for (let i = 0; i < count; i++) spark(x - i * dx / count, y - i * dy / count, false)
    cursor.inside = true
    cursor.x = x
    cursor.y = y
  })
  home.addEventListener('pointerleave', () => { cursor.inside = false })
  home.addEventListener('click', event => {
    if (paused || event.target.closest('a, button')) return
    const rect = canvas.getBoundingClientRect()
    for (let i = 0; i < 36; i++) spark(event.clientX - rect.left, event.clientY - rect.top, true)
  })

  function paint() {
    ctx.clearRect(0, 0, w, h)
    ctx.globalCompositeOperation = 'lighter'
    drawHero(ctx, w, h, elapsed, cursor)
    for (let i = sparks.length - 1; i >= 0; i--) {
      const p = sparks[i]
      const age = (elapsed - p.born) / p.life
      if (age >= 1) {
        sparks.splice(i, 1)
        continue
      }
      const travel = 1 - (1 - age) ** 3
      dot(ctx, p.x + p.dx * travel, p.y + p.dy * travel - age * 24,
        p.size * (1 - age * .65), p.color, 1 - age ** 2)
    }
  }

  function step(now) {
    if (now - last >= 1000 / 40) {
      elapsed += Math.min((now - last) / 1000, .08)
      last = now
      cursor.strength += (Number(cursor.inside) - cursor.strength) * .18
      cursor.panX += ((cursor.x / w - .5) * 44 * cursor.strength - cursor.panX) * .10
      cursor.panY += ((cursor.y / h - .5) * 30 * cursor.strength - cursor.panY) * .10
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
