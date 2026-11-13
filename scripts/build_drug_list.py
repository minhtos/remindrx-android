#!/usr/bin/env python3
"""Generate the bundled drug list from the FDA NDC Directory product file.

Run once at data-prep time (needs network; the app itself stays offline):
    python3 -I scripts/build_drug_list.py
A copy of the zip at .work/ndc-cache/ndctext.zip (gitignored) is used instead of downloading when present.

Source: https://www.accessdata.fda.gov/cder/ndctext.zip (public US-government data, no account).
Emits app/src/main/assets/drugs.json and app/src/main/assets/drugs-PROVENANCE.md.
The NDC-derived entries are NDC-Directory-derived (NOT RxNorm). A small hand-curated overlay
(scripts/supplement_overlay.json: supplement classes the directory cannot represent) is merged in and is NOT NDC data.

Entry shape (compact arrays, one per product, to keep the asset small):
    {"n": generic name as printed, "b": [brand synonyms], "s": strength value, "u": strength unit,
     "f": dosage form, "c": [product NDCs, labeler+product digits, no dashes]}
Multi-component products (2..MAX_COMPONENTS active ingredients, every component parsed) add
    "k": [[value, unit], ...]   all components, NDC order; "s"/"u" repeat the first one.
Single-strength entries have no "k" and are byte-identical to the previous format.
"""
import io
import json
import re
import sys
import tempfile
import urllib.request
import zipfile
from collections import defaultdict
from datetime import date
from pathlib import Path

URL = "https://www.accessdata.fda.gov/cder/ndctext.zip"
ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app" / "src" / "main" / "assets"
CACHE = ROOT / ".work" / "ndc-cache" / "ndctext.zip"
OVERLAY = ROOT / "scripts" / "supplement_overlay.json"

# Outpatient-relevant dosage forms (FDA DOSAGEFORMNAME, upper-cased) kept as-is.
FORMS = {
    "TABLET", "TABLET, FILM COATED", "TABLET, COATED", "TABLET, CHEWABLE", "TABLET, ORALLY DISINTEGRATING",
    "TABLET, EXTENDED RELEASE", "TABLET, FILM COATED, EXTENDED RELEASE", "TABLET, DELAYED RELEASE",
    "TABLET, SUGAR COATED", "TABLET, MULTILAYER, EXTENDED RELEASE", "TABLET, ORALLY DISINTEGRATING, DELAYED RELEASE",
    "CAPSULE", "CAPSULE, GELATIN COATED", "CAPSULE, LIQUID FILLED", "CAPSULE, EXTENDED RELEASE",
    "CAPSULE, DELAYED RELEASE", "CAPSULE, COATED PELLETS", "CAPSULE, DELAYED RELEASE PELLETS",
    "SOLUTION", "SOLUTION, CONCENTRATE", "SUSPENSION", "SUSPENSION, EXTENDED RELEASE", "SYRUP",
    "ELIXIR", "POWDER, FOR SUSPENSION", "POWDER, FOR SOLUTION", "TABLET, FOR SUSPENSION",
    "TABLET, SOLUBLE", "TABLET, EFFERVESCENT", "GRANULE, FOR SUSPENSION",
}
# Routes: oral only (the label routes are semicolon separated).
ROUTE_OK = "ORAL"
# Unit tokens the matcher can pair with a parsed "N mg" strength.
UNITS = {"MG": "mg", "MCG": "mcg", "UG": "mcg", "G": "g", "ML": "ml", "[IU]": "iu", "[USP'U]": "units", "UNITS": "units"}
MAX_COMPONENTS = 4
MAX_STRENGTH_VARIANTS = 12
PRUNE_ABOVE = 40000


def norm_ndc(product_ndc: str) -> str:
    return re.sub(r"\D", "", product_ndc)


