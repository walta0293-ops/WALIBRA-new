# التاريخ والمجموعات: datetime و collections
from datetime import date, timedelta
from collections import Counter, defaultdict, deque

today = date(2026, 12, 24)
print("اليوم:", today.isoformat())
print("بعد أسبوع:", today + timedelta(days=7))

votes = Counter(["أحمر", "أزرق", "أحمر", "أخضر", "أحمر", "أزرق"])
print("الأكثر تصويتًا:", votes.most_common(2))

groups = defaultdict(list)
for name, team in [("سارة", "أ"), ("عمر", "ب"), ("ليان", "أ")]:
    groups[team].append(name)
print(dict(groups))

queue = deque(["الأول", "الثاني"])
queue.append("الثالث")
print(queue.popleft(), list(queue))
