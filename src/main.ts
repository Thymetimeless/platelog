import './style.css'
import { analyzeMeal, PROVIDERS, readLabel, suggestMeals, type FoodItem } from './ai.ts'
import { extractGtin } from './gs1.ts'
import { lookupBarcode, searchProducts } from './off.ts'
import {
  addDays, dailyTarget, forGrams, guessMeal, localDate, scale, streak, sum,
  type Entry, type Nutrients, type Product, type Profile, type Source,
} from './nutrition.ts'
import { canLiveScan, scanImage, startLiveScan, toJpegBase64 } from './scanner.ts'
import * as store from './store.ts'
import * as sync from './sync.ts'

// ---------- tiny DOM helper: strings always become text nodes, so API data can never inject HTML ----------
type Child = Node | string | number | null | undefined | false
type Props = Record<string, unknown>

function h<K extends keyof HTMLElementTagNameMap>(tag: K, props: Props = {}, ...children: Child[]): HTMLElementTagNameMap[K] {
  const el = document.createElement(tag)
  for (const [k, v] of Object.entries(props)) {
    if (v == null || v === false) continue
    if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2), v as EventListener)
    else if (k === 'value' || k === 'checked') (el as unknown as Record<string, unknown>)[k] = v
    else el.setAttribute(k, v === true ? '' : String(v))
  }
  for (const c of children) if (c != null && c !== false) el.append(c instanceof Node ? c : String(c))
  return el
}

const app = document.querySelector<HTMLDivElement>('#app')!
let cleanup: (() => void) | null = null
let today = localDate()
let day = today // the day shown on the home screen
let nav = 0 // bumped on every screen change; async flows compare it to know the user has moved on
let onHome = false

function paint(nodes: (Node | null)[], isHome: boolean) {
  cleanup?.()
  cleanup = null
  nav++
  onHome = isHome
  app.replaceChildren(...nodes.filter((n): n is Node => n != null))
  window.scrollTo(0, 0)
}

/** Shows any screen except home, with one history entry so the phone's Back button returns home instead of leaving. */
function show(...nodes: (Node | null)[]) {
  if (!history.state?.platelog) history.pushState({ platelog: true }, '')
  paint(nodes, false)
}

window.addEventListener('popstate', () => home())

/** Keeps "Today" right when the app stays open past midnight; a past day the user picked stays put. */
function syncToday() {
  const now = localDate()
  if (now === today) return
  if (day === today) day = now
  today = now
}

document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible' && localDate() !== today) {
    syncToday()
    if (onHome) home()
  }
})

// Values as recorded, not rounded to whole units: 0.1 stays 0.1 (at most 2 decimals, same as the Android app).
const fmt = (n: number | undefined) => (n == null ? '–' : (Math.round(n * 100) / 100).toLocaleString())
const fmt1 = fmt
const amountText = (f: { grams: number | null; servings?: number }) =>
  f.servings ? `${fmt(f.servings)}\u00A0${f.servings > 1 ? 'units' : 'unit'}` : f.grams ? `${fmt(f.grams)} g` : ''
