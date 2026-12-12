import { parseCommand } from 'particle-viewer/src/command/parse.ts'
import { createPreview } from 'particle-viewer/src/preview/create-preview.ts'

// Fail the build if an example stops working with the pinned editor and renderer.
export function checkPreview(source, label) {
  const { command, issue } = parseCommand(source)
  if (!command || issue) throw Error(`${label}: ${issue?.key} at ${issue?.offset}\n${source}`)
  const preview = createPreview(command)
  for (const tick of [0, 1, 10, preview.duration / 2]) {
    const frame = preview.frame(tick)
    if (frame.count || frame.segments.length) return preview
  }
  throw Error(`${label}: empty preview\n${source}`)
}
