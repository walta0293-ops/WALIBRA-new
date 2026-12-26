import com.walibra.local.*;
import java.util.*;
public class BroadcastImprovementsTest{
 static int n=0; static void ok(boolean c,String m){n++;if(!c)throw new AssertionError(m);}
 public static void main(String[] a){
  ok(BroadcastImprovements.HOME_PRIMARY.length==2,"home two");
  ok(BroadcastImprovements.PHRASES.length==8&&BroadcastImprovements.PHRASE_LABELS.length==8,"phrases");
  ok(BroadcastImprovements.nextCalmBg("rain").equals("none"),"bg cycle");
  ok(BroadcastImprovements.tickerText("  ").contains("أهلًا"),"ticker default");
  ok(BroadcastImprovements.tickerText(" خبر ").equals("خبر"),"ticker trim");
  List<String> names=BroadcastImprovements.raffleNames("أحمد، سارة, أحمد\nخالد");
  ok(names.size()==3,"raffle dedupe "+names);
  ok(names.contains(BroadcastImprovements.rafflePick(names,42)),"raffle pick");
  ok(BroadcastImprovements.pollPercent(3,4)==75,"poll pct");
  ok(BroadcastImprovements.pollText("",3,1).contains("75"),"poll text");
  ok(BroadcastImprovements.volumeAction(true,false).equals("next"),"vol up");
  ok(BroadcastImprovements.volumeAction(false,false).equals("emergency"),"vol down");
  ok(BroadcastImprovements.volumeAction(true,true).equals("show"),"vol show");
  ok(BroadcastImprovements.clampRate(9)==2f&&BroadcastImprovements.clampPitch(0)==0.5f,"clamp tts");
  ok(BroadcastImprovements.fontScale(true)>1f,"font");
  String r=BroadcastImprovements.report(1000,61000,Arrays.asList("بدأ","انقطع"),2,3,1,false);
  ok(r.contains("مشاهد أُرسلت: 2")&&r.contains("انقطع")&&r.contains("لا أرقام مخترعة"),"report");
  System.out.println("BroadcastImprovementsTest OK "+n);
 }
}
