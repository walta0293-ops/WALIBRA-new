# عدّ الكلمات
text = 'البث الصامت جميل والتعلم ممتع'
words = text.split()
print('عدد الكلمات', len(words))
for w in words:
    print(w, len(w))