const uid = () => crypto.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(36).slice(2)}`
const nowTime = () => new Date().toTimeString().slice(0, 5)

const topBar = (title: string, back: () => void = home) =>
  h('header', { class: 'bar' }, h('button', { class: 'icon', 'aria-label': 'Back', onclick: back }, '‹'), h('h1', {}, title))

function loading(text: string, extra?: Node) {
  // A ticking counter shows the app is still waiting, not frozen (AI answers can take a while).
  const elapsed = h('small', { class: 'muted block' }, '0 s')
  show(topBar('Working…'), h('div', { class: 'center' }, extra ?? null, h('div', { class: 'spinner', role: 'status' }), h('p', {}, text), elapsed))
  const start = Date.now()
  const timer = setInterval(() => {
    const s = Math.round((Date.now() - start) / 1000)
    elapsed.textContent = s < 30 ? `${s} s` : `${s} s · still waiting for the AI. Tap ‹ to cancel.`
  }, 1000)
  cleanup = () => clearInterval(timer)
}

function errorView(e: unknown, retry?: () => void) {
  show(
    topBar('Something went wrong'),
    h('div', { class: 'card error' }, h('p', {}, (e as Error)?.message ?? String(e))),
    h('div', { class: 'row' },
      retry ? h('button', { class: 'primary', onclick: retry }, 'Try again') : null,
      h('button', { onclick: home }, 'Home')),
  )
}


// Strong reference: a detached file input can be garbage-collected while the camera app is open, losing the photo.
let picker: HTMLInputElement | null = null

function pickFiles(accept: string, capture: string | null, multiple: boolean, onFiles: (fs: File[]) => void) {
  const input = h('input', { type: 'file', accept, capture, multiple })
  picker = input
  input.addEventListener('change', () => {
    const fs = [...(input.files ?? [])]
    if (picker === input) picker = null
    if (fs.length) onFiles(fs)
  })
  input.click()
}

const pickFile = (accept: string, onFile: (f: File) => void) => pickFiles(accept, null, false, (fs) => onFile(fs[0]))
const pickImage = (onBlob: (b: Blob) => void, camera: boolean) => pickFiles('image/*', camera ? 'environment' : null, false, (fs) => onBlob(fs[0]))
const MAX_PHOTOS = 3

function requireKey(): boolean {
  const s = store.getSettings()
  if (s.keys[s.provider] || (s.provider === 'gemini' && store.currentUser())) return true // signed in: server AI
  alert(`Add your ${PROVIDERS[s.provider].label} API key in Settings first (Gemini has a free tier).`)
  settings()
  return false
}

// ---------- home / today ----------
const dayTitle = (d: string) =>
  d === today ? 'Today' : d === addDays(today, -1) ? 'Yesterday'
  : new Date(`${d}T12:00:00`).toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short' })

/** Calorie ring: the arc fills as the day's calories add up and turns red past the goal. */
function ring(eaten: number, goal: number) {
  const ns = 'http://www.w3.org/2000/svg'
  const svg = document.createElementNS(ns, 'svg')
  svg.setAttribute('viewBox', '0 0 120 120')
  svg.setAttribute('aria-hidden', 'true')
  // Gradient for the arc (coral -> pink); referenced from style.css as url(#ring-grad).
  const defs = document.createElementNS(ns, 'defs')
  const grad = document.createElementNS(ns, 'linearGradient')
  grad.id = 'ring-grad'
  for (const [offset, color] of [['0%', 'var(--grad-a)'], ['100%', 'var(--grad-b)']]) {
    const stop = document.createElementNS(ns, 'stop')
    stop.setAttribute('offset', offset)
    stop.setAttribute('style', `stop-color:${color}`)
    grad.append(stop)
  }
  defs.append(grad)
  svg.append(defs)
  const len = 2 * Math.PI * 52
  for (const [cls, part] of [['track', 1], [eaten > goal ? 'fill over' : 'fill', Math.min(1, eaten / goal)]] as const) {
    const c = document.createElementNS(ns, 'circle')
    for (const [k, v] of Object.entries({ cx: 60, cy: 60, r: 52, class: cls, 'stroke-dasharray': `${part * len} ${len}` })) c.setAttribute(k, String(v))
    svg.append(c)
  }
  return svg
}

function macroTile(icon: string, label: string, eaten: number, goal: number, cls: string) {
  const pct = goal > 0 ? Math.min(100, (eaten / goal) * 100) : 0
  const left = goal - eaten
  return h('div', { class: `macro ${cls}` },
    h('span', { class: 'macro-icon', 'aria-hidden': 'true' }, icon),
    h('span', { class: 'macro-label' }, label),
    h('span', { class: 'macro-val' }, h('b', {}, fmt(eaten)), `/${fmt(goal)}g`),
    h('div', { class: `progress${eaten > goal ? ' over' : ''}`, role: 'progressbar', 'aria-label': `${label} ${fmt(eaten)} of ${fmt(goal)} grams`,
      'aria-valuenow': Math.round(pct), 'aria-valuemin': 0, 'aria-valuemax': 100 }, h('div', { style: `width:${pct}%` })),
    h('small', { class: 'macro-left' }, left >= 0 ? `${fmt(left)} g left` : `${fmt(-left)} g over`))
}

/** Monday-to-Sunday strip for the week of the shown day; a dot marks days with entries. */
function weekStrip(logged: Set<string>) {
  const dow = (new Date(`${day}T12:00:00`).getDay() + 6) % 7 // 0 = Monday
  const monday = addDays(day, -dow)
  return h('nav', { class: 'week', 'aria-label': 'Week' }, ...Array.from({ length: 7 }, (_, i) => {
    const d = addDays(monday, i)
    const date = new Date(`${d}T12:00:00`)
    return h('button', {
      class: `${d === day ? 'sel' : ''}${logged.has(d) ? ' has' : ''}`, disabled: d > today, 'aria-current': d === day ? 'date' : null,
      'aria-label': date.toLocaleDateString(undefined, { weekday: 'long', day: 'numeric', month: 'long' }),
      onclick: () => { day = d; home() },
    }, h('small', {}, date.toLocaleDateString(undefined, { weekday: 'narrow' })), String(date.getDate()))
  }))
}

/** Water card: one tappable drop per glass of the goal; tapping drop N sets the day to N glasses. */
function waterCard(goal: number) {
  const count = h('b')
  const litres = h('small')
  const drops = h('div', { class: 'drops' })
  const paintWater = () => {
    const n = store.getWater(day)
    count.textContent = `${n} / ${goal} glasses`
    litres.textContent = ` · ${(n * 0.25).toLocaleString()} L`
    drops.replaceChildren(...Array.from({ length: Math.max(goal, n) }, (_, i) =>
      h('button', { class: `drop${i < n ? ' full' : ''}`, 'aria-label': `${i + 1} glass${i ? 'es' : ''}`, 'aria-pressed': i < n,
        onclick: () => set(i + 1 === n ? i : i + 1) }, '💧')))
  }
  const set = (n: number) => {
    store.setWater(day, n)
    paintWater()
  }
  const card = h('section', { class: 'card water' },
    h('div', { class: 'water-head' },
      h('p', {}, h('span', { 'aria-hidden': 'true' }, '💧 '), count, litres),
      h('button', { class: 'round', 'aria-label': 'Remove a glass of water', onclick: () => set(store.getWater(day) - 1) }, '−'),
      h('button', { class: 'round add', 'aria-label': 'Add a glass of water (250 ml)', onclick: () => set(store.getWater(day) + 1) }, '+')),
    drops)
  paintWater()
  return card
}


function home() {
  if (history.state?.platelog) return history.back() // popstate calls home() again from the base entry
  syncToday()
  const s = store.getSettings()
  const g = s.goals
  const all = store.getEntries()
  const entries = all.filter((e) => e.date === day)
  const total = sum(entries.map((e) => e.nutrients))
  const left = g.kcal - total.kcal
  const logged = new Set(all.map((e) => e.date))
  const days = streak(logged, today)
  const isToday = day === today

  paint([
    h('header', { class: 'bar' },
      h('button', { class: 'icon', 'aria-label': 'Previous day', onclick: () => { day = addDays(day, -1); home() } }, '‹'),
      h('h1', {}, dayTitle(day)),
      h('button', { class: 'icon', 'aria-label': 'Next day', onclick: () => { day = addDays(day, 1); home() }, disabled: isToday }, '›')),
    weekStrip(logged),
    h('section', { class: 'card summary' },
      h('div', { class: 'ring-row' },
        h('div', { class: 'ring' }, ring(total.kcal, g.kcal),
          h('div', { class: 'ring-text' },
            h('b', {}, fmt(Math.abs(left))), h('small', {}, left >= 0 ? 'kcal left' : 'kcal over'))),
        h('div', { class: 'ring-side' },
          h('p', {}, h('small', { class: 'muted block' }, 'Eaten'), h('b', {}, fmt(total.kcal)), ' kcal'),
          h('p', {}, h('small', { class: 'muted block' }, 'Goal'), h('b', {}, fmt(g.kcal)), ' kcal'),
          days ? h('p', { class: 'streak' }, `🔥 ${days}-day streak`) : null)),
      h('div', { class: 'macros' },
        macroTile('🍞', 'Carbs', total.carbs, g.carbs, 'carbs'),
        macroTile('🥩', 'Protein', total.protein, g.protein, 'protein'),
        macroTile('🧀', 'Fat', total.fat, g.fat, 'fat'))),
    waterCard(g.water),
    h('h2', { class: 'section-title' }, 'Add food'),
    h('nav', { class: 'actions' },
      h('button', { class: 'a-photo', onclick: photoFlow }, h('span', {}, '📷'), 'Photo'),
      h('button', { class: 'a-scan', onclick: scanFlow }, h('span', {}, '▥'), 'Barcode'),
      h('button', { class: 'a-text', onclick: describeFlow }, h('span', {}, '✍️'), 'Describe'),
      h('button', { class: 'a-search', onclick: searchFlow }, h('span', {}, '🔍'), 'Search'),
      h('button', { class: 'a-quick', onclick: quickAdd }, h('span', {}, '⚡'), 'Quick add'),
      h('button', { class: 'a-fav', onclick: favoritesFlow }, h('span', {}, '⭐'), 'Favorites')),
    isToday ? h('button', { class: 'ideas', onclick: () => ideasFlow(total, g) }, '💡 What can I still eat today? (AI ideas)') : null,
    // One list in the order eaten (no breakfast/lunch/dinner groups: meals are not at fixed times).
    entries.length
      ? h('section', { class: 'card' },
          h('h2', { class: 'food-head' }, 'Food', h('small', {}, `${fmt(total.kcal)} kcal`)),
          h('ul', { class: 'entries' }, ...[...entries].sort((a, b) => a.time.localeCompare(b.time)).map((e) =>
            h('li', {},
              h('button', { class: 'entry', 'aria-label': `Edit ${e.name}`, onclick: () => editEntry(e) },
                h('span', { class: 'time' }, e.time),
                h('span', { class: 'name' }, e.name, h('small', {}, ` ${amountText(e)}`),
                  h('small', { class: 'muted block' }, macroText(e.nutrients))),
                h('b', {}, fmt(e.nutrients.kcal))),
              h('button', { class: 'icon del', 'aria-label': `Delete ${e.name}`, onclick: () => { if (confirm(`Delete "${e.name}"?`)) { store.deleteEntry(e.id); home() } } }, '×')))))
      : h('p', { class: 'center muted' }, 'Nothing logged yet. Snap a meal or scan a barcode.'),
    h('footer', { class: 'row' }, h('button', { onclick: weightFlow }, '⚖ Weight'), h('button', { onclick: settings }, '⚙ Settings')),
  ], true)
}

function save(list: Omit<Entry, 'id' | 'date' | 'time' | 'meal'>[]) {
  syncToday()
  try {
    // `meal` is no longer shown; it is still filled from the clock so stored data and backups keep their shape.
    store.addEntries(list.map((e) => ({ ...e, id: uid(), date: day, time: nowTime(), meal: guessMeal() })))
    home()
  } catch (e) {
    errorView(e)
  }
}

// ---------- photo / describe -> AI estimate ----------
/** Collect up to MAX_PHOTOS photos and an optional description first, then send everything in one AI request. */
function photoFlow() {
  if (!requireKey()) return
  const photos: { blob: Blob; url: string }[] = []
  const note = h('textarea', { rows: 3, 'aria-label': 'Description',
    placeholder: 'Optional, e.g. "large portion", "I ate half the rice", "fried in lots of oil", "2 eggs, not 1"' })
  const strip = h('div', { class: 'photo-picks' })
  const pickRow = h('div', { class: 'row' })
  const analyze = h('button', { class: 'primary', onclick: () => {
    if (photos.length) runAnalysis({ blobs: photos.map((p) => p.blob), text: note.value.trim() })
  } }, '✨ Analyze')
  const add = (blobs: Blob[]) => {
    for (const blob of blobs.slice(0, MAX_PHOTOS - photos.length)) photos.push({ blob, url: URL.createObjectURL(blob) })
    paintPicks()
  }
  const paintPicks = () => {
    strip.replaceChildren(...photos.map((p, i) => h('div', { class: 'pick' },
      h('img', { src: p.url, alt: `Meal photo ${i + 1}` }),
      h('button', { class: 'icon del', 'aria-label': `Remove photo ${i + 1}`, onclick: () => {
        URL.revokeObjectURL(photos.splice(i, 1)[0].url)
        paintPicks()
      } }, '×'))))
    const full = photos.length >= MAX_PHOTOS
    pickRow.replaceChildren(
      h('button', { class: photos.length ? '' : 'primary', disabled: full,
        onclick: () => pickImage((b) => add([b]), true) }, photos.length ? '📷 Add another' : '📷 Take photo'),
      h('button', { disabled: full, onclick: () => pickFiles('image/*', null, true, add) }, '🖼 From gallery'))
    analyze.disabled = !photos.length
  }
  paintPicks()

  show(
    topBar('Photo of a meal'),
    h('div', { class: 'card' },
      h('p', {}, 'Take a photo from above with the whole plate in view. A spoon or hand in the frame helps estimate portion size.'),
      h('p', { class: 'muted small' }, `Up to ${MAX_PHOTOS} photos of one meal (other angles or other dishes).`),
      strip,
      pickRow,
      h('label', {}, 'Description (optional)', note),
      analyze),
  )
}

function describeFlow() {
  if (!requireKey()) return
  const text = h('textarea', { rows: 4, placeholder: 'e.g. "chicken rice with soup, iced milk tea less sweet" or "2 boiled eggs and a banana"' })
  show(
    topBar('Describe a meal'),
    h('div', { class: 'card' }, text,
      h('button', { class: 'primary', onclick: () => text.value.trim() && runAnalysis({ text: text.value.trim() }) }, 'Estimate')),
  )
}

const photoStrip = (urls: string[]) =>
  urls.length ? h('div', { class: 'photos' }, ...urls.map((src, i) => h('img', { class: 'preview', src, alt: `Meal photo ${i + 1}` }))) : null

async function runAnalysis(input: { blobs?: Blob[]; text?: string }) {
  const blobs = input.blobs ?? []
  const previews = blobs.map((b) => URL.createObjectURL(b))
  loading(blobs.length ? 'Identifying food and estimating portions…' : 'Estimating…', photoStrip(previews) ?? undefined)
  const my = nav
  try {
    const images = await Promise.all(blobs.map((b) => toJpegBase64(b)))
    const res = await analyzeMeal({ images, text: input.text }, store.getSettings())
    if (my !== nav) return // the user left this screen; do not take over the one they are on
    if (!res.items.length) throw new Error(res.notes || 'No food recognised. Try a clearer photo or describe it instead.')
    review(res.items, res.notes, blobs.length ? 'photo' : 'text', previews)
  } catch (e) {
    if (my === nav) errorView(e, () => runAnalysis(input))
  }
}

const macroText = (n: Nutrients) => `Protein ${fmt1(n.protein)} g · Carbs ${fmt1(n.carbs)} g · Fat ${fmt1(n.fat)} g`

/**
 * Amount + calories/protein/carbs/fat inputs. Changing the amount rescales from the last values the user
 * (or the AI) set, so typing "6" on the way to "60" never loses precision; editing a nutrient sets it directly.
 * Without grams (e.g. quick add) the amount is a portion multiplier.
 */
function nutritionEditor(grams: number | null, nutrients: Nutrients, onChange: () => void, servings?: number) {
  if (servings) grams = null // counted in servings
  const state = { amount: servings ?? grams ?? 1, n: { ...nutrients } }
  let anchor = { amount: state.amount, n: { ...nutrients } }
  const FIELDS = [['kcal', 'Calories (kcal)'], ['protein', 'Protein (g)'], ['carbs', 'Carbs (g)'], ['fat', 'Fat (g)']] as const
  // Zero is left to the placeholder, so typing does not give "05".
  const show1 = (k: string, v: number) => v ? String(k === 'kcal' ? Math.round(v) : Math.round(v * 10) / 10) : ''
  // Counted in units: what one unit gives is written under each field.
  const notes = new Map<string, HTMLElement>()
  const showPerUnit = () => {
    for (const [k, note] of notes) note.textContent = state.amount > 0 ? ` ${fmt(state.n[k as 'kcal'] / state.amount)} per unit` : ''
  }
  const inputs = FIELDS.map(([k, label]) => {
    const input = h('input', { type: 'number', inputmode: 'decimal', min: 0, step: k === 'kcal' ? 1 : 0.1, value: show1(k, state.n[k]), placeholder: '0' })
    const note = h('small', { class: 'muted block' })
    if (servings) notes.set(k, note)
    input.addEventListener('input', () => {
      state.n[k] = Math.max(0, Number(input.value) || 0)
      anchor = { amount: state.amount, n: { ...state.n } }
      showPerUnit()
      onChange()
    })
    return [k, input, h('label', { class: `nut nut-${k}` }, label, input, note)] as const
  })
  const amount = h('input', { type: 'number', inputmode: 'decimal', min: 0, step: grams ? 5 : 0.25, value: state.amount })
  amount.addEventListener('input', () => {
    state.amount = Math.max(0, Number(amount.value) || 0)
    state.n = anchor.amount > 0 ? scale(anchor.n, state.amount / anchor.amount) : { ...anchor.n }
    for (const [k, input] of inputs) input.value = show1(k, state.n[k])
    showPerUnit()
    onChange()
  })
  const el = h('div', { class: 'nutri-edit' },
    h('label', { class: 'nut-amount' }, grams ? 'Amount (g)' : servings ? 'Units' : 'Portion (× this amount)', amount),
    h('div', { class: 'nut-grid' }, ...inputs.map(([, , label]) => label)))
  showPerUnit()
  return { el, state }
}

function review(items: FoodItem[], notes: string, source: Source, previews: string[]) {
  const totalEl = h('b')
  const refresh = () => {
    totalEl.textContent = `${fmt(sum(rows.filter(counts).map((r) => r.ed.state.n)).kcal)} kcal`
  }
  // An estimate without grams (e.g. a sauce) is edited as a portion multiplier instead.
  const rows = items.map((it) => ({ it, name: it.name, keep: true, ed: nutritionEditor(it.grams > 0 ? it.grams : null, it.nutrients, () => refresh()) }))
  type Row = (typeof rows)[number]
  const counts = (r: Row) => r.keep && r.ed.state.amount > 0 // same rule for the total and for saving

  const list = h('ul', { class: 'review' }, ...rows.map((r) => {
    const li = h('li', { class: `conf-${r.it.confidence}` },
      h('div', { class: 'review-head' },
        h('input', { class: 'name', value: r.name, 'aria-label': 'Food name', oninput: (e: Event) => (r.name = (e.target as HTMLInputElement).value) }),
        h('button', { class: 'icon del', 'aria-label': `Remove ${r.name}`, onclick: () => { r.keep = false; li.remove(); refresh() } }, '×')),
      r.ed.el,
      r.it.confidence === 'low' ? h('small', { class: 'warn block' }, 'Low confidence — check the amount') : null)
    return li
  }))

  show(
    topBar('Check the estimate'),
    photoStrip(previews),
    notes ? h('p', { class: 'card muted' }, notes) : null,
    h('section', { class: 'card' }, list, h('p', { class: 'total' }, 'Total ', totalEl)),
    h('div', { class: 'row' },
      h('button', { class: 'primary', onclick: () => save(rows.filter(counts).map((r) => ({
        name: r.name.trim() || r.it.name,
        grams: r.it.grams > 0 ? Math.round(r.ed.state.amount) : null, nutrients: r.ed.state.n, source,
      }))) }, 'Add to log')),
    h('p', { class: 'muted small' }, 'AI estimates can be off by 20–40%, mostly on hidden oil and portion size. Fix any number you know better, e.g. from the label.'),
  )
  refresh()
}

// ---------- barcode ----------
function scanFlow() {
  const status = h('p', { class: 'muted' })
  const video = h('video', { class: 'scanner', autoplay: true, muted: true, playsinline: true })
  const manual = h('input', { type: 'text', inputmode: 'numeric', placeholder: 'Barcode digits', 'aria-label': 'Barcode number' })
  const live = canLiveScan()

  show(
    topBar('Scan a barcode'),
    live ? h('div', { class: 'scan-wrap' }, video, h('div', { class: 'reticle' })) : h('span'),
    status,
    h('div', { class: 'card' },
      h('button', { onclick: () => pickImage(fromPhoto, true) }, '📷 Photo of the barcode'),
      h('form', { class: 'row', onsubmit: (e: Event) => { e.preventDefault(); if (manual.value.trim()) handleCode(manual.value.trim()) } },
        manual, h('button', { class: 'primary', type: 'submit' }, 'Look up'))),
    h('p', { class: 'muted small' }, 'Works with EAN/UPC barcodes, GS1 DataMatrix (7-Eleven ready meals) and GS1 QR codes.'),
  )

  if (live) {
    status.textContent = 'Point the camera at the barcode…'
    cleanup = startLiveScan(video, handleCode,
      (e) => (status.textContent = `Camera unavailable (${e.message}). Use a photo instead.`),
      () => (status.textContent = 'That code is not a product barcode. Aim at the barcode itself.'))
  } else {
    status.textContent = 'Live scanning needs HTTPS. Take a photo of the barcode instead.'
  }
  const my = nav

  async function fromPhoto(b: Blob) {
    status.textContent = 'Reading barcode…'
    try {
      const raw = await scanImage(b)
      if (my !== nav) return
      if (raw) handleCode(raw)
      else status.textContent = 'No barcode found in that photo. Get closer and keep it sharp.'
    } catch (e) {
      status.textContent = `Could not read the photo: ${(e as Error).message}`
    }
  }
}

async function handleCode(raw: string) {
  const code = extractGtin(raw)
  if (!code) return errorView(new Error(`That code is not a product barcode: "${raw.slice(0, 120)}"`), scanFlow)
  loading(`Looking up ${code}…`)
  const my = nav
  let product = store.getProduct(code)
  if (!product) {
    try {
      product = (await lookupBarcode(code)) ?? undefined
      if (product) store.saveProduct(product) // cache for offline reuse
    } catch (e) {
      if (my === nav) notFound(code, undefined, `Open Food Facts could not be reached (${(e as Error).message}).`)
      return
    }
    if (my !== nav) return
  }
  if (!product || (!product.per100 && !product.perServing)) return notFound(code, product)
  productView(product, 'barcode')
}

function notFound(code: string, partial?: Product, reason?: string) {
  show(
    topBar('No nutrition data'),
    h('div', { class: 'card' },
      partial?.name ? h('h2', {}, partial.name) : null,
      h('p', {}, reason ?? `Open Food Facts has no nutrition facts for ${code} yet.`),
      h('p', {}, 'Photograph the nutrition facts label and the AI will read it. Kalculator remembers it for the next scan.'),
      h('div', { class: 'row' },
        h('button', { class: 'primary', onclick: () => requireKey() && pickImage((b) => labelFlow(code, b, partial), true) }, '🏷️ Photo of label'),
        h('button', { onclick: () => requireKey() && pickImage((b) => labelFlow(code, b, partial), false) }, '🖼 From gallery')),
      h('button', { onclick: describeFlow }, '✎ Describe it instead')),
  )
}

async function labelFlow(code: string, blob: Blob, partial?: Product) {
  loading('Reading the nutrition label…')
  const my = nav
  try {
    const label = await readLabel(await toJpegBase64(blob, 1600), store.getSettings())
    if (my !== nav) return
    const product: Product = {
      ...label,
      code,
      name: label.name || partial?.name || `Product ${code}`,
      brand: label.brand || partial?.brand,
      image: partial?.image,
      source: 'label',
    }
    if (!product.per100 && !product.perServing) throw new Error('Could not read nutrition values from that photo. Try again with the label flat and in focus.')
    store.saveProduct(product)
    productView(product, 'label')
  } catch (e) {
    if (my === nav) errorView(e, () => notFound(code, partial))
  }
}

function productView(p: Product, source: Source) {
  const byGrams = !!(p.per100 || p.servingGrams)
  const start = p.servingGrams ?? p.packageGrams ?? 100
  const amount = h('input', { type: 'number', inputmode: 'decimal', min: 0, step: byGrams ? 5 : 0.5, value: byGrams ? start : 1, 'aria-label': byGrams ? 'Grams' : 'Units' })
  const preview = h('p', { class: 'total' })
  const calc = (): Nutrients | null => {
    const a = Number(amount.value) || 0
    return byGrams ? forGrams(p, a) : p.perServing ? scale(p.perServing, a) : null
  }
  const paint = () => {
    const n = calc()
    preview.textContent = n ? `${fmt(n.kcal)} kcal · ${macroText(n)}` : '–'
  }
  amount.addEventListener('input', paint)
  const quick = (label: string, v: number) => h('button', { class: 'chip', onclick: () => { amount.value = String(v); paint() } }, label)

  const rowsDef: [string, keyof Nutrients, string][] = [
    ['Energy', 'kcal', 'kcal'], ['Protein', 'protein', 'g'], ['Carbohydrate', 'carbs', 'g'], ['of which sugars', 'sugar', 'g'],
    ['Fat', 'fat', 'g'], ['Fibre', 'fiber', 'g'], ['Sodium', 'sodium', 'mg'],
  ]

  show(
    topBar(p.brand ? `${p.brand}` : 'Product', source === 'search' ? searchFlow : scanFlow),
    h('section', { class: 'card product' },
      p.image ? h('img', { src: p.image, alt: '', loading: 'lazy', referrerpolicy: 'no-referrer' }) : null,
      h('h2', {}, p.name),
      h('p', { class: 'muted small' }, p.code ? `Barcode ${p.code}` : '', p.source === 'label' ? ' · read from label by AI' : ' · Open Food Facts'),
      p.source === 'off' && p.code ? offLink(p.code) : null,
      h('table', {},
        h('thead', {}, h('tr', {}, h('th'), h('th', {}, 'per 100 g'),
          h('th', {}, 'per serving', p.servingGrams ? h('small', { class: 'muted block' }, `${fmt(p.servingGrams)} g`) : null))),
        h('tbody', {}, ...rowsDef.map(([label, k, unit]) =>
          h('tr', {}, h('td', { class: k === 'sugar' ? 'sub' : null }, label),
            h('td', {}, p.per100?.[k] != null ? `${(k === 'kcal' || k === 'sodium' ? fmt : fmt1)(p.per100[k])} ${unit}` : '–'),
            h('td', {}, p.perServing?.[k] != null ? `${(k === 'kcal' || k === 'sodium' ? fmt : fmt1)(p.perServing[k])} ${unit}` : '–')))))),
    h('section', { class: 'card' },
      h('label', { class: 'amount' }, byGrams ? 'Amount eaten (g)' : 'Units eaten', amount),
      h('div', { class: 'row wrap' },
        byGrams && p.servingGrams ? quick(`1 serving (${fmt(p.servingGrams)} g)`, p.servingGrams) : null,
        byGrams && p.packageGrams ? quick(`Whole pack (${fmt(p.packageGrams)} g)`, p.packageGrams) : null,
        byGrams ? quick('100 g', 100) : null),
      preview,
      h('div', { class: 'row' },
        h('button', { class: 'primary', onclick: () => {
          const n = calc()
          if (!n) return
          save([{ name: p.brand ? `${p.name} (${p.brand})` : p.name, grams: byGrams ? Number(amount.value) : null, nutrients: n, source, barcode: p.code }])
        } }, 'Add to log'))),
    p.code ? h('button', { class: 'link', onclick: () => requireKey() && pickImage((b) => labelFlow(p.code, b, p), true) }, 'Numbers look wrong? Re-read from the label') : h('span'),
  )
  paint()
}

// ---------- text search in Open Food Facts ----------
function searchFlow() {
  const q = h('input', { type: 'search', placeholder: 'Brand or product, e.g. "ezy taste"', 'aria-label': 'Search products' })
  const results = h('ul', { class: 'results' })
  const status = h('p', { class: 'muted' })
  const run = async (e: Event) => {
    e.preventDefault()
    const term = q.value.trim()
    if (!term) return
    status.textContent = 'Searching…'
    results.replaceChildren()
    try {
      const list = await searchProducts(term)
      status.textContent = list.length ? '' : 'No products found. Try fewer words, or use Describe.'
      // Same rule as a barcode scan: without nutrition data, offer the label photo instead of a dead "Add" button.
      const open = (p: Product) => (p.per100 || p.perServing ? productView(p, 'search') : notFound(p.code, p))
      const kcalLabel = (p: Product) =>
        p.per100 ? `${fmt(p.per100.kcal)} kcal/100 g` : p.perServing ? `${fmt(p.perServing.kcal)} kcal/serving` : 'no nutrition data'
      results.replaceChildren(...list.map((p) => h('li', { onclick: () => open(p), tabindex: 0, role: 'button',
        onkeydown: (ev: KeyboardEvent) => ev.key === 'Enter' && open(p) },
        p.image ? h('img', { src: p.image, alt: '', loading: 'lazy', referrerpolicy: 'no-referrer' }) : h('span', { class: 'noimg' }),
        h('span', {}, p.name, h('small', { class: 'muted block' }, [p.brand, kcalLabel(p)].filter(Boolean).join(' · '))))))
    } catch (err) {
      status.textContent = `Search failed: ${(err as Error).message}`
    }
  }
  show(topBar('Search products'), h('form', { class: 'row', onsubmit: run }, q, h('button', { class: 'primary', type: 'submit' }, 'Search')), status, results)
  q.focus()
}

// ---------- quick add ----------
function quickAdd() {
  const name = h('input', { type: 'text', placeholder: 'e.g. Coffee with milk', 'aria-label': 'Food name' })
  const num = (label: string) => {
    const input = h('input', { type: 'number', inputmode: 'decimal', min: 0, step: 1 })
    return [input, h('label', {}, label, input)] as const
  }
  const [kcal, kcalRow] = num('Calories (kcal)')
  const [carbs, carbsRow] = num('Carbohydrate (g)')
  const [protein, proteinRow] = num('Protein (g)')
  const [fat, fatRow] = num('Fat (g)')
  const v = (el: HTMLInputElement) => Math.max(0, Number(el.value) || 0)
  show(
    topBar('Quick add'),
    h('form', { class: 'card', onsubmit: (e: Event) => {
      e.preventDefault()
      if (!(v(kcal) > 0)) return alert('Enter the calories.')
      save([{ name: name.value.trim() || 'Quick add', grams: null,
        nutrients: { kcal: v(kcal), carbs: v(carbs), protein: v(protein), fat: v(fat) }, source: 'manual' }])
    } },
      h('label', {}, 'Name', name), kcalRow, carbsRow, proteinRow, fatRow,
      h('div', { class: 'row' }, h('button', { class: 'primary', type: 'submit' }, 'Add to log'))),
  )
}

// ---------- favorites and recent foods ----------
const foodLine = (f: { name: string; grams: number | null; nutrients: Nutrients }) =>
  h('span', { class: 'name' }, f.name, h('small', {}, ` ${amountText(f)}`),
    h('small', { class: 'muted block' }, `${fmt(f.nutrients.kcal)} kcal · ${macroText(f.nutrients)}`))

function favoritesFlow() {
  const favs = store.getFavorites()
  // Recent: the latest distinct foods from the diary that are not favorites yet.
  const recent: Entry[] = []
  for (const e of [...store.getEntries()].reverse()) {
    if (recent.length >= 20) break
    if (!favs.some((f) => store.sameFood(f, e)) && !recent.some((r) => store.sameFood(r, e))) recent.push(e)
  }
  const add = (f: { name: string; grams: number | null; nutrients: Nutrients; source: Source; barcode?: string; servings?: number }) =>
    save([{ name: f.name, grams: f.grams, nutrients: f.nutrients, source: f.source, barcode: f.barcode, servings: f.servings }])

  show(
    topBar('Favorites'),
    h('section', { class: 'card' },
      h('h2', {}, '⭐ Favorites'),
      favs.length
        ? h('ul', { class: 'entries' }, ...favs.map((f) => h('li', {}, foodLine(f),
            h('button', { class: 'chip primary', onclick: () => add(f) }, 'Add'),
            h('button', { class: 'icon del', 'aria-label': `Remove ${f.name} from favorites`, onclick: () => { store.removeFavorite(f.id); favoritesFlow() } }, '×'))))
        : h('p', { class: 'muted small' }, 'Tap ☆ on a recent food, or open a logged food on the home screen, to save it here.')),
    h('section', { class: 'card' },
      h('h2', {}, '🕒 Recent'),
      recent.length
        ? h('ul', { class: 'entries' }, ...recent.map((e) => h('li', {}, foodLine(e),
            h('button', { class: 'chip primary', onclick: () => add(e) }, 'Add'),
            h('button', { class: 'icon', 'aria-label': `Save ${e.name} as favorite`, onclick: () => { store.addFavorite(toFavorite(e)); favoritesFlow() } }, '☆'))))
        : h('p', { class: 'muted small' }, 'Foods you log will show up here.')),
  )
}

const toFavorite = (e: Entry): store.Favorite => ({ id: uid(), name: e.name, grams: e.grams, nutrients: e.nutrients, source: e.source, barcode: e.barcode, servings: e.servings })

const offLink = (code: string) =>
  h('p', {}, h('a', { href: `https://world.openfoodfacts.org/product/${encodeURIComponent(code)}`, target: '_blank', rel: 'noopener noreferrer' }, 'View on Open Food Facts'))

