# PlateLog research: OFF write API and fallback barcode databases

Researched 2026-12-18. Read-only: only GET requests were made. Sources are the OFF docs and server code on GitHub (main branch), plus live read-only probes. Anything I could not verify is marked UNVERIFIED.

---------------------------------------------------------------
## Task 1: Adding a product to Open Food Facts
---------------------------------------------------------------

### 1.1 Which write API to use

Source: https://github.com/openfoodfacts/openfoodfacts-server/blob/main/docs/api/index.md

- The OFF docs now label API v3 (latest v3.6) as "Current, recommended for all new integrations".
- API v2 is labelled "Deprecated, still supported for backward compatibility".

The v3 write API cannot yet write nutrition facts.
- Source: https://github.com/openfoodfacts/openfoodfacts-server/blob/main/docs/api/ref/api-v3.yaml and `.../docs/api/ref/schemas/product_update_api_v3.yaml`.
- `PATCH /api/v3/product/{code}` takes a JSON body. The supported fields are:
  - language-specific fields (`product_name_xx`, `ingredients_text_xx`);
  - tag fields (`categories`, `labels`, `brands`);
  - packagings;
  - `lang`, `quantity`, `serving_size`;
  - `images.selected`.
- The spec says "The new API is gradually being extended to support other product fields." Nutriments are not in the schema.
- So to write nutrition facts today you must use the legacy form endpoint, and that is the only practical path for a calorie app:

