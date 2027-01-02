"""Collects known answers from the source of the second set of systems, without using doc-architect: collect.py <systems> <output.json>

A route that accepts every method counts as GET. Left out: routes that a library adds (also the API documentation of Plane), routes that Maybe only has in
tests, and websockets; tables that a framework makes without the code naming them. Tolgee's controllers for development count.
"""
import ast, json, pathlib, re, sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(sys.argv[1])
VERBS = ("get", "post", "put", "patch", "delete")
STRING = r"""(?:"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|`[^`]*`)"""


def files(folder, pattern):
    return [p for p in sorted((ROOT / folder).rglob(pattern)) if p.is_file() and not re.search(r"/(tests?|node_modules)/", str(p.relative_to(ROOT)))]


def join(*parts):
    return "/" + "/".join(p.strip("/") for p in parts if p and p.strip("/"))


def no_comments(text):
    return re.sub(rf"({STRING})|/\*.*?\*/|//[^\n]*", lambda m: m[1] or "", text, flags=re.S)


def annotations(text, names, sign="@"):
    """Finds annotations with everything between their parentheses."""
    for m in re.finditer(re.escape(sign) + rf"({names})\b(?!:)", text):
        end = m.end()
        if text[end:end + 1] == "(":
            depth = 0
            for token in re.finditer(rf"{STRING}|[()]", text[end:]):
                depth += {"(": 1, ")": -1}.get(token[0], 0)
                if depth == 0:
                    yield m.start(), m[1], text[end + 1:end + token.start()]
                    break
        else:
            yield m.start(), m[1], ""


def texts(source):
    return [s[1:-1] for s in re.findall(STRING, source)]


def robot_shop():
    ends = set()
    for p in files("robot-shop", "server.js"):
        ends |= set(re.findall(r"app\.(get|post|put|delete)\('([^']+)'", no_comments(p.read_text())))
    for path, verb in re.findall(r"@app\.route\('([^']+)', methods=\['(\w+)'\]", (ROOT / "robot-shop/payment/payment.py").read_text()):
        ends.add((verb, path))
    for p in files("robot-shop/shipping", "*.java"):
        ends |= set(re.findall(r'@(Get|Post)Mapping\((?:path = )?"([^"]+)"', p.read_text()))
    ends |= {("PUT", "/api/rate/{sku}/{score}"), ("GET", "/api/fetch/{sku}"), ("GET", "/_health")}  # annotations in the two PHP controllers
    links = {"web": "catalogue user cart shipping payment ratings", "catalogue": "mongodb", "user": "mongodb redis", "cart": "redis catalogue",
             "shipping": "mysql cart", "ratings": "mysql catalogue", "payment": "rabbitmq user cart", "dispatch": "rabbitmq", "load": "web"}
    return ends, {"cities", "codes", "ratings", "products", "users", "orders"}, set(), {(a, b) for a, bs in links.items() for b in bs.split()}


def ghostfolio():
    ends = set()
    for p in files("ghostfolio/apps/api/src", "*.controller.ts"):
        text = no_comments(p.read_text()).replace("${MCP_ENDPOINT}", "/mcp")
        found = list(annotations(text, "Controller|Version|Get|Post|Put|Patch|Delete"))
        bases = next((texts(args) or [""] for _, name, args in found if name == "Controller"), None)
        for at, name, args in found:
            if name in ("Controller", "Version"):
                continue
            # The decorators of one method stand together, up to its name
            start, end = text.rfind("\n\n", 0, at), re.compile(r"\n  (?:public|private|async)\b").search(text, at).start()
            version = next((a for i, n, a in found if n == "Version" and start < i < end), "'1'")
            number = "" if "NEUTRAL" in version else "v" + texts(version)[0]
            for base in bases:
                for path in texts(args) or [""]:
                    ends.add((name, join("" if base in (".well-known", "sitemap.xml") else "api", number, base, path)))
    models = re.findall(r"^model (\w+) \{(.*?)^\}", (ROOT / "ghostfolio/prisma/schema.prisma").read_text(), re.S | re.M)
    refs = {(name, target) for name, body in models for target in re.findall(r"^\s+\w+\s+(\w+)\??\s+@relation\([^)]*fields:", body, re.M)}
    table = {name: (re.search(r'@@map\("(\w+)"\)', body) or [0, name])[1] for name, body in models}
    return ends, set(table.values()), {(table[a], table[b]) for a, b in refs}, None


