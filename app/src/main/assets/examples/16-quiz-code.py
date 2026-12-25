# مسابقة برمجية
questions = [('عاصمة اليمن؟', 'صنعاء'), ('2+2؟', '4')]
score = 0
for q, a in questions:
    ans = input(q + ' ')
    if ans == a:
        score += 10
        print('صحيح')
    else:
        print('الصحيح:', a)
print('نقاطك', score)
