# مكتبتا json و re المضمّنتان دون نت
import json
import re

data = {"الاسم": "وليد", "النقاط": [10, 20, 30], "نشط": True}
text = json.dumps(data, ensure_ascii=False, sort_keys=True)
print(text)
back = json.loads(text)
print(back["الاسم"], sum(back["النقاط"]))

message = "تواصل: walid@example.com أو 777123456"
print(re.findall(r"\d+", message))
m = re.search(r"(\w+)@(\w+)", message)
print(m.group(1), m.group(2))
print(re.sub(r"\s+", "-", "بث مباشر اليوم"))
