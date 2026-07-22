count = 0
for i in range(300000):
    s = 'abcdef'[i % 5:]
    if 'cd' in s:
        count += 1
print(count)
