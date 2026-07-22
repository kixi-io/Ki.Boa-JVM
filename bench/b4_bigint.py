x = 10 ** 100 + 7
total = 0
for i in range(20000):
    total += x * x % (x - 1)
print(total % 10 ** 9)
