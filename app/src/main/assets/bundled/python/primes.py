# الأعداد الأولية حتى ٥٠
primes = []
for n in range(2, 51):
    ok = True
    for d in range(2, n):
        if n % d == 0:
            ok = False
            break
    if ok:
        primes.append(n)
print(primes)
print("عددها:", len(primes))