def one_strength(num: str, unit: str):
    n = num.strip()
    u = unit.strip().upper()
    u = u.split("/")[0].strip() if "/" in u and u.split("/")[0] in UNITS else u
    if u not in UNITS or not n:
        return None
    try:
        v = float(n)
    except ValueError:
        return None
    if v <= 0:
        return None
    return (int(v) if v == int(v) else v), UNITS[u]


def strength_components(num: str, unit: str):
    """The product's strength as a list of (value, unit) components, one per active ingredient, in NDC order.

    Every component must parse: a partly-parsed list would silently drop a component. When any component does not
    parse, or there are more than MAX_COMPONENTS (kits of vitamins, homeopathic mixes), fall back to the legacy
    first-ingredient strength as a one-component list (the name still lists every ingredient).
    """
    nums = num.split(";")
    units = unit.split(";")
    if 1 < len(nums) <= MAX_COMPONENTS and len(units) == len(nums):
        parsed = [one_strength(n, u) for n, u in zip(nums, units)]
        if all(parsed):
            return parsed, True
    first = one_strength(nums[0], units[0])
    return ([first] if first else None), False


def load_overlay():
    """The hand-curated supplement class entries (scripts/supplement_overlay.json). NOT NDC data."""
    entries = json.loads(OVERLAY.read_text(encoding="utf-8"))["entries"]
    for e in entries:
        assert set(e) == {"n", "b", "s", "u", "f", "c", "k"} and e["c"] == [], f"bad overlay entry: {e}"
    return entries


