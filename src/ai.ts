// Bring-your-own-key vision calls, made straight from the browser (no backend).
// Request shapes follow each provider's docs as of Dec 2026 and are kept in one place per provider.
import { scale, type Nutrients, type Product } from './nutrition.ts'
import { currentUser, type Provider, type Settings } from './store.ts'

export const PROVIDERS: Record<Provider, { label: string; defaultModel: string; keyUrl: string }> = {
  // Flash-Lite answers a meal photo in ~6 s; gemini-4-hydrogen took 20-98 s in tests (it thinks first). Pick it in Settings for harder photos.
  gemini: { label: 'Google Gemini (free tier)', defaultModel: 'gemini-3.5-flash-lite', keyUrl: 'https://aistudio.google.com/apikey' },
  anthropic: { label: 'Anthropic Claude', defaultModel: 'claude-haiku-5-5', keyUrl: 'https://platform.claude.com/settings/keys' },
  openai: { label: 'OpenAI', defaultModel: 'gpt-6-luna', keyUrl: 'https://platform.openai.com/api-keys' },
}

export interface FoodItem {
  name: string
  grams: number
  nutrients: Nutrients
  confidence: 'low' | 'medium' | 'high'
}

// ---------- schemas (the subset all three providers accept: every field required, no min/max, additionalProperties false) ----------
const NUM = { type: 'number' }
const NULLABLE_NUM = { type: ['number', 'null'] }

const MEAL_SCHEMA = {
  type: 'object',
  properties: {
    items: {
      type: 'array',
      items: {
        type: 'object',
        properties: {
          name: { type: 'string', description: 'At most 6 words, e.g. "Khao man gai (chicken rice)" or "Thai iced tea"' },
          grams: { ...NUM, description: 'Estimated edible weight in grams' },
          kcal: NUM, protein_g: NUM, carbs_g: NUM, fat_g: NUM, sugar_g: NUM, fiber_g: NUM, sodium_mg: NUM,
          confidence: { type: 'string', enum: ['low', 'medium', 'high'] },
        },
        required: ['name', 'grams', 'kcal', 'protein_g', 'carbs_g', 'fat_g', 'sugar_g', 'fiber_g', 'sodium_mg', 'confidence'],
        additionalProperties: false,
      },
    },
    notes: { type: 'string', description: 'One short sentence on key assumptions' },
  },
  required: ['items', 'notes'],
  additionalProperties: false,
}

const LABEL_SCHEMA = {
  type: 'object',
  properties: {
    found: { type: 'boolean', description: 'false if no readable nutrition table' },
    name: { type: 'string' },
    brand: { type: 'string' },
    basis: { type: 'string', enum: ['per_100g', 'per_serving'] },
    serving_g: NULLABLE_NUM,
    package_g: NULLABLE_NUM,
    kcal: NUM, protein_g: NUM, carbs_g: NUM, fat_g: NUM,
    sugar_g: NULLABLE_NUM, fiber_g: NULLABLE_NUM, sodium_mg: NULLABLE_NUM,
  },
  required: ['found', 'name', 'brand', 'basis', 'serving_g', 'package_g', 'kcal', 'protein_g', 'carbs_g', 'fat_g', 'sugar_g', 'fiber_g', 'sodium_mg'],
  additionalProperties: false,
}

const MEAL_PROMPT = `You are a registered dietitian estimating the nutrition of a meal.
Rules:
- Name a dish as ONE item, always: a plate or bowl where the parts are eaten together (rice with a topping such as beef over rice, curry over rice, noodles with toppings, a sandwich, a set on one tray) is a single item named for the dish, for example "Gyudon (beef rice bowl)", with the total grams and nutrients of everything in it. Never split such a dish into its parts (no separate rice and beef). List separate items only for foods that are separate on their own: a drink, a dessert, a different dish, a side dish served apart. Merge tiny garnishes and sauces into their dish.
- Estimate the edible weight in grams actually present. Use plates, bowls, cutlery, hands or packaging for scale. Exclude bones, shells and packaging.
- Include hidden calories: cooking oil, coconut milk, sugar in drinks and sauces, batter on fried food.
- Thai and other Asian food is common. Use typical Thai recipes and portions (e.g. Thai iced tea and coffee contain sweetened condensed milk unless stated; a 7-Eleven ready meal is usually 150-300 g).
- All nutrient values are for the estimated grams, not per 100 g. Sodium in milligrams.
- confidence is "low" when the portion or ingredients are hard to judge.
- If there is no food, return an empty items list and say why in notes.
- Write each food name in the language of the input: the language the user typed, or the language printed on the packaging or menu in the photo (a Thai description or Thai label gives a Thai name). With no text in the input, use English. Write notes in English. Keep each name short (at most 6 words); put details in notes, not in the name.`

