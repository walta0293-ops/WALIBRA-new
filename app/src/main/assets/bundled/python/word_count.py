# عدّ الكلمات والحروف
text = "العلم نور والجهل ظلام"
words = text.split()
print("عدد الكلمات:", len(words))
for w in words:
    print(w, "حروفها", len(w))
