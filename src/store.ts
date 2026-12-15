import { MEALS, NUTRIENT_KEYS, SOURCES, type Entry, type Nutrients, type Product, type Profile, type Source } from './nutrition.ts'
import * as sync from './sync.ts'

// shortcut: localStorage (~5 MB, roughly 7 years of entries); move to IndexedDB if it ever fills up.
const KEYS = {
  entries: 'platelog.entries',
  products: 'platelog.products',
  settings: 'platelog.settings',
  water: 'platelog.water', // { "YYYY-MM-DD": glasses }
  weights: 'platelog.weights', // WeightRecord[], oldest first
  favorites: 'platelog.favorites', // Favorite[]
}

export const PROVIDER_IDS = ['gemini', 'anthropic', 'openai'] as const
export type Provider = (typeof PROVIDER_IDS)[number]

export interface Goals {
  kcal: number
  carbs: number // g
  protein: number // g
  fat: number // g
  water: number // glasses of 250 ml
}

export interface Settings {
  provider: Provider
  keys: Partial<Record<Provider, string>>
  models: Partial<Record<Provider, string>>
  goals: Goals
  profile: Profile | null
}

export interface WeightRecord { date: string; kg: number }
export interface Favorite { id: string; name: string; grams: number | null; nutrients: Nutrients; source: Source }

// The owner's own targets are the defaults, so a fresh browser (e.g. the phone) starts with them.
export const DEFAULT_GOALS: Goals = { kcal: 2000, carbs: 210, protein: 150, fat: 62, water: 8 }
const DEFAULT_SETTINGS: Settings = { provider: 'gemini', keys: {}, models: {}, goals: DEFAULT_GOALS, profile: null }

// Owner's Gemini key from .env.local (gitignored), injected at build time so every device works without setup.
// Anyone who can open this build can read it: only serve the build privately (tailnet), never publish it.
const BUILD_GEMINI_KEY = (import.meta.env.VITE_GEMINI_KEY as string | undefined) || undefined

function read<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key)
    return raw ? (JSON.parse(raw) as T) : fallback
  } catch {
    return fallback
  }
}

function writeLocal(key: string, value: unknown) {
  try {
    localStorage.setItem(key, JSON.stringify(value))
  } catch (e) {
    // Quota or private-mode failure: surface it instead of silently losing the log.
    throw new Error(`Could not save to this browser's storage: ${(e as Error).message}`)
  }
}

// Server-side name of each whole-document key; entries sync one by one instead (see addEntries etc.).
const KV_NAME: Record<string, string> = {
  [KEYS.products]: 'products', [KEYS.water]: 'water', [KEYS.weights]: 'weights', [KEYS.favorites]: 'favorites',
}

/** Saves locally, then queues the change for the server (a no-op when no account is in use). */
function write(key: string, value: unknown) {
  writeLocal(key, value)
  if (KV_NAME[key]) sync.queue({ method: 'PUT', path: `kv/${KV_NAME[key]}`, body: value })
}

const withoutKeys = ({ keys: _keys, ...rest }: Settings) => rest // API keys stay on the device

// ---------- validation for anything read from a backup file (a trust boundary) ----------
type Raw = Record<string, unknown>
const isObj = (v: unknown): v is Raw => typeof v === 'object' && v !== null && !Array.isArray(v)
const isNum = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v) && v >= 0
const oneOf = <T extends string>(list: readonly T[], v: unknown): v is T => list.includes(v as T)
const text = (v: unknown, max = 120) => (typeof v === 'string' ? v.slice(0, max) : '')
const isCode = (v: unknown): v is string => typeof v === 'string' && /^\d{8,14}$/.test(v)
const isDate = (v: unknown): v is string => typeof v === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(v)
const clamp = (v: unknown, min: number, max: number, fallback: number) =>
  typeof v === 'number' && Number.isFinite(v) ? Math.min(max, Math.max(min, Math.round(v))) : fallback