def plane():
    base = ROOT / "plane/apps/api"
    trees = {str(p.relative_to(base).with_suffix("")).replace("/", ".").removesuffix(".__init__"): ast.parse(p.read_text())
             for p in files("plane/apps/api/plane", "*.py") if "/migrations/" not in str(p)}

    def classes(package):
        return [(m, n) for m, t in trees.items() if m == package or m.startswith(package + ".") for n in t.body if isinstance(n, ast.ClassDef)]

    def imports(module):
        return {a.asname or a.name: (("." * n.level) + (n.module or ""), a.name) for n in trees[module].body if isinstance(n, ast.ImportFrom) for a in n.names}

    def methods(module, name):
        package = imports(module)[name][0]
        if package.startswith("."):
            package = ".".join(module.split(".")[:-len(re.match(r"\.+", package)[0])] + [package.strip(".")])
        nodes = [n for _, n in classes(package) if n.name == name]
        if not nodes:
            return methods(package, name)  # only imported there
        [node] = nodes
        found = {f.name for f in node.body if isinstance(f, ast.FunctionDef)}
        for parent in node.bases:
            if isinstance(parent, ast.Name) and not parent.id.startswith("Base"):
                found |= {f.name for _, n in classes("plane") if n.name == parent.id for f in n.body if isinstance(f, ast.FunctionDef)}
        return found
    ends = set()

    def text(node):
        return node.value if isinstance(node, ast.Constant) else ""

    def read(module, prefix):
        routers = {}
        for n in ast.walk(trees[module]):
            if isinstance(n, ast.Call) and getattr(n.func, "attr", "") == "register":
                routers[text(n.args[0])] = methods(module, n.args[1].id)
        for name, (source, what) in imports(module).items():
            if what == "urlpatterns":
                read(module + source if source.startswith(".") else source, prefix)
        lists = [n.value for n in trees[module].body if isinstance(n, ast.Assign) and isinstance(n.value, ast.List)]
        for call in [c for l in lists for c in l.elts if isinstance(c, ast.Call)]:
            path, view = join(prefix, text(call.args[0])), call.args[1]
            if isinstance(view, ast.Name):
                ends.add(("GET", path))
            elif getattr(view.func, "id", "") == "include":
                if isinstance(view.args[0], ast.Constant):
                    read(view.args[0].value, path)
                else:
                    for name, has in routers.items():
                        for verb, action, one in (("get", "list", 0), ("post", "create", 0), ("get", "retrieve", 1), ("patch", "partial_update", 1),
                                                  ("delete", "destroy", 1), ("put", "update", 1)):
                            ends.add((verb, join(path, name, "{pk}" if one else "")))  # ModelViewSet has all six
            elif view.args:
                ends.update((text(k), path) for k in view.args[0].keys)
            else:
                only = next(({text(e) for e in k.value.elts} for k in view.keywords if k.arg == "http_method_names"), set(VERBS))
                verbs = methods(module, view.func.value.id) & set(VERBS) & only
                assert verbs, (module, path)
                ends.update((v, path) for v in verbs)
    read("plane.urls", "")
    ends |= {("GET", "/live/health"), ("POST", "/live/convert-document"), ("POST", "/live/pdf-export")}  # three controllers in apps/live

    models = {n.name.lower(): n for p in ("plane.db.mixins", "plane.db.models", "plane.license.models") for _, n in classes(p)}
    option = lambda node, name: next((text(s.value) for m in node.body if isinstance(m, ast.ClassDef) and m.name == "Meta" for s in m.body
                                      if isinstance(s, ast.Assign) and s.targets[0].id == name), None)
    table, refs = {k: option(n, "db_table") for k, n in models.items() if option(n, "db_table")}, set()

    def keys(node, me):
        for s in node.body:
            if isinstance(s, ast.Assign) and isinstance(s.value, ast.Call) and getattr(s.value.func, "attr", "") in ("ForeignKey", "OneToOneField"):
                to = s.value.args[0] if s.value.args else next(k.value for k in s.value.keywords if k.arg == "to")
                name = text(to) if isinstance(to, ast.Constant) else getattr(to, "id", "user")  # settings.AUTH_USER_MODEL
                yield me if name == "self" else table[name.split(".")[-1].lower()]
        for parent in node.bases:
            if isinstance(parent, ast.Name) and parent.id.lower() in models and not option(models[parent.id.lower()], "db_table"):
                yield from keys(models[parent.id.lower()], me)
    for k, t in table.items():
        refs |= {(t, to) for to in keys(models[k], t)}
    return ends, set(table.values()), refs, None


