# كل عدد مجموع العددين قبله
a, b = 0, 1
for i in range(12):
    print(a)
    a, b = b, a + b
