import { describe, expect, it } from 'vitest'
import { extractGtin, isValidGtin } from './gs1.ts'
import { dailyTarget, forGrams, scale, sum } from './nutrition.ts'

describe('extractGtin', () => {
  it('accepts plain EAN-13 from a 7-Eleven Thailand product', () => {
    expect(extractGtin('8851351621121')).toBe('8851351621121')
  })
  it('rejects a bad check digit', () => {
    expect(extractGtin('8851351621122')).toBeNull()
  })
  it('pads UPC-A to 13 digits', () => {
    expect(extractGtin('036000291452')).toBe('0036000291452')
  })
  it('keeps EAN-8', () => {
    expect(extractGtin('96385074')).toBe('96385074')
  })
  it('reads GS1 DataMatrix element strings with symbology id and GS separators', () => {
    expect(extractGtin(']d2010885135162112117261231\x1d10LOT42')).toBe('8851351621121')
    expect(extractGtin('\x1d0108851351621121172612311')).toBe('8851351621121')
    expect(extractGtin('10LOT42\x1d0108851351621121')).toBe('8851351621121')
  })
  it('reads human-readable and all-digit element strings', () => {
    expect(extractGtin('(01)08851351621121(17)261231')).toBe('8851351621121')
    expect(extractGtin('0108851351621121')).toBe('8851351621121')
    expect(extractGtin('010885135162112117261231')).toBe('8851351621121')
  })
  it('reads GS1 Digital Link QR codes', () => {
    expect(extractGtin('https://id.gs1.org/01/08851351621121/10/ABC?17=261231')).toBe('8851351621121')
    expect(extractGtin('https://example.com/01/08851351621121')).toBe('8851351621121')
  })
  it('ignores QR codes that are not products', () => {
    expect(extractGtin('https://www.7eleven.co.th/')).toBeNull()
    expect(extractGtin('hello')).toBeNull()
  })
  it('validates GTIN-14 check digits', () => {
    expect(isValidGtin('08851351621121')).toBe(true)
    expect(isValidGtin('08851351621120')).toBe(false)
  })
})

describe('nutrition math', () => {
  const per100 = { kcal: 250, protein: 8, carbs: 30.5, fat: 10, sodium: 400 }
  it('scales per-100 g values to the eaten amount', () => {
    expect(scale(per100, 0.5)).toEqual({ kcal: 125, protein: 4, carbs: 15.3, fat: 5, sodium: 200 })
  })
  it('falls back to per-serving data', () => {
    const p = { code: 'x', name: 'x', per100: null, perServing: { kcal: 200, protein: 5, carbs: 20, fat: 9 }, servingGrams: 50, source: 'off' as const }
    expect(forGrams(p, 100)?.kcal).toBe(400)
  })
  it('sums a day', () => {
    expect(sum([per100, per100]).kcal).toBe(500)
  })
  it('computes a Mifflin-St Jeor target', () => {
    // 10*70 + 6.25*175 - 5*30 + 5 = 1648.75; *1.55 = 2555.6; -500 = 2055.6 -> 2060
    expect(dailyTarget({ sex: 'male', age: 30, heightCm: 175, weightKg: 70, activity: 1.55, goal: 'lose' })).toBe(2060)
  })
})
