let worker
try {
  worker = new Worker('./worker.js', { type: 'module' })
  worker.onmessage = ({ data: message }) => {
    if (message.type === 'ready') NativeOcr.ready()
    if (message.type === 'result') NativeOcr.result(message.page, message.text)
    if (message.type === 'error') NativeOcr.failed(message.message)
  }
  worker.onerror = event => NativeOcr.failed(event.message || 'OCR worker failed')
  globalThis.readPage = (page, screen) => worker.postMessage({ page, screen })
} catch (error) {
  NativeOcr.failed(String(error))
}
