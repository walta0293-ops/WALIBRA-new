# أدوات قوية: itertools و functools و heapq
import itertools
import functools
import heapq

print(list(itertools.combinations(["أ", "ب", "ج"], 2)))
print(list(itertools.accumulate([5, 10, 15, 20])))
print(functools.reduce(lambda a, b: a * b, [1, 2, 3, 4]))

@functools.lru_cache(maxsize=50)
def fib(n):
    return n if n < 2 else fib(n - 1) + fib(n - 2)

print("فيبوناتشي 15:", fib(15))
scores = [70, 95, 88, 100, 60]
print("أعلى 3 نتائج:", heapq.nlargest(3, scores))
