"""Collects known answers from the source of the systems, without using doc-architect: collect.py <systems> <output.json>

Reads what each system itself treats as the truth: EF's model snapshot, the list of synced tables, migrations, and Python's own parser.
"""
import ast, json, pathlib, re, sys

ROOT = pathlib.Path(sys.argv[1])
VERBS = "get post put delete patch head options".split()
TEST = re.compile(r"(^|/)(tests?|fixtures|vendor|node_modules|e2e)/|Tests?\.java$|_test\.go$", re.I)


def files(folder, pattern):
    return [p for p in sorted((ROOT / folder).rglob(pattern)) if p.is_file() and not TEST.search(str(p.relative_to(ROOT)))]


def snake(name):
    return re.sub(r"(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])", "_", name).lower()


def join(*parts):
    return "/" + "/".join(p.strip("/") for p in parts if p and p.strip("/"))


def no_comments(text):
    """Leaves strings alone, because they can hold "/*" or "//"."""
    return re.sub(r"""("(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*')|/\*.*?\*/|//[^\n]*""", lambda m: m[1] or "", text, flags=re.S)


def strings(node):
    return [n.value for n in ast.walk(node) if isinstance(n, ast.Constant) and isinstance(n.value, str)]


def keyword(call, name):
    return next((k.value for k in call.keywords if k.arg == name), None)


def bank():
    ends = set()
    for p in files("bank-of-anthos/src", "*.py"):
        for f in ast.walk(ast.parse(p.read_text())):
            for d in getattr(f, "decorator_list", []):
                if isinstance(d, ast.Call) and getattr(d.func, "attr", "") == "route":
                    for verb in strings(keyword(d, "methods")) if keyword(d, "methods") else ["GET"]:
                        ends.add((verb, d.args[0].value))
    for p in files("bank-of-anthos/src", "*.java"):
        for verb, path in re.findall(r'@(Get|Post|Put|Delete|Patch)Mapping\((?:value\s*=\s*)?"([^"]+)"', p.read_text()):
            ends.add((verb, path))
    tables, refs = set(), set()
    for p in files("bank-of-anthos/src", "*.sql"):
        for name, body in re.findall(r"CREATE TABLE (?:IF NOT EXISTS )?(\w+) \((.*?)\n\);", p.read_text(), re.S):
            tables.add(name); refs |= {(name, t) for t in re.findall(r"REFERENCES (\w+)", body)}
    links = {"frontend": "ledgerwriter balancereader transactionhistory contacts userservice", "ledgerwriter": "balancereader ledger-db",
             "balancereader": "ledger-db", "transactionhistory": "ledger-db", "contacts": "accounts-db", "userservice": "accounts-db",
             "loadgenerator": "frontend"}
    return ends, tables, refs, {(a, b) for a, bs in links.items() for b in bs.split()}


def apollo():
    ends = set()
    for p in files("apollo", "*.java"):
        text = no_comments(p.read_text())
        kind = re.search(r"\b(class|interface) \w+", text)
        if not re.search(r"@(Rest)?Controller\b", text) or not kind:
            continue
        const = dict(re.findall(r'static final String (\w+)\s*=\s*"([^"]*)"\s*;', text))
        for name, expr in re.findall(r"static final String (\w+)\s*=\s*([^;]+);", text):
            const[name] = "".join(s if s else const.get(c, "") for s, c in re.findall(r'"([^"]*)"|(\w+)', expr))

        def paths(args):
            args = re.sub(r"\b(produces|consumes|params|headers|name|method)\s*=\s*(\{[^}]*\}|\"[^\"]*\"|[\w.]+)", "", args)
            found = []
            for part in re.split(",", re.sub(r"[{}](?=\s*[\",]|\s*$)|^\s*(?:value|path)?\s*=?\s*\{(?=\s*\")", "", args)) if '"' in args and '{"' in args else [args]:
                value = "".join(s if s or not c else const.get(c.split(".")[-1], "") for s, c in re.findall(r'"([^"]*)"|\b(?!value\b|path\b)([A-Za-z_][\w.]*)', part))
                if value or '""' in part:
                    found.append(value)
            return found or [""]
        head, body = text[:kind.start()], text[kind.start():]
        base = re.search(r"@RequestMapping\(((?:[^()\"]|\"[^\"]*\")*)\)", head)
        for verb, args in re.findall(r"@(Get|Post|Put|Delete|Patch)Mapping(?:\(((?:[^()\"]|\"[^\"]*\")*)\))?", body):
            for b in paths(base.group(1)) if base else [""]:
                for path in paths(args):
                    ends.add((verb, join(b, path)))
        for args in re.findall(r"@RequestMapping(?:\(((?:[^()\"]|\"[^\"]*\")*)\))?", body):
            for verb in re.findall(r"RequestMethod\.(\w+)", args) or ["GET"]:
                for path in paths(args):
                    ends.add((verb, join(paths(base.group(1))[0] if base else "", path)))
    tables = {t for p in (ROOT / "apollo/scripts/sql/src").glob("*.sql") for t in re.findall(r"CREATE TABLE `(\w+)`", p.read_text())}
    return ends, tables, set(), None


