import com.walibra.local.*;
import java.util.*;
public class EtherAssistantTest{
 static int n=0; static void ok(boolean c,String m){n++;if(!c)throw new AssertionError(m);}
 public static void main(String[] a){
  ok(EtherAssistant.TITLE.equals("إيتر — مساعدك الرسمي"),"official title");
  ok(EtherAssistant.HONESTY.contains("لست عقل إيتر الكامل"),"honesty full mind");
  ok(EtherAssistant.HONESTY.contains("دون مفاتيح ونت"),"honesty keys");
  ok(EtherAssistant.HONESTY.contains("لا إرسال تلقائي"),"honesty no auto send");
  ok(EtherAssistant.topicKind("درس قرآن وأذكار").equals("ديني"),"kind religious");
  ok(EtherAssistant.topicKind("برمجة وذكاء اصطناعي").equals("تقني"),"kind tech");
  ok(EtherAssistant.topicKind("مباراة كرة").equals("رياضي"),"kind sport");
  ok(EtherAssistant.topicKind("موضوع حر").equals("عام"),"kind general");
  ok(EtherAssistant.preparePhrases("مسابقة أسئلة").size()>=5,"prepare phrases");
  ok(EtherAssistant.preparePhrases("مسابقة أسئلة").get(0).contains("مسابقة أسئلة"),"phrase uses topic");
  ok(EtherAssistant.prepareQuestions("درس عربي").size()>=3,"prepare questions");
  ok(EtherAssistant.preparePoll("درس عربي").contains("نعم أو لا"),"poll yes no");
  ok(EtherAssistant.preparePlan("درس عربي").contains("لا يُعرض ولا يُنطق"),"plan approval note");
  ok(EtherAssistant.replySuggestions("شكرًا على الهدية","درس").get(0).contains("دعمك"),"reply gift first");
  ok(EtherAssistant.replySuggestions("ما هذا؟","").size()>=2,"reply question");
  ok(new HashSet<>(EtherAssistant.replySuggestions("سلام","سلام")).size()
     ==EtherAssistant.replySuggestions("سلام","سلام").size(),"reply dedupe");
  ok(EtherAssistant.silenceMoves("درس",200000).size()>=4,"silence moves");
  ok(EtherAssistant.silenceNote(200000).contains("طويل"),"silence note long");
  ok(EtherAssistant.silenceNote(10000).contains("يتحرك"),"silence note moving");
  String sum=EtherAssistant.afterSummary("درس","تقرير فعلي",Arrays.asList("لحظة جميلة"),
      Arrays.asList("سؤال باق"),"لم يُعرض بعد: الختام");
  ok(sum.contains("تقرير فعلي")&&sum.contains("لحظة جميلة")&&sum.contains("1"),"summary real data");
  ok(EtherAssistant.closingPhrase("درس عربي").contains("درس عربي"),"closing topic");
  ok(EtherAssistant.preparePhrases(null).size()>=5,"null topic safe");
  ok(EtherAssistant.replySuggestions(null,null).size()>=2,"null comment safe");
  System.out.println("EtherAssistantTest OK "+n);
 }
}