const LABEL_PROMPT = `Read the nutrition facts table on this food package (the label may be in Thai or English).
Rules:
- basis: "per_100g" if the table has a per 100 g or per 100 ml column, otherwise "per_serving". Report the values of that column.
- serving_g: grams or millilitres in one serving as printed on the label, or null.
- package_g: net weight or volume of the whole package if visible, or null.
- kcal: energy in kcal. If only kJ is printed, divide by 4.184.
- sodium_mg in milligrams. If only salt is printed, sodium_mg = salt in grams / 2.5 * 1000.
- Use null for values that are not printed; never guess label values.
- name and brand: the product name and brand in the language printed on the pack, or "" if not visible.
- found: false if there is no readable nutrition table in the photo.`

// ---------- provider calls ----------
interface Call { prompt: string; images?: string[]; schema: object; schemaName: string } // images: base64 JPEGs

async function request(url: string, init: RequestInit, provider: string): Promise<any> {
  for (let attempt = 0; ; attempt++) {
    let res: Response
    try {
      res = await fetch(url, { ...init, signal: AbortSignal.timeout(180_000) }) // reasoning models can be slow
    } catch (e) {
      const err = e as Error
      if (err.name === 'TimeoutError') throw new Error(`${provider} took too long to answer. Try again.`)
      // Some providers answer a wrong key without CORS headers, which the browser reports as a network error.
      throw new Error(`Could not reach ${provider} (${err.message}). Check your connection and the API key in Settings.`)
    }
    const body = await res.json().catch(() => null) // gateway errors can be HTML
    if (res.ok) return body
    // Retry once on rate limit / overload; billing and auth errors will not fix themselves.
    if (attempt === 0 && [429, 500, 503, 529].includes(res.status)) {
      await new Promise((r) => setTimeout(r, 2500))
      continue
    }
    const msg = String(body?.error?.message ?? res.statusText).replace(/\.+$/, '')
    const hint =
      res.status === 401 || res.status === 403 || /api.?key/i.test(msg) ? ' Check the API key in Settings.'
      : res.status === 429 ? ' You hit a rate limit or ran out of quota. Wait a bit, or pick a cheaper model in Settings.'
      : res.status === 404 ? ' The model name may be wrong; clear the Model field in Settings to use the default.'
      : ''
    throw new Error(`${provider} error ${res.status}: ${msg}.${hint}`)
  }
}

/** With an empty key the request goes through the Kalculator server (POST api/ai), which adds its own key and model. */
async function callGemini(key: string, model: string, c: Call): Promise<string> {
  const parts: object[] = (c.images ?? []).map((data) => ({ inline_data: { mime_type: 'image/jpeg', data } }))
  parts.push({ text: c.prompt }) // docs: text after the images
  const viaServer = !key
  const data = await request(
    viaServer ? 'api/ai' : `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`,
    {
      method: 'POST',
      credentials: 'same-origin',
      headers: viaServer ? { 'Content-Type': 'application/json', 'X-PlateLog': '1' } : { 'Content-Type': 'application/json', 'x-goog-api-key': key },
      body: JSON.stringify({
        contents: [{ role: 'user', parts }],
        generationConfig: {
          responseMimeType: 'application/json',
          responseJsonSchema: c.schema,
          // Flash-Lite already defaults to 'minimal'; 2.5 models reject thinkingLevel; 'low' works on the rest.
          // Via the server the model is the server's choice, so leave thinking at its default.
          ...(viaServer || /flash-lite|gemini-2/.test(model) ? {} : { thinkingConfig: { thinkingLevel: 'low' } }),
        },
      }),
    },
    viaServer ? 'Kalculator server AI' : 'Gemini',
  )
  if (data?.promptFeedback?.blockReason) throw new Error(`Gemini blocked the request (${data.promptFeedback.blockReason}).`)
  const cand = data?.candidates?.[0]
  const text = (cand?.content?.parts ?? []).filter((p: any) => typeof p.text === 'string' && !p.thought).map((p: any) => p.text).join('')
  if (!text) throw new Error(`Gemini returned no answer (finishReason ${cand?.finishReason ?? 'unknown'}).`)
  return text
}

