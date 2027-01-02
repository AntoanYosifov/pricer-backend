"""Calls the running app and checks each endpoint. Started by api-check.sh; needs the dev profile's invented prices.

A new endpoint gets a function here, marked with @check and the feature it proves.
"""
import json
import sys
import urllib.error
import urllib.request

BASE = sys.argv[1]
CHECKS = []


def check(feature):
    def register(function):
        CHECKS.append((feature, function))
        return function
    return register


def get(path):
    """The status and the parsed JSON body, or None for an empty body."""
    try:
        with urllib.request.urlopen(BASE + path, timeout=10) as response:
            status, body = response.status, response.read()
    except urllib.error.HTTPError as error:
        status, body = error.code, error.read()
    return status, json.loads(body) if body else None


def expect(condition, problem):
    if not condition:
        raise AssertionError(problem)


def page_of_products(query):
    status, page = get(f"/api/products?{query}")
    expect(status == 200, f"GET /api/products?{query} answered {status}")
    return page


def all_products():
    """Every product, read page by page."""
    first = page_of_products("size=20")
    products = list(first["products"])
    for number in range(1, first["totalPages"]):
        products += page_of_products(f"size=20&page={number}")["products"]
    expect(len(products) == first["totalProducts"], f"{len(products)} products read, totalProducts says {first['totalProducts']}")
    return products


@check("GET /api/products: all pages together hold every product once, in order, with all six badge types")
def list_of_products():
    products = all_products()
    slugs = [product["slug"] for product in products]
    expect(slugs, "the list is empty")
    expect(slugs == sorted(set(slugs)), "products are repeated or not ordered by slug")
    badges = {store["badge"]["type"] for product in products for store in product["stores"]}
    expected = {"LOWEST_SEEN", "GOOD_PRICE", "NORMAL", "HIGHER_THAN_USUAL", "STILL_LEARNING", "NO_CURRENT_PRICE"}
    expect(badges == expected, f"badge types missing {expected - badges}, unknown {badges - expected}")


@check("GET /api/products: a page past the end is empty, an impossible page or size answers 400 with the reason")
def edges_of_the_list():
    beyond = page_of_products("page=9999")
    expect(beyond["products"] == [] and beyond["totalProducts"] > 0, "the page past the end is not empty, or lost its total")
    for query in ("size=0", "size=101", "page=-1"):
        status, problem = get(f"/api/products?{query}")
        expect(status == 400, f"{query} answered {status}")
        expect(query.split("=")[0] in problem["detail"], f"{query}: the detail doesn't name the parameter")


@check("GET /api/products: search, category and both together keep exactly the matching products")
def filters_of_the_list():
    products = all_products()
    word, category = "milch", products[0]["category"]
    slug = products[0]["slug"]

    def matches(product, text):
        return any(text in product[field].lower() for field in ("slug", "name", "category"))

    expect(any(matches(p, word) and p["category"] != word for p in products), f"every {word} match is in {word}, choose another word")
    for query, expected in (
        (f"search={word.upper()}", [p for p in products if matches(p, word)]),
        ("search=k%C3%A4se", [p for p in products if matches(p, "käse") or matches(p, "kaese")]),
        (f"category={category}", [p for p in products if p["category"] == category]),
        # The search decides the first of these, the category the second: Milchschokolade is not in milch.
        (f"search={slug}&category={category}", [p for p in products if matches(p, slug) and p["category"] == category]),
        (f"search={word}&category={word}", [p for p in products if matches(p, word) and p["category"] == word]),
    ):
        expect(expected, f"{query}: nothing to find, choose another value")
        found = page_of_products(f"size=100&{query}")
        expect(found["products"] == expected, f"{query}: found {[p['slug'] for p in found['products']]}")
        expect(found["totalProducts"] == len(expected), f"{query}: totalProducts is {found['totalProducts']}")


@check("GET /api/products/{slug}: the list entry plus its price history, oldest first")
def details_of_every_product():
    for product in all_products():
        slug = product["slug"]
        status, details = get(f"/api/products/{slug}")
        expect(status == 200, f"{slug} answered {status}")
        histories = [store.pop("history", None) for store in details["stores"]]
        expect(details == product, f"{slug}: the details differ from the list entry")
        for store, history in zip(details["stores"], histories):
            expect(history, f"{slug}: no history")
            days = [day["observedOn"] for day in history]
            expect(days == sorted(set(days)), f"{slug}: days are repeated or not oldest first")
            newest = (history[-1]["observedOn"], history[-1]["price"])
            expect(newest == (store["observedOn"], store["price"]), f"{slug}: the history doesn't end with the shown price")


@check("GET /api/products: every available product has a price per kg, l or piece, except one sold by weight")
def unit_prices():
    missing = [product["slug"] for product in all_products() for store in product["stores"]
               if store["price"] is not None and not store["unitPrice"]]
    expect(missing == ["bananen"], f"no unit price: {missing}")


@check("GET /api/products/{slug}: an unknown product answers 404")
def unknown_product():
    status, _ = get("/api/products/no-such-product")
    expect(status == 404, f"answered {status}")


@check("GET /api/products/{slug}/national-trend: months oldest first with the right yearly change, or an empty trend")
def national_trend_of_every_product():
    with_trend = without_trend = 0
    for product in all_products():
        slug = product["slug"]
        status, trend = get(f"/api/products/{slug}/national-trend")
        expect(status == 200, f"{slug} answered {status}")
        expect("Statistik Austria" in trend["source"]["text"], f"{slug}: the attribution is missing")
        months = trend["months"]
        if not months:
            without_trend += 1
            expect(trend["group"] is trend["latestMonth"] is trend["percentVsYearAgo"] is None, f"{slug}: an empty trend has values")
            continue
        with_trend += 1
        names = [month["month"] for month in months]
        expect(names == sorted(set(names)) and len(names) == 61, f"{slug}: {len(names)} months, or repeated, or not oldest first")
        expect(trend["latestMonth"] == names[-1] and trend["group"]["name"], f"{slug}: wrong newest month or no group name")
        change = (months[-1]["index"] / months[-13]["index"] - 1) * 100
        expect(abs(trend["percentVsYearAgo"] - change) <= 0.0501, f"{slug}: {trend['percentVsYearAgo']} %, expected {change}")
    expect(with_trend and without_trend, "the invented data must show both a trend and a missing one")


@check("GET /api/products/{slug}/national-trend: an unknown product answers 404")
def national_trend_of_an_unknown_product():
    status, _ = get("/api/products/no-such-product/national-trend")
    expect(status == 404, f"answered {status}")


failed = 0
for feature, function in CHECKS:
    try:
        function()
        print(f"OK    {feature}")
    except Exception as problem:  # one broken endpoint must not hide the others
        failed += 1
        print(f"FAIL  {feature}\n      {type(problem).__name__}: {problem}")
print(f"{len(CHECKS) - failed} of {len(CHECKS)} checks passed")
sys.exit(1 if failed else 0)