export function cleanNutrients(v: unknown): Nutrients | null {
  if (!isObj(v) || !isNum(v.kcal)) return null
  const out: Nutrients = { kcal: v.kcal, protein: 0, carbs: 0, fat: 0 }
  for (const k of NUTRIENT_KEYS) if (k !== 'kcal' && isNum(v[k])) out[k] = v[k]
  return out
}

export function cleanEntry(v: unknown): Entry | null {
  if (!isObj(v)) return null
  const nutrients = cleanNutrients(v.nutrients)
  if (!nutrients || typeof v.id !== 'string' || !v.id || !isDate(v.date)) return null
  return {
    id: v.id.slice(0, 64),
    date: v.date,
    time: typeof v.time === 'string' && /^\d{2}:\d{2}$/.test(v.time) ? v.time : '00:00',
    meal: oneOf(MEALS, v.meal) ? v.meal : 'snack',
    name: text(v.name) || 'Food',
    grams: isNum(v.grams) ? v.grams : null,
    nutrients,
    source: oneOf(SOURCES, v.source) ? v.source : 'manual',
    ...(isCode(v.barcode) ? { barcode: v.barcode } : {}),
  }
}

export function cleanProduct(v: unknown): Product | null {
  if (!isObj(v) || !isCode(v.code)) return null
  const per100 = cleanNutrients(v.per100)
  const perServing = cleanNutrients(v.perServing)
  if (!per100 && !perServing) return null
  return {
    code: v.code,
    name: text(v.name) || `Product ${v.code}`,
    brand: text(v.brand) || undefined,
    per100,
    perServing,
    servingGrams: isNum(v.servingGrams) && v.servingGrams > 0 ? v.servingGrams : undefined,
    packageGrams: isNum(v.packageGrams) && v.packageGrams > 0 ? v.packageGrams : undefined,
    image: typeof v.image === 'string' && v.image.startsWith('https://') ? v.image : undefined,
    source: v.source === 'label' ? 'label' : 'off',
  }
}

function cleanFavorite(v: unknown): Favorite | null {
  if (!isObj(v) || typeof v.id !== 'string' || !v.id) return null
  const nutrients = cleanNutrients(v.nutrients)
  if (!nutrients) return null
  return {
    id: v.id.slice(0, 64),
    name: text(v.name) || 'Food',
    grams: isNum(v.grams) ? v.grams : null,
    nutrients,
    source: oneOf(SOURCES, v.source) ? v.source : 'manual',
  }
}

function cleanProfile(v: unknown): Profile | null {
  if (!isObj(v) || !oneOf(['male', 'female'] as const, v.sex) || !oneOf(['lose', 'maintain', 'gain'] as const, v.goal)) return null
  const { age, heightCm, weightKg, activity } = v
  if (!isNum(age) || !isNum(heightCm) || !isNum(weightKg) || !isNum(activity) || activity < 1 || activity > 2.5) return null
  return { sex: v.sex, goal: v.goal, age, heightCm, weightKg, activity }
}

export function cleanGoals(v: unknown, legacyKcal?: unknown): Goals {
  const g = isObj(v) ? v : {}
  return {
    kcal: clamp(g.kcal ?? legacyKcal, 800, 6000, DEFAULT_GOALS.kcal),
    carbs: clamp(g.carbs, 0, 1000, DEFAULT_GOALS.carbs),
    protein: clamp(g.protein, 0, 1000, DEFAULT_GOALS.protein),
    fat: clamp(g.fat, 0, 1000, DEFAULT_GOALS.fat),
    water: clamp(g.water, 1, 20, DEFAULT_GOALS.water),
  }
}

const stringMap = (v: unknown): Partial<Record<Provider, string>> =>
  isObj(v) ? Object.fromEntries(PROVIDER_IDS.filter((p) => typeof v[p] === 'string' && v[p]).map((p) => [p, v[p] as string])) : {}

