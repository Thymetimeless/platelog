import { describe, expect, it } from 'vitest'
import { streak } from './nutrition.ts'
import { cleanEntry, cleanProduct, cleanSettings, DEFAULT_GOALS } from './store.ts'

describe('streak', () => {
  const days = new Set(['2026-12-11', '2026-12-12', '2026-12-13'])
  it('counts back from yesterday while today is still empty', () => expect(streak(days, '2026-12-14')).toBe(3))
  it('includes today once logged', () => expect(streak(new Set([...days, '2026-12-14']), '2026-12-14')).toBe(4))
  it('breaks on a missed day', () => expect(streak(days, '2026-12-16')).toBe(0))
  it('crosses month ends', () => expect(streak(new Set(['2026-11-30', '2026-12-01']), '2026-12-01')).toBe(2))
})

describe('backup validation', () => {
  it('repairs settings that would break the Settings screen (models: null, unknown provider)', () => {
    const s = cleanSettings({ provider: 'x', models: null, keys: 5, goals: 'lots', profile: { sex: 'other' } })
    expect(s).toEqual({ provider: 'gemini', keys: {}, models: {}, goals: DEFAULT_GOALS, profile: null })
  })
  it('defaults to the owner goals: 2000 kcal, 210 g carbs, 150 g protein, 62 g fat', () => {
    expect(cleanSettings(null).goals).toEqual({ kcal: 2000, carbs: 210, protein: 150, fat: 62, water: 8 })
  })
  it('keeps valid settings and clamps the goals', () => {
    const profile = { sex: 'male', age: 30, heightCm: 175, weightKg: 70, activity: 1.55, goal: 'lose' }
    const s = cleanSettings({ provider: 'openai', keys: { openai: 'k', evil: 'x' }, models: { openai: 'gpt-6-luna' },
      goals: { kcal: 99999, carbs: 180.4, protein: -5, fat: 70, water: 0 }, profile })
    expect(s).toEqual({ provider: 'openai', keys: { openai: 'k' }, models: { openai: 'gpt-6-luna' },
      goals: { kcal: 6000, carbs: 180, protein: 0, fat: 70, water: 1 }, profile })
  })
  it('migrates the old single calorie target', () => {
    expect(cleanSettings({ dailyKcal: 1800 }).goals.kcal).toBe(1800)
  })
  it('handles a missing or non-object value', () => {
    expect(cleanSettings(null).provider).toBe('gemini')
    expect(cleanSettings([1, 2]).goals.kcal).toBe(2000)
  })
  it('cleans entries field by field', () => {
    const e = cleanEntry({ id: 'a', date: '2026-12-14', time: 'noon', meal: 'brunch', name: { x: 1 }, grams: -3, source: 'hack',
      nutrients: { kcal: 300, protein: '9', fat: 4, sodium: Infinity }, barcode: '<img>' })
    expect(e).toEqual({ id: 'a', date: '2026-12-14', time: '00:00', meal: 'snack', name: 'Food', grams: null, source: 'manual',
      nutrients: { kcal: 300, protein: 0, carbs: 0, fat: 4 } })
  })
  it('rejects entries without an id, date or kcal', () => {
    expect(cleanEntry({ date: '2026-12-14', nutrients: { kcal: 1 } })).toBeNull()
    expect(cleanEntry({ id: 'a', date: 'today', nutrients: { kcal: 1 } })).toBeNull()
    expect(cleanEntry({ id: 'a', date: '2026-12-14', nutrients: { kcal: 'x' } })).toBeNull()
    expect(cleanEntry('nope')).toBeNull()
  })
  it('cleans products and drops non-https images', () => {
    const p = cleanProduct({ code: '8851351621121', name: 'Bread', per100: { kcal: 307 }, image: 'javascript:alert(1)', source: 'x' })
    expect(p).toEqual({ code: '8851351621121', name: 'Bread', brand: undefined, per100: { kcal: 307, protein: 0, carbs: 0, fat: 0 },
      perServing: null, servingGrams: undefined, packageGrams: undefined, image: undefined, source: 'off' })
    expect(cleanProduct({ code: '../x', per100: { kcal: 1 } })).toBeNull()
    expect(cleanProduct({ code: '8851351621121' })).toBeNull()
  })
})
