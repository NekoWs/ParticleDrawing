import { mkdirSync, writeFileSync } from 'node:fs'
import { strToU8, zipSync } from 'fflate'
import assert from 'node:assert/strict'

// One entry per pack format, shared by the version tables and ZIP metadata.
const formats = [
  [['1.21', '1.21.1'], 48],
  [['1.21.2', '1.21.3'], 57],
  [['1.21.4'], 61],
  [['1.21.5'], 71],
  [['1.21.6'], 80],
  [['1.21.7', '1.21.8'], 81],
  [['1.21.9', '1.21.10'], [88, 0]],
  [['1.21.11'], [94, 1]],
  [['26.2'], [107, 1]],
  [['26.3'], [121, 0]],
  [['26.4'], [129, 0]],
]
const filename = version => `pd-ring-${version}.zip`
export const packLinks = new Set(formats.map(([[version]]) => filename(version)))

export function packTable(lang) {
  const zh = lang === 'zh'
  const table = [zh ? '| Minecraft | 数据包格式 | 下载示例 |' : '| Minecraft | Data pack format | Download |',
    '| --- | --- | --- |']
  for (const [versions, format] of formats) {
    const label = versions.join(zh ? '、' : ', ')
    const code = JSON.stringify(format)
    table.push('| ' + label + ' | `' + code + '` | [ZIP](' + filename(versions[0]) + ') |')
  }
  return table.join('\n')
}

export function writePacks(examples) {
  const functions = examples.filter(([kind]) => kind === 'mcfunction')
  assert.equal(functions.length, 2, 'Expected start and stop functions in datapacks.md')
  const dir = 'data/pd_demo/function/ring/'
  mkdirSync('build/docs/packs')
  for (const [[version], format] of formats) {
    const pack = {
      description: 'ParticleDrawing ring',
      ...(Array.isArray(format) ? { min_format: format, max_format: format } : { pack_format: format }),
    }
    if (version === '26.3') {
      assert.deepEqual(JSON.parse(examples.find(([kind]) => kind === 'json')[1]), { pack })
    }
    const bytes = zipSync({
      'pack.mcmeta': strToU8(JSON.stringify({ pack }) + '\n'),
      [dir + 'start.mcfunction']: strToU8(functions[0][1] + '\n'),
      [dir + 'stop.mcfunction']: strToU8(functions[1][1] + '\n'),
    }, { mtime: new Date(2020, 0, 1) })
    writeFileSync('build/docs/packs/' + filename(version), bytes)
  }
}