// ---------- edit a logged entry ----------
function editEntry(e: Entry) {
  const name = h('input', { type: 'text', value: e.name, 'aria-label': 'Food name' })
  const ed = nutritionEditor(e.grams, e.nutrients, () => {}, e.servings)
  const isFav = store.getFavorites().some((f) => store.sameFood(f, e))

  show(
    topBar('Edit food'),
    h('form', { class: 'card', onsubmit: (ev: Event) => {
      ev.preventDefault()
      if (!(ed.state.amount > 0)) return alert('Enter an amount above 0, or delete the entry.')
      try {
        store.updateEntry({ ...e, name: name.value.trim() || e.name,
          grams: !e.grams ? null : Math.round(e.servings ? e.grams * ed.state.amount / e.servings : ed.state.amount),
          ...(e.servings ? { servings: ed.state.amount } : {}), nutrients: ed.state.n })
        home()
      } catch (err) {
        errorView(err)
      }
    } },
      h('label', {}, 'Name', name),
      ed.el,
      e.barcode && e.source !== 'label' ? offLink(e.barcode) : null,
      h('div', { class: 'row' }, h('button', { class: 'primary', type: 'submit' }, 'Save'))),
    h('div', { class: 'row' },
      isFav ? h('span', { class: 'muted center' }, '⭐ In favorites')
        : h('button', { onclick: (ev: Event) => { store.addFavorite(toFavorite(e)); (ev.target as HTMLButtonElement).replaceWith(h('span', { class: 'muted center' }, '⭐ Saved to favorites')) } }, '☆ Save to favorites'),
      h('button', { class: 'danger', onclick: () => { if (confirm(`Delete "${e.name}"?`)) { store.deleteEntry(e.id); home() } } }, 'Delete')),
  )
}

