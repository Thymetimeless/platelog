// Open Food Facts: free, open product database (ODbL). Browser calls are allowed (CORS *).
import type { Nutrients, Product } from './nutrition.ts'

const BASE = 'https://world.openfoodfacts.org'
const FIELDS = [
  'code', 'product_name', 'product_name_en', 'product_name_th', 'brands', 'nutriments',
  // `quantity` is unused but must be requested: with `nutriments` present, the server omits product_quantity without it.
  'serving_size', 'serving_quantity', 'quantity', 'product_quantity', 'image_front_small_url',
].join(',')
// Browsers drop User-Agent; Open Food Facts' own web app identifies itself with X-User-Agent instead.
const HEADERS = { 'X-User-Agent': 'Kalculator/0.1 (open-source web app)' }

type Raw = Record<string, any>

const n = (v: unknown): number | undefined => {
  const x = typeof v === 'string' ? Number(v) : v
  return typeof x === 'number' && Number.isFinite(x) && x >= 0 ? x : undefined
}

function nutrients(m: Raw, suffix: '_100g' | '_serving'): Nutrients | null {
  const kj = n(m[`energy-kj${suffix}`]) ?? n(m[`energy${suffix}`]) // plain "energy" is in kJ
  const kcal = n(m[`energy-kcal${suffix}`]) ?? (kj != null ? kj / 4.184 : undefined)
  if (kcal == null) return null
  const sodiumG = n(m[`sodium${suffix}`]) ?? (n(m[`salt${suffix}`]) != null ? n(m[`salt${suffix}`])! / 2.5 : undefined)
  return {
    kcal,
    protein: n(m[`proteins${suffix}`]) ?? 0,
    carbs: n(m[`carbohydrates${suffix}`]) ?? 0,
    fat: n(m[`fat${suffix}`]) ?? 0,
    sugar: n(m[`sugars${suffix}`]),
    fiber: n(m[`fiber${suffix}`]),
    sodium: sodiumG != null ? sodiumG * 1000 : undefined,
  }
}

export function toProduct(p: Raw, code: string): Product {
  const m: Raw = p.nutriments ?? {}
  const per100 = nutrients(m, '_100g')
  const perServing = nutrients(m, '_serving')
  const name = [p.product_name_th, p.product_name, p.product_name_en].find((s) => typeof s === 'string' && s.trim())
  // Product API: "7-11, EZYBAKE"; search API: ["xx:7-11", "xx:EZYBAKE"]
  const firstBrand = Array.isArray(p.brands) ? p.brands[0] : typeof p.brands === 'string' ? p.brands.split(',')[0] : undefined
  const brand = typeof firstBrand === 'string' ? firstBrand.replace(/^[a-z]{2}:/, '').trim() : undefined
  const image = typeof p.image_front_small_url === 'string' && p.image_front_small_url.startsWith('https://') ? p.image_front_small_url : undefined
  return {
    code: String(p.code ?? code),
    name: (name ?? `Product ${code}`).trim(),
    brand: brand || undefined,
    per100, // full precision; rounding happens when scaled or shown
    perServing,
    servingGrams: n(p.serving_quantity) || undefined,
    packageGrams: n(p.product_quantity) || undefined,
    image,
    source: 'off',
  }
}


async function getJson(url: string): Promise<Raw | null> {
  const res = await fetch(url, { headers: HEADERS, signal: AbortSignal.timeout(15_000) })
  if (res.status === 404) return null // unknown barcode
  if (res.status === 429 || res.status === 503) throw new Error('Open Food Facts is busy (rate limit). Wait a minute and try again')
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return res.json()
}

export async function lookupBarcode(code: string): Promise<Product | null> {
  if (!/^\d{8,14}$/.test(code)) return null
  // v3.4 is pinned on purpose: v3.5+ replace the flat `nutriments` object with a new `nutrition` shape.
  const data = await getJson(`${BASE}/api/v3.4/product/${code}?fields=${FIELDS}`)
  if (!data?.product || data.status === 'failure') return null
  return toProduct(data.product, code)
}

/** search-a-licious parses `q` as Lucene: escape operators so input like "(" or "brand:" cannot cause a 400. */
export const escapeLucene = (s: string) =>
  s.replace(/[+\-!(){}[\]^"~*?:\\/&|]/g, '\\$&').replace(/\b(AND|OR|NOT)\b/g, (w) => w.toLowerCase())

// The old /cgi/search.pl now requires a login; search-a-licious is the public, CORS-enabled search.
export async function searchProducts(query: string): Promise<Product[]> {
  const q = encodeURIComponent(escapeLucene(query))
  // No extra query params: search-a-licious rejects unknown ones with 422.
  const data = await getJson(`https://search.openfoodfacts.org/search?q=${q}&page_size=24&langs=en,th&fields=${FIELDS}`)
  return (data?.hits ?? []).filter((p: Raw) => p?.code).map((p: Raw) => toProduct(p, String(p.code)))
}