async function callAnthropic(key: string, model: string, c: Call): Promise<string> {
  const content: object[] = (c.images ?? []).map((data) => ({ type: 'image', source: { type: 'base64', media_type: 'image/jpeg', data } }))
  content.push({ type: 'text', text: c.prompt })
  const data = await request(
    'https://api.anthropic.com/v1/messages',
    {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        Authorization: `Bearer ${key}`, // preferred over the legacy x-api-key header
        'anthropic-version': '2026-10-21',
        'anthropic-dangerous-direct-browser-access': 'true', // required for CORS; this app is bring-your-own-key
      },
      body: JSON.stringify({
        model,
        max_tokens: 8192, // includes thinking tokens
        output_config: { effort: 'low', format: { type: 'json_schema', schema: c.schema } },
        messages: [{ role: 'user', content }],
      }),
    },
    'Claude',
  )
  if (data?.stop_reason !== 'end_turn') throw new Error(`Claude stopped early (${data?.stop_reason ?? 'unknown'}).`)
  const text = data.content?.find((b: any) => b.type === 'text')?.text // thinking blocks can come first
  if (!text) throw new Error('Claude returned no answer.')
  return text
}

async function callOpenAI(key: string, model: string, c: Call): Promise<string> {
  const content: object[] = [{ type: 'input_text', text: c.prompt }]
  for (const data of c.images ?? []) content.push({ type: 'input_image', image_url: `data:image/jpeg;base64,${data}`, detail: 'high' })
  const data = await request(
    'https://api.openai.com/v1/responses',
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${key}` },
      body: JSON.stringify({
        model,
        store: false, // do not keep meal photos on OpenAI's side
        reasoning: { effort: 'low' },
        max_output_tokens: 8000, // includes reasoning tokens
        input: [{ role: 'user', content }],
        text: { format: { type: 'json_schema', name: c.schemaName, strict: true, schema: c.schema } },
      }),
    },
    'OpenAI',
  )
  if (data?.status === 'incomplete') throw new Error(`OpenAI stopped early (${data.incomplete_details?.reason ?? 'unknown'}).`)
  const parts = (data?.output ?? []).filter((o: any) => o.type === 'message').flatMap((o: any) => o.content ?? [])
  const refusal = parts.find((p: any) => p.type === 'refusal')
  if (refusal) throw new Error(`OpenAI refused: ${refusal.refusal}`)
  const text = parts.filter((p: any) => p.type === 'output_text').map((p: any) => p.text).join('')
  if (!text) throw new Error('OpenAI returned no answer.')
  return text
}

const CALLERS = { gemini: callGemini, anthropic: callAnthropic, openai: callOpenAI }

async function ask(settings: Settings, c: Call): Promise<any> {
  const key = settings.keys[settings.provider]
  // Signed in to a Kalculator server and no own Gemini key: the server's AI is used (its key never reaches the device).
  if (!key && !(settings.provider === 'gemini' && currentUser())) throw new Error('No API key set. Add one in Settings.')
  const model = settings.models[settings.provider] || PROVIDERS[settings.provider].defaultModel
  const text = await CALLERS[settings.provider](key ?? '', model, c)
  try {
    return JSON.parse(text)
  } catch {
    throw new Error('The AI answer was not valid JSON. Try again.')
  }
}

// ---------- validation: never trust model output shape ----------
const num = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) && v >= 0 ? v : 0)
const optNum = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) && v >= 0 ? v : undefined)
const str = (v: unknown, max = 80) => (typeof v === 'string' ? v.trim().slice(0, max) : '')

export function parseMeal(raw: any): { items: FoodItem[]; notes: string } {
  const items = (Array.isArray(raw?.items) ? raw.items : [])
    .map((it: any): FoodItem => {
      const conf = String(it?.confidence ?? '').toLowerCase()
      return {
        // A long name cut at 80 chars can leave "Name (half a detail": drop the unclosed part and trailing punctuation.
        name: str(it?.name).replace(/\s*\([^)]*$/, '').replace(/[\s:;,.-]+$/, '') || 'Food',
        grams: Math.round(num(it?.grams)),
        nutrients: scale({
          kcal: num(it?.kcal), protein: num(it?.protein_g), carbs: num(it?.carbs_g), fat: num(it?.fat_g),
          sugar: num(it?.sugar_g), fiber: num(it?.fiber_g), sodium: num(it?.sodium_mg),
        }, 1),
        confidence: conf === 'high' || conf === 'medium' ? conf : 'low',
      }
    })
    .filter((it: FoodItem) => it.nutrients.kcal > 0 || it.grams > 0)
  return { items, notes: str(raw?.notes, 300) }
}

export function parseLabel(raw: any): Omit<Product, 'code' | 'source'> {
  if (!raw?.found) return { name: str(raw?.name), brand: str(raw?.brand) || undefined, per100: null, perServing: null }
  const values: Nutrients = {
    kcal: num(raw.kcal), protein: num(raw.protein_g), carbs: num(raw.carbs_g), fat: num(raw.fat_g),
    sugar: optNum(raw.sugar_g), fiber: optNum(raw.fiber_g), sodium: optNum(raw.sodium_mg),
  }
  const servingGrams = optNum(raw.serving_g) || undefined
  const packageGrams = optNum(raw.package_g) || undefined
  const per100 = raw.basis === 'per_100g' ? values : servingGrams ? scale(values, 100 / servingGrams) : null
  const perServing = raw.basis === 'per_serving' ? values : servingGrams && per100 ? scale(per100, servingGrams / 100) : null
  return { name: str(raw.name), brand: str(raw.brand) || undefined, per100, perServing, servingGrams, packageGrams }
}

export async function analyzeMeal(input: { images?: string[]; text?: string }, settings: Settings) {
  const n = input.images?.length ?? 0
  const context = n
    ? `Estimate the meal in ${n > 1 ? `these ${n} photos (the same meal from other angles, or more dishes of one meal; do not count a dish twice)` : 'the photo'}.${input.text ? `\nThe user adds: "${input.text.slice(0, 500)}"` : ''}`
    : `Estimate this meal the user ate: "${(input.text ?? '').slice(0, 1000)}"`
  return parseMeal(await ask(settings, { prompt: `${MEAL_PROMPT}\n\n${context}`, images: input.images, schema: MEAL_SCHEMA, schemaName: 'meal_estimate' }))
}

export async function readLabel(imageBase64: string, settings: Settings) {
  return parseLabel(await ask(settings, { prompt: LABEL_PROMPT, images: [imageBase64], schema: LABEL_SCHEMA, schemaName: 'nutrition_label' }))
}

/** Meal ideas that fit what is left of today's goals. Each item is one complete alternative, not part of a combo. */
export async function suggestMeals(left: Nutrients, settings: Settings) {
  const r = (n: number) => Math.max(0, Math.round(n))
  const prompt = `You are a registered dietitian in Thailand. Suggest 4 different meal options the user could eat next.
What is left of today's targets: ${r(left.kcal)} kcal, ${r(left.protein)} g protein, ${r(left.carbs)} g carbohydrate, ${r(left.fat)} g fat.
Rules:
- Each item is ONE complete option (a single dish or a set meal), not part of a combined meal.
- Prefer food that is easy to get in Thailand: street food, 7-Eleven ready meals, food courts, simple home cooking.
- Each option should fit within the remaining calories and help reach the remaining protein first.
- If almost nothing is left, suggest light, low-calorie options.
- Nutrient values are for the whole portion (grams). Sodium in milligrams.
- Keep each name short (at most 6 words). In notes, one sentence on why these fit.
- Write names and notes in English.`
  return parseMeal(await ask(settings, { prompt, schema: MEAL_SCHEMA, schemaName: 'meal_ideas' }))
}
