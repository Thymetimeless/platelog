import { describe, expect, it } from 'vitest'
import { parseLabel, parseMeal } from './ai.ts'
import { forGrams } from './nutrition.ts'
import { escapeLucene, toProduct } from './off.ts'

describe('Open Food Facts mapping', () => {
  // Trimmed from a live response for 7-Eleven Thailand "Raisin Filled Bread", 2026-12-14.
  const raw = {
    code: '8851351621121', brands: '7-11, EZYBAKE', product_name: 'Raisin Filled Bread', product_name_th: 'ขนมปังไส้ลูกเกด',
    serving_quantity: 150, image_front_small_url: 'https://images.openfoodfacts.org/x.jpg',
    nutriments: {
      'energy-kcal_100g': 306.666666666667, 'energy-kcal_serving': 460, carbohydrates_100g: 53.3333333333333,
      proteins_100g: 6, fat_100g: 7.33333333333333, sugars_100g: 22.6666666666667, fiber_100g: 3.33333333333333,
      sodium_100g: 0.14, sodium_serving: 0.21, carbohydrates_serving: 80, proteins_serving: 9, fat_serving: 11,
    },
  }
  it('maps per-100 g and per-serving values', () => {
    const p = toProduct(raw, '8851351621121')
    expect(p.name).toBe('ขนมปังไส้ลูกเกด') // the Thai name on the pack wins
    expect(p.brand).toBe('7-11')
    expect(p.per100?.kcal).toBeCloseTo(306.67, 1)
    expect(p.per100?.sodium).toBeCloseTo(140)
    expect(forGrams(p, 150)).toEqual({ kcal: 460, protein: 9, carbs: 80, fat: 11, sugar: 34, fiber: 5, sodium: 210 })
    expect(p.perServing?.kcal).toBe(460)
    expect(p.servingGrams).toBe(150)
  })
  it('converts kJ-only energy and salt-only sodium', () => {
    const p = toProduct({ nutriments: { energy_100g: 418.4, salt_100g: 1 } }, '1')
    expect(p.per100?.kcal).toBeCloseTo(100)
    expect(p.per100?.sodium).toBeCloseTo(400)
    expect(p.perServing).toBeNull()
  })
  it('reads brand tags from the search API', () => {
    expect(toProduct({ brands: ['xx:7-11', 'xx:EZY TASTE'] }, '1').brand).toBe('7-11')
  })
  it('escapes Lucene syntax in search text', () => {
    expect(escapeLucene('ezy taste')).toBe('ezy taste')
    expect(escapeLucene('7-11 (sandwich) brand:x')).toBe('7\\-11 \\(sandwich\\) brand\\:x')
    expect(escapeLucene('milk AND tea "')).toBe('milk and tea \\"')
  })
  it('drops non-https images', () => {
    expect(toProduct({ ...raw, image_front_small_url: 'javascript:alert(1)' }, '1').image).toBeUndefined()
  })
})

describe('AI output validation', () => {
  it('cleans meal items and lower-cases confidence', () => {
    const r = parseMeal({
      items: [
        { name: ' Khao man gai (chicken rice) ', grams: 350.4, kcal: 596, protein_g: 28, carbs_g: 75, fat_g: 20, sugar_g: 2, fiber_g: 1, sodium_mg: 900, confidence: 'High' },
        { name: 'nothing', grams: 0, kcal: 0, protein_g: 0, carbs_g: 0, fat_g: 0, sugar_g: 0, fiber_g: 0, sodium_mg: 0, confidence: 'low' },
        { name: 'bad', grams: -5, kcal: 'lots', confidence: '?' },
      ],
      notes: 'ok',
    })
    expect(r.items).toHaveLength(1)
    expect(r.items[0]).toMatchObject({ name: 'Khao man gai (chicken rice)', grams: 350, confidence: 'high' })
    expect(r.items[0].nutrients.kcal).toBe(596)
  })
  it('tidies names cut mid-parenthesis', () => {
    const long = 'Cha Yen (Thai iced tea with sweetened condensed milk and evaporated milk, extra ice):'
    expect(parseMeal({ items: [{ name: long, grams: 300, kcal: 220 }] }).items[0].name).toBe('Cha Yen')
    expect(parseMeal({ items: [{ name: 'Thai iced tea:', grams: 300, kcal: 220 }] }).items[0].name).toBe('Thai iced tea')
  })
  it('survives garbage', () => {
    expect(parseMeal(null).items).toEqual([])
    expect(parseMeal({ items: 'x' }).items).toEqual([])
  })
  it('derives per-100 g from a per-serving label', () => {
    const p = parseLabel({ found: true, name: 'Milk', brand: '', basis: 'per_serving', serving_g: 200, package_g: 200, kcal: 130, protein_g: 6, carbs_g: 10, fat_g: 7, sugar_g: 10, fiber_g: null, sodium_mg: 100 })
    expect(p.perServing?.kcal).toBe(130)
    expect(p.per100).toEqual({ kcal: 65, protein: 3, carbs: 5, fat: 3.5, sugar: 5, sodium: 50 })
    expect(p.packageGrams).toBe(200)
  })
  it('returns no values when the label was not found', () => {
    const p = parseLabel({ found: false, name: '', brand: '' })
    expect(p.per100).toBeNull()
    expect(p.perServing).toBeNull()
  })
})
