package com.walibra.local;
import java.security.MessageDigest;
import java.util.*;
/** تحسينات 13–60: منطق نقي قابل للاختبار، بلا Android وبلا نت. */
public final class MoreImprovements {
 private MoreImprovements(){}
 // 13 ترجمة دون نت: عبارات بث كاملة + كلمات، وتصريح عند عدم المعرفة
 public static final String[] LANGS={"en","fr","ur"};
 public static final String[] LANG_LABELS={"English — الإنجليزية","Français — الفرنسية","اردو — الأردية"};
 static final String[][] PHRASES={
  {"أهلًا وسهلًا بكم","Welcome everyone","Bienvenue à tous","سب کو خوش آمدید"},
  {"شكرًا لدعمكم","Thank you for your support","Merci pour votre soutien","آپ کے تعاون کا شکریہ"},
  {"اكتبوا إجاباتكم في التعليقات","Write your answers in the comments","Écrivez vos réponses en commentaire","اپنے جوابات تبصروں میں لکھیں"},
  {"نعود بعد لحظات","We will be back in a moment","Nous revenons dans un instant","ہم کچھ دیر میں واپس آئیں گے"},
  {"إلى اللقاء في بث قادم","See you in the next live","À bientôt dans le prochain live","اگلی لائیو میں ملاقات ہوگی"},
  {"ما رأيكم؟","What do you think?","Qu'en pensez-vous ?","آپ کی کیا رائے ہے؟"},
  {"السؤال التالي","Next question","Question suivante","اگلا سوال"},
  {"استعدوا","Get ready","Préparez-vous","تیار ہو جائیں"},
  {"تابعوا الحساب","Follow the account","Suivez le compte","اکاؤنٹ کو فالو کریں"},
  {"شاركوا البث","Share the live","Partagez le live","لائیو شیئر کریں"},
  {"مرحبًا","Hello","Bonjour","السلام علیکم"},
  {"شكرًا","Thank you","Merci","شکریہ"},
  {"نعم","Yes","Oui","جی ہاں"},{"لا","No","Non","نہیں"},
  {"اليوم","Today","Aujourd'hui","آج"},{"غدًا","Tomorrow","Demain","کل"},
  {"أحسنت","Well done","Bravo","شاباش"},
  {"استراحة قصيرة","A short break","Une courte pause","مختصر وقفہ"}};
 public static String norm(String s){if(s==null)return "";
  return s.trim().replaceAll("[\\u064B-\\u065F\\u0670]","").replace('أ','ا').replace('إ','ا')
   .replace('آ','ا').replace('ة','ه').replace('ى','ي').replaceAll("\\s+"," ");}
 /** @return الترجمة أو null إن لم تكن في القاموس المدمج المحدود. */
 public static String translate(String text,int lang){
  String n=norm(text); if(n.isEmpty()||lang<0||lang>2)return null;
  for(String[] p:PHRASES) if(norm(p[0]).equals(n)) return p[lang+1];
  // تركيب كلمة كلمة إن عُرفت كل الكلمات، وإلا لا تخمين
  String[] words=n.split(" "); StringBuilder b=new StringBuilder();
  for(String w:words){String found=null;
   for(String[] p:PHRASES) if(norm(p[0]).equals(w)) found=p[lang+1];
   if(found==null) return null;
   if(b.length()>0)b.append(' '); b.append(found);}
  return b.toString();}
 // 14/34 ردود مقترحة محلية تراجع قبل العرض، لا إرسال تلقائي
 public static List<String> replySuggestions(String comment){
  String c=comment==null?"":comment; List<String> o=new ArrayList<>();
  if(c.contains("؟")||c.contains("?")){o.add("سؤال جميل! الإجابة بعد لحظات، شاركونا رأيكم");
   o.add("شكرًا لسؤالك، نجيب عنه في فقرة الأسئلة");}
  else if(c.contains("سلام")||c.contains("مرحب")||c.contains("هلا")){o.add("أهلًا وسهلًا بك، نوّرت البث");
   o.add("وعليكم السلام، من أين تتابعنا؟");}
  else if(c.contains("شكر")){o.add("العفو، سعداء بوجودك معنا");o.add("شكرًا لك على التفاعل الجميل");}
  else if(c.contains("سعر")||c.contains("كم")){o.add("التفاصيل تظهر على الشاشة الآن، تابعنا");}
  else if(c.contains("متى")||c.contains("وقت")){o.add("موعدنا يظهر على الشاشة، فعّل التنبيه");}
  else if(c.contains("سيئ")||c.contains("ملل")||c.contains("ضعيف")){o.add("نأسف، نعمل على تحسين البث الآن، ابق معنا");}
  else{o.add("أهلًا بك! نورت البث، اكتب لنا من أين تتابع");
   o.add("شكرًا لتفاعلك، شاركنا رأيك في التعليقات");}
  o.add("شاركوا البث مع من تحبون"); return o;}
 // 15/41/42 فقرات
 public static final String[] SEGMENTS={"الترحيب","الموضوع","الأسئلة","الاستراحة","الختام"};
 public static final int[] SEGMENT_MIN={5,15,10,3,5};
 public static List<String> remainingSegments(Set<String> done){
  List<String> o=new ArrayList<>(); for(String s:SEGMENTS) if(done==null||!done.contains(s))o.add(s); return o;}
 public static String segmentReminder(Set<String> done){
  List<String> r=remainingSegments(done);
  return r.isEmpty()?"عُرضت كل الفقرات ✓":"لم يُعرض بعد: "+String.join("، ",r);}
 // 16/35 أسئلة
 public static List<String> parseLines(String in){List<String> o=new ArrayList<>();
  if(in!=null)for(String s:in.split("\\n")){s=s.trim();if(!s.isEmpty()&&!o.contains(s))o.add(s);}return o;}
 // 17 إيموجي وملصقات
 public static final String[] EMOJIS={"❤️","👏","⭐","🎉","🔥","🌙","✅","❓","💡","🏆","🎁","🚀"};
 public static final int[] STICKER_SIZES={140,190,260,340};
 public static int nextStickerSize(int cur){for(int s:STICKER_SIZES)if(s>cur)return s;return STICKER_SIZES[0];}
 // 18 إطار وشعار
 public static final String[] FRAME_IDS={"none","gold","neon","glass","islamic"};
 public static final String[] FRAME_LABELS={"بلا إطار","إطار ذهبي","إطار مضيء","إطار زجاجي","إطار مزخرف"};
 public static final String[] LOGO_CORNERS={"أعلى يمين","أعلى يسار","أسفل يمين","أسفل يسار"};
 public static int[] logoPos(int corner,int w,int h){int lw=300,lh=80;
  switch(corner){case 1:return new int[]{30,30};case 2:return new int[]{w-lw-30,h-lh-30};
   case 3:return new int[]{30,h-lh-30};default:return new int[]{w-lw-30,30};}}
 // 19 موسيقى خلفية هادئة منخفضة
 public static final String[] BG_MUSIC={"music-calm.ogg","music-focus.ogg","piano_calm.wav","amb-waves.ogg","amb-rain.ogg"};
 public static final String[] BG_MUSIC_LABELS={"موسيقى هادئة","موسيقى تركيز","بيانو هادئ","أمواج","مطر هادئ"};
 public static final float BG_MUSIC_VOLUME=0.18f;
 // 20/54/59 ملخص وأفضل لحظات
 public static String liveSummary(String report,List<String> moments){
  StringBuilder b=new StringBuilder(report==null?"":report);
  b.append("\nأفضل اللحظات:\n");
  if(moments==null||moments.isEmpty())b.append("لا لحظات محفوظة بعد.\n");
  else{int i=1;for(String m:moments)b.append(i++).append(". ").append(m).append("\n");}
  return b.toString();}
 // 21 تدريب
 public static final String[] TRAINING_STEPS={"١ اختر مرسلًا أو جهازًا واحدًا","٢ اعرض عبارة ترحيب",
  "٣ جرّب سؤالًا واستطلاعًا","٤ جرّب الاستراحة والطوارئ","٥ راجع تقرير ما بعد البث"};
 // 22 نسخ احتياطي
 public static final String[] BACKUP_KEYS={"scene","savedScenes","customPhrases","shortcuts","segmentsDone",
  "audienceQueue","moments","goals","theme","pinHash","soundLogJson","pyProjects"};
 public static boolean looksLikeBackup(String s){return s!=null&&s.contains("\"scene\"")&&s.contains("\"savedScenes\"");}
 // 23/57 جودة اتصال وإعادة ربط
 public static String linkQuality(boolean connected,long rttMs,long bps){
  if(!connected)return "ضعيف — غير متصل";
  if(rttMs>0&&rttMs<=120&&(bps==0||bps>=200_000))return "جيد";
  if(rttMs>0&&rttMs<=400)return "متوسط";
  return "ضعيف";}
 public static String reconnectAdvice(boolean connected,boolean hasIp){
  if(connected)return "متصل ✓ لا حاجة لإعادة الربط";
  if(!hasIp)return "لا شبكة مشتركة: فعّل نقطة اتصال أحد الجوالين وصِل الآخر بها، أو Wi-Fi Direct";
  return "اضغط «حاول الربط من جديد»، وتأكد من الرمز والموافقة على المرسل";}
 // 24 قفل برقم سري: بصمة فقط لا الرقم نفسه
 public static boolean validPin(String pin){return pin!=null&&pin.matches("\\d{4,6}");}
 public static String pinHash(String pin){
  try{MessageDigest d=MessageDigest.getInstance("SHA-256");
   byte[] h=d.digest(("walibra:"+pin).getBytes("UTF-8"));StringBuilder b=new StringBuilder();
   for(byte x:h)b.append(String.format("%02x",x));return b.toString();}
  catch(Exception e){return "";}}
 public static boolean pinMatches(String pin,String hash){return validPin(pin)&&pinHash(pin).equals(hash);}
 // 25 بدائل ربط بصدق حدود أندرويد
 public static final String[] LINK_FALLBACKS={"نقطة اتصال أحد الجوالين (تُفعَّل من إعدادات أندرويد)",
  "الواي فاي نفسه للجوالين","Wi-Fi Direct من داخل التطبيق","مسح QR ثم الربط","إدخال العنوان يدويًا"};
 // 26 جودة فيديو متكيفة
 public static String adaptiveQuality(long rttMs,long bps,boolean saver){
  if(saver)return "خفيفة — وضع التوفير";
  if(rttMs>400||(bps>0&&bps<150_000))return "خفيفة — الاتصال ضعيف";
  if(rttMs>180||(bps>0&&bps<600_000))return "متوسطة — الاتصال متوسط";
  return "عالية — الاتصال جيد";}
 // 27 تقديم صوت/صورة
 public static int clampAvOffset(int sec){return Math.max(-5,Math.min(5,sec));}
 public static String avOffsetLabel(int sec){sec=clampAvOffset(sec);
  return sec==0?"الصوت والصورة معًا":sec>0?"الصوت قبل الصورة بـ"+sec+" ثوانٍ":"الصورة قبل الصوت بـ"+(-sec)+" ثوانٍ";}
 // 29 بحث شامل
 public static List<String> searchAll(String q,List<String> items){
  String n=norm(q);List<String> o=new ArrayList<>();
  if(items!=null)for(String it:items)if(n.isEmpty()||norm(it).contains(n))o.add(it);return o;}
 // 30 اختصارات المستخدم أولًا
 public static List<String> shortcutsFirst(List<String> user,List<String> defaults){
  List<String> o=new ArrayList<>();
  if(user!=null)for(String s:user){s=s==null?"":s.trim();if(!s.isEmpty()&&!o.contains(s))o.add(s);}
  if(defaults!=null)for(String s:defaults)if(!o.contains(s))o.add(s);
  return o;}
 // 31 بطارية الجوالين
 public static String batteryWarning(int here,int receiver){
  StringBuilder b=new StringBuilder();
  if(here>=0&&here<20)b.append("بطارية هذا الجوال منخفضة: ").append(here).append("٪. ");
  if(receiver>=0&&receiver<20)b.append("بطارية المستقبل منخفضة: ").append(receiver).append("٪. ");
  return b.length()==0?"بطارية الجوالين مقبولة أو غير معروفة بعد":b.toString().trim();}
 public static int parseBattery(String status){
  if(status==null)return -1; java.util.regex.Matcher m=
   java.util.regex.Pattern.compile("(\\d+)\\s*%").matcher(status);
  return m.find()?Integer.parseInt(m.group(1)):-1;}
 // 32 توفير
 public static String saverProfile(boolean on){return on
  ?"التوفير مفعّل: جودة فيديو خفيفة، خلفية بلا حركة، نبضات أبطأ"
  :"التوفير موقف: الجودة تتكيف مع الاتصال";}
 // 33/43 عدم إزعاج
 public static String dndNote(boolean granted,boolean active){
  if(active)return "عدم الإزعاج مفعّل على هذا الجهاز ✓";
  if(granted)return "الإذن ممنوح: فعّل عدم الإزعاج من الزر";
  return "أندرويد لا يسمح للتطبيق بكتم الإشعارات وحده: امنح الإذن من الإعدادات أولًا";}
 // 36 انتظار
 public static String waitingText(int sec){return sec<=0?"نبدأ الآن 🎉":"يبدأ البث بعد "+sec+" ثانية\nاستعدوا وشاركوا البث";}
 // 37 شخصية
 public static String characterExpr(String text){String t=text==null?"":text;
  if(t.contains("شكر")||t.contains("مبروك")||t.contains("فوز"))return "يحتفل";
  if(t.contains("أهل")||t.contains("مرحب")||t.contains("سلام"))return "يرحب";
  if(t.contains("؟")||t.contains("سؤال"))return "يفكر";
  if(t.contains("ضحك"))return "يضحك";
  if(t.contains("استراح")||t.contains("نعود"))return "ينام";
  return "سعيد";}
 // 38 بطاقة تلقائية
 public static String[] cardParts(String text){String t=text==null?"":text.trim();
  if(t.isEmpty())return new String[]{"اكتب عبارتك","ستظهر هنا كبطاقة جميلة"};
  int cut=t.indexOf('\n'); if(cut<0)cut=t.indexOf('،');
  if(cut>4&&cut<t.length()-4)return new String[]{t.substring(0,cut).trim(),t.substring(cut+1).trim()};
  String[] w=t.split("\\s+");
  if(w.length<=5)return new String[]{t,"شاركونا في التعليقات"};
  int mid=w.length/2;return new String[]{String.join(" ",Arrays.copyOfRange(w,0,mid)),
   String.join(" ",Arrays.copyOfRange(w,mid,w.length))};}
 public static int cardBg(String text){String t=text==null?"":text;
  if(t.contains("عاجل")||t.contains("تنبيه"))return 0xFFB91C1C;
  if(t.contains("شكر")||t.contains("مبروك"))return 0xFF14532D;
  if(t.contains("؟")||t.contains("سؤال"))return 0xFF1E3A5F;
  if(t.contains("استراح")||t.contains("نعود"))return 0xFF581C87;
  return 0xFF0B1F3A;}
 // 39 إبراز مشاهد
 public static String viewerHighlight(String name,boolean thanks){
  String n=name==null||name.trim().isEmpty()?"صديقنا":name.trim();
  return thanks?"🌟 شكرًا "+n+" 🌟":"🌟 أهلًا "+n+" 🌟";}
 // 40 مؤثرات
 public static final String[] EFFECT_LABELS={"تصفيق","تنبيه","نجاح","احتفال","جرس"};
 public static final String[] EFFECT_FILES={"applause.ogg","alert-soft.ogg","success.ogg","cheer.wav","bell.wav"};
 // 44 اهتزاز
 public static long vibrateMs(String event){return "disconnect".equals(event)?200:"question".equals(event)?80:40;}
 // 45 ألوان واجهة
 public static final String[] THEME_LABELS={"كحلي","أخضر","بنفسجي","رملي فاتح"};
 public static final int[][] THEMES={{0xFFF4F7FA,0xFFFFFFFF,0xFF14304F,0xFF0B1F3A},
  {0xFFF2F8F3,0xFFFFFFFF,0xFF14532D,0xFF14532D},{0xFFF6F2FB,0xFFFFFFFF,0xFF581C87,0xFF581C87},
  {0xFFFBF6EC,0xFFFFFFFF,0xFF7C4A12,0xFF7C4A12}};
 // 46 خط أكبر تلقائيًا بحسب طول النص
 public static int autoFontSize(String text){int n=text==null?0:text.trim().length();
  if(n<=12)return 130; if(n<=30)return 104; if(n<=60)return 84; if(n<=110)return 68; return 56;}
 // 47 مشهد واحد
 public static String combinedNote(boolean hasImage,boolean hasText,boolean speak){
  return "مشهد واحد: "+(hasImage?"صورة + ":"بلا صورة + ")+(hasText?"نص":"بلا نص")+(speak?" + صوت اصطناعي":"");}
 // 49 عبارات حسب الموضوع
 public static final String[] TOPICS={"عام","تعليم","أسئلة ومسابقة","منتج","مناسبة"};
 public static List<String> topicPhrases(String topic){
  List<String> o=new ArrayList<>();
  if("تعليم".equals(topic)){o.add("درس اليوم يبدأ الآن، جهّزوا أسئلتكم");o.add("ركّزوا معنا، النقطة التالية مهمة");}
  else if("أسئلة ومسابقة".equals(topic)){o.add("مسابقتنا تبدأ، أسرع إجابة في التعليقات");o.add("من يعرف الإجابة؟ اكتبوها الآن");}
  else if("منتج".equals(topic)){o.add("عرض اليوم على الشاشة، التفاصيل أمامكم");o.add("اسألونا عن المنتج في التعليقات");}
  else if("مناسبة".equals(topic)){o.add("كل عام وأنتم بخير، نوّرتم المناسبة");o.add("شاركونا فرحتكم في التعليقات");}
  else{o.add("أهلًا وسهلًا بكم في بثّنا الصامت");o.add("شاركونا رأيكم في التعليقات");}
  o.add("شكرًا لدعمكم وتفاعلكم");o.add("إلى اللقاء في بث قادم بإذن الله");return o;}
 // 51 جدد
 public static String newcomersText(){return "أهلًا بالجدد 🌟\nتابعوا الحساب واكتبوا من أين تتابعوننا";}
 // 52 أهداف للمرسل فقط
 public static String goalProgress(String goal,int done,int target){
  int pct=target<=0?0:Math.min(100,Math.round(100f*done/target));
  return "هدفك (للمُرسل فقط): "+(goal==null||goal.trim().isEmpty()?"هدف البث":goal.trim())
   +" — "+done+" من "+Math.max(0,target)+" ("+pct+"٪)";}
 // 53 صمت
 public static String silenceAdvice(long silentMs){
  if(silentMs<60_000)return "البث يتحرك، لا صمت طويل";
  if(silentMs<180_000)return "صمت منذ دقيقة: اعرض سؤالًا أو عبارة ترحيب";
  return "صمت طويل: شغّل استطلاعًا أو قرعة أو فقرة أسئلة الآن";}
 // 55 قصص
 public static String storyCaption(int idx,int total,String text){
  return "قصة "+(idx+1)+" من "+Math.max(1,total)+(text==null||text.trim().isEmpty()?"":" — "+text.trim());}
 // 57 مؤشر
 public static String qualityDot(String q){return q!=null&&q.startsWith("جيد")?"🟢 "+q
  :q!=null&&q.startsWith("متوسط")?"🟡 "+q:"🔴 "+q;}
 // 60 سماع قبل العرض
 public static String previewNote(){return "تسمع العبارة على هذا الجوال فقط قبل عرضها؛ لا تظهر للمشاهدين إلا بموافقتك";}
 // 61 وقفات طبيعية للنطق: تقسيم جمل وفواصل
 public static String speechPauses(String text){String t=text==null?"":text.trim();
  t=t.replaceAll("\\s+"," ").replace("،","، ").replace("؟","؟ ").replace("!","! ")
     .replaceAll("(?<!\\.)\\.(?!\\.)",". ");
  if(!t.isEmpty()&&!t.matches(".*[.؟!]$"))t+=".";
  return t.replaceAll("\\s+"," ").trim();}
 public static List<String> speechChunks(String text){List<String> o=new ArrayList<>();
  for(String s:speechPauses(text).split("(?<=[.؟!])\\s+"))if(!s.trim().isEmpty())o.add(s.trim());
  return o;}
 // 62 تخفيف فيديو تلقائي
 public static String autoVideoAction(String quality){return quality!=null&&quality.startsWith("خفيفة")
  ?"خفّف الجودة الآن لمنع التجميد":quality!=null&&quality.startsWith("متوسطة")
  ?"راقب: الجودة المتوسطة تكفي":"الجودة العالية آمنة على هذا الاتصال";}
 // 63 تشكيل جزئي بقاموس + خطوط عرض
 public static final String[] DISPLAY_FONTS={"Cairo.ttf","Almarai-Regular.ttf","Amiri-Bold.ttf",
  "ArefRuqaa-Regular.ttf","ElMessiri.ttf","ScheherazadeNew.ttf"};
 public static String tashkeel(String text){Map<String,String> d=new HashMap<>();
  d.put("مرحبا","مَرْحَبًا");d.put("اهلا","أَهْلًا");d.put("شكرا","شُكْرًا");d.put("اليوم","الْيَوْم");
  d.put("سؤال","سُؤَال");d.put("اجابه","إِجَابَة");d.put("بث","بَثّ");d.put("كتاب","كِتَاب");
  d.put("سلام","سَلَام");d.put("نور","نُور");d.put("حب","حُبّ");d.put("علم","عِلْم");
  StringBuilder b=new StringBuilder();
  for(String w:(text==null?"":text).split("\\s+")){if(b.length()>0)b.append(' ');
   b.append(d.getOrDefault(norm(w),w));}
  return b.toString().trim();}
 // 64 صورة: قص/تكبير/فلتر
 public static final String[] IMAGE_FILTERS={"بلا فلتر","دافئ","بارد","أبيض وأسود","تباين عالٍ"};
 public static float nextZoom(float z){return z>=2f?1f:z+0.25f;}
 // 65 تذكّر الجوال الثاني
 public static String rememberedPeer(String ip){return ip==null||ip.trim().isEmpty()
  ?"لا جوال محفوظ بعد: اربط مرة وسيُحفظ عنوانه":"الجوال المحفوظ: "+ip.trim()+" — ربط تلقائي عند ظهوره";}
 // 66 أزرار أكبر وبحث أسرع
 public static int bigButtonSp(boolean bigger){return bigger?21:18;}
 // 67 نسخ مشهد
 public static String copySceneName(String name){String n=name==null||name.trim().isEmpty()?"مشهد":name.trim();
  return n.endsWith("(نسخة)")?n+" ٢":n+" (نسخة)";}
 // 68 أسئلة: ترتيب وإخفاء مجاب
 public static List<String> visibleQuestions(List<String> qs,Set<Integer> answered,boolean hide){
  List<String> o=new ArrayList<>();if(qs!=null)for(int i=0;i<qs.size();i++)
   if(!hide||answered==null||!answered.contains(i))o.add(qs.get(i));return o;}
 // 69 رسم جودة في التقرير
 public static String qualityChart(List<Integer> rtts){StringBuilder b=new StringBuilder("جودة الاتصال (زمن الرد):\n");
  if(rtts==null||rtts.isEmpty())return b.append("لا عينات بعد — شغّل فحص الاتصال").toString();
  for(int r:rtts){int bars=r<=0?1:Math.max(1,Math.min(20,600/Math.max(30,r)));
   b.append(r).append("ms ").append("█".repeat(bars)).append("\n");}
  return b.toString().trim();}
 // 70 قفل وبصمة بصدق
 public static String biometricNote(boolean hasHardware,boolean enrolled){
  if(hasHardware&&enrolled)return "البصمة متاحة على هذا الجهاز ويمكن استخدامها مع الرقم السري";
  if(hasHardware)return "الجهاز يدعم البصمة لكن لا بصمة مسجلة: سجّلها من إعدادات أندرويد";
  return "لا بصمة في هذا الجهاز: الرقم السري وحده يحمي التحكم";}
 // 71 توفير بطارية بإطفاء غير اللازم
 public static final String[] BATTERY_SAVERS={"إيقاف الخلفية المتحركة","جودة فيديو خفيفة",
  "إيقاف الموسيقى الخلفية","تقليل نبضات الاتصال","خط بلا تأثيرات"};
 // 72 فحص سريع قبل البث
 public static String quickCheck(boolean connected,int batteryHere,int batteryRecv,boolean hasScene){
  StringBuilder b=new StringBuilder("فحص سريع قبل البث:\n");
  b.append(connected?"١ الاتصال: متصل ✓\n":"١ الاتصال: غير متصل — اربط الجوالين أولًا\n");
  b.append("٢ البطارية: ").append(batteryWarning(batteryHere,batteryRecv)).append("\n");
  b.append(hasScene?"٣ المشهد: جاهز للعرض ✓\n":"٣ المشهد: فارغ — جهّز عبارة أو قالبًا\n");
  b.append("٤ الصوت: جرّب «سماع العبارة قبل عرضها» وتأكد من مسار الصوت");
  return b.toString();}
 // 73 معاينة قبل الإرسال
 public static String previewSummary(String text,boolean hasImage,boolean speak){
  return "معاينة قبل الإرسال:\nالنص: "+(text==null||text.trim().isEmpty()?"(فارغ)":text.trim())
   +"\nالصورة: "+(hasImage?"موجودة":"لا صورة")+"\nالصوت: "+(speak?"نطق اصطناعي":"عرض فقط")
   +"\nلا يصل للمشاهدين إلا بعد ضغط «اعرض الآن»";}
 // 74/75 تراجع وإعادة
 public static String undoNote(boolean canUndo,boolean canRedo){
  return "إلغاء آخر إجراء: "+(canUndo?"متاح":"لا شيء")+" — إعادة الملغي: "+(canRedo?"متاحة":"لا شيء");}
 // 76 مفضلة أعلى
 public static List<String> favoritesFirst(List<String> fav,List<String> all){
  return shortcutsFirst(fav,all);}
 // 77 ألوان تنبيه
 public static int alertColor(String level){return "red".equals(level)?0xFFEF4444
  :"yellow".equals(level)?0xFFF59E0B:0xFF22C55E;}
 public static String alertLevel(boolean connected,int battery){
  if(!connected||(battery>=0&&battery<10))return "red";
  if(battery>=0&&battery<25)return "yellow";return "green";}
 // 78 شرح أول مرة
 public static String sectionExplain(String key){
  switch(key==null?"":key){
   case "prepare":return "التجهيز والربط: صِل الجوالين هنا ثم جهّز الشاشة مثل المستقبل.";
   case "text":return "النصوص والخطوط: اكتب واختر خطًا من 39 خطًا عربيًا.";
   case "video":return "الفيديو: اختر فيديو وأرسله، ولا يظهر قبل تجهيزه كاملًا.";
   case "audio":return "الصوت: نطق اصطناعي وفحص مسار الصوت قبل البث.";
   case "image":return "الصور والخلفيات: صورة وخلفية وفلتر وقص.";
   case "quiz":return "الأسئلة: سؤال وخيارات وعدّاد ونقاط.";
   case "code":return "الكود والمساعد: Python آمن واقتراحات تراجعها قبل العرض.";
   case "more":return "المزيد: كل الأقسام والتحسينات في مكان واحد.";
   default:return "اختر قسمًا من الأسفل، وكل شيء خلف «المزيد».";}}
 // 79 يد واحدة
 public static String oneHandNote(boolean on){return on
  ?"يد واحدة مفعّلة: الأزرار المهمة أسفل الشاشة في متناول الإبهام"
  :"يد واحدة موقفة";}
 // 80/81 شاشة وسطوع
 public static float clampBrightness(float v){return Math.max(0.1f,Math.min(1f,v));}
 // 82 حفظ تلقائي
 public static boolean autosaveDue(long now,long last){return now-last>=60_000;}
 // 83 تصدير/استيراد ملف
 public static String exportFileName(String kind){return "walibra-"+kind+".json";}
 // 84 اختبار سريع شامل
 public static String quickAvTest(boolean connected,boolean hasText){
  return "اختبار سريع صوت وفيديو ونص:\n١ نص تجريبي يعرض الآن\n٢ نغمة قصيرة إن سمح مسار الصوت\n٣ "
   +(connected?"المشهد يصل للمستقبل للتحقق من الفيديو":"لا اتصال: الفيديو لا يُختبر حتى الربط")
   +"\n"+(hasText?"النص جاهز":"اكتب نصًا أولًا أو استخدم النص التجريبي");}
 // 85 ساعة/سماعة بلوتوث بصدق
 public static String bluetoothNote(boolean sessionActive){return sessionActive
  ?"جلسة وسائط نشطة: أزرار السماعة/الساعة المقترنة قد تصل كالتالي/إيقاف بحسب أندرويد"
  :"فعّل جلسة الوسائط أولًا؛ الساعة تحتاج اقترانًا وأن يوجّه أندرويد أزرارها للتطبيق";}
 // 86 ساعة وتاريخ
 public static String clockDateText(java.util.Date d){
  return new java.text.SimpleDateFormat("HH:mm:ss",Locale.US).format(d)+"\n"
   +new java.text.SimpleDateFormat("EEEE d MMMM yyyy",new Locale("ar")).format(d);}
 // 87 عدّاد مشاهدة يدوي
 public static String viewerCountText(int n){return "👁 "+Math.max(0,n)+" مشاهد";}
 // 88 تنبيه مرسل فقط
 public static String senderAlertNote(boolean on){return on
  ?"تنبيه الانقطاع يعمل على المرسل فقط، لا يصل للمشاهدين":"تنبيه الانقطاع للمرسل موقف";}
 // 89/90 عرض نظيف ودوران
 public static String cleanDisplayNote(boolean locked,boolean rotationLocked){
  return "شاشة العرض: "+(locked?"التحكم مخفي ومقفل":"التحكم ظاهر عند اللمس")
   +" — الدوران: "+(rotationLocked?"مقفل عموديًا":"حر");}
 // 91 نسخة قبل تحديث
 public static String preUpdateNote(){return "انسخ النسخة الاحتياطية واحفظها في ملف قبل تثبيت أي تحديث";}
 // 92 سجل أخطاء
 public static String errorLog(List<String> log){StringBuilder b=new StringBuilder("سجل أخطاء WALIBRA:\n");
  if(log==null||log.isEmpty())return b.append("لا أخطاء مسجلة").toString();
  int i=1;for(String e:log)b.append(i++).append(". ").append(e).append("\n");
  return b.toString().trim();}
 // 93 مبتدئ/محترف
 public static String modeNote(boolean beginner){return beginner
  ?"وضع مبتدئ: خطوات مرقمة وشرح قصير لكل قسم":"وضع محترف: مختصر، بلا شرح أول مرة";}
 // 94 تذكير موعد بث
 public static String liveReminder(String when,String topic){
  return "تذكير بث: "+(when==null||when.trim().isEmpty()?"حدد الموعد":when.trim())
   +" — الموضوع: "+(topic==null||topic.trim().isEmpty()?"عام":topic.trim())
   +"\nجهّز عباراتك من «مساعد عبارات حسب الموضوع» قبل البدء";}
 // 95 مكتبة أصوات تنبيه
 public static final String[] ALERT_SOUNDS={"alert-soft.ogg","bell.wav","chime.ogg","ding.wav","notification.wav"};
 public static final String[] ALERT_LABELS={"تنبيه هادئ","جرس","رنين","دينغ","إشعار"};
 // 96 كل شيء جاهز
 public static String allReady(boolean connected,boolean soundOk,boolean videoOk,int battery){
  StringBuilder b=new StringBuilder("كل شيء جاهز؟\n");
  b.append(connected?"١ الربط: متصل ✓\n":"١ الربط: غير متصل ✗\n");
  b.append(soundOk?"٢ الصوت: مسار غير صامت ✓\n":"٢ الصوت: مسار صامت بصري (اختيارك) •\n");
  b.append(videoOk?"٣ الفيديو: جاهز ✓\n":"٣ الفيديو: لا فيديو مجهز بعد •\n");
  b.append("٤ البطارية: ").append(battery<0?"غير معروفة":battery+"٪").append(battery>=0&&battery<20?" منخفضة ✗":" ✓");
  boolean ok=connected&&battery>=20;
  b.append("\nالنتيجة: ").append(ok?"جاهز للبث ✓":"راجع البنود أعلاه قبل البث");
  return b.toString();}
 // علاج فشل 13-24
 public static String numberWords(String text){String t=text==null?"":text;
  String[] ones={"صفر","واحد","اثنان","ثلاثة","أربعة","خمسة","ستة","سبعة","ثمانية","تسعة","عشرة"};
  java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\d+").matcher(t);
  StringBuffer b=new StringBuffer();
  while(m.find()){int n;try{n=Integer.parseInt(m.group());}catch(Exception e){n=-1;}
   String w=n>=0&&n<=10?ones[n]:n==100?"مئة":n==1000?"ألف":m.group();
   m.appendReplacement(b,java.util.regex.Matcher.quoteReplacement(w));}
  m.appendTail(b);return b.toString();}
 public static double contrastRatio(int fg,int bg){
  java.util.function.IntToDoubleFunction lum=c->{double[] ch={((c>>16)&255)/255.0,((c>>8)&255)/255.0,(c&255)/255.0};
   double s=0;double[] k={0.2126,0.7152,0.0722};
   for(int i=0;i<3;i++){double v=ch[i]<=0.03928?ch[i]/12.92:Math.pow((ch[i]+0.055)/1.055,2.4);s+=k[i]*v;}return s;};
  double a=lum.applyAsDouble(fg),c=lum.applyAsDouble(bg);
  return (Math.max(a,c)+0.05)/(Math.min(a,c)+0.05);}
 public static int readableTextColor(int bg){return contrastRatio(0xFFFFFFFF,bg)>=contrastRatio(0xFF111111,bg)
  ?0xFFFFFFFF:0xFF111111;}
 public static String fileSizeAdvice(long bytes,long limit){
  long mb=bytes/1048576,lm=limit/1048576;
  return bytes<=limit?"الحجم مقبول: "+mb+"MB من "+lm+"MB"
   :"الملف "+mb+"MB أكبر من حد "+lm+"MB: اضغطه من «ضغط الفيديو» أو اختر نسخة أخف، ولن يُرسل ناقصًا";}
 public static final String[] SECTION_MAP={"التجهيز والربط: أسفل الشاشة، أول قسم",
  "النصوص والخطوط: أسفل الشاشة","الفيديو والصوت: أسفل الشاشة","الصور: أسفل الشاشة",
  "المزيد: كل الأقسام والتحسينات ١٣–٩٦","فحص الاتصال وحل الاتصال: داخل المزيد والرئيسية",
  "البحث: داخل متقدم في كل قسم، أو تحسين ٢٩","سجل التغيير: تحسينات إضافية، أول بند"};
 public static String heatAdvice(int tempC){return tempC>=42
  ?"الحرارة مرتفعة ("+tempC+"°): خفّف الفيديو والتأثيرات وأوقف الخلفية المتحركة"
  :"الحرارة مقبولة ("+tempC+"°)" ;}
}
