# فصل الأعداد الزوجية والفردية
nums = list(range(1, 21))
even = [n for n in nums if n % 2 == 0]
odd = [n for n in nums if n % 2 == 1]
print("زوجية:", even)
print("فردية:", odd)
print("مجموع الزوجية:", sum(even))