// ---------- weight ----------
function weightChart(list: store.WeightRecord[]) {
  const pts = list.slice(-30)
  if (pts.length < 2) return null
  const ns = 'http://www.w3.org/2000/svg'
  const min = Math.min(...pts.map((p) => p.kg)) - 0.5
  const max = Math.max(...pts.map((p) => p.kg)) + 0.5
  const x = (i: number) => 10 + (i / (pts.length - 1)) * 280
  const y = (kg: number) => 10 + (1 - (kg - min) / (max - min)) * 100
  const svg = document.createElementNS(ns, 'svg')
  svg.setAttribute('viewBox', '0 0 300 120')
  svg.setAttribute('class', 'chart')
  svg.setAttribute('role', 'img')
  svg.setAttribute('aria-label', `Weight from ${pts[0].kg} kg to ${pts.at(-1)!.kg} kg over ${pts.length} records`)
  const line = document.createElementNS(ns, 'polyline')
  line.setAttribute('points', pts.map((p, i) => `${x(i)},${y(p.kg)}`).join(' '))
  svg.append(line)
  for (const [i, p] of pts.entries()) {
    const c = document.createElementNS(ns, 'circle')
    for (const [k, v] of Object.entries({ cx: x(i), cy: y(p.kg), r: 3 })) c.setAttribute(k, String(v))
    svg.append(c)
  }
  return svg
}

