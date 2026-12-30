import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { chromium, webkit } from 'playwright'
import { preview } from 'vite'
import { commands } from '../showcase.js'

let server
let root = process.env.SITE_URL
before(async () => {
  if (root) return
  server = await preview({ preview: { host: '127.0.0.1', port: 0 }, build: { outDir: 'build' } })
  root = server.resolvedUrls.local[0]
})
after(() => server?.close())

for (const browserType of [chromium, webkit]) {
  const desktop = browserType === chromium
  async function openPage(t, options = {}) {
    const browser = await browserType.launch()
    t.after(() => browser.close())
    const page = await browser.newPage({
      viewport: desktop ? { width: 1366, height: 768 } : { width: 320, height: 700 },
      ...(desktop ? { permissions: ['clipboard-read', 'clipboard-write'] } : { hasTouch: true }),
      ...options,
    })
    const errors = []
    page.on('pageerror', error => errors.push(error.message))
    t.after(() => assert.deepEqual(errors, []))
    return page
  }

  test(browserType.name() + ' — showcase playback, commands and reduced motion', async t => {
    const page = await openPage(t, { reducedMotion: 'reduce' })
    await page.goto(root + '#showcase')
    await page.locator('.stage').scrollIntoViewIfNeeded()
    await page.locator('.stage[data-state=loaded] #preview canvas').waitFor()
    const active = page.locator('[data-shape][aria-pressed=true]')
    const selected = () => active.getAttribute('data-shape')
    const progress = () => active.evaluate(el => Number(el.style.getPropertyValue('--progress')))
    const link = async () => new URL(await page.locator('#viewer-link').getAttribute('href')).searchParams.get('command')
    const motion = page.locator('#preview-motion')
    const order = await page.locator('[data-shape]').evaluateAll(items => items.map(item => item.dataset.shape))
    assert.deepEqual(order, Object.keys(commands))
    assert.equal(await selected(), order[0])
    assert.equal(await progress(), 0)
    for (const name of order) {
      await page.locator(`[data-shape="${name}"]`).click()
      assert.equal(await selected(), name)
      assert.equal(await link(), commands[name])
      if (desktop) {
        await page.locator('#copy-scene').click()
        assert.equal(await page.evaluate(() => navigator.clipboard.readText()), commands[name])
      }
    }
    await page.locator('#language').click()
    assert.equal(await selected(), order.at(-1))
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth), 0)
    await motion.click()
    await page.locator(`[data-shape="${order[0]}"][aria-pressed=true]`).waitFor()
    assert.equal(await link(), commands[order[0]])
    await motion.click()
    const pausedAt = await progress()
    await page.evaluate(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done))))
    assert.equal(await progress(), pausedAt)
  })

  test(browserType.name() + ' — edit, render, copy, search and navigate', async t => {
    const page = await openPage(t)
    await page.goto(root + 'docs/')
    const sample = page.locator('[data-playground]').first()
    const editor = sample.locator('.cm-content')
    const source = () => sample.locator('pre code').textContent()
    const link = async () => new URL(await sample.locator('.bar a').getAttribute('href')).searchParams.get('command')
    await sample.locator('.viewport[data-renderer] canvas').waitFor()
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth), 0)
    const initial = await source()
    await sample.locator('input[name=radius]').fill('3')
    assert.match(await source(), /radius 3\b/)
    assert.equal(await link(), await source())
    await sample.locator('.seek').fill('20')
    assert.match(await sample.locator('.time').textContent(), /^20 \/ /)

    if (desktop) {
      await editor.focus()
      await page.keyboard.press('Control+a')
      await page.keyboard.press('/')
      assert.equal(await page.locator('dialog').isVisible(), false)
      await page.keyboard.insertText('pdraw draw ci')
      await page.getByRole('option', { name: 'circle' }).waitFor()
      await page.keyboard.press('Tab')
      assert.equal((await source()).trim(), '/pdraw draw circle')
      await page.keyboard.press('Control+a')
      await page.keyboard.insertText('/pdraw draw invalid_shape')
      await sample.locator('.issue').waitFor()
      await page.keyboard.press('Control+a')
      await page.keyboard.insertText('/pdraw draw sphere radius 2 count 32')
      await sample.locator('.issue').waitFor({ state: 'hidden' })
      const routed = '/pdraw particle emitter wave at 0 79 26 sample count 2048 spawn set color.a "0.5" look glow normal life -1 rate all max all window 0 until 1 start instanced'
      await page.keyboard.press('Control+a')
      await page.keyboard.insertText(routed)
      const route = sample.locator('.route-jump')
      await route.click()
      assert.equal(await page.evaluate(() => window.getSelection()?.toString()), 'color.a')
      assert.equal(await link(), routed)
      assert.equal(await sample.locator('.preview-panel').isVisible(), true)
      await page.keyboard.insertText('color.r')
      await sample.locator('.issue').waitFor({ state: 'hidden' })
      assert.equal(await source(), routed.replace('color.a', 'color.r'))
      await sample.locator('.copy').click()
      assert.equal(await page.evaluate(() => navigator.clipboard.readText()), await source())
      assert.equal(await link(), await source())
    }
    await sample.locator('.reset').click()
    assert.equal(await source(), initial)
    await sample.locator('.toggle-preview').click()
    assert.equal(await sample.locator('.preview-panel').isVisible(), false)

    await page.locator('.language').click()
    await page.waitForURL(root + 'docs/en/')
    await page.locator('.find').click()
    await page.locator('dialog input').fill('bezier')
    await page.locator('dialog a.selected').waitFor()
    await page.keyboard.press('Enter')
    await page.waitForURL(/docs\/en\/formulas\//)
    await sample.locator('.toggle-preview').click()
    await sample.locator('.viewport[data-renderer] canvas').waitFor()
    await page.waitForFunction(() => document.querySelector('.seek').max > 0)
    assert.equal(await sample.locator('.issue').isVisible(), false)
  })
}
