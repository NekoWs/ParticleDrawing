import { ParticleAssets } from 'particle-viewer/src/assets/particle-assets.ts'
import { clamp01, mix, mixColor } from 'particle-viewer/src/command/appearance.ts'
import { parseCommand } from 'particle-viewer/src/command/parse.ts'
import { drawing } from 'particle-viewer/src/preview/drawing.ts'
import { mixPosition } from 'particle-viewer/src/preview/geometry.ts'
import { Viewport } from 'particle-viewer/src/preview/viewport.ts'

// Distance for landscape and portrait framing, then elevation in radians.
const shots = {
  wing: [13.1, 13.1, 0],
  orbit: [8.5, 10.6, .38],
  wave: [8.6, 16.6, .31],
  lotus: [10.2, 10.5, .15],
}

function ease(t) {
  return t * t * (3 - 2 * t)
}

export function createShowcase(host, commands) {
  const models = new Map()
  const viewport = new Viewport(host, undefined, new ParticleAssets(() => {}), {
    orbitOnly: true, background: 'black',
  })
  viewport.setGrid(false)
  let model, shot, transition, frame, lastTick
  let lower, upper, interval

  function camera(progress = 1) {
    const [wide, narrow, elevation] = shot
    let distance = Math.max(wide, narrow / viewport.aspect)
    let pitch = elevation, yaw = 0
    const [x, y, z] = model.anchor
    if (transition?.camera) {
      // Orbit back from a dragged view, even if the camera is behind the particles.
      const [px, py, pz] = transition.camera
      const radius = Math.hypot(px - x, pz - z)
      distance = mix(Math.hypot(radius, py - y), distance, progress)
      pitch = mix(Math.atan2(py - y, radius), elevation, progress)
      yaw = Math.atan2(px - x, pz - z) * (1 - progress)
    }
    const radius = distance * Math.cos(pitch)
    return [x + radius * Math.sin(yaw), y + distance * Math.sin(pitch), z + radius * Math.cos(yaw), x, y, z, 38]
  }

  function show(name, morph) {
    if (!models.has(name)) models.set(name, drawing(parseCommand(commands[name]).command))
    model = models.get(name)
    shot = shots[name]
    transition = morph ? { frame, camera: viewport.cameraPose() } : undefined
    lastTick = interval = undefined
    if (!transition) viewport.setPreview(model, true, undefined, camera())
  }
  new ResizeObserver(() => {
    if (model) viewport.setPreview(model, true, undefined, camera())
  }).observe(host)
  host.addEventListener('pointerdown', () => {
    if (transition) transition.camera = undefined
  })

  function sample(tick) {
    // Evaluate formulas once per game tick. Only interpolate the two samples between ticks.
    const start = Math.floor(tick)
    if (start !== interval) {
      lower = start === interval + 1 ? upper : model.frame(start)
      upper = model.frame((start + 1) % model.duration)
      interval = start
    }
    const fraction = tick - start
    const progress = Math.min(1, tick / 26)
    if (transition?.camera) viewport.setPreview(model, true, undefined, camera(ease(progress)))
    if (progress === 1) transition = undefined
    const points = lower.points.map((p, i) => {
      const next = upper.points[i]
      const point = { ...p, position: mixPosition(p.position, next.position, fraction),
        color: mixColor(p.color, next.color, fraction) }
      if (transition) {
        const from = transition.frame.points[i]
        // Stagger the strands and bow their paths so the centre never collapses to a flash.
        const t = ease(clamp01(progress * 1.4 - .4 * i / lower.count))
        const arc = .18 * Math.sin(Math.PI * t)
        const [x, y] = point.position
        point.position = mixPosition(from.position, point.position, t)
        point.position[0] -= arc * (y - from.position[1])
        point.position[1] += arc * (x - from.position[0])
        point.color = mixColor(from.color, point.color, t)
        point.scale = 1 - 2 * arc
      }
      return point
    })
    return { ...lower, points }
  }

  return {
    show,
    get duration() { return model.duration },
    render(tick, dt) {
      if (tick !== lastTick) {
        frame = sample(tick)
        viewport.setFrame(frame)
        lastTick = tick
      }
      viewport.render(dt)
    },
  }
}
