#!/usr/bin/env python3
"""Regenerates flow_random_cases.txt (seeded). Pair with oracle.py to refresh
the expected file:  python3 gen_flow_cases.py && python3 -W ignore oracle.py \
../src/test/resources/crosscheck/flow_random_cases.txt > .../flow_random_expected.txt"""
import random
rng = random.Random(20260702)

cases = []

def gen_loop_case():
    kind = rng.choice(['for_range', 'for_list', 'for_str', 'while'])
    body = []
    acc_init = rng.randint(-5, 5)
    lines = [f"acc = {acc_init}"]
    guard_break = rng.random() < 0.45
    guard_cont = rng.random() < 0.45
    has_else = rng.random() < 0.4
    if kind == 'for_range':
        a, b = rng.randint(-6, 6), rng.randint(-6, 12)
        step = rng.choice([1, 1, 2, 3, -1, -2])
        hdr = f"for i in range({a}, {b}, {step}):" if step != 1 else (f"for i in range({a}, {b}):" if rng.random() < 0.7 else f"for i in range({max(0,b)}):")
    elif kind == 'for_list':
        items = [rng.randint(-9, 9) for _ in range(rng.randint(0, 6))]
        hdr = f"for i in {items}:"
    elif kind == 'for_str':
        s = ''.join(rng.choice('abcde') for _ in range(rng.randint(0, 6)))
        lines.append("acc = ''")
        hdr = f"for i in '{s}':"
    else:
        n = rng.randint(0, 8)
        lines.append(f"i = {n}")
        hdr = "while i > 0:"
    lines.append(hdr)
    if kind == 'while':
        body.append("    i -= 1")
    if guard_cont:
        if kind == 'for_str':
            body.append(f"    if i == '{rng.choice('abcde')}':")
        else:
            body.append(f"    if i % {rng.randint(2,4)} == {rng.randint(0,1)}:" if kind != 'while' else f"    if i == {rng.randint(1,5)}:")
        body.append("        continue")
    if kind == 'for_str':
        body.append("    acc = acc + i")
    else:
        body.append(f"    acc += i" if rng.random() < 0.7 else f"    acc = acc * 2 + i")
    if guard_break:
        if kind == 'for_str':
            body.append(f"    if i == '{rng.choice('abcde')}':")
        else:
            body.append(f"    if acc > {rng.randint(5, 40)}:" )
        body.append("        break")
    lines.extend(body)
    if has_else:
        lines.append("else:")
        lines.append(f"    acc = acc, 'done'")
    lines.append("")
    lines.append("acc")
    return "\n".join(lines)

def gen_if_case():
    v = rng.randint(-10, 10)
    lines = [f"x = {v}", "if x > 5:", "    'high'"]
    n_elif = rng.randint(0, 3)
    thresholds = sorted(rng.sample(range(-9, 5), n_elif), reverse=True)
    for t in thresholds:
        lines.append(f"elif x > {t}:")
        lines.append(f"    'gt{t}'")
    if rng.random() < 0.8:
        lines.append("else:")
        lines.append("    'low'")
    return "\n".join(lines)

def gen_range_expr_case():
    exprs = []
    for _ in range(rng.randint(3, 6)):
        a, b = rng.randint(-8, 8), rng.randint(-8, 16)
        step = rng.choice([1, 2, 3, -1, -2, 5])
        r = f"range({a}, {b}, {step})" if step != 1 else f"range({a}, {b})"
        e = rng.choice([
            f"list({r})", f"len({r})", f"{r}", f"{rng.randint(-8, 16)} in {r}",
            f"{r} == range({rng.randint(-8,8)}, {rng.randint(-8,16)})",
            f"list({r}[::{rng.choice([2, -1, -2, 3])}])",
            f"sum({r})", f"tuple({r})",
        ])
        exprs.append(e)
    return "\n".join(exprs)

def gen_nested_case():
    lines = ["out = []"]
    a, b = rng.randint(1, 4), rng.randint(1, 4)
    lines.append(f"for i in range({a}):")
    lines.append(f"    for j in range({b}):")
    inner = rng.choice([
        ["        if j == i:", "            continue", "        out += [(i, j)]"],
        ["        if i + j == 3:", "            break", "        out += [i * 10 + j]"],
        ["        out += [i * j]"],
    ])
    lines.extend(inner)
    lines.append("")
    lines.append("out")
    lines.append("len(out)")
    return "\n".join(lines)

gens = [gen_loop_case] * 5 + [gen_if_case] * 2 + [gen_range_expr_case] * 3 + [gen_nested_case] * 2
for _ in range(120):
    cases.append(rng.choice(gens)())

import os
out = os.path.join(os.path.dirname(__file__) or '.', '..', 'src', 'test', 'resources', 'crosscheck', 'flow_random_cases.txt')
with open(out, 'w') as f:
    f.write("\n#===\n".join(cases) + "\n")
print(f"{len(cases)} cases written to {out}")
