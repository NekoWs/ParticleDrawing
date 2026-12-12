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
  ctx.globalAlpha = Math.min(1, alpha)
  const radius = size * 2.65
  ctx.drawImage(sprites[color], x - radius, y - radius, radius * 2, radius * 2)
}

const tau = 2 * Math.PI
const clamp = value => Math.min(1, Math.max(0, value))

// A particle keeps its displacement separately from its undisturbed orbit.
function particle() {
  return { x: 0, y: 0, vx: 0, vy: 0, light: 0, phase: tau * Math.random(), depth: Math.random() }
}

const ambientCount = 220
const dust = Array.from({ length: 1600 }, (_, i) => {
  const p = particle()
  const u = Math.random(), v = Math.random()
  const faint = i >= ambientCount
  // The fine grains take their tint from the same left-to-right gradient as the wordmark.
  const color = faint
    ? Math.round(clamp(u + (p.depth - .5) * .22) * (colors.length - 1))
    : Math.floor(Math.random() * colors.length)
  return { ...p, u, v, color, faint }
})

const streams = [0, 1].map(() => Array.from({ length: 500 }, () => ({
  ...particle(), t: Math.random(), radius: Math.random() ** 2,
  size: .8 + Math.random() ** 2 * 4, speed: .025 + Math.random() * .02
})))

function displace(p, x, y, field, dt) {
  if (!dt || (!field.length2 && !field.bursts.length && !p.light)) return
  let tx = 0, ty = 0, light = 0
  if (field.length2) {
    // Measure from the stroke so a fast swipe can't skip over particles.
    const rx = x - field.x, ry = y - field.y
    const u = clamp((rx * field.dx + ry * field.dy) / field.length2)
    const ax = rx - u * field.dx, ay = ry - u * field.dy
    const d2 = ax * ax + ay * ay
    const radius = field.radius * (.7 + .3 * p.depth)
    if (d2 < radius * radius) {
      // Individual sideways kicks, with no attraction to a resting cursor.
      const weight = (1 - d2 / (radius * radius)) ** 2
      const flick = weight * field.kick * (.5 + .55 * p.depth)
      const spread = 4 + 6 * p.depth
      const sx = ax + Math.cos(p.phase) * spread
      const sy = ay + Math.sin(p.phase) * spread
      const scale = 960 * flick / Math.max(4, Math.sqrt(sx * sx + sy * sy))
      p.vx += sx * scale
      p.vy += sy * scale
      light = Math.min(1, flick * 2.6)
      p.light = Math.max(p.light, light)
    }
  }
  // Each click retains its own expanding front, even during rapid clicks.
  for (const wave of field.bursts) {
    const ax = x - wave.x, ay = y - wave.y
    const distance = Math.sqrt(ax * ax + ay * ay)
    const offset = (distance - wave.radius) / wave.width
    if (Math.abs(offset) < 1) {
      const envelope = (1 - offset * offset) ** 3 * wave.strength
      const push = envelope * (offset + .34) * wave.width / Math.max(1, distance)
      tx += ax * push
      ty += ay * push
      light += envelope
    }
  }

  if (!light && !p.light) return
  if (!light && p.light < .001 && Math.abs(p.x) + Math.abs(p.y) < .05) {
    p.x = p.y = p.vx = p.vy = p.light = 0
    return
  }
  // Integrate a critically damped spring with the actual frame interval.
  const speed = 24 + 12 * p.depth
  const decay = Math.exp(-speed * dt)
  const sx = (p.vx + (p.x - tx) * speed) * dt
  const sy = (p.vy + (p.y - ty) * speed) * dt
  p.x = tx + (p.x - tx + sx) * decay
  p.y = ty + (p.y - ty + sy) * decay
  p.vx = (p.vx - speed * sx) * decay
  p.vy = (p.vy - speed * sy) * decay
  p.light += (clamp(light) - p.light) * (1 - decay)
}

function drawHero(ctx, w, h, time, field, dt) {
  const scale = Math.max(.68, Math.min(w / 1300, 1.35))
  const count = Math.min(dust.length, ambientCount + Math.round(w * h / 690))
  for (let i = 0; i < count; i++) {
    const p = dust[i]
    const x = p.u * w + Math.sin(p.phase + time * .28) * 15
    const y = ((p.v + 1 - time * (.004 + .014 * p.depth) % 1) % 1) * h
    displace(p, x, y, field, dt)
    const light = .62 + .38 * Math.sin(p.phase + time * .87)
    const edge = Math.min(1, Math.abs(x / w - .5) * 2.6 + .1)
    const size = (p.faint ? .85 + 1.45 * p.depth : 1.3 + 5 * p.depth ** 4) * scale
    const intensity = light * edge * (p.faint ? .042 : .95) + p.light * (p.faint ? .6 : .44)
    if (intensity < .025) continue
    const px = x + p.x, py = y + p.y
    dot(ctx, px, py, size * (1 + p.light * .3), p.color, intensity * clamp(Math.min(y, h - y) / 50))
    if (!p.faint && p.depth > .925 && edge > .8) {
      ctx.fillStyle = colors[p.color]
      ctx.fillRect(px - size * 1.2, py - size * .14, size * 2.4, size * .28)
      ctx.fillRect(px - size * .14, py - size * 1.2, size * .28, size * 2.4)
    }
  }
  // Two loose, twisting streams drift up from the crystals on either bank.
  for (const side of [0, 1]) {
    const count = w < 700 ? 210 : streams[side].length
    for (let i = 0; i < count; i++) {
      const p = streams[side][i]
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
      displace(p, x, y, field, dt)
      dot(ctx, x + p.x, y + p.y, size * (1 + .14 * p.light), color,
        (.72 + depth * .25 + .25 * p.light) * Math.min(1, 3 * (1 - t)))
    }
  }
}