function weightFlow() {
  const list = store.getWeights()
  const last = list.at(-1)
  const kg = h('input', { type: 'number', inputmode: 'decimal', min: 20, max: 400, step: 0.1, value: last?.kg ?? '', 'aria-label': 'Weight in kg' })
  const change = list.length >= 2 ? list.at(-1)!.kg - list[0].kg : null
  show(
    topBar('Weight'),
    h('form', { class: 'card row', onsubmit: (e: Event) => {
      e.preventDefault()
      const v = Number(kg.value)
      if (!(v >= 20 && v <= 400)) return alert('Enter your weight in kg (20–400).')
      try {
        store.saveWeight(today, Math.round(v * 10) / 10)
        weightFlow()
      } catch (err) {
        errorView(err)
      }
    } }, h('label', {}, `Today (kg)`, kg), h('button', { class: 'primary', type: 'submit' }, 'Save')),
    list.length
      ? h('section', { class: 'card' },
          change != null ? h('p', {}, h('b', {}, `${change > 0 ? '+' : ''}${fmt1(change)} kg`), ` since ${dayTitle(list[0].date)}`) : null,
          weightChart(list),
          h('ul', { class: 'entries' }, ...[...list].reverse().map((w) => h('li', {},
            h('span', { class: 'name' }, dayTitle(w.date)), h('b', {}, `${fmt1(w.kg)} kg`),
            h('button', { class: 'icon del', 'aria-label': `Delete weight of ${dayTitle(w.date)}`, onclick: () => { store.deleteWeight(w.date); weightFlow() } }, '×')))))
      : h('p', { class: 'center muted' }, 'Log your weight once a day, at the same time, to see the trend.'),
  )
}