**`POST https://world.openfoodfacts.org/cgi/product_jqm2.pl`**
- It is a symlink to `cgi/product_jqm_multilingual.pl`. The server code (https://raw.githubusercontent.com/openfoodfacts/openfoodfacts-server/main/cgi/product_jqm_multilingual.pl) says "API v3 is handled by a different /api/v3/product route".
- Encoding is `multipart/form-data`, or urlencoded (the OpenAPI spec lists multipart/form-data).
- The OpenAPI spec calls it "Edit Product". If the barcode does not exist the product is created. See https://github.com/openfoodfacts/openfoodfacts-server/blob/main/docs/api/ref/api.yaml.
- Success response: `{"status_verbose":"fields saved","status":1}`.
- Failure responses are still HTTP 200 with `status:0` and a `status_verbose` such as `no user credentials`, `no code or invalid code` or `Edit against edit rules`. The app must check the body, not only the HTTP status.

### 1.2 Parameters for `product_jqm2.pl`

Sources:
- `docs/api/ref/requestBodies/add_or_edit_a_product.yaml`
- `docs/api/ref/requestBodies/change_ref_properties.yaml`
- `docs/api/ref-cheatsheet.md`
- the handler code in `cgi/product_jqm_multilingual.pl`
- `lib/ProductOpener/Nutrition.pm`

All are under https://github.com/openfoodfacts/openfoodfacts-server/blob/main/.

| Param | Meaning |
|---|---|
| `code` | Barcode. The only field the API spec marks `required`. `code=new` makes the server assign a code (a handler comment says apps may create products without barcodes). |
| `user_id`, `password` | Auth. `user_id` is the username, not the email. |
| `lc` | Interface language, 2 letters. It decides the language of `product_name`, `categories` and similar fields when the unsuffixed form is sent. |
| `cc` | Country code (read in the handler; used to infer language). |
| `lang` | Main language of the product (2 letters). |
| `product_name` and `product_name_th` | The suffixed form is preferred. The unsuffixed form is "for backward compatibility only" per the spec. |
| `generic_name`, `generic_name_xx` | Legal or common name. |
| `quantity` | Free text with unit, for example `150 g`. |
| `brands`, `categories`, `labels`, `stores`, `countries`, `origins`, `traces`, `packaging` | Comma-separated tag lists. |
| `ingredients_text` and `ingredients_text_xx` | Raw ingredient text. |
| `packaging_text`, `packaging_text_xx` | Packaging text. |
| `serving_size` | For example `38 g`. Required in practice when `nutrition_data_per=serving`. |
| `nutrition_data_per` | `100g` or `serving`. The handler also accepts `100ml`, `1kg` and `1l`. It applies to all nutriment fields, so send them all together. |
| `nutriment_<id>` | Value. The cheatsheet names `energy`, `energy-kj`, `energy-kcal`, `sodium`. The spec pattern is `nutriment_[\w-]+` using IDs from `nutrients.txt`, for example `fat`, `saturated-fat`, `carbohydrates`, `sugars`, `fiber`, `proteins`, `salt`, `sodium`. |
| `nutriment_<id>_unit` | `g`, `mg`, `kJ`, `kcal` and so on. |
| `nutriment_<id>_prepared` | Value for the prepared product. |
| `no_nutrition_data=on` | The label has no nutrition table. |
| `add_categories`, `add_brands`, `add_labels` | Append rather than overwrite. |
| `comment` | Shown in the product history. |
| `app_name`, `app_version`, `app_uuid` | Request identification (see 1.4). |
| `User-Agent` form field | Overrides the UA header where a browser cannot set it. |

Energy handling, from `Nutrition.pm`:
- If you send `nutriment_energy` with `nutriment_energy_unit=kcal` or `kJ`, the server maps it to `energy-kcal` or `energy-kj`.
- The cheatsheet example is `nutriment_energy=450` with `nutriment_energy_unit=kJ`.
- Sending `nutriment_energy-kcal=...` directly is consistent with the handler code, which loops over the nutrient taxonomy IDs. I did not execute a write to confirm.

The handler also accepts a newer parameter scheme. It reads these before the old one, so both exist:
- `nutrition_input_sets_<preparation>_<per>_nutrients_<id>_value_string`
- `..._unit`
- `..._modifier`

The legacy `nutriment_*` names are still supported. The change log says the nutrition schema changed in product version 1003 / API 3.5 and is "still currently under active development". Test against staging before shipping.

### 1.3 Photo upload

Sources: `docs/api/tutorial-uploading-photo-to-a-product.md` and `docs/api/ref/api.yaml`.

Legacy endpoint: `POST https://world.openfoodfacts.org/cgi/product_image_upload.pl`, multipart/form-data.
- `user_id`, `password`.
- `code`.
- `imagefield`. One of `front`, `ingredients`, `nutrition`, `packaging`, `other`, with an optional language suffix such as `front_th` or `ingredients_en`.
- `imgupload_<imagefield>`: the binary file. The part name must be `imgupload_` plus the imagefield value, for example `imgupload_front_th`.
- The response gives `imgid` and `"status":"status ok"`. On failure it gives `"status":"status not ok"` with a `debug` field.
- From the OpenAPI text: "The first photo uploaded for a product is auto-selected as the product's front photo." For other types, only the latest selected photo per type is shown, and a later upload does not automatically select itself according to the tutorial.
- Selection and crop use `POST /cgi/product_image_crop.pl`. This is in `api.yaml`; I did not read its params. UNVERIFIED in detail.

Newer endpoint, v3.3 and later: `POST /api/v3/product/{code}/images` (JSON).
- `user_id`, `password` in the body.
- `image_data_base64`, in JPEG, PNG, GIF or HEIC.
- Optional `selected`, to select and crop it for front, ingredients, nutrition or packaging by language.
- "If the product does not exist, it will be created."

Rules from the tutorial:
- Minimum size is 640 x 160 px.
- Images are licensed CC BY-SA. Upload only the user's own photos, or photos taken by users who consented to that licence. Do not upload scraped images.
- Source: https://github.com/openfoodfacts/openfoodfacts-server/blob/main/docs/api/tutorial-uploading-photo-to-a-product.md

### 1.4 Authentication and identification

Source: https://github.com/openfoodfacts/openfoodfacts-server/blob/main/docs/api/index.md

- READ needs no auth, only a custom User-Agent.
- WRITE requires an OFF account ("another layer of protection against spam").
- Two options are documented:
  1. Preferred: log in with `POST /cgi/session.pl` (`user_id`, `password`, urlencoded) and reuse the session cookie. The session must always be used from the same IP, and there is a cap of 10 sessions per user (currently), with older ones logged out. A mobile app changes IP all the time, so this is fragile.
  2. Send `user_id` and `password` as parameters on POST, PUT and DELETE, never on GET.
- There is no anonymous write. The old shared "off:off" account is not the production write route. The `off:off` pair is HTTP basic auth for the staging site only, and staging has a separate account database.
- OFF says an app may create a global account so its users can contribute without individual OFF accounts: "This way, we know that these contributions came from your application." That account must be registered and the API usage form filled in (Google Form link in `index.md`). OFF asks that you tell them about your use.
- A future OAuth/OIDC (Keycloak) bearer-token option is announced: "will be supported in the future". The password approach stays for backward compatibility. Not available today.
- User-Agent format, mandatory for all calls: `AppName/Version (ContactEmail)`, for example `PlateLog/0.10 (contact@example.org)`.
- Write queries should also send `app_name`, `app_version` and `app_uuid`.
  - `app_uuid` is a salted random UUID per user, so moderators can ban one user without banning the whole app account.
- Do all development and testing against https://world.openfoodfacts.net (basic auth `off:off`), with a separate staging account.

Rate limits (index.md):
- 15 req/min/IP for product reads.
- 10 req/min/IP for search.
- No limit on product writes.
- If requests come from users' phones, the limits apply per user.
- Global limits can return HTTP 503.
- Bulk needs go through the CSV/JSONL dumps.

Write error handling (index.md): queue writes, retry with exponential backoff and jitter on network errors, timeouts, 429 and 5xx, and do not retry other 4xx responses.

Licence:
- Database: ODbL. Contents: DbCL. Images: CC BY-SA 3.0.
- A contributor's data goes into the open database under those terms.
- The docs tell you to read https://world.openfoodfacts.org/terms-of-use and https://wiki.openfoodfacts.org/ODBL_License. I could not fetch the wiki; it is behind an Anubis bot challenge, so I did not read its text.
- There is no explicit "forbidden practices" list in the docs I read. Implied bans from the docs:
  - scraped images;
  - search-as-you-type;
  - exceeding the rate limits;
  - not identifying the app.
  - The server code also contains per-app hacks for Yuka (`kiliweb`), which shows that apps are expected to send data accurately, with the right language and units.

### 1.5 Required vs recommended vs optional

A. Hard requirements for the write to be accepted. From the handler code (`cgi/product_jqm_multilingual.pl`) and the spec:
- Valid credentials (`user_id` and `password`, or a session cookie). Without them: `status:0`, `no user credentials`.
- `code`, a valid barcode after normalisation (or the literal `new`). Otherwise: `no code or invalid code`.
- Nothing else is enforced. A call with only `code` and credentials is accepted and creates an empty product.

B. Required by the OFF project (User-Agent, `app_name`, `app_version`, `app_uuid`). These are not enforced by the handler but the docs say they are mandatory. A missing UA risks being treated as a bot.

C. Required for the product to be "complete" on OFF.
- Source: `compute_completeness_and_missing_tags` in https://github.com/openfoodfacts/openfoodfacts-server/blob/main/lib/ProductOpener/Products.pm (lines about 1837-2060).
- `en:complete` is set only if all of these hold:
  1. At least one uploaded photo. Otherwise `en:photos-to-be-uploaded`.
  2. The front, ingredients, nutrition and packaging photos are each selected in the product's main language. Otherwise `en:photos-to-be-validated`. The nutrition photo is waived if `no_nutrition_data` is set.
  3. All of `product_name`, `quantity`, `packaging`, `brands`, `categories`, `origins` are non-empty. Otherwise `en:characteristics-to-be-completed`.
  4. `ingredients_text` is non-empty and contains no `?`. Otherwise `en:ingredients-to-be-completed`.
  5. Nutrition facts present (not only estimated), or `no_nutrition_data` set. Otherwise `en:nutrition-facts-to-be-completed`.
- Anything else gets `en:to-be-completed`.
- Not needed for complete: `emb_codes` and `expiration_date`. Both are tracked but do not block `en:complete` (the expiration-date line is commented out).
- A complete product is then tagged `en:to-be-checked` until a human marks it checked.

D. Recommended minimum for a useful calorie-tracker entry:
- `code`, `lc`, `product_name_<lang>`, `brands`, `quantity`.
- `nutrition_data_per` plus `serving_size` if per-serving.
- `nutriment_energy-kcal`, `nutriment_proteins`, `nutriment_carbohydrates`, `nutriment_fat`, plus sugars, salt or sodium, and saturated fat if known.
- `categories`.
- A front photo and a nutrition-table photo.

E. Optional: `generic_name`, `labels`, `stores`, `countries`, `origins`, `traces`, `packaging`, `ingredients_text`, ingredients photo, `comment`, and other nutrients.

Real-world note from a live API query: Thailand has 11,570 products on OFF, but only 21 are `en:complete`. Most Thai entries are partial, which the Thai fallback sources below cannot fill.

Also from live pages (search snippets of th.openfoodfacts.org/states, not independently re-verified): thousands of Thai products have nutrition facts still "to be completed". This matches the numbers above.

### 1.6 CORS, browser use and mobile gotchas

CORS. Source: `conf/nginx/snippets/cors-headers.include`, `productopener-mappings.include` and `productopener-server.include` (https://github.com/openfoodfacts/openfoodfacts-server/tree/main/conf/nginx).
- It is included for `location /` and `location /cgi/`.
- Allowed methods: HEAD, GET, PATCH, POST, PUT, OPTIONS.
- Allowed headers include `User-Agent`, `X-User-Agent`, `Content-Type`, `Authorization`.
- `Access-Control-Allow-Origin` is `*` for a foreign origin. It echoes the origin, with credentials allowed, only for open*facts.* domains.
- So a browser PWA may call OFF cross-origin without cookies, and password-in-body works.
- A browser cannot set `User-Agent`, so send it as the `User-Agent` form field or the `X-User-Agent` header (both are listed in the config; the form field is in the OpenAPI spec).
- Cross-origin session cookies from `session.pl` will not work for foreign origins (credentials are not allowed there). Use password-in-body from the web version.
- I did not make a live browser CORS test.

Mobile (HttpURLConnection) gotchas:
- Build multipart by hand: `Content-Type: multipart/form-data; boundary=...`. Use UTF-8 for the Thai text part, with correct boundaries and CRLFs.
- Use chunked or fixed-length streaming for large JPEGs. Downscale the photo, since there is a 640x160 minimum but no stated maximum (UNVERIFIED).
- Always send the custom User-Agent.
- Success is judged from the JSON body (`status` and `status_verbose`), not the HTTP code.
- Queue and retry writes (as OFF recommends).
- Send the same `lc=th` and `product_name_th` consistently. Do not put the Thai name in the unsuffixed `product_name` unless `lc=th`.
- `user_id` must be the username, not the email.
- The app should not embed one shared OFF password in an open-source APK where anyone can extract it. Per-user OFF accounts, or a small proxy that holds the shared account's credentials, are the safer options. This is my inference from the auth model, not an OFF statement.
- Barcodes: the server normalises (`normalize_code`). Send the full EAN-13 digits.

---------------------------------------------------------------
## Task 2: Fallback barcode databases
---------------------------------------------------------------

Method: official docs where fetchable, plus live read-only probes of a handful of real Thai barcodes taken from OFF (so the sample is biased towards products OFF already has, which makes it a poor test of gaps). Sample size is tiny; treat hit rates as indicative only.

Probe results (6 Thai barcodes: 8850987101205 Mama, 8850124003850, 8850358373101, 8850329145546, 8851952350147, 8850124065407):
- UPCitemdb trial endpoint: Mama found (title only, wrong category, no nutrition); 8850124003850 found as a cosmetic product ("Ocean Skin ... Face"); 3 of the first 5 returned no items; the sixth hit the rate limit (HTTP 429, 6 requests per minute on trial).
- USDA FDC (DEMO_KEY): 0 hits for all barcodes tried in 13-digit form. USDA stores `gtinUpc` as 14 digits (a Cheerios test matched on `00016000322622`), so the 13-digit probe is not a fair test. I could not retest with 14-digit padding because DEMO_KEY (30 req/h) was exhausted. The conclusion is inconclusive for Thai products. Regardless, USDA FDC is a US-market database, and zero hits was the expected result.

### Comparison table

| Source | Nutrition? | Free tier and limits | Key/signup | Phone-app use | Licence / caching | Realistic Thai coverage |
|---|---|---|---|---|---|---|
| Open Beauty Facts / Open Products Facts / Open Pet Food Facts | Food-style nutrition only for pet food (analytical constituents); none useful for people | Same API and limits as OFF | None for read | Yes | ODbL, caching fine | Not useful. The OFF server returns "found with a different product type" and redirects between sibling sites (api.yaml shows a redirect example). A probe of the OBF API for a Thai barcode returned "product found with a different product type: food", so a lookup by barcode already works through OFF redirects. Low value. |
| USDA FoodData Central (Branded) | Yes, full label data for US branded foods | 1,000 req/hour per IP with a key; DEMO_KEY 30/hour (https://fdc.nal.usda.gov/api-guide/) | Free data.gov key | Yes | Public domain, "not copyrighted"; credit requested. Open-source app can use and cache. | Poor for Thai barcodes (US products only). Probe was inconclusive (see above). |
| UPCitemdb | No (title, brand, category, images, prices) | Trial endpoint without key: 100 requests/day, 6/minute per the response headers `X-RateLimit-Limit` | None for trial; paid plans above that | Yes, but IP-limited | Terms not read (page was not fetchable). UNVERIFIED for caching. "As-is, no guarantees" per its docs. | Spotty. Gave a name for Mama but with the wrong category; useless for calories. At best a product-name fallback. |
| Go-UPC | Lists "Nutrition Facts" as a returned field (example "Calories 75, Protein 6g") | Paid from $74.95/mo for 5,000 requests (https://go-upc.com/plans); free trial key by request, limits not stated | Key required | Yes | Terms on storing not stated on the page. UNVERIFIED. | UNVERIFIED for Thailand. Paid, so poor fit for a free open-source app. |
| Barcode Lookup | Lists "Nutrition Facts" as a returned field | From $99/mo for 5,000 calls (https://www.barcodelookup.com/api); "free test API account" with unstated limits | Key required | Yes | Terms not stated on the page. UNVERIFIED. | UNVERIFIED. Paid. Skip. |
| Nutritionix | Yes (branded UPC lookup) | Second-hand report only: public free tier removed and pricing by active users (about $999/mo MVP). UNVERIFIED, I did not reach Nutritionix's own pages. | Key | Yes | Restrictive commercial terms likely; not verified | Strong in US restaurants and brands; weak for Thailand. Skip. |
| FatSecret Platform | Yes | Basic: free, 5,000 calls/day, US dataset only, no barcode scanning. Premier Free: US dataset, barcode yes, unlimited calls, but only for start-ups under US$1M revenue and under US$1M raised, non-profits and students, with verification. Attribution required on both. Premier (paid): 62+ countries. Source: https://platform.fatsecret.com/api-editions | OAuth2 client credentials | Yes (call from a backend, since the client secret should not ship in an APK) | Caching: "Not listed" on free tiers; custom permission on Premier. Commercial use not stated. | Thai coverage needs paid Premier (more than 62 countries; whether Thailand is included is UNVERIFIED). Barcode API takes a `region` param (default US). The free tiers are US only. Not a good free fallback. |
| Edamam Food Database | Yes | Third-party sources disagree on a free plan; paid from about $14/mo. UNVERIFIED (not confirmed on developer.edamam.com). | Key | Yes | "Powered by Edamam" attribution reportedly required. UNVERIFIED. | Reported UPC counts are about 550k-680k, mostly US. Skip. |
| Eatsmart and similar | Not researched in detail. UNVERIFIED. | | | | | |
| GS1 (Verified by GS1, GEPIR) | No nutrition. Confirms brand owner and basic product identity (company, GTIN validity). | Public tool: 30 queries/day per one FAQ. API only through your local GS1 member organisation (https://gs1.org/services/verified-by-gs1). Thailand pricing not found. | Member sign-up | Not practical | GS1 terms of use apply (https://gs1.org/docs/verified-by-gs1/public-verified-by-gs1-tou.pdf, not read) | Authoritative for company prefix, no nutrition. Not useful for calories. Skip. |
| Thai FDA (อย.) product registry | Registration data only. No nutrition facts or barcodes found. | I found no public food API. Only a drug web-service on data.go.th. Thai FDA announced (Oct 2025) a planned API for e-commerce platforms; no endpoints or terms given. | n/a | n/a | n/a | Not usable. Searched, nothing found. |
| Thai Food Composition Database (INMU, Mahidol, Version 3, Aug 2025) | Yes, generic foods (not barcodes) | Online lookup; download not confirmed | None | Not designed for it | "All rights reserved". Reproduction needs email permission to INMU (kunchit.jud@mahidol.ac.th). Source: https://inmu.mahidol.ac.th/thaifcd/content/term-and-condition and the content search result. | Excellent for Thai dishes and fresh foods, not packaged barcodes. Good only for a generic-food search, and only with written permission before bundling the data. |
| 7-Eleven / CP / Lotus's / Big C | Retailers publish no open nutrition data that I found | | | | | I found no public data feed or API for any of them. Not researched beyond a web search. UNVERIFIED. |

OFF's own Thai coverage (live count from `/api/v2/search?countries_tags_en=thailand`):
- 11,570 products tagged Thailand.
- 21 are `en:complete`.
- The OFF 7-Eleven brand listing shows hundreds of products. Many pages are marked "not complete".

### Ranked recommendation

Honest summary: nothing free and open covers Thai packaged-food nutrition better than OFF. The other databases are US-centred, paid, or give names without nutrition.

1. **Make OFF itself better (the in-app "Add to Open Food Facts" feature).** Since no alternative has Thai barcodes with nutrition, the best fallback is user contribution: capture a nutrition-label photo plus typed values, save locally for the user's own use immediately, and offer to upload to OFF.
2. **USDA FoodData Central: add only as a cheap fallback for imported/US-brand products.** Free, public domain, no cache restrictions, 1,000 req/hour. Searching GTIN needs the 14-digit zero-padded form (confirmed for a US item; my 13-digit Thai probes returned nothing). Expect low Thai hit rate. Low effort, low risk, low value.
3. **UPCitemdb: name-only fallback, optional.** It can give a product name for some Thai barcodes (Mama matched), so the user can type the nutrition. No nutrition data, 100 requests/day trial, caching terms unverified, so use it with care or skip it. If you want a "this barcode is X" hint only.

Useful vs waste of time:
- Useful: OFF contribution flow, USDA (small), possibly the Thai FCD for a generic Thai-food search once INMU gives written permission.
- Waste of time or not viable for a free open-source app: Go-UPC, Barcode Lookup, Nutritionix, Edamam (paid or unverified, US-centred), FatSecret free tiers (US only, no barcode on Basic), GS1 (no nutrition, member-only API), Thai FDA registry (no API found), Open Beauty/Products/Pet Food Facts (wrong product types).

### What I did not verify
- OFF wiki pages (blocked by Anubis), so no wiki text on ODbL contributor terms.
- Any real write call (read-only brief); parameter behaviour comes from the docs and server code.
- USDA 13-digit vs 14-digit GTIN handling on Thai items (rate limit hit).
- Go-UPC, Barcode Lookup, Nutritionix, Edamam, Eatsmart terms and Thai coverage.
- UPCitemdb terms.
- Whether FatSecret Premier includes Thailand.
- The `product_image_crop.pl` parameter list.
