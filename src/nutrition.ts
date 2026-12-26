export interface Nutrients {
  kcal: number
  protein: number // g
  carbs: number // g
  fat: number // g
  sugar?: number // g
  fiber?: number // g
  sodium?: number // mg
}

export const MEALS = ['breakfast', 'lunch', 'dinner', 'snack'] as const
export const SOURCES = ['photo', 'barcode', 'label', 'text', 'search', 'manual'] as const
export type Meal = (typeof MEALS)[number]
export type Source = (typeof SOURCES)[number]

export interface Entry {
  id: string
  date: string // local YYYY-MM-DD
  time: string // HH:MM
  meal: Meal
  name: string
  grams: number | null
  servings?: number // logged by the serving or plate instead of by weight
  nutrients: Nutrients
  source: Source
  barcode?: string
}

export interface Product {
  code: string
  name: string
  brand?: string
  per100: Nutrients | null // per 100 g or 100 ml
  perServing: Nutrients | null
  servingGrams?: number
  packageGrams?: number
  image?: string
  source: 'off' | 'label'
}

export const NUTRIENT_KEYS = ['kcal', 'protein', 'carbs', 'fat', 'sugar', 'fiber', 'sodium'] as const

const round1 = (n: number) => Math.round(n * 10) / 10

export function scale(n: Nutrients, factor: number): Nutrients {
  const out = {} as Nutrients
  for (const k of NUTRIENT_KEYS) {
    const v = n[k]
    if (v != null && Number.isFinite(v)) out[k] = k === 'kcal' || k === 'sodium' ? Math.round(v * factor) : round1(v * factor)
  }
  return out
}

/** Nutrients for `grams` of a product, preferring per-100 g data. */
export function forGrams(p: Product, grams: number): Nutrients | null {
  if (p.per100) return scale(p.per100, grams / 100)
  if (p.perServing && p.servingGrams) return scale(p.perServing, grams / p.servingGrams)
  return null
}

export function sum(list: Nutrients[]): Nutrients {
  const total: Nutrients = { kcal: 0, protein: 0, carbs: 0, fat: 0, sugar: 0, fiber: 0, sodium: 0 }
  for (const n of list) for (const k of NUTRIENT_KEYS) total[k] = (total[k] ?? 0) + (n[k] ?? 0)
  return scale(total, 1)
}

export interface Profile {
  sex: 'male' | 'female'
  age: number
  heightCm: number
  weightKg: number
  activity: number // 1.2 sedentary ... 1.9 very active
  goal: 'lose' | 'maintain' | 'gain'
}

/** Mifflin-St Jeor BMR x activity, +/- 500 kcal for the goal (about 0.5 kg per week). */
export function dailyTarget(p: Profile): number {
  const bmr = 10 * p.weightKg + 6.25 * p.heightCm - 5 * p.age + (p.sex === 'male' ? 5 : -161)
  const adjust = p.goal === 'lose' ? -500 : p.goal === 'gain' ? 500 : 0
  return Math.max(1200, Math.round((bmr * p.activity + adjust) / 10) * 10)
}

/** Local calendar date, not UTC, so a 1 a.m. snack in Bangkok lands on the right day. */
export function localDate(d = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

export function addDays(date: string, n: number): string {
  const t = new Date(`${date}T12:00:00`) // noon: safe across DST changes
  t.setDate(t.getDate() + n)
  return localDate(t)
}

/** Consecutive days with at least one entry, ending today (or yesterday while today is still empty). */
export function streak(dates: Set<string>, today: string): number {
  let d = dates.has(today) ? today : addDays(today, -1)
  let n = 0
  while (dates.has(d)) {
    n++
    d = addDays(d, -1)
  }
  return n
}

export function guessMeal(d = new Date()): Meal {
  const h = d.getHours()
  return h < 10 ? 'breakfast' : h < 15 ? 'lunch' : h < 21 ? 'dinner' : 'snack'
}