// ---------- AI meal ideas for what is left today ----------
async function ideasFlow(eaten: Nutrients, g: store.Goals) {
  if (!requireKey()) return
  const left: Nutrients = { kcal: g.kcal - eaten.kcal, carbs: g.carbs - eaten.carbs, protein: g.protein - eaten.protein, fat: g.fat - eaten.fat }
  loading(`Finding meals for the ${fmt(Math.max(0, left.kcal))} kcal you have left…`)
  const my = nav
  try {
    const res = await suggestMeals(left, store.getSettings())
    if (my !== nav) return
    if (!res.items.length) throw new Error(res.notes || 'No ideas came back. Try again.')
    show(
      topBar('Meal ideas'),
      h('p', { class: 'card muted' },
        `Left today: ${fmt(Math.max(0, left.kcal))} kcal · Protein ${fmt(Math.max(0, left.protein))} g · Carbs ${fmt(Math.max(0, left.carbs))} g · Fat ${fmt(Math.max(0, left.fat))} g`,
        res.notes ? h('span', { class: 'block' }, res.notes) : null),
      h('section', { class: 'card' }, h('ul', { class: 'entries' }, ...res.items.map((it) => h('li', {}, foodLine(it),
        h('button', { class: 'chip primary', onclick: () => save([{ name: it.name, grams: it.grams || null, nutrients: it.nutrients, source: 'text' }]) }, 'I ate this'))))),
      h('p', { class: 'muted small' }, 'Ideas are AI estimates. Tap "I ate this" only after eating it, then adjust the amount if needed.'),
    )
  } catch (e) {
    if (my === nav) errorView(e, () => ideasFlow(eaten, g))
  }
}