// Give immediate feedback before the click wave reaches the streams.
function burst(x, y, start, width) {
  const count = width < 700 ? 12 : 18
  const phase = tau * Math.random()
  const sparks = Array.from({ length: count }, (_, i) => {
    const angle = phase + tau * (i + Math.random() * .65) / count
    const range = (35 + 65 * Math.random()) * Math.min(1, width / 600 + .28)
    return {
      dx: Math.cos(angle) * range, dy: Math.sin(angle) * range,
      life: .25 + .24 * Math.random(), size: 2.4 + Math.random() * 2.8,
      color: Math.floor(i * colors.length / count),
    }
  })
  return { x, y, start, sparks, width: Math.min(94, Math.max(58, width * .066)) }
}

function drawSparks(ctx, wave, time) {
  for (const spark of wave.sparks) {
    const t = (time - wave.start) / spark.life
    if (t >= 1) continue
    const travel = 1 - (1 - t) ** 2.6
    dot(ctx, wave.x + spark.dx * travel, wave.y + spark.dy * travel + 9 * t * t,
      spark.size * (1 - .62 * t), spark.color, (1 - t) ** 1.5)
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
  const home = canvas.parentElement
  const field = { length2: 0, bursts: [] }
  let pointer, previous, activeUntil = 0

  home.addEventListener('pointermove', event => {
    if (paused || event.pointerType === 'touch') return
    pointer = { x: event.clientX, y: event.clientY }
    previous ??= pointer
  })
  function leave() {
    previous = pointer = undefined
    field.length2 = 0
  }
  home.addEventListener('pointerleave', leave)
  home.addEventListener('pointercancel', leave)
  window.addEventListener('blur', leave)
  home.addEventListener('click', event => {
    if (paused || event.target.closest('a, button')) return
    const rect = canvas.getBoundingClientRect()
    if (field.bursts.length === 3) field.bursts.shift()
    field.bursts.push(burst(event.clientX - rect.left, event.clientY - rect.top, elapsed, w))
  })

  function advance(dt) {
    field.length2 = 0
    if (pointer && pointer !== previous) {
      const rect = canvas.getBoundingClientRect()
      field.x = previous.x - rect.left
      field.y = previous.y - rect.top
      field.dx = pointer.x - previous.x
      field.dy = pointer.y - previous.y
      field.length2 = field.dx ** 2 + field.dy ** 2
      // Scale a velocity-based impulse by elapsed time for high refresh displays.
      const seconds = Math.min(dt, 1 / 36)
      field.kick = (1 - Math.exp(-Math.sqrt(field.length2) / (1080 * seconds))) * 60 * seconds
      activeUntil = elapsed + .32
      previous = pointer
    }
    for (let i = field.bursts.length - 1; i >= 0; i--) {
      const wave = field.bursts[i]
      const age = (elapsed - wave.start) / 1.12
      if (age >= 1) {
        field.bursts.splice(i, 1)
        continue
      }
      wave.radius = Math.min(860, w * .65) * (1 - (1 - age) ** 2)
      wave.strength = clamp((1 - age) * 1.55)
    }
  }

  function paint(dt = 0) {
    ctx.clearRect(0, 0, w, h)
    ctx.globalCompositeOperation = 'lighter'
    drawHero(ctx, w, h, elapsed, field, dt)
    for (const wave of field.bursts) drawSparks(ctx, wave, elapsed)
  }

  function step(now) {
    const active = pointer !== previous || elapsed < activeUntil || field.bursts.length
    // Use the display cadence during gestures, with a lower idle rate.
    if (now > last && (active || now - last >= 25)) {
      const dt = Math.min((now - last) / 1000, .08)
      elapsed += dt
      last = now
      advance(dt)
      paint(dt)
    }
    frame = requestAnimationFrame(step)
  }

  function sync() {
    cancelAnimationFrame(frame)
    if (!w || !h || !visible || document.hidden) {
      leave()
      return
    }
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
    field.radius = Math.min(110, Math.max(76, w * .075))
    leave()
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
    setPaused(value) {
      paused = value
      leave()
      sync()
    }
  }
}
