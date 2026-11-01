#!/usr/bin/env python3
"""Generates a randomized battery of regular expressions (REPL '#===' format)
for the CPython cross-check of Boa's `re`. Deterministic: seeded, so
regeneration is reproducible.

Patterns are built from Python's syntax (classes, anchors, \\b, look-arounds,
groups, named groups, scoped flags, greedy, lazy and possessive repeats) and
run with findall, sub, split, finditer spans and lastindex over short subjects
that mix ASCII, accents, an emoji (outside the BMP), whitespace and newlines.

Left out: repeats whose body can match the empty string (`(?:(^))+`,
`(?:a*?){2}`). Java's engine handles such empty iterations differently from
CPython's, choosing another valid match or keeping a group an empty
iteration captured (a documented deviation, see CHANGELOG.md).

Usage: python3.12 gen_re_random.py > re_random_cases.txt
"""
import random
import re._parser as sre_parse

rng = random.Random(20261101)

ATOMS = ['a', 'b', 'c', 'ab', '.', r'\w', r'\W', r'\d', r'\s', r'\b', r'\B', '^', '$', r'\A', r'\Z',
         '[ab]', '[^a]', '[a-c]', r'[\w-]', 'x', ' ', '😀', 'é', r'\n']


def min_width(p):
    try:
        return sre_parse.parse(p).getwidth()[0]
    except Exception:
        return 0


def gen(d=0):
    r = rng.random()
    if d > 3 or r < 0.35:
        return rng.choice(ATOMS)
    if r < 0.5:
        return gen(d + 1) + gen(d + 1)
    if r < 0.6:
        return '(' + gen(d + 1) + ')'
    if r < 0.67:
        return '(?:' + gen(d + 1) + '|' + gen(d + 1) + ')'
    if r < 0.8:
        a = gen(d + 1)
        if min_width(a) == 0:
            a = 'a'
        return '(?:' + a + ')' + rng.choice(['*', '+', '?', '*?', '+?', '??', '{1,2}', '{2}', '*+'])
    if r < 0.86:
        return rng.choice(['(?=', '(?!']) + gen(d + 1) + ')'
    if r < 0.9:
        return rng.choice(['(?<=', '(?<!']) + rng.choice(['a', 'b', r'\w', '😀', '.', 'ab', r'\s']) + ')'
    if r < 0.94:
        return '(?P<g' + str(rng.randrange(100)) + '>' + gen(d + 1) + ')'
    return '(?i:' + gen(d + 1) + ')'


SUBJECT = 'abcABxé😀 \n_1'

print('#===')
print('import re')
print('def t(p, s, f=0):')
print('    try:')
print('        print(repr(p), repr(s), re.findall(p, s, f), re.sub(p, "<\\\\g<0>>", s, flags=f),'
      ' re.split(p, s, flags=f), [m.span() for m in re.finditer(p, s, f)],'
      ' [m.lastindex for m in re.finditer(p, s, f)])')
print('    except re.error as e:')
print('        print(repr(p), "error", e)')
print()
for _ in range(400):
    p = gen()
    s = ''.join(rng.choice(SUBJECT) for _ in range(rng.randrange(0, 9)))
    f = rng.choice(['0', 're.M', 're.S', 're.I', 're.A', 're.M|re.S'])
    print(f't({p!r}, {s!r}, {f})')
