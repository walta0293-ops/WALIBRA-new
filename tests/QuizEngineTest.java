import com.walibra.local.QuizEngine;
import com.walibra.local.QuizEngine.Question;
import com.walibra.local.QuizEngine.Team;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/**
 * اختبارات JVM لمحرك الأسئلة. التشغيل:
 *   javac -encoding UTF-8 -d /tmp/quiz-test \
 *     app/src/main/java/com/walibra/local/QuizEngine.java tests/QuizEngineTest.java
 *   java -cp /tmp/quiz-test QuizEngineTest
 * تطبع pass/fail لكل فحص وتخرج بكود غير صفري عند أي فشل.
 */
public class QuizEngineTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("pass - " + name);
        } else {
            failed++;
            System.out.println("FAIL - " + name);
        }
    }

    private static void checkThrows(String name, Runnable action) {
        boolean threw = false;
        try {
            action.run();
        } catch (RuntimeException e) {
            threw = true;
        }
        check(name, threw);
    }

    private static QuizEngine sample() {
        QuizEngine engine = new QuizEngine();
        engine.addQuestion(new Question("ما عاصمة اليمن؟",
                Arrays.asList("عدن", "صنعاء", "تعز", "الحديدة"), 1, "مدينة جبلية", 10));
        engine.addQuestion(new Question("كم عدد أيام الأسبوع؟",
                Arrays.asList("7", "5"), 0, "", 5));
        engine.addQuestion(new Question("أي لون ينتج من خلط الأزرق والأصفر؟",
                Arrays.asList("أحمر", "بنفسجي", "أخضر"), 2, "لون العشب", 15));
        return engine;
    }

    private static List<String> texts(QuizEngine engine) {
        List<String> result = new ArrayList<String>();
        for (Question q : engine.getQuestions()) result.add(q.getText());
        return result;
    }

    public static void main(String[] args) {
        // --- التحقق من صحة السؤال ---
        checkThrows("reject 1 option", () -> new Question("س؟", Arrays.asList("أ"), 0));
        checkThrows("reject 5 options", () -> new Question("س؟",
                Arrays.asList("أ", "ب", "ج", "د", "هـ"), 0));
        checkThrows("reject correctIndex out of range", () -> new Question("س؟",
                Arrays.asList("أ", "ب"), 2));
        checkThrows("reject blank question", () -> new Question("  ",
                Arrays.asList("أ", "ب"), 0));
        checkThrows("reject blank option", () -> new Question("س؟",
                Arrays.asList("أ", " "), 0));
        checkThrows("reject non-positive points", () -> new Question("س؟",
                Arrays.asList("أ", "ب"), 0, "", 0));
        Question defaults = new Question("س؟", Arrays.asList("أ", "ب"), 1);
        check("defaults: 10 points, empty hint",
                defaults.getPoints() == 10 && !defaults.hasHint());

        // --- محرك فارغ ---
        QuizEngine empty = new QuizEngine();
        check("empty: current null, index -1, progress 0/0",
                empty.current() == null && empty.getCurrentIndex() == -1
                        && "0/0".equals(empty.getProgressText()));
        check("empty: next/previous false", !empty.next() && !empty.previous());
        checkThrows("empty: reveal throws", empty::revealAnswer);

        // --- التنقّل ---
        QuizEngine engine = sample();
        check("starts at first question",
                engine.getCurrentIndex() == 0 && "1/3".equals(engine.getProgressText()));
        check("previous at start returns false", !engine.previous());
        check("next moves forward", engine.next() && engine.getCurrentIndex() == 1);
        check("next to last", engine.next() && !engine.hasNext());
        check("next at end returns false and stays",
                !engine.next() && engine.getCurrentIndex() == 2);
        check("previous moves back", engine.previous() && engine.getCurrentIndex() == 1);
        engine.goTo(0);
        check("goTo(0)", engine.getCurrentIndex() == 0);
        checkThrows("goTo out of range throws", () -> engine.goTo(3));

        // --- التلميح وكشف الإجابة ---
        check("hint of current", "مدينة جبلية".equals(engine.currentHint()));
        check("not revealed initially", !engine.isRevealed());
        checkThrows("checkAnswer before reveal is not a guessing oracle",
                () -> engine.checkAnswer(1));
        check("revealAnswer returns correct index and marks revealed",
                engine.revealAnswer() == 1 && engine.isRevealed());
        check("checkAnswer correct/wrong after reveal",
                engine.checkAnswer(1) && !engine.checkAnswer(0));
        engine.next();
        check("reveal state is per question", !engine.isRevealed() && engine.isRevealed(0));
        engine.previous();
        check("reveal persists when returning", engine.isRevealed());
        engine.hideAnswer();
        check("hideAnswer clears reveal", !engine.isRevealed());

        // --- العدّاد ---
        engine.setTimerDurationSeconds(3);
        check("timer reset to duration, stopped",
                engine.getRemainingSeconds() == 3 && !engine.isTimerRunning());
        check("tick while stopped does nothing", engine.tickSecond() == 3);
        engine.startTimer();
        check("tick while running decrements",
                engine.tickSecond() == 2 && engine.tickSecond() == 1);
        engine.pauseTimer();
        check("pause stops ticking", engine.tickSecond() == 1);
        engine.startTimer();
        check("timer reaches zero and stops",
                engine.tickSecond() == 0 && engine.isTimeUp() && !engine.isTimerRunning());
        check("tick at zero stays zero", engine.tickSecond() == 0);
        engine.next();
        check("navigation resets timer",
                engine.getRemainingSeconds() == 3 && !engine.isTimeUp());
        checkThrows("negative timer duration rejected",
                () -> engine.setTimerDurationSeconds(-1));

        // --- الفرق والنقاط والترتيب ---
        QuizEngine game = sample();
        game.addTeam("الأحمر");
        game.addTeam("الأزرق");
        check("re-adding team returns same team", game.getTeams().size() == 2);
        check("wrong answer: no points, no reveal, team locked out",
                !game.answerForTeam("الأحمر", 0)
                        && game.getTeam("الأحمر").getScore() == 0 && !game.isRevealed()
                        && game.hasTeamAttemptedCurrent("الأحمر"));
        check("same team cannot brute-force retry same question",
                !game.answerForTeam("الأحمر", 1)
                        && game.getTeam("الأحمر").getScore() == 0 && !game.isRevealed());
        check("correct answer by other team: points + reveal + lock",
                game.answerForTeam("الأزرق", 1)
                        && game.getTeam("الأزرق").getScore() == 10 && game.isRevealed()
                        && game.isCurrentLocked());
        check("same question cannot be awarded twice",
                game.awardCurrentQuestionTo("الأحمر") == 0
                        && game.getTeam("الأحمر").getScore() == 0);
        check("answer after lock returns false even if correct",
                !game.answerForTeam("الأحمر", 1));
        game.next();
        check("award next question to other team",
                game.awardCurrentQuestionTo("الأحمر") == 5
                        && game.getTeam("الأحمر").getScore() == 5);
        check("addPoints creates team and can deduct",
                game.addPoints("الأخضر", 20) == 20 && game.addPoints("الأخضر", -5) == 15);
        List<Team> ranking = game.getRanking();
        check("ranking sorted by score desc",
                ranking.size() == 3
                        && "الأخضر".equals(ranking.get(0).getName())
                        && "الأزرق".equals(ranking.get(1).getName())
                        && "الأحمر".equals(ranking.get(2).getName()));
        check("leader is top team", game.leader() == ranking.get(0));
        game.addPoints("الأزرق", 5); // يتعادل مع الأخضر بـ15 (10+5)
        ranking = game.getRanking();
        check("tie broken alphabetically by name",
                ranking.get(0).getScore() == 15 && ranking.get(1).getScore() == 15
                        && ranking.get(0).getName().compareTo(ranking.get(1).getName()) < 0);
        game.resetScores();
        check("resetScores zeroes and allows re-award",
                game.getTeam("الأحمر").getScore() == 0
                        && game.awardCurrentQuestionTo("الأحمر") == 5);
        checkThrows("blank team name rejected", () -> game.addTeam(" "));

        // --- الخلط ببذرة ---
        QuizEngine a = sample();
        QuizEngine b = sample();
        a.shuffleQuestions(42L);
        b.shuffleQuestions(42L);
        check("shuffleQuestions deterministic for same seed",
                texts(a).equals(texts(b)));
        check("shuffleQuestions is a permutation",
                new HashSet<String>(texts(a)).equals(new HashSet<String>(texts(sample()))));
        check("shuffle resets to first question", a.getCurrentIndex() == 0);

        QuizEngine c = sample();
        QuizEngine d = sample();
        c.shuffleOptions(7L);
        d.shuffleOptions(7L);
        boolean sameOptions = true;
        boolean correctPreserved = true;
        List<Question> original = sample().getQuestions();
        for (int i = 0; i < c.size(); i++) {
            sameOptions &= c.getQuestions().get(i).getOptions()
                    .equals(d.getQuestions().get(i).getOptions());
            correctPreserved &= c.getQuestions().get(i).getCorrectOption()
                    .equals(original.get(i).getCorrectOption());
            correctPreserved &= new HashSet<String>(c.getQuestions().get(i).getOptions())
                    .equals(new HashSet<String>(original.get(i).getOptions()));
        }
        check("shuffleOptions deterministic for same seed", sameOptions);
        check("shuffleOptions preserves correct option text", correctPreserved);

        // --- التصدير/الاستيراد النصي ---
        QuizEngine tricky = new QuizEngine();
        tricky.addQuestion(new Question("سؤال فيه | و \\ وسطر\nجديد؟",
                Arrays.asList("خيار|أ", "خيار\\ب"), 1, "تلميح|سري", 20));
        tricky.addQuestion(new Question("بدون تلميح؟",
                Arrays.asList("أ", "ب", "ج", "د"), 3, "", 5));
        String exported = tricky.exportText();
        QuizEngine restored = QuizEngine.fromText(exported);
        check("export/import round-trip size", restored.size() == 2);
        Question r0 = restored.getQuestions().get(0);
        check("round-trip preserves escaping, hint, points, correct",
                "سؤال فيه | و \\ وسطر\nجديد؟".equals(r0.getText())
                        && r0.getOptions().equals(Arrays.asList("خيار|أ", "خيار\\ب"))
                        && "تلميح|سري".equals(r0.getHint())
                        && r0.getPoints() == 20 && r0.getCorrectIndex() == 1);
        Question r1 = restored.getQuestions().get(1);
        check("round-trip 4 options, empty hint",
                r1.getOptions().size() == 4 && r1.getCorrectIndex() == 3 && !r1.hasHint());
        check("re-export is identical", exported.equals(restored.exportText()));

        QuizEngine imported = QuizEngine.fromText(
                "# تعليق\n"
                + "\n"
                + "10|2|ما عاصمة اليمن؟|عدن|صنعاء|||مدينة جبلية\n"
                + "5|1|كم عدد أيام الأسبوع؟|7|5\n");
        check("import skips comments/blanks, accepts short form",
                imported.size() == 2
                        && imported.getQuestions().get(0).getOptions().size() == 2
                        && "مدينة جبلية".equals(imported.getQuestions().get(0).getHint())
                        && imported.getQuestions().get(1).getCorrectIndex() == 0);
        check("importText returns count and appends",
                imported.importText("5|2|س؟|أ|ب\n") == 1 && imported.size() == 3);

        checkThrows("import rejects bad points", () -> QuizEngine.fromText("x|1|س؟|أ|ب\n"));
        checkThrows("import rejects correct out of range",
                () -> QuizEngine.fromText("5|3|س؟|أ|ب\n"));
        checkThrows("import rejects too few fields", () -> QuizEngine.fromText("5|1|س؟|أ\n"));
        checkThrows("import rejects empty option before filled option",
                () -> QuizEngine.fromText("5|1|س؟|أ|ب||د|تلميح\n"));
        boolean lineNumberInMessage = false;
        try {
            QuizEngine.fromText("5|1|س؟|أ|ب\n5|9|س؟|أ|ب\n");
        } catch (IllegalArgumentException e) {
            lineNumberInMessage = e.getMessage() != null && e.getMessage().contains("line 2");
        }
        check("import error names the line number", lineNumberInMessage);

        
        // Invalid team must not consume award or reveal.
        QuizEngine guard = sample();
        boolean guardThrew = false;
        try { guard.answerForTeam(" ", guard.current().getCorrectIndex()); }
        catch (RuntimeException e) { guardThrew = true; }
        check("blank team rejected without consuming award",
                guardThrew && !guard.isCurrentAwarded() && !guard.isRevealed()
                        && guard.awardCurrentQuestionTo("Red") > 0);
        // shuffleOptions preserves progress and award.
        QuizEngine sh = sample();
        sh.awardCurrentQuestionTo("Red"); sh.next();
        sh.shuffleOptions(7);
        check("shuffleOptions preserves index/award",
                sh.getCurrentIndex() == 1 && sh.isCurrentAwarded() == false);
        sh.previous();
        check("shuffleOptions no double award", sh.awardCurrentQuestionTo("Red") == 0);
        // --- بند 16/18: كشف مؤقّت، قفل، حدود نقاط وأحجام ---
        QuizEngine pub = sample();
        QuizEngine.PublicQuestion pq = pub.currentPublic();
        check("public view hides correct answer and hint before reveal",
                pq != null && pq.getRevealedCorrectIndex() == -1 && !pq.isRevealed()
                        && pq.getOptions().size() == 4 && pq.getPoints() == 10
                        && !pq.toString().contains("correct"));
        check("question toString does not leak correct index",
                !pub.current().toString().contains("correct"));
        pub.revealAnswer();
        check("public view shows correct only after reveal",
                pub.currentPublic().getRevealedCorrectIndex() == 1);
        check("no points after reveal (answer already known)",
                pub.awardCurrentQuestionTo("Red") == 0);
        pub.hideAnswer();
        check("hideAnswer does not unlock points/answers",
                pub.isCurrentLocked() && pub.awardCurrentQuestionTo("Red") == 0
                        && !pub.answerForTeam("Red", 1));
        pub.resetScores();
        check("resetScores starts a new round (unlock + re-award)",
                !pub.isCurrentLocked() && pub.awardCurrentQuestionTo("Red") == 10);
        check("public list hides unrevealed answers",
                pub.getPublicQuestions().get(1).getRevealedCorrectIndex() == -1);

        QuizEngine timed = sample();
        timed.setTimerDurationSeconds(1);
        timed.startTimer();
        timed.tickSecond();
        check("no answer/points after time up",
                timed.isTimeUp() && !timed.answerForTeam("Red", 1)
                        && timed.awardCurrentQuestionTo("Red") == 0
                        && (timed.getTeam("Red") == null
                                || timed.getTeam("Red").getScore() == 0));
        checkThrows("timer duration capped",
                () -> timed.setTimerDurationSeconds(QuizEngine.MAX_TIMER_SECONDS + 1));
        checkThrows("choice index out of range rejected",
                () -> sample().answerForTeam("Red", 99));

        QuizEngine bounds = sample();
        checkThrows("addPoints delta capped",
                () -> bounds.addPoints("Red", QuizEngine.MAX_POINTS_DELTA + 1));
        check("rejected addPoints creates no team", bounds.getTeam("Red") == null);
        bounds.addPoints("Red", QuizEngine.MAX_POINTS_DELTA);
        checkThrows("score cap enforced without partial change",
                () -> {
                    for (int i = 0; i < 200; i++) {
                        bounds.addPoints("Red", QuizEngine.MAX_POINTS_DELTA);
                    }
                });
        check("score never exceeds cap",
                bounds.getTeam("Red").getScore() <= QuizEngine.MAX_SCORE);
        checkThrows("oversized question text rejected", () -> new Question(
                "س".repeat(QuizEngine.MAX_QUESTION_CHARS + 1),
                Arrays.asList("أ", "ب"), 0));
        checkThrows("oversized option rejected", () -> new Question("س؟",
                Arrays.asList("أ".repeat(QuizEngine.MAX_OPTION_CHARS + 1), "ب"), 0));
        checkThrows("oversized hint rejected", () -> new Question("س؟",
                Arrays.asList("أ", "ب"), 0,
                "ت".repeat(QuizEngine.MAX_HINT_CHARS + 1), 10));
        QuizEngine many = new QuizEngine();
        List<Question> bulk = new ArrayList<Question>();
        for (int i = 0; i < QuizEngine.MAX_QUESTIONS + 1; i++) {
            bulk.add(new Question("س" + i + "؟", Arrays.asList("أ", "ب"), 0));
        }
        checkThrows("question count capped atomically",
                () -> many.addQuestions(bulk));
        check("rejected bulk add added nothing", many.size() == 0);
        QuizEngine teamCap = new QuizEngine();
        for (int i = 0; i < QuizEngine.MAX_TEAMS; i++) teamCap.addTeam("t" + i);
        checkThrows("team count capped", () -> teamCap.addTeam("one-too-many"));

        System.out.println("---");
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.out.println("FAIL");
            System.exit(1);
        }
        System.out.println("ALL TESTS PASSED");
    }
}