def dispatch():
    base = ROOT / "dispatch/src"
    trees = {str(p.relative_to(base).with_suffix("")).replace("/", ".").removesuffix(".__init__"): ast.parse(p.read_text())
             for p in files("dispatch/src/dispatch", "*.py") if "down_revision" not in p.read_text()}  # not the copies in migrations
    own, children, imports = {}, {}, {}
    for module, tree in trees.items():
        for n in ast.walk(tree):
            if isinstance(n, ast.ImportFrom) and n.module:
                for a in n.names:
                    imports[module, a.asname or a.name] = (n.module, a.name)
            if isinstance(n, ast.Assign) and isinstance(n.value, ast.Call) and getattr(n.value.func, "id", "") == "APIRouter":
                prefix = keyword(n.value, "prefix"); own[module, n.targets[0].id] = prefix.value if prefix else ""
        for n in ast.walk(tree):
            if isinstance(n, ast.Call) and getattr(n.func, "attr", "") == "include_router" and isinstance(n.args[0], ast.Name):
                child = imports.get((module, n.args[0].id), (module, n.args[0].id)); prefix = keyword(n, "prefix")
                children.setdefault((module, n.func.value.id), []).append((child, prefix.value if prefix else ""))
    places = {}

    def walk(router, path):
        here = join(path, own.get(router, "")); places.setdefault(router, set()).add(here)
        for child, prefix in children.get(router, []):
            walk(child, join(here, prefix))
    walk(("dispatch.api", "api_router"), "/api/v1")
    ends = set()
    for module, tree in trees.items():
        for f in ast.walk(tree):
            for d in getattr(f, "decorator_list", []):
                if isinstance(d, ast.Call) and getattr(d.func, "attr", "") in VERBS and isinstance(d.func.value, ast.Name) and d.args:
                    for place in places.get((module, d.func.value.id), ()):
                        ends.add((d.func.attr, join(place, d.args[0].value)))
    classes = {n.name: n for t in trees.values() for n in ast.walk(t) if isinstance(n, ast.ClassDef)
               and (any(getattr(b, "id", "") == "Base" for b in n.bases) or n.name.endswith("Mixin"))}

    def table_of(name):
        return next((strings(s.value)[0] for s in classes[name].body if isinstance(s, ast.Assign) and getattr(s.targets[0], "id", "") == "__tablename__"),
                    "_".join(x.lower() for x in re.split("(?=[A-Z])", name) if x))

    def keys(node):
        calls = [c for c in ast.walk(node) if isinstance(c, ast.Call) and getattr(c.func, "id", "") in ("ForeignKey", "ForeignKeyConstraint") and c.args]
        return {strings(c.args[0])[0].split(".")[-2] for c in calls if strings(c.args[0])} | {
            table_of(c.args[0].value.id) for c in calls if isinstance(c.args[0], ast.Attribute)}  # ForeignKey(User.id)
    tables, refs = set(), set()
    for name, node in classes.items():
        if name.endswith("Mixin"):
            continue
        table = table_of(name)
        tables.add(table); refs |= {(table, t) for t in keys(node)}
        todo = [b.id for b in node.bases if isinstance(b, ast.Name)]
        while todo:
            mixin = classes.get(todo.pop())
            if mixin and mixin.name.endswith("Mixin"):
                refs |= {(table, t) for t in keys(mixin)}; todo += [b.id for b in mixin.bases if isinstance(b, ast.Name)]
    for t in trees.values():
        for c in ast.walk(t):
            if isinstance(c, ast.Call) and getattr(c.func, "id", "") == "Table" and len(c.args) > 1 and isinstance(c.args[0], ast.Constant):
                tables.add(c.args[0].value); refs |= {(c.args[0].value, x) for x in keys(c)}
    return ends, tables, refs, None


def woodpecker():
    ends = set()
    for name in ("api.go", "router.go"):
        groups = {"e": ""}
        for line in (ROOT / "woodpecker/server/router" / name).read_text().splitlines():
            g = re.search(r'(\w+)\s*:?=\s*(\w+)\.Group\("([^"]*)"', line)
            if g and g[2] in groups:
                groups[g[1]] = join(groups[g[2]], g[3])
            e = re.search(r'\b(\w+)\.(GET|POST|PUT|PATCH|DELETE|HEAD)\((?:[\w.]+\s*\+\s*)?"([^"]*)"', line)
            if e and e[1] in groups and not line.strip().startswith("//"):
                ends.add((e[2], join(groups[e[1]], e[3])))
    model = "".join(p.read_text() for p in files("woodpecker/server/model", "*.go"))
    beans = re.findall(r"^\tnew\(model\.(\w+)\)", (ROOT / "woodpecker/server/store/datastore/migration/migration.go").read_text(), re.M)
    return ends, {re.search(rf"func \((?:\w+ )?\*?{b}\) TableName\(\) string \{{\s*return \"(\w+)\"", model)[1] for b in beans}, set(), None