// ---------- settings ----------
function settings() {
  const s = store.getSettings()
  const provider = h('select', { 'aria-label': 'AI provider' },
    ...Object.entries(PROVIDERS).map(([id, p]) => h('option', { value: id, selected: id === s.provider }, p.label)))
  const key = h('input', { type: 'password', autocomplete: 'off', placeholder: store.currentUser() ? 'Empty = use your Kalculator server (Gemini)' : 'Paste your API key', 'aria-label': 'API key' })
  const model = h('input', { type: 'text', 'aria-label': 'Model' })
  const keyLink = h('a', { target: '_blank', rel: 'noopener' })
  let shown = s.provider
  const syncProvider = () => {
    const id = provider.value as store.Provider
    shown = id
    key.value = s.keys[id] ?? ''
    model.value = s.models[id] ?? ''
    model.placeholder = `Default: ${PROVIDERS[id].defaultModel}`
    keyLink.href = PROVIDERS[id].keyUrl
    keyLink.textContent = `Get a ${PROVIDERS[id].label} key`
  }
  provider.addEventListener('change', () => {
    // Keep what was typed for the previous provider, so switching back and forth before Save loses nothing.
    s.keys[shown] = key.value.trim() || undefined
    s.models[shown] = model.value.trim() || undefined
    syncProvider()
  })
  syncProvider()

  const goalInput = (value: number, step: number) => h('input', { type: 'number', inputmode: 'numeric', min: 0, step, value })
  const kcal = goalInput(s.goals.kcal, 10)
  const carbs = goalInput(s.goals.carbs, 1)
  const protein = goalInput(s.goals.protein, 1)
  const fat = goalInput(s.goals.fat, 1)
  const water = goalInput(s.goals.water, 1)
  // Macro calories (4/4/9 kcal per gram) next to the calorie goal, so a mismatch is easy to spot.
  const macroKcal = h('p', { class: 'muted small' })
  const paintMacroKcal = () => {
    const m = 4 * Number(carbs.value) + 4 * Number(protein.value) + 9 * Number(fat.value)
    macroKcal.textContent = `Carbs, protein and fat add up to ${fmt(m)} kcal.`
  }
  for (const el of [carbs, protein, fat]) el.addEventListener('input', paintMacroKcal)
  paintMacroKcal()
  const goalRow = (icon: string, label: string, input: HTMLInputElement) =>
    h('label', { class: 'goal' }, h('span', { class: 'goal-icon', 'aria-hidden': 'true' }, icon), h('span', {}, label, input))
  const p: Profile = s.profile ?? { sex: 'female', age: 30, heightCm: 165, weightKg: 60, activity: 1.375, goal: 'maintain' }
  const num = (label: string, v: number, set: (n: number) => void) =>
    h('label', {}, label, h('input', { type: 'number', inputmode: 'decimal', value: v, oninput: (e: Event) => set(Number((e.target as HTMLInputElement).value)) }))
  const sel = <T extends string | number>(label: string, v: T, opts: [T, string][], set: (x: T) => void) =>
    h('label', {}, label, h('select', { onchange: (e: Event) => { const raw = (e.target as HTMLSelectElement).value; set((typeof v === 'number' ? Number(raw) : raw) as T) } },
      ...opts.map(([val, text]) => h('option', { value: String(val), selected: val === v }, text))))

  const persist = () => {
    const id = provider.value as store.Provider
    const next: store.Settings = {
      ...s,
      provider: id,
      keys: { ...s.keys, [id]: key.value.trim() || undefined },
      models: { ...s.models, [id]: model.value.trim() || undefined },
      goals: store.cleanGoals({
        kcal: Number(kcal.value), carbs: Number(carbs.value), protein: Number(protein.value), fat: Number(fat.value), water: Number(water.value),
      }),
      profile: s.profile,
    }
    try {
      store.saveSettings(next)
      Object.assign(s, next)
      return true
    } catch (e) {
      alert((e as Error).message)
      return false
    }
  }

  show(
    topBar('Settings', () => persist() && home()),
    h('section', { class: 'card' },
      h('h2', {}, 'AI for photos'),
      h('label', {}, 'Provider', provider),
      h('label', {}, 'API key', key),
      keyLink,
      h('label', {}, 'Model (optional)', model),
      h('p', { class: 'muted small' }, 'Your key stays in this browser and is sent only to the provider you pick. Anyone with access to this browser can read it, so do not use a shared device, and set a spending limit on paid keys.'),
      h('p', { class: 'muted small' }, 'Photos go to that provider for analysis. Google may use free-tier Gemini requests to improve its products.')),
    h('section', { class: 'card' },
      h('h2', {}, 'Daily goals'),
      goalRow('🔥', 'Calories (kcal)', kcal),
      goalRow('🍞', 'Carbohydrate (g)', carbs),
      goalRow('🥩', 'Protein (g)', protein),
      goalRow('🧀', 'Fat (g)', fat),
      macroKcal,
      goalRow('💧', 'Water (glasses of 250 ml)', water),
      h('details', {},
        h('summary', {}, 'Calculate from my body'),
        sel('Sex', p.sex, [['female', 'Female'], ['male', 'Male']], (v) => (p.sex = v)),
        num('Age', p.age, (v) => (p.age = v)),
        num('Height (cm)', p.heightCm, (v) => (p.heightCm = v)),
        num('Weight (kg)', p.weightKg, (v) => (p.weightKg = v)),
        sel('Activity', p.activity, [[1.2, 'Sedentary'], [1.375, 'Light (1–3 days/week)'], [1.55, 'Moderate (3–5 days)'], [1.725, 'Very active (6–7 days)'], [1.9, 'Athlete / physical job']], (v) => (p.activity = v)),
        sel('Goal', p.goal, [['lose', 'Lose ~0.5 kg/week'], ['maintain', 'Maintain'], ['gain', 'Gain ~0.5 kg/week']], (v) => (p.goal = v)),
        h('button', { onclick: () => {
          if (!(p.age > 0 && p.heightCm > 0 && p.weightKg > 0)) return alert('Fill in age, height and weight.')
          kcal.value = String(dailyTarget(p))
          s.profile = { ...p }
          persist()
        } }, 'Use calculated calorie goal'))),
    store.currentUser()
      ? h('section', { class: 'card' },
          h('h2', {}, 'Account'),
          h('p', {}, 'Signed in as ', h('b', {}, store.currentUser()!)),
          h('p', { class: 'muted small' }, sync.pending()
            ? `${sync.pending()} change(s) waiting to sync. They are sent automatically when the server is reachable.`
            : 'Everything is synced to your Kalculator server.'),
          h('button', { onclick: signOut }, 'Sign out'))
      : null,
    h('section', { class: 'card' },
      h('h2', {}, 'Your data'),
      h('p', { class: 'muted small' }, store.currentUser()
        ? 'Your diary is saved on your Kalculator server and cached on this device. Export a backup now and then (API keys are not included).'
        : 'Everything is stored only on this device. Export a backup now and then (API keys are not included).'),
      h('div', { class: 'row' },
        h('button', { onclick: () => {
          const url = URL.createObjectURL(new Blob([store.exportData()], { type: 'application/json' }))
          h('a', { href: url, download: `platelog-backup-${localDate()}.json` }).click()
          setTimeout(() => URL.revokeObjectURL(url), 1000)
        } }, 'Export backup'),
        h('button', { onclick: () => pickFile('application/json,.json', async (f) => {
          try {
            alert(`Imported ${store.importData(await f.text())} new entries.`)
            settings()
          } catch (e) {
            alert(`Import failed: ${(e as Error).message}`)
          }
        }) }, 'Import backup'))),
    h('div', { class: 'row' }, h('button', { class: 'primary', onclick: () => persist() && home() }, 'Save')),
    h('p', { class: 'muted small' },
      'Product data and images from ', h('a', { href: 'https://world.openfoodfacts.org', target: '_blank', rel: 'noopener' }, 'Open Food Facts'),
      ' (data: Open Database License, images: CC BY-SA). Kalculator is open source.'),
  )
}

