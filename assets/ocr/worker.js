import * as ort from './vendor/ort.wasm.min.mjs'
import bidiFactory from './vendor/bidi.min.mjs'
import { Reader } from './reader/khatkhan.js'

ort.env.wasm.wasmPaths = new URL('./vendor/', import.meta.url).href
ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.min(2, navigator.hardwareConcurrency || 1) : 1

async function resource(path) {
  const response = await fetch(path, { cache: 'no-store' })
  if (!response.ok) throw new Error(path + ': ' + response.status)
  return response
}

async function gunzip(path) {
  const response = await resource(path)
  return new Response(response.body.pipeThrough(new DecompressionStream('gzip'))).text()
}

async function createReader() {
  const [det, rec, dict, lexicon, words, numbers, detPP] = await Promise.all([
    resource('./models/det.onnx').then(r => r.arrayBuffer()),
    resource('./models/rec.onnx').then(r => r.arrayBuffer()),
    resource('./models/rec.dict.txt').then(r => r.text()),
    gunzip('./models/lexicon.txt.gz'),
    gunzip('./models/words.tsv.gz'),
    resource('./models/numbers.onnx').then(r => r.arrayBuffer()),
    resource('./models/detector.json').then(r => r.json()),
  ])
  return Reader.create({
    ort, bidi: bidiFactory(), det: new Uint8Array(det), rec: new Uint8Array(rec),
    dict, lexicon, words, numbers: new Uint8Array(numbers), detPP,
    recBatch: 4, sessionOptions: { executionProviders: ['wasm'] },
  })
}

const report = error => postMessage({ type: 'error', message: String(error.message || error) })
const reader = createReader()
reader.then(() => postMessage({ type: 'ready' }), report)

self.onmessage = async ({ data: { page, screen } }) => {
  let bitmap
  try {
    const engine = await reader
    bitmap = await createImageBitmap(await (await resource('./page/' + page)).blob())
    const { width: w, height: h } = bitmap
    const canvas = new OffscreenCanvas(w, h)
    const context = canvas.getContext('2d', { willReadFrequently: true })
    context.fillStyle = '#fff'
    context.fillRect(0, 0, w, h)
    context.drawImage(bitmap, 0, 0)
    let rgba = context.getImageData(0, 0, w, h).data
    const data = new Uint8Array(w * h * 3)
    for (let source = 0, target = 0; source < rgba.length; source += 4) {
      data[target++] = rgba[source]
      data[target++] = rgba[source + 1]
      data[target++] = rgba[source + 2]
    }
    rgba = null
    canvas.width = canvas.height = 0
    const image = { w, h, c: 3, data }
    // App screens may use bright text over dark backgrounds.
    let dark = 0, sampled = 0
    for (let index = 0; screen && index < data.length; index += 117) {
      sampled++
      if (data[index] + data[index + 1] + data[index + 2] < 285) dark++
    }
    if (dark > sampled * 0.68) {
      for (let index = 0; index < data.length; index++) data[index] = 255 - data[index]
    }
    const lines = await engine.readPage(image)
    const text = lines.map(line => line.text.trim()).filter(Boolean).join('\n')
    postMessage({ type: 'result', page, text })
  } catch (error) {
    report(error)
  } finally {
    bitmap?.close()
  }
}
