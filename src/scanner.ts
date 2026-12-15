import { BarcodeDetector, prepareZXingModule } from 'barcode-detector/ponyfill'
import wasmUrl from 'zxing-wasm/reader/zxing_reader.wasm?url'
import { extractGtin } from './gs1.ts'

// Serve the ZXing wasm from our own origin (works offline, no CDN dependency).
prepareZXingModule({
  overrides: { locateFile: (path: string, prefix: string) => (path.endsWith('.wasm') ? wasmUrl : prefix + path) },
})

// Retail barcodes plus QR (GS1 Digital Link) and DataMatrix (7-Eleven ready meals).
// Created on first use: the constructor starts the ~1 MB wasm download.
let detector: BarcodeDetector | null = null
const getDetector = () =>
  (detector ??= new BarcodeDetector({ formats: ['ean_13', 'ean_8', 'upc_a', 'upc_e', 'qr_code', 'data_matrix'] }))

export const canLiveScan = () => window.isSecureContext && !!navigator.mediaDevices?.getUserMedia

// Packs often print a promo/LINE QR next to the barcode, and zxing lists codes by position, so prefer a product code.
const productCode = (codes: { rawValue: string }[]) => codes.find((c) => extractGtin(c.rawValue))?.rawValue

/** Reads a still photo: the first product code, else the first code of any kind (so the caller can explain it). */
export async function scanImage(blob: Blob): Promise<string | null> {
  const codes = await getDetector().detect(blob)
  return productCode(codes) ?? codes[0]?.rawValue ?? null
}

/**
 * Streams the rear camera into `video` and calls onCode with the first product code seen.
 * Codes that are not products (e.g. a website QR) only trigger onOther and scanning continues.
 * Call the returned stop() to cancel; it also runs automatically after a hit.
 */
export function startLiveScan(
  video: HTMLVideoElement,
  onCode: (raw: string) => void,
  onError: (e: Error) => void,
  onOther: (raw: string) => void,
) {
  let stream: MediaStream | null = null
  let stopped = false
  let timer = 0

  const stop = () => {
    stopped = true
    clearTimeout(timer)
    stream?.getTracks().forEach((t) => t.stop())
    video.srcObject = null
  }

  const tick = async () => {
    if (stopped) return
    try {
      if (video.readyState >= 2) {
        const codes = await getDetector().detect(video)
        const hit = productCode(codes)
        if (hit && !stopped) {
          stop()
          onCode(hit)
          return
        }
        if (codes.length && !stopped) onOther(codes[0].rawValue)
      }
    } catch {
      // A single bad frame is not fatal; keep scanning.
    }
    timer = window.setTimeout(tick, 150)
  }

  navigator.mediaDevices
    .getUserMedia({ video: { facingMode: { ideal: 'environment' }, width: { ideal: 1280 }, height: { ideal: 720 } }, audio: false })
    .then(async (s) => {
      if (stopped) return s.getTracks().forEach((t) => t.stop())
      stream = s
      video.setAttribute('playsinline', '') // iOS: no fullscreen takeover
      video.muted = true
      video.srcObject = s
      await video.play()
      tick()
    })
    .catch((e: Error) => {
      stop()
      onError(e)
    })

  return stop
}

/** Downscales a photo to a JPEG suitable for a vision model (smaller = faster and cheaper). */
export async function toJpegBase64(blob: Blob, maxSide = 1280): Promise<string> {
  const bmp = await createImageBitmap(blob)
  const scale = Math.min(1, maxSide / Math.max(bmp.width, bmp.height))
  const canvas = document.createElement('canvas')
  canvas.width = Math.round(bmp.width * scale)
  canvas.height = Math.round(bmp.height * scale)
  canvas.getContext('2d')!.drawImage(bmp, 0, 0, canvas.width, canvas.height)
  bmp.close()
  return canvas.toDataURL('image/jpeg', 0.85).split(',')[1]
}
