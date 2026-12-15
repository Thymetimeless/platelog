// Turns whatever a scanner returns (EAN/UPC digits, GS1 DataMatrix element strings,
// GS1 Digital Link QR URLs) into a product code that Open Food Facts can look up.

const GS = '\x1d'

/** Mod-10 check used by every GTIN length (8, 12, 13, 14). */
export function isValidGtin(code: string): boolean {
  if (!/^(\d{8}|\d{12,14})$/.test(code)) return false
  const digits = [...code].map(Number)
  const check = digits.pop()!
  const sum = digits.reverse().reduce((acc, d, i) => acc + d * (i % 2 === 0 ? 3 : 1), 0)
  return (10 - (sum % 10)) % 10 === check
}

/** GTIN-14/13/12/8 -> the shortest standard form (EAN-8, or 13 digits for EAN-13/UPC-A). */
export function normalizeGtin(code: string): string {
  if (code.length === 14 && code.startsWith('000000')) return code.slice(6) // GTIN-8 padded to 14
  if (code.length === 14 && code.startsWith('0')) return code.slice(1)
  if (code.length === 12) return '0' + code // UPC-A as EAN-13, the form Open Food Facts stores
  return code
}

/** Returns a normalized GTIN, or null when the scan holds no product code (e.g. a plain website QR). */
export function extractGtin(raw: string): string | null {
  let s = raw.trim()
  // AIM symbology identifiers some scanners prepend: ]d2 DataMatrix, ]Q3 QR, ]C1 GS1-128, ]e0 DataBar
  s = s.replace(/^\][A-Za-z]\d/, '')

  let gtin: string | null = null
  if (/^\d+$/.test(s)) {
    if (s.length === 16 && s.startsWith('01')) gtin = s.slice(2) // bare "01" + GTIN-14
    else if ([8, 12, 13, 14].includes(s.length)) gtin = s
    else if (s.startsWith('01') && s.length > 16) gtin = s.slice(2, 16) // element string with more AIs after
  } else {
    const m =
      s.match(/^(?:\x1d)?01(\d{14})/) ?? // element string starting with AI 01
      s.match(new RegExp(`${GS}01(\\d{14})`)) ?? // AI 01 after a variable-length AI
      s.match(/\(01\)\s*(\d{14})/) ?? // human-readable "(01)0885..."
      s.match(/^https?:\/\/[^?#]*\/01\/(\d{8,14})(?:[/?#]|$)/i) // GS1 Digital Link
    if (m) gtin = m[1].padStart(14, '0')
  }
  if (!gtin || !isValidGtin(gtin)) return null
  return normalizeGtin(gtin)
}