def jellyfin():
    ends = set()
    for p in files("jellyfin/Jellyfin.Api", "*Controller.cs"):
        text = no_comments(re.sub(r"(?m)^\s*///.*$", "", p.read_text()))
        kind = re.search(r"class (\w+)Controller\b", text)
        route = re.search(r'\[Route\("([^"]*)"', text[:kind.start()])
        base = (route[1] if route else "[controller]").replace("[controller]", kind[1])
        for verb, path in re.findall(r'\[Http(\w+?)(?:\(\s*(?:"([^"]*)")?[^\]]*?\))?\]', text[kind.start():]):
            ends.add((verb, join(path) if path.startswith(("/", "~/")) else join(base, path)))
    snapshot = next((ROOT / "jellyfin").rglob("JellyfinDbModelSnapshot.cs")).read_text()
    blocks = re.split(r'modelBuilder\.Entity\("', snapshot)[1:]
    name = {b.split('"')[0]: re.search(r'ToTable\("(\w+)"', b)[1] for b in blocks if "ToTable(" in b}
    refs = {(name[b.split('"')[0]], name[t]) for b in blocks for t in re.findall(r'HasOne\("([\w.]+)"', b)}
    return ends, set(name.values()), refs, None


def monica():
    ends = set()
    for file, base in (("web", ""), ("auth", ""), ("administrator", ""), ("ai", ""), ("api", "api")):
        text = no_comments((ROOT / f"monica/routes/{file}.php").read_text())
        stack, depth, pos = [], 0, 0
        for m in re.finditer(r"Route::(\w+)\(|->prefix\('([^']*)'\)|function \(\)(?:: void)? \{|'(?:[^'\\]|\\.)*'|[{}]", text):
            token = m[0]
            if token.startswith("Route::") and m[1] in VERBS + ["match", "prefix"]:
                rest = text[m.end():]
                if m[1] == "prefix":
                    pending = re.match(r"'([^']*)'", rest)[1]; stack.append((depth, pending)); continue
                verbs, path = re.match(r"(?:\[([^\]]*)\],\s*)?'([^']*)'", rest).groups()
                for verb in re.findall(r"\w+", verbs) if verbs else [m[1]]:
                    ends.add((verb, join(base, *[p for _, p in stack], path)))
            elif token.endswith("{"):
                depth += 1
            elif token == "}":
                depth -= 1
                while stack and stack[-1][0] >= depth:
                    stack.pop()
    ends = {(v, p) for v, p in ends if v.upper() != "QUERY"}
    tables, refs = {}, set()
    models = {p.stem: (re.search(r"protected \$table = '(\w+)'", p.read_text()) or [0, None])[1] for p in files("monica/app/Models", "*.php")}

    def table_of(cls):
        if cls == "Client":
            return "oauth_clients"  # Laravel Passport
        s = snake(cls); options = [models.get(cls), s + "s", re.sub("y$", "ies", s), s + "es", s]
        return next((o for o in options if o and o in tables), s)
    todo = []
    for p in sorted((ROOT / "monica/database/migrations").glob("*.php")):
        text = no_comments(p.read_text()); up = text[text.index("function up"):].split("function down")[0]
        for m in re.finditer(r"Schema::(create|table|rename|drop\w*)\('(\w+)'(?:, '(\w+)')?", up):
            if m[1] == "create":
                tables[m[2]] = 1
            elif m[1].startswith("drop"):
                tables.pop(m[2], None)
            elif m[1] == "rename":
                tables.pop(m[2], None); tables[m[3]] = 1; todo.append(("rename", m[2], m[3])); continue
            if m[1] in ("create", "table"):
                body = up[m.end():]; cut = body.find("Schema::"); todo.append((m[2], body if cut < 0 else body[:cut], None))
    for table, body, new in todo:
        if table == "rename":
            refs = {(new if a == body else a, new if b == body else b) for a, b in refs}; continue
        for statement in body.split(";"):
            f = re.search(r"foreign(IdFor|Id)\((\w+)?(?:::class)?(?:'(\w+)')?", statement); c = re.search(r"constrained\((?:'(\w+)')?", statement)
            if f and c:
                refs.add((table, c[1] or (table_of(f[2]) if f[2] else f[3].removesuffix("_id") + "s")))
    return ends, set(tables), {(a, b) for a, b in refs if a in tables}, None


result, systems = {}, {bank: "bank-of-anthos"}
for read in (bank, apollo, dispatch, woodpecker, jellyfin, monica):
    ends, tables, refs, links = read()
    result[systems.get(read, read.__name__)] = {"endpoints": sorted({f"{v.upper()} {p}" for v, p in ends}), "tables": sorted(tables),
                             "relations": sorted(f"{a} -> {b}" for a, b in refs), **({"links": sorted(f"{a} -> {b}" for a, b in links)} if links else {})}
pathlib.Path(sys.argv[2]).write_text(json.dumps(result, indent=1))
