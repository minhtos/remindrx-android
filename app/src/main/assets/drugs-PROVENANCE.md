# drugs.json provenance

- Source: FDA National Drug Code Directory, product file (`product.txt` inside https://www.accessdata.fda.gov/cder/ndctext.zip).
  Public US-government data, downloaded without an account.
- Retrieved: 2026-10-30 by `scripts/build_drug_list.py` (run once at prep time; the app never touches the network).
- This list is derived from the NDC Directory. It is **not** RxNorm; the FHIR RxNorm coding field stays unpopulated.
- Product rows read: 116552
- Filters: dosage form in {capsule, capsule, coated pellets, capsule, delayed release, capsule, delayed release pellets, capsule, extended release, capsule, gelatin coated, capsule, liquid filled, elixir, granule, for suspension, powder, for solution, powder, for suspension, solution, solution, concentrate, suspension, suspension, extended release, syrup, tablet, tablet, chewable, tablet, coated, tablet, delayed release, tablet, effervescent, tablet, extended release, tablet, film coated, tablet, film coated, extended release, tablet, for suspension, tablet, multilayer, extended release, tablet, orally disintegrating, tablet, orally disintegrating, delayed release, tablet, soluble, tablet, sugar coated}; route includes ORAL;
  marketing category not "unapproved drug other" / "bulk ingredient"; a non-empty nonproprietary name; a parseable
  first-ingredient strength with unit in {g, iu, mcg, mcg, mg, ml, units, units}.
- Dedupe: identical (generic name, strength value, strength unit, dosage form) merge into one entry; brand names and
  product NDCs (labeler+product digits, no dashes) are unioned (at most 6 brands and 8 NDCs kept per entry).
- Strength-variant pruning (>40000 entries -> keep the 12 most-marketed strengths per name+form): not needed.
- Entries: 7002
- Asset size: 993157 bytes
- Case and punctuation are kept as printed; the matcher normalizes at match time.
- Combination products keep the first ingredient's strength; the name lists every ingredient.