def main() -> int:
    retrieved = date.today()
    if CACHE.exists():  # an already downloaded copy (gitignored, local to this VM): reproducible rebuilds with no network
        data = CACHE.read_bytes()
        retrieved = date.fromtimestamp(CACHE.stat().st_mtime)
    else:
        print(f"downloading {URL}", file=sys.stderr)
        req = urllib.request.Request(URL, headers={"User-Agent": "remindrx-drug-list-builder"})
        data = urllib.request.urlopen(req, timeout=120).read()
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        raw = z.read("product.txt").decode("latin-1")
    lines = raw.splitlines()
    header = lines[0].split("\t")
    col = {h: i for i, h in enumerate(header)}
    total = 0
    multi_rows = 0
    groups = {}  # (name, sorted components, form) -> {"brands": set, "ndcs": set, "name", "comps"}
    for line in lines[1:]:
        p = line.split("\t")
        if len(p) < len(header):
            continue
        total += 1
        form = p[col["DOSAGEFORMNAME"]].strip().upper()
        if form not in FORMS or ROUTE_OK not in p[col["ROUTENAME"]].upper().split(";"):
            continue
        if p[col["MARKETINGCATEGORYNAME"]].upper().startswith(("UNAPPROVED DRUG OTHER", "BULK")):
            continue
        comps, multi = strength_components(p[col["ACTIVE_NUMERATOR_STRENGTH"]], p[col["ACTIVE_INGRED_UNIT"]])
        name = re.sub(r"\s+", " ", p[col["NONPROPRIETARYNAME"]].strip())
        if comps is None or not name:
            continue
        multi_rows += multi
        # Combination products list every ingredient in the name ("A and B"); the components are an unordered set
        # (the NDC lists "10; 12.5" and "12.5; 10" for the same product), so the dedupe key sorts them.
        key = (name.upper(), tuple(sorted(comps, key=lambda c: (c[1], c[0]))), form)
        g = groups.setdefault(key, {"brands": set(), "ndcs": set(), "name": name, "comps": comps})
        brand = re.sub(r"\s+", " ", p[col["PROPRIETARYNAME"]].strip())
        if brand and brand.upper() != name.upper():
            g["brands"].add(brand)
        g["ndcs"].add(norm_ndc(p[col["PRODUCTNDC"]]))
    entries = [(k, g) for k, g in groups.items()]
    pruned = 0
    if len(entries) > PRUNE_ABOVE:
        by_nf = defaultdict(list)
        for k, g in entries:
            by_nf[(k[0], k[2])].append((k, g))
        entries = []
        for items in by_nf.values():
            if len(items) > MAX_STRENGTH_VARIANTS:
                items.sort(key=lambda it: -len(it[1]["ndcs"]))  # most-marketed strengths are the standard ones
                pruned += len(items) - MAX_STRENGTH_VARIANTS
                items = items[:MAX_STRENGTH_VARIANTS]
            entries.extend(items)
    entries.sort(key=lambda kg: (kg[0][0], kg[0][2], kg[0][1]))
    out = []
    for k, g in entries:
        e = {"n": g["name"], "b": sorted(g["brands"])[:6], "s": k[1][0][0], "u": k[1][0][1], "f": k[2].lower(), "c": sorted(g["ndcs"])[:8]}
        if len(k[1]) > 1:
            e["k"] = [[v, u] for v, u in g["comps"]]
            e["s"], e["u"] = g["comps"][0]
        out.append(e)
    multi = sum(1 for e in out if "k" in e)
    ndc_entries = len(out)
    overlay = load_overlay()
    out.extend(overlay)  # appended after the NDC entries, so those stay byte-identical to an overlay-free build
    ASSETS.mkdir(parents=True, exist_ok=True)
    asset = ASSETS / "drugs.json"
    asset.write_text(json.dumps(out, separators=(",", ":")), encoding="utf-8")
    size = asset.stat().st_size
    (ASSETS / "drugs-PROVENANCE.md").write_text(
        f"""# drugs.json provenance

- Source: FDA National Drug Code Directory, product file (`product.txt` inside {URL}).
  Public US-government data, downloaded without an account.
- Retrieved: {retrieved.isoformat()} by `scripts/build_drug_list.py` (run once at prep time; the app never touches the network).
- The NDC-derived entries come from the NDC Directory. They are **not** RxNorm; the FHIR RxNorm coding field stays unpopulated.
- Product rows read: {total}
- Filters: dosage form in {{{", ".join(sorted(f.lower() for f in FORMS))}}}; route includes ORAL;
  marketing category not "unapproved drug other" / "bulk ingredient"; a non-empty nonproprietary name; a parseable
  strength with unit in {{{", ".join(sorted(UNITS.values()))}}}.
- Strength components: a product with 2..{MAX_COMPONENTS} active ingredients whose every component parses keeps the full
  component list (`k`; {multi} entries from {multi_rows} product rows). A product with a component that does not parse, or
  with more than {MAX_COMPONENTS} ingredients (vitamin kits, homeopathic mixes), keeps only the first ingredient's strength as before.
- Marketing categories are unchanged: "unapproved drug other" is still excluded, which is where prenatal vitamins and
  multivitamins live in the NDC Directory (5 prenatal-named products, none with a 28 mg / 0.8 mg strength).
- Dedupe: identical (generic name, sorted strength components, dosage form) merge into one entry; brand names and
  product NDCs (labeler+product digits, no dashes) are unioned (at most 6 brands and 8 NDCs kept per entry).
- Strength-variant pruning (>{PRUNE_ABOVE} entries -> keep the {MAX_STRENGTH_VARIANTS} most-marketed strengths per name+form): {"applied, dropped " + str(pruned) + " entries" if pruned else "not needed"}.
- Overlay: {len(overlay)} entries, appended after the NDC entries from `scripts/supplement_overlay.json`. These are
  **hand-curated class entries (Prenatal Vitamins, Multivitamin), NOT NDC Directory data**: they carry no NDCs, and
  Multivitamin has no strength components (strength-unconstrained for the matcher).
- Entries: {len(out)} total = {ndc_entries} NDC-derived + {len(overlay)} hand-curated overlay
- Asset size: {size} bytes
- Case and punctuation are kept as printed; the matcher normalizes at match time.
- The name lists every ingredient of a combination product.
""",
        encoding="utf-8",
    )
    print(f"entries={len(out)} ndc={ndc_entries} overlay={len(overlay)} multi={multi} multi_rows={multi_rows} size={size} pruned={pruned} rows={total}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
