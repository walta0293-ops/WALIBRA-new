# أصول WALIBRA المدمجة
الحزمة الكاملة داخل APK دون نت: 39 خطًا مرخصًا (assets/fonts ورخصها
وجردها في assets/licenses/ASSET-LICENSE-INVENTORY.txt)، 40 خلفية،
12 مؤثرًا بصريًا، 45 صوتًا، 20 مثال Python في examples/ و12 في
bundled/python/، 4 مكتبات نصية في library/، و44 ملف مشاهد/قوالب/
أسئلة/عبارات في bundled/ (112 أصلًا في bundled-manifest.json).
ما عدا الخطوط مولّد برمجيًا داخل المشروع (عمل أصلي بحسب توثيق
المشروع، لا حقوق خارجية مسجلة): tools/generate_assets.py يولّد
12 خلفية مرقمة و17 صوت OGG والأمثلة العشرين والمكتبات الأربع
(يحتاج Pillow وnumpy وffmpeg وقت البناء فقط)،
وtools/generate_bundled_assets.py يولّد 28 خلفية و12 مؤثرًا و28 صوت
WAV وملفات bundled/ وbundled-manifest.json (Pillow وnumpy فقط).
الخطوط الـ39 ثنائيات لا يولّدها أي سكربت: 35 خط OFL مصادرها URL في
fonts-manifest.json، و4 خطوط Typewriter Studio تُنسخ من حزمتها
الأصلية (لا URL مسجلًا في المشروع). التحقق الصارم من الحزمة كلها
(أسماء وأحجام وبصمات الخطوط): python3 tools/verify_assets.py —
يفشل بصوت عالٍ عند أي نقص بدل APK ناقص صامت.