/** Any stored or imported settings object -> valid Settings; bad fields fall back to defaults. */
export function cleanSettings(v: unknown): Settings {
  if (!isObj(v)) return { ...DEFAULT_SETTINGS, goals: { ...DEFAULT_GOALS } }
  return {
    provider: oneOf(PROVIDER_IDS, v.provider) ? v.provider : DEFAULT_SETTINGS.provider,
    keys: stringMap(v.keys),
    models: stringMap(v.models),
    goals: cleanGoals(v.goals, v.dailyKcal), // dailyKcal: settings saved before macro goals existed
    profile: cleanProfile(v.profile),
  }
}

export function getSettings(): Settings {
  const s = cleanSettings(read<unknown>(KEYS.settings, null))
  // A key typed in Settings wins; otherwise fall back to the build's default key.
  if (!s.keys.gemini && BUILD_GEMINI_KEY) s.keys.gemini = BUILD_GEMINI_KEY
  return s
}
export function saveSettings(s: Settings) {
  writeLocal(KEYS.settings, s)
  sync.queue({ method: 'PUT', path: 'kv/settings', body: withoutKeys(s) })
}

// ---------- diary (synced entry by entry, so two devices adding meals never overwrite each other) ----------
export const getEntries = (): Entry[] => read<Entry[]>(KEYS.entries, [])
export const entriesOn = (date: string) => getEntries().filter((e) => e.date === date)

export function addEntries(list: Entry[]) {
  writeLocal(KEYS.entries, [...getEntries(), ...list])
  for (const e of list) sync.queue({ method: 'PUT', path: `entries/${e.id}`, body: e })
}

export function updateEntry(entry: Entry) {
  writeLocal(KEYS.entries, getEntries().map((e) => (e.id === entry.id ? entry : e)))
  sync.queue({ method: 'PUT', path: `entries/${entry.id}`, body: entry })
}

export function deleteEntry(id: string) {
  writeLocal(KEYS.entries, getEntries().filter((e) => e.id !== id))
  sync.queue({ method: 'DELETE', path: `entries/${id}` })
}

// ---------- account data on this device ----------
const USER = 'platelog.user'
export const currentUser = () => localStorage.getItem(USER)
export const setCurrentUser = (name: string) => localStorage.setItem(USER, name)

/** Removes this device's copy of the diary (used when signing out or switching account). */
export function clearAll() {
  for (const k of [...Object.values(KEYS), USER]) localStorage.removeItem(k)
}

export const hasLocalData = () => getEntries().length > 0 || getWeights().length > 0 || getFavorites().length > 0

/** Everything the server keeps, for the first upload from a device that already has a diary. */
export function snapshot(): sync.ServerData {
  return {
    entries: getEntries(),
    kv: {
      settings: withoutKeys(getSettings()), products: read(KEYS.products, {}), water: read(KEYS.water, {}),
      weights: getWeights(), favorites: getFavorites(),
    },
  }
}

/** Replaces this device's copy with the account's data from the server; API keys on the device are kept. */
export function replaceAll(data: sync.ServerData) {
  writeLocal(KEYS.entries, data.entries.map(cleanEntry).filter((e): e is Entry => !!e))
  for (const [key, name] of Object.entries(KV_NAME)) {
    if (name in data.kv) writeLocal(key, data.kv[name])
    else localStorage.removeItem(key)
  }
  const keys = getSettings().keys
  if ('settings' in data.kv) writeLocal(KEYS.settings, { ...cleanSettings(data.kv.settings), keys })
}

// ---------- barcode cache ----------
export const getProduct = (code: string): Product | undefined => read<Record<string, Product>>(KEYS.products, {})[code]

export function saveProduct(p: Product) {
  write(KEYS.products, { ...read<Record<string, Product>>(KEYS.products, {}), [p.code]: p })
}