def maybe():
    ends, stack = set(), []
    words = lambda line, key: (re.findall(r"\w+", m[1].removeprefix("%i")) if (m := re.search(rf"{key}: (%i\[[^\]]*\]|\[[^\]]*\]|:\w+)", line)) else None)
    text = (ROOT / "maybe/config/routes.rb").read_text()
    singular = lambda w: re.sub("ies$", "y", w) if w.endswith("ies") else w.removesuffix("s")
    for line in (l.strip() for l in text[text.index("draw do") + 7:].splitlines()):
        here, kind = (stack[-1] if stack else ("", "scope"))[:2]
        block = None
        if not line or line.startswith("#"):
            continue
        if line == "end":
            if stack:
                stack.pop()
            continue
        if kind == "skip":
            if re.search(r"\bdo\b|^if ", line):
                stack.append(("", "skip"))
            continue
        # Where nested routes, members and collections of the resource around this line start
        inside = join(here, "{id}") if kind in ("resources", "member") else here
        if m := re.match(r"(resources?) :(\w+)", line):
            many, path = m[1] == "resources", join(inside, m[2])
            actions = set(words(line, "only") or ["index", "show", "new", "create", "edit", "update", "destroy"]) - set(words(line, "except") or [])
            one = join(path, "{id}") if many else path
            for action, verbs, at in (("index", "get", path if many else None), ("show", "get", one), ("new", "get", join(path, "new")), ("create", "post", path),
                                      ("edit", "get", join(one, "edit")), ("update", "patch put", one), ("destroy", "delete", one)):
                if action in actions and at:
                    ends |= {(v, at) for v in verbs.split()}
            block = (path, m[1])
        elif m := re.match(r"namespace :(\w+)", line):
            block = (join(inside, m[1]), "scope")
        elif line.startswith(("member do", "collection do")):
            block = (here, line.split()[0])
        elif m := re.match(r"(get|post|put|patch|delete) (?::|\")([^\"\s,]+)", line):
            at = here if "on: :collection" in line or kind == "collection" else inside
            ends.add((m[1], join(at, re.sub(r":\w+", "{id}", m[2]))))
        elif line.startswith("root "):
            ends.add(("get", "/"))
        elif re.search(r"\bdo\b|^if ", line):
            block = ("", "skip")
        if block and re.search(r"\bdo\b|^if ", line):
            stack.append(block)
    schema = (ROOT / "maybe/db/schema.rb").read_text()
    return ends, set(re.findall(r'create_table "(\w+)"', schema)), set(re.findall(r'add_foreign_key "(\w+)", "(\w+)"', schema)), None


def tolgee():
    sources = {p: no_comments(p.read_text()) for p in files("tolgee", "*.kt") if re.search(r"/src/main\w*/", str(p)) and "Mapping" in p.read_text()
               or p.parent.name == "e2eData"}

    def paths(args):
        args = re.sub(r"\b(produces|consumes|params|headers|name)\s*=\s*(\[[^\]]*\]|[^,]+)", "", args)
        return texts(args) or [""]

    constants = {}  # in the order they are written, so a later one can use an earlier one
    for name in ("FileStoragePath", "McpConstants", "OAuth2Constants"):
        for const, value in re.findall(r'const val (\w+) =\s*([^\n]+)', files("tolgee", name + ".kt")[0].read_text()):
            constants[const] = "".join(t[1:-1] if t[0] == '"' else constants.get(t.split(".")[-1], "") for t in re.findall(r'"[^"]*"|[\w.]+', value))

    def mapped(text):
        text = re.sub(r"\$\{FileStoragePath\.(\w+)\}", lambda m: constants[m[1]], text)
        text = re.sub(r"\bOAuth2Constants\.(\w+_PATH)\b", lambda m: f'"{constants[m[1]]}"', text)
        return [(name.removesuffix("Mapping"), path) for _, name, args in annotations(text, "(?:Get|Post|Put|Patch|Delete)Mapping") for path in paths(args)]
    shared = mapped(next(t for p, t in sources.items() if p.name == "AbstractE2eDataController.kt"))
    ends = set()
    for p, text in sources.items():
        kind = re.search(r"^(?:abstract |open |internal )*class \w+", text, re.M)
        if not kind or not re.search(r"@(RestController|InternalController|Controller)\b", text[:kind.start()]):
            continue
        bases = next((paths(args) for _, _, args in annotations(text[:kind.start()], "RequestMapping|InternalController")), [""])
        for verb, path in mapped(text[kind.start():]) + (shared if re.search(r"\bAbstractE2eDataController\(\)", text) else []):
            ends |= {(verb, join(b, path)) for b in bases}
    tables, keys = set(), {}
    for p in ("backend/data/src/main/resources/db/changelog/schema.xml", "ee/backend/app/src/main/resources/db/changelog/ee-schema.xml"):
        for change in ET.parse(ROOT / "tolgee" / p).getroot().iterfind(".//{*}changeSet"):
            for e in (e for top in change if not top.tag.endswith(("rollback", "preConditions")) for e in top.iter()):
                tag, get = e.tag.split("}")[-1], lambda name: (e.get(name) or "").split(".")[-1]
                if tag == "createTable":
                    tables.add(get("tableName"))
                elif tag == "dropTable":
                    tables.discard(get("tableName")); keys = {k: v for k, v in keys.items() if get("tableName") not in v}
                elif tag == "renameTable":
                    old, new = get("oldTableName"), get("newTableName")
                    tables = {new if t == old else t for t in tables}; keys = {(new if k[0] == old else k[0], k[1]): tuple(new if t == old else t for t in v) for k, v in keys.items()}
                elif tag == "addForeignKeyConstraint":
                    keys[get("baseTableName"), get("constraintName")] = (get("baseTableName"), get("referencedTableName"))
                elif tag == "dropForeignKeyConstraint":
                    keys.pop((get("baseTableName"), get("constraintName")), None)
            for table in (e for top in change if not top.tag.endswith("rollback") for e in top.iter() if e.tag.endswith("}createTable")):
                for c in table.iterfind(".//{*}constraints"):
                    if c.get("references"):
                        keys[table.get("tableName"), c.get("foreignKeyName")] = (table.get("tableName"), c.get("references").split("(")[0])
    return ends, tables, {v for v in keys.values() if v[0] in tables}, None


