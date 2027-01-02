"""Compares the names in doc-architect's models with the known answers: score.py <directory with <system>/model.json> [-v] [<known.json>]"""
import json, pathlib, re, sys

KNOWN = pathlib.Path(__file__).parent / "known.json"


def path(text):
    verb, _, p = text.partition(" ")
    p = re.sub(r"\{[^/]*?\}(?=/|$|\.)|<[^>]*>|[:*]\w+", "{}", p.split("?")[0])
    return verb.upper() + " /" + re.sub(r"\{.*?\}", "{}", p).strip("/").lower()


def table(text):
    return re.sub(r"[_\s\"]", "", text.split(".")[-1]).lower()


def found(model):
    ids = {}
    stored = [e for e in model["dataEntities"] if e["type"] in ("table", "collection")]
    for e in stored:
        ids[e["componentId"]] = table(e["name"])
    ids |= {e["name"]: table(e["name"]) for e in stored}
    kinds = {c["id"]: c for c in model["deployment"]["containers"]}
    return {"endpoints": {path(f"{e['method']} {e['path']}") for e in model["apiEndpoints"]}, "tables": {table(e["name"]) for e in stored},
            "relations": {(ids[r["sourceId"]], ids[r["targetId"]]) for r in model["relationships"] if r["sourceId"] in ids and r["targetId"] in ids},
            "links": {(kinds[r["sourceId"]]["name"], kinds[r["targetId"]]["name"]) for r in model["deployment"]["relationships"]
                      if kinds[r["targetId"]]["type"] != "EXTERNAL"}}


def expected(known):
    pair = lambda f: lambda t: tuple(f(x) for x in t.split(" -> "))
    change = {"endpoints": path, "tables": table, "relations": pair(table), "links": pair(str)}
    return {k: {change[k](t) for t in v} for k, v in known.items() if v}


def main(out, verbose, answers=KNOWN):
    shares, right = [], []
    for system, answer in json.loads(answers.read_text()).items():
        got = found(json.loads((out / system / "model.json").read_text()))
        for kind, want in expected(answer).items():
            hit, extra = want & got[kind], got[kind] - want
            shares.append(len(hit) / len(want))
            if got[kind]:
                right.append(len(hit) / len(got[kind]))
            print(f"{system:15}{kind:10} {len(hit):4} of {len(want):4} found = {100 * len(hit) // len(want):3}%   {len(extra):4} not in the answers")
            if verbose:
                print("     missing", sorted(want - hit)); print("     extra  ", sorted(extra))
    print(f"\nFound of what is known, average of {len(shares)}: {100 * sum(shares) / len(shares):.0f}%")
    print(f"Right of what is reported, average of {len(right)}: {100 * sum(right) / len(right):.0f}%")


if __name__ == "__main__":
    others = [pathlib.Path(a) for a in sys.argv[2:] if a != "-v"]
    main(pathlib.Path(sys.argv[1]), "-v" in sys.argv, *others)
