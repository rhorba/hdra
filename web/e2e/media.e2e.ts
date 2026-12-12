import { expect, test, type Locator, type Page } from '@playwright/test'
import {
  expectTick,
  messages,
  openChat,
  send,
  signIn,
  startChat,
  unique,
  USERS,
  type Device,
} from './helpers'

let devices: Device[] = []
test.afterEach(async () => {
  await Promise.all(devices.map((d) => d.context.close()))
  devices = []
})

async function open(...args: Parameters<typeof signIn>): Promise<Device> {
  const device = await signIn(...args)
  devices.push(device)
  return device
}

/** A real 1200 × 900 PNG drawn in the page: something the API's thumbnail consumer can decode. */
async function photoFile(page: Page): Promise<{ name: string; mimeType: string; buffer: Buffer }> {
  const base64 = await page.evaluate(() => {
    const canvas = document.createElement('canvas')
    canvas.width = 1200
    canvas.height = 900
    const ctx = canvas.getContext('2d')!
    const gradient = ctx.createLinearGradient(0, 0, 1200, 900)
    gradient.addColorStop(0, '#f4b942')
    gradient.addColorStop(1, '#3c3f99')
    ctx.fillStyle = gradient
    ctx.fillRect(0, 0, 1200, 900)
    return canvas.toDataURL('image/png').split(',')[1]
  })
  return { name: 'medina.png', mimeType: 'image/png', buffer: Buffer.from(base64, 'base64') }
}

/** The newest bubble holding a photo with this alt text. */
function lastPhoto(page: Page, alt: string): Locator {
  return messages(page)
    .getByRole('listitem')
    .filter({ has: page.getByAltText(alt) })
    .last()
}

/** The image really decoded in the browser, not just an <img> with a src. */
async function expectLoaded(image: Locator) {
  await expect
    .poll(() => image.evaluate((img: HTMLImageElement) => img.complete && img.naturalWidth > 0), {
      timeout: 15_000,
    })
    .toBe(true)
}

test('photo — amina sends a photo; youssef sees the thumbnail, then the full image', async ({
  browser,
}) => {
  const amina = await open(browser, 'amina')
  const youssef = await open(browser, 'youssef')
  await startChat(amina.page, USERS.youssef.name)
  // A marker so this run's photo is the one right after it (conversations persist between runs).
  const marker = unique('photo next')
  await send(amina.page, marker)

  // When amina attaches a photo, it uploads straight to the store and goes out as an IMAGE message.
  await amina.page.getByTestId('photo-input').setInputFiles(await photoFile(amina.page))
  const mine = lastPhoto(amina.page, 'Your photo')
  await expect(mine.locator('[data-tick]')).toHaveAttribute('data-tick', /sent|delivered|read/, {
    timeout: 20_000,
  })
  await expectLoaded(mine.getByAltText('Your photo'))
  await expectTick(amina.page, marker, 'delivered')

  // Youssef sees it after the marker: a thumbnail in a box sized from the re-encoded 1200 × 900.
  await openChat(youssef.page, USERS.amina.name)
  const theirs = lastPhoto(youssef.page, `Photo from ${USERS.amina.name}`)
  await expect(theirs).toBeVisible()
  const thumb = theirs.getByAltText(`Photo from ${USERS.amina.name}`)
  await expectLoaded(thumb)
  const box = await theirs.getByRole('button', { name: /open full size/ }).boundingBox()
  expect(box?.width).toBeCloseTo(240, 0)
  expect(box?.height).toBeCloseTo(180, 0)
  // Straight from the store with a short-lived signed URL: the bytes never pass through the API.
  expect(await thumb.getAttribute('src')).toMatch(/X-Amz-Signature=/)

  // A tap opens the full image; Escape closes it.
  await theirs.getByRole('button', { name: /open full size/ }).click()
  const viewer = youssef.page.getByRole('dialog', { name: `Photo from ${USERS.amina.name}` })
  await expectLoaded(viewer.getByAltText(`Photo from ${USERS.amina.name}`))
  await youssef.page.keyboard.press('Escape')
  await expect(viewer).toBeHidden()

  // Amina's ticks follow: youssef has looked.
  await expect(mine.locator('[data-tick]')).toHaveAttribute('data-tick', 'read', {
    timeout: 15_000,
  })
})