if ('serviceWorker' in navigator && import.meta.env.PROD) {
  navigator.serviceWorker
    .register('./sw.js')
    .then(() => {
      // The first visit loaded the app before the worker existed, so cache what it loaded now; otherwise
      // the app would only open offline after a second online visit. Cache name matches public/sw.js.
      const own = performance.getEntriesByType('resource').map((e) => e.name).filter((u) => new URL(u).origin === location.origin)
      return caches.open('platelog-v1').then((c) => c.addAll(['./', ...own]))
    })
    .catch(() => {})
}

// ---------- accounts ----------
function loginView(message?: string) {
  const username = h('input', { type: 'text', autocomplete: 'username', autocapitalize: 'none', spellcheck: 'false', required: true })
  const password = h('input', { type: 'password', autocomplete: 'current-password', required: true })
  const status = h('p', { class: 'error-text', role: 'alert' }, message ?? '')
  const submit = h('button', { class: 'primary', type: 'submit' }, 'Sign in')
  paint([
    h('div', { class: 'login' },
      h('img', { src: './icon-192.png', alt: '', class: 'login-logo' }),
      h('h1', {}, 'Kalculator'),
      h('p', { class: 'muted' }, 'Sign in to sync your food diary across your devices.'),
      h('form', { class: 'card', onsubmit: async (e: Event) => {
        e.preventDefault()
        submit.disabled = true
        status.textContent = ''
        try {
          await signedIn(await sync.login(username.value.trim(), password.value))
          applyPendingImport()
          home()
        } catch (err) {
          status.textContent = (err as Error).message
          submit.disabled = false
        }
      } },
        h('label', {}, 'Username', username),
        h('label', {}, 'Password', password),
        submit,
        status)),
  ], false)
  username.focus()
}

/** After sign-in: keep this account's data separate, send pending changes, then load the account's diary. */
async function signedIn(username: string) {
  const prev = store.currentUser()
  if (prev && prev.toLowerCase() !== username.toLowerCase()) store.clearAll() // another account's cache
  store.setCurrentUser(username)
  sync.setEnabled(true)
  const data = await sync.pull()
  if (!data) return // offline or unsent changes: keep the local copy for now
  const serverEmpty = !data.entries.length && !Object.keys(data.kv).length
  // First sign-in from a device that already has a diary: upload it instead of wiping it with the empty account.
  if (serverEmpty && store.hasLocalData()) await sync.upload(store.snapshot())
  else store.replaceAll(data)
}

async function signOut() {
  const waiting = sync.pending()
  if (waiting && !confirm(`${waiting} change(s) have not reached the server yet and will be lost. Sign out anyway?`)) return
  await sync.logout()
  store.clearAll()
  loginView()
}

sync.setSignedOutHandler(() =>
  loginView('Your session has ended. Please sign in again; changes made on this device are kept and will sync.'))
window.addEventListener('online', () => void sync.flush())

// ---------- moving a diary from the old Kalculator address (it opens this page with #import=<base64url JSON>) ----------
const PENDING_IMPORT = 'platelog.pendingImport'

/** Takes the data out of the address bar right away and keeps it until the user is signed in. */
function takeImportFromLink() {
  const m = location.hash.match(/^#import=([\w-]+)$/)
  if (!m) return
  history.replaceState(null, '', location.pathname + location.search)
  try {
    const bin = atob(m[1].replace(/-/g, '+').replace(/_/g, '/'))
    sessionStorage.setItem(PENDING_IMPORT, new TextDecoder().decode(Uint8Array.from(bin, (c) => c.charCodeAt(0))))
  } catch {
    alert('The data from the old link could not be read. Export a backup there and import it in Settings instead.')
  }
}

/** Merges the old diary into this account (validated by importData; the change syncs like any other edit). */
function applyPendingImport() {
  const json = sessionStorage.getItem(PENDING_IMPORT)
  if (!json) return
  sessionStorage.removeItem(PENDING_IMPORT)
  try {
    const n = (JSON.parse(json) as { entries?: unknown[] }).entries?.length ?? 0
    if (!confirm(`Move ${n} food entries, plus water, weight, favorites and goals, from the old Kalculator link into this account?`)) return
    alert(`Moved ${store.importData(json)} new entries. They are being saved to your server.`)
  } catch (e) {
    alert(`Could not move the old data: ${(e as Error).message}`)
  }
}

async function start() {
  takeImportFromLink()
  // Show the cached diary immediately; the server check below runs in the background.
  const shown = !!store.currentUser()
  if (shown) {
    sync.setEnabled(true)
    home()
  }
  const who = await sync.me()
  if (who === null) return loginView() // the server is there but this device is not signed in
  if (who) {
    await signedIn(who)
    applyPendingImport()
    if (!shown || onHome) home() // refresh with the account's data unless the user already moved on
  } else if (!shown) {
    home() // no server (local dev) or offline before ever signing in: local-only mode
  }
}

void start()