def kimai():
    ends = set()
    for folder, prefix in (("src/Controller", "{_locale}"), ("src/Controller/Auth", "auth"), ("src/API", "api")):
        for p in files("kimai/" + folder, "*.php"):
            if p.parent.name == "Auth" and prefix != "auth":
                continue  # the routes with the same names under /auth replace them
            text = no_comments(p.read_text())
            kind = re.search(r"^(?:final |abstract )*class \w+", text, re.M)
            place = lambda args: (m[1] if (m := re.search(r"(?:path: |^)'([^']*)'", args)) else "")
            routes = list(annotations(text, "Route", "#["))
            base = next((place(args) for at, _, args in routes if at < kind.start()), "")
            for at, _, args in routes:
                if at > kind.start():
                    verbs = re.search(r"methods: \[([^\]]*)\]", args)
                    ends |= {(v, join(prefix, base, place(args))) for v in (texts(verbs[1]) if verbs else ["GET"])}
    ends |= {("GET", path) for path in re.findall(r"^    path: (\S+)", (ROOT / "kimai/config/routes.yaml").read_text(), re.M)}
    sources = {p.stem: no_comments(p.read_text()) for p in files("kimai/src/Entity", "*.php")}
    table = {name: m[1] for name, t in sources.items() if (m := re.search(r"#\[ORM\\Table\(name: '(\w+)'", t))}
    tables, refs = set(table.values()), set()
    for name, t in table.items():
        text = sources[name] + "".join(sources.get(use, "") for use in re.findall(r"^    use (\w+);", sources[name], re.M))
        refs |= {(t, table[to]) for to in re.findall(r"#\[ORM\\(?:ManyToOne|OneToOne)\(targetEntity: (\w+)::class(?![^\]]*mappedBy)", text)}
        for field in re.split(r"\n(?=    (?:private|protected|public) )", text):  # the attributes in front of each property
            to, link = re.search(r"ORM\\ManyToMany\(targetEntity: (\w+)::class", field), re.search(r"#\[ORM\\JoinTable\(name: '(\w+)'", field)
            if to and link:
                tables.add(link[1]); refs |= {(link[1], t), (link[1], table[to[1]])}
    return ends, tables, refs, None


result = {}
for read in (robot_shop, ghostfolio, plane, maybe, tolgee, kimai):
    ends, tables, refs, links = read()
    result[read.__name__.replace("_", "-")] = {"endpoints": sorted({f"{v.upper()} {p}" for v, p in ends}), "tables": sorted(tables),
        "relations": sorted(f"{a} -> {b}" for a, b in refs), **({"links": sorted(f"{a} -> {b}" for a, b in links)} if links else {})}
pathlib.Path(sys.argv[2]).write_text(json.dumps(result, indent=1) + "\n")
