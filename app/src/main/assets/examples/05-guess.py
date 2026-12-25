# لعبة تخمين (إدخال مسبق)
secret = 7
guess = int(input('خمّن رقمًا من 1 إلى 10: '))
if guess == secret:
    print('أحسنت! 🎉')
elif guess < secret:
    print('أكبر من ذلك')
else:
    print('أصغر من ذلك')
