#!/usr/bin/env python3
"""Generates a randomized HOF-builtins battery (REPL '#===' format) for the
CPython cross-check. Deterministic: seeded, so regeneration is reproducible.

Restricted to the feature intersection Boa implements today: no attribute
access, no comprehensions, no f-strings, no iterator reprs (addresses), and
no bare StopIteration (whose empty message renders differently here).

Usage: python3 gen_hof_random.py > hof_random_cases.txt
"""
import random

rng = random.Random(20260708)


def small_list(lo=-9, hi=15, n=None):
    n = rng.randrange(0, 7) if n is None else n
    return "[" + ", ".join(str(rng.randrange(lo, hi)) for _ in range(n)) + "]"


def nonempty_list():
    return small_list(n=rng.randrange(1, 7))


def word_list():
    words = rng.sample(
        ["'fig'", "'kiwi'", "'plum'", "'apple'", "'mango'", "'cherry'", "'banana'", "'a'", "'bb'"],
        rng.randrange(2, 5),
    )
    return "[" + ", ".join(words) + "]"


def unary_lambda():
    k = rng.randrange(2, 6)
    body = rng.choice([
        f"x * {k}", f"x + {k}", f"x - {k}", f"x % {k}", "x * x", "-x",
        f"x if x > {k} else {k}", f"x * x - {k}",
    ])
    return f"lambda x: {body}"


def predicate():
    k = rng.randrange(1, 5)
    return rng.choice([
        f"lambda x: x % {k + 1} == 0", f"lambda x: x > {k}", f"lambda x: x < {k}",
        "None",
    ])


def source():
    kind = rng.randrange(4)
    if kind == 0:
        return small_list()
    if kind == 1:
        lo = rng.randrange(-3, 4)
        return f"range({lo}, {lo + rng.randrange(0, 8)})"
    if kind == 2:
        return f"map({unary_lambda()}, {small_list()})"
    return f"filter({predicate()}, {small_list()})"


def sorted_case():
    lines = []
    if rng.random() < 0.5:
        kw = rng.choice(["", ", reverse=True", f", key={unary_lambda()}",
                         f", key={unary_lambda()}, reverse=True", ", key=abs"])
        lines.append(f"print(sorted({source()}{kw}))")
    else:
        kw = rng.choice(["", ", key=len", ", key=len, reverse=True", ", reverse=True"])
        lines.append(f"print(sorted({word_list()}{kw}))")
    return "\n".join(lines)


def map_filter_case():
    lines = [f"f = {unary_lambda()}"]
    lines.append(f"print(list(map(f, {source()})))")
    lines.append(f"print(list(filter({predicate()}, map(f, {nonempty_list()}))))")
    return "\n".join(lines)


def zip_case():
    a, b = nonempty_list(), nonempty_list()
    lines = [f"print(list(zip({a}, {b})))"]
    lines.append(f"print(dict(zip('abcdef', {nonempty_list()})))")
    n = rng.randrange(1, 6)
    lines.append(f"print(list(zip(range({n}), {small_list(n=n)}, strict=True)))")
    return "\n".join(lines)


def enumerate_case():
    start = rng.randrange(-5, 10)
    lines = [f"print(list(enumerate({source()}, {start})))"]
    lines.append(f"print(list(enumerate('xyz', start={rng.randrange(0, 5)})))")
    return "\n".join(lines)


def reversed_case():
    lo = rng.randrange(-2, 3)
    step = rng.choice([1, 2, 3, -1, -2])
    hi = lo + rng.randrange(0, 9) * (1 if step > 0 else -1)
    return "\n".join([
        f"print(list(reversed({nonempty_list()})))",
        f"print(list(reversed(range({lo}, {hi}, {step}))))",
        f"print(list(reversed('{''.join(rng.choices('abcdef', k=rng.randrange(1, 6)))}')))",
    ])


def reduce_case():
    lines = [f"xs = {nonempty_list()}"]
    lines.append("print(min(xs), max(xs), sum(xs))")
    lines.append(f"print(max(xs, key={unary_lambda()}))")
    lines.append(f"print(sum(map({unary_lambda()}, xs), {rng.randrange(-5, 20)}))")
    lines.append(f"print(any(map({predicate() if rng.random() < 0.7 else unary_lambda()}, xs)), all(xs))")
    return "\n".join(lines)


def iter_next_case():
    xs = nonempty_list()
    d = rng.randrange(90, 99)
    return "\n".join([
        f"it = iter({xs})",
        "print(next(it))",
        f"print(next(it, {d}))",
        "print(list(it))",
        f"print(next(it, {d}))",
    ])


def hof_def_case():
    k = rng.randrange(2, 5)
    return "\n".join([
        "def apply_all(fn, xs):",
        "    out = []",
        "    for x in xs:",
        "        out = out + [fn(x)]",
        "    return out",
        "",
        f"print(apply_all({unary_lambda()}, range({rng.randrange(1, 6)})))",
        f"print(sorted(apply_all(lambda v: v % {k}, {nonempty_list()})))",
    ])


def kwargs_misc_case():
    kind = rng.randrange(4)
    if kind == 0:
        vals = ", ".join(str(rng.randrange(0, 99)) for _ in range(rng.randrange(1, 4)))
        sep = rng.choice(["'-'", "''", "' | '", "': '"])
        end = rng.choice(["'!'", "''", "' '"])
        return f"print({vals}, sep={sep}, end={end})\nprint('tail')"
    if kind == 1:
        return "\n".join([
            f"print(round({rng.randrange(1, 999)}{rng.randrange(0, 10)}.{rng.randrange(10, 99)}, ndigits=1))",
            f"print(round(number={rng.randrange(-99, 99)}))",
        ])
    if kind == 2:
        n = rng.randrange(0, 256)
        return "\n".join([
            f"print(int('{n:x}', 16))",
            f"print(int('{n:b}', base=2))",
            f"print(int('{n:o}', 0) if False else int('0o{n:o}', 0))",
            f"print(int('{n}', 0))",
        ])
    ks = rng.sample("abcdef", rng.randrange(1, 4))
    kw = ", ".join(f"{k}={rng.randrange(0, 9)}" for k in ks)
    return "\n".join([
        f"print(dict({kw}))",
        f"print(dict({{'z': 0}}, {kw}))",
    ])


def error_case():
    return rng.choice([
        "sorted()",
        f"sorted({nonempty_list()}, {small_list()})",
        f"sorted({nonempty_list()}, foo=1)",
        "max([])",
        "min([], [])" if False else "min(())",
        "max(1, 2, default=9)",
        f"sum({nonempty_list()}, 'x')",
        "any()",
        "map(len)",
        "filter(None)",
        "zip(7)",
        f"list(zip({small_list(n=rng.randrange(2, 5))}, {small_list(n=1)}, strict=True))",
        "enumerate()",
        "enumerate('ab', 'q')",
        "reversed({1, 2})",
        "reversed(9)",
        "iter(3)",
        "next([])",
        f"print(1, sep={rng.randrange(2, 9)})",
        "int('kk', 8)",
        "int(7, 16)",
        "dict([5])",
    ])


KINDS = [sorted_case, map_filter_case, zip_case, enumerate_case, reversed_case,
         reduce_case, iter_next_case, hof_def_case, kwargs_misc_case, error_case]


def main():
    out = []
    for i in range(130):
        out.append("#===")
        out.append(KINDS[i % len(KINDS)]())
    print("\n".join(out))


if __name__ == "__main__":
    main()