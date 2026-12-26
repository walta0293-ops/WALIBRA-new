# نقاط فريقين
team1 = [10, 10, 0, 10]
team2 = [10, 0, 10, 10]
print("فريق ١:", sum(team1))
print("فريق ٢:", sum(team2))
if sum(team1) > sum(team2):
    print("الفائز فريق ١")
elif sum(team2) > sum(team1):
    print("الفائز فريق ٢")
else:
    print("تعادل!")