// ---------- water ----------
export const getWater = (date: string): number => read<Record<string, number>>(KEYS.water, {})[date] ?? 0

export function setWater(date: string, glasses: number) {
  write(KEYS.water, { ...read<Record<string, number>>(KEYS.water, {}), [date]: Math.max(0, Math.min(50, glasses)) })
}

// ---------- weight ----------
export const getWeights = (): WeightRecord[] => read<WeightRecord[]>(KEYS.weights, [])

/** One record per day: saving again on the same day replaces it. */
export function saveWeight(date: string, kg: number) {
  const list = getWeights().filter((w) => w.date !== date)
  write(KEYS.weights, [...list, { date, kg }].sort((a, b) => a.date.localeCompare(b.date)))
}

export function deleteWeight(date: string) {
  write(KEYS.weights, getWeights().filter((w) => w.date !== date))
}

// ---------- favorites ----------
export const getFavorites = (): Favorite[] => read<Favorite[]>(KEYS.favorites, [])
export const sameFood = (a: { name: string; nutrients: Nutrients }, b: { name: string; nutrients: Nutrients }) =>
  a.name === b.name && Math.round(a.nutrients.kcal) === Math.round(b.nutrients.kcal)

export function addFavorite(f: Favorite) {
  const list = getFavorites()
  if (!list.some((x) => sameFood(x, f))) write(KEYS.favorites, [f, ...list])
}

export function removeFavorite(id: string) {
  write(KEYS.favorites, getFavorites().filter((f) => f.id !== id))
}

// ---------- backup ----------
/** Backup without API keys, so the file is safe to share or keep in cloud storage. */
export function exportData(): string {
  const { keys: _keys, ...settings } = getSettings()
  return JSON.stringify(
    {
      app: 'platelog', version: 2, entries: getEntries(), products: read(KEYS.products, {}), settings,
      water: read(KEYS.water, {}), weights: getWeights(), favorites: getFavorites(),
    },
    null,
    2,
  )
}

/** Merges a backup into this device. Every field is validated; data already on this device wins; API keys are kept. */
export function importData(json: string): number {
  const data: unknown = JSON.parse(json)
  if (!isObj(data) || data.app !== 'platelog' || !Array.isArray(data.entries)) throw new Error('Not a PlateLog backup file')
  const known = new Set(getEntries().map((e) => e.id))
  const fresh: Entry[] = []
  for (const e of data.entries.map(cleanEntry)) {
    if (e && !known.has(e.id)) {
      known.add(e.id) // also drops duplicates inside the file
      fresh.push(e)
    }
  }
  addEntries(fresh)
  if (isObj(data.products)) {
    // Products already on this device win, so a backup cannot overwrite nutrition data you have checked.
    const incoming = Object.values(data.products).map(cleanProduct).filter((p): p is Product => !!p)
    write(KEYS.products, { ...Object.fromEntries(incoming.map((p) => [p.code, p])), ...read(KEYS.products, {}) })
  }
  if (isObj(data.water)) {
    const incoming = Object.entries(data.water).filter(([d, n]) => isDate(d) && isNum(n) && n <= 50)
    write(KEYS.water, { ...Object.fromEntries(incoming), ...read(KEYS.water, {}) })
  }
  if (Array.isArray(data.weights)) {
    const mine = new Set(getWeights().map((w) => w.date))
    for (const w of data.weights) {
      if (isObj(w) && isDate(w.date) && isNum(w.kg) && w.kg >= 20 && w.kg <= 400 && !mine.has(w.date)) saveWeight(w.date, w.kg)
    }
  }
  if (Array.isArray(data.favorites)) {
    for (const f of data.favorites.map(cleanFavorite)) if (f) addFavorite(f)
  }
  if (isObj(data.settings)) {
    const current = getSettings()
    saveSettings({ ...cleanSettings(data.settings), keys: current.keys })
  }
  return fresh.length
}
