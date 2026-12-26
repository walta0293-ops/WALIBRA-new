package com.walibra.local;
import java.util.*;
/** تحسينات البث الـ12: منطق نقي قابل للاختبار، بلا Android. */
public final class BroadcastImprovements {
 private BroadcastImprovements(){}
 public static final String[] HOME_PRIMARY={"جهاز مرسل — التحكم والكتابة","جهاز مستقبل — العرض النظيف للبث"};
 public static final String[] PHRASE_LABELS={"ترحيب","شكر","سؤال","استراحة","ختام","تابعونا","شاركوا","نعود قريبًا"};
 public static final String[] PHRASES={"أهلًا وسهلًا بكم، نوّرتم البث","شكرًا لدعمكم وتفاعلكم الجميل","اكتبوا إجاباتكم في التعليقات","استراحة قصيرة، نعود بعد لحظات","إلى اللقاء في بث قادم بإذن الله","تابعوا الحساب ليصلكم كل جديد","شاركوا البث مع من تحبون","نعود قريبًا، ابقوا معنا"};
 public static final String[] CALM_BG_MODES={"none","stars","waves","particles","rain"};
 public static final String[] CALM_BG_LABELS={"بلا حركة","نجوم هادئة","موجات هادئة","جزيئات ضوئية","مطر هادئ"};
 public static String nextCalmBg(String cur){int i=Arrays.asList(CALM_BG_MODES).indexOf(cur==null?"none":cur);return CALM_BG_MODES[(i+1)%CALM_BG_MODES.length];}
 public static String calmBgLabel(String m){int i=Arrays.asList(CALM_BG_MODES).indexOf(m);return i<0?CALM_BG_LABELS[0]:CALM_BG_LABELS[i];}
 public static String tickerText(String in){String t=in==null?"":in.trim();return t.isEmpty()?"أهلًا بكم في بثّنا الصامت • اكتبوا في التعليقات • تابعونا":t;}
 public static List<String> raffleNames(String in){List<String> o=new ArrayList<>();if(in!=null)for(String s:in.split("[,،\\n]")){s=s.trim();if(!s.isEmpty()&&!o.contains(s))o.add(s);}return o;}
 public static String rafflePick(List<String> n,long seed){return n==null||n.isEmpty()?"":n.get(new Random(seed).nextInt(n.size()));}
 public static int pollPercent(int part,int total){return total<=0?0:Math.round(100f*part/total);}
 public static String pollText(String q,int yes,int no){int t=yes+no;return (q==null||q.trim().isEmpty()?"استطلاع":q.trim())+"\nنعم "+yes+" ("+pollPercent(yes,t)+"٪) — لا "+no+" ("+pollPercent(no,t)+"٪)";}
 public static String volumeAction(boolean up,boolean emergency){if(emergency)return up?"show":"hide";return up?"next":"emergency";}
 public static float clampRate(float v){return Math.max(0.5f,Math.min(2f,v));}
 public static float clampPitch(float v){return Math.max(0.5f,Math.min(2f,v));}
 public static float fontScale(boolean large){return large?1.25f:1f;}
 public static String durationText(long ms){long s=Math.max(0,ms/1000);return (s/3600)+" ساعة و"+((s%3600)/60)+" دقيقة و"+(s%60)+" ثانية";}
 public static String report(long startMs,long endMs,List<String> log,int scenes,int phrases,int emergencies,boolean connected){
  StringBuilder b=new StringBuilder("تقرير بعد البث\n");
  b.append("١ مدة الجلسة: ").append(startMs<=0?"غير مسجلة":durationText(endMs-startMs)).append("\n");
  b.append("٢ الاتصال بالمستقبل الآن: ").append(connected?"متصل":"غير متصل").append("\n");
  b.append("٣ مشاهد أُرسلت: ").append(scenes).append("\n");
  b.append("٤ عبارات عُرضت أو نُطقت: ").append(phrases).append("\n");
  b.append("٥ مرات الطوارئ: ").append(emergencies).append("\n");
  b.append("٦ سجل الأحداث:\n");
  if(log==null||log.isEmpty())b.append("لا أحداث مسجلة بعد.\n");
  else{int i=1;for(String e:log)b.append(i++).append(". ").append(e).append("\n");}
  b.append("ما نجح: ما ظهر في السجل أعلاه. ما تعطل: راجع أحداث الانقطاع والطوارئ إن وجدت، ولا أرقام مخترعة.");
  return b.toString();}
}
