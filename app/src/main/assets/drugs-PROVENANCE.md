# drugs.json provenance

- Source: FDA National Drug Code Directory, product file (`product.txt` inside https://www.accessdata.fda.gov/cder/ndctext.zip).
  Public US-government data, downloaded without an account.
- Retrieved: 2026-10-30 by `scripts/build_drug_list.py` (run once at prep time; the app never touches the network).
- The NDC-derived entries come from the NDC Directory. They are **not** RxNorm; the FHIR RxNorm coding field stays unpopulated.
- Product rows read: 116552
- Filters: dosage form in {capsule, capsule, coated pellets, capsule, delayed release, capsule, delayed release pellets, capsule, extended release, capsule, gelatin coated, capsule, liquid filled, elixir, granule, for suspension, powder, for solution, powder, for suspension, solution, solution, concentrate, suspension, suspension, extended release, syrup, tablet, tablet, chewable, tablet, coated, tablet, delayed release, tablet, effervescent, tablet, extended release, tablet, film coated, tablet, film coated, extended release, tablet, for suspension, tablet, multilayer, extended release, tablet, orally disintegrating, tablet, orally disintegrating, delayed release, tablet, soluble, tablet, sugar coated}; route includes ORAL;
  marketing category not "unapproved drug other" / "bulk ingredient"; a non-empty nonproprietary name; a parseable
  strength with unit in {g, iu, mcg, mcg, mg, ml, units, units}.
- Strength components: a product with 2..4 active ingredients whose every component parses keeps the full
  component list (`k`; 1644 entries from 6206 product rows). A product with a component that does not parse, or
  with more than 4 ingredients (vitamin kits, homeopathic mixes), keeps only the first ingredient's strength as before.
- Marketing categories are unchanged: "unapproved drug other" is still excluded, which is where prenatal vitamins and
  multivitamins live in the NDC Directory (5 prenatal-named products, none with a 28 mg / 0.8 mg strength).
- Dedupe: identical (generic name, sorted strength components, dosage form) merge into one entry; brand names and
  product NDCs (labeler+product digits, no dashes) are unioned (at most 6 brands and 8 NDCs kept per entry).
- Strength-variant pruning (>40000 entries -> keep the 12 most-marketed strengths per name+form): not needed.
- Overlay: 4 entries, appended after the NDC entries from `scripts/supplement_overlay.json`. These are
  **hand-curated class entries (Prenatal Vitamins, Multivitamin), NOT NDC Directory data**: they carry no NDCs, and
  Multivitamin has no strength components (strength-unconstrained for the matcher).
- Entries: 7074 total = 7070 NDC-derived + 4 hand-curated overlay
- Asset size: 1055551 bytes
- Case and punctuation are kept as printed; the matcher normalizes at match time.
- The name lists every ingredient of a combination product.
