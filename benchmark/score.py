"""Compares doc-architect's model of each test system with the known answer: score.py <directory with <system>/model.json>"""
import json, pathlib, re, sys

HERE = pathlib.Path(__file__).parent


def links(model, truth):
    def name(text):
        for pattern, alias in truth.get("alias", {}).items():
            if re.fullmatch(pattern, text):
                return alias
        return text
    deployment = model["deployment"]
    kinds = {c["id"]: c for c in deployment["containers"]}
    ignore = re.compile(truth["ignore"])
    found = set()
    for r in deployment["relationships"]:
        a, b = kinds[r["sourceId"]], kinds[r["targetId"]]
        if "EXTERNAL" in (a["type"], b["type"]) or ignore.fullmatch(a["name"]) or ignore.fullmatch(b["name"]):
            continue
        pair = (name(a["name"]), name(b["name"]))
        if pair[0] != pair[1]:
            found.add(pair)
    return found


def main(out, verbose):
    parts = []
    for system, truth in json.loads((HERE / "truth.json").read_text()).items():
        path = out / system / "model.json"
        if not path.exists():
            print(f"{system}: no model"); continue
        model = json.loads(path.read_text()); row = []
        if "links" in truth:
            known = {(a, b) for a, bs in truth["links"].items() for b in bs.split()}
            found = links(model, truth); hit = known & found
            row.append(f"connections {len(hit)}/{len(known)}, {len(found - known)} wrong"); parts.append(len(hit) / len(known))
            if verbose:
                print("   missing", sorted(known - found)); print("   wrong", sorted(found - known))
        for key, field in (("endpoints", "apiEndpoints"), ("entities", "dataEntities")):
            if key in truth:
                n = len(model[field]); parts.append(min(n, truth[key]) / truth[key] if n <= truth[key] * 1.25 else truth[key] / n)
                row.append(f"{key} {n}/{truth[key]}")
        print(f"{system:18}{'; '.join(row)}")
    print(f"\nAverage of {len(parts)} measurements: {100 * sum(parts) / len(parts):.0f}%")


if __name__ == "__main__":
    main(pathlib.Path(sys.argv[1]), "-v" in sys.argv)
