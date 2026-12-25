package com.walibra.local;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * محرك فقرة أسئلة خالص (Pure Java — بدون أي اعتماد على Android).
 *
 * <p>يدعم: أسئلة بخيارات من 2 إلى 4 مع إجابة صحيحة وتلميح ونقاط،
 * تنقّلًا تالٍ/سابق، عدّادًا تنازليًا، كشف الإجابة، فرقًا ونقاطًا وترتيبًا،
 * خلطًا اختياريًا ببذرة (seed) للأسئلة و/أو الخيارات، وتصديرًا/استيرادًا نصيًا.</p>
 *
 * <h2>صيغة النص (سطر لكل سؤال)</h2>
 * <pre>
 * points|correct|question|option1|option2|option3|option4|hint
 * </pre>
 * <ul>
 *   <li>{@code points}: عدد صحيح موجب (نقاط السؤال).</li>
 *   <li>{@code correct}: رقم الإجابة الصحيحة بدءًا من 1 (1..عدد الخيارات).</li>
 *   <li>{@code option3} و{@code option4} قد يكونان فارغين (سؤال بخيارين أو ثلاثة)،
 *       لكن لا يجوز أن يكون option3 فارغًا وoption4 ممتلئًا.</li>
 *   <li>{@code hint}: التلميح، وقد يكون فارغًا.</li>
 *   <li>التصدير يكتب دائمًا الحقول الثمانية. الاستيراد يقبل أيضًا صيغة مختصرة
 *       من 5 إلى 7 حقول (كل ما بعد السؤال خيارات، وبدون تلميح).</li>
 *   <li>الأسطر الفارغة والأسطر التي تبدأ بـ {@code #} تُتجاهل عند الاستيراد.</li>
 *   <li>الهروب (escaping) داخل أي حقل: {@code \|} لعلامة |، و{@code \\} لشرطة مائلة،
 *       و{@code \n} لسطر جديد، و{@code \r} لرجوع عربة.</li>
 * </ul>
 * مثال:
 * <pre>
 * # أسئلة عامة
 * 10|2|ما عاصمة اليمن؟|عدن|صنعاء|||مدينة جبلية
 * 5|1|كم عدد أيام الأسبوع؟|7|5|6|8|
 * </pre>
 *
 * <p>هذه الكلاسات ليست آمنة للخيوط (not thread-safe)؛ تُستخدم من خيط واحد
 * (عادة خيط الواجهة).</p>
 */
public final class QuizEngine {

    /** حدود صلبة ضد التلاعب واستنزاف الذاكرة (بند فحص 16/18). */
    public static final int MAX_QUESTIONS = 1000;
    public static final int MAX_TEAMS = 128;
    public static final int MAX_QUESTION_CHARS = 2000;
    public static final int MAX_OPTION_CHARS = 500;
    public static final int MAX_HINT_CHARS = 1000;
    public static final int MAX_TEAM_NAME_CHARS = 100;
    public static final int MAX_POINTS_PER_QUESTION = 100000;
    /** أكبر تعديل يدوي واحد للنقاط عبر {@link #addPoints}. */
    public static final int MAX_POINTS_DELTA = 100000;
    /** سقف مطلق لمجموع نقاط أي فريق (موجبًا أو سالبًا). */
    public static final int MAX_SCORE = 10000000;
    public static final int MAX_TIMER_SECONDS = 3600;

    /** سؤال واحد: نص، 2-4 خيارات، مؤشر إجابة صحيحة (بدءًا من 0)، تلميح، نقاط. */
    public static final class Question {
        private final String text;
        private final List<String> options;
        private final int correctIndex;
        private final String hint;
        private final int points;

        public Question(String text, List<String> options, int correctIndex,
                        String hint, int points) {
            if (text == null || text.trim().isEmpty()) {
                throw new IllegalArgumentException("question text must not be blank");
            }
            if (text.length() > MAX_QUESTION_CHARS) {
                throw new IllegalArgumentException(
                        "question text too long: " + text.length());
            }
            if (hint != null && hint.length() > MAX_HINT_CHARS) {
                throw new IllegalArgumentException("hint too long: " + hint.length());
            }
            if (options == null || options.size() < 2 || options.size() > 4) {
                throw new IllegalArgumentException("question must have 2 to 4 options");
            }
            List<String> copy = new ArrayList<String>(4);
            for (String option : options) {
                if (copy.size() >= 4) throw new IllegalArgumentException("question must have 2 to 4 options");
                if (option == null || option.trim().isEmpty()) {
                    throw new IllegalArgumentException("option must not be blank");
                }
                if (option.length() > MAX_OPTION_CHARS) {
                    throw new IllegalArgumentException(
                            "option too long: " + option.length());
                }
                copy.add(option);
            }
            if (correctIndex < 0 || correctIndex >= copy.size()) {
                throw new IllegalArgumentException(
                        "correctIndex out of range: " + correctIndex);
            }
            if (points <= 0 || points > MAX_POINTS_PER_QUESTION) {
                throw new IllegalArgumentException("points must be positive: " + points);
            }
            this.text = text;
            this.options = Collections.unmodifiableList(copy);
            this.correctIndex = correctIndex;
            this.hint = hint == null ? "" : hint;
            this.points = points;
        }

        /** منشئ مختصر: بدون تلميح، و10 نقاط افتراضيًا. */
        public Question(String text, List<String> options, int correctIndex) {
            this(text, options, correctIndex, "", 10);
        }

        public String getText() { return text; }
        public List<String> getOptions() { return options; }
        /**
         * للمضيف فقط (تأليف/حفظ/خلط): لا يُرسَل إلى الجمهور أو جهاز
         * المستقبِل قبل الكشف؛ للعرض استخدم {@link PublicQuestion}.
         */
        public int getCorrectIndex() { return correctIndex; }
        /** للمضيف فقط؛ انظر {@link #getCorrectIndex()}. */
        public String getCorrectOption() { return options.get(correctIndex); }
        public String getHint() { return hint; }
        public boolean hasHint() { return !hint.trim().isEmpty(); }
        public int getPoints() { return points; }
        public boolean isCorrect(int choiceIndex) { return choiceIndex == correctIndex; }

        @Override public String toString() {
            // لا تكشف الإجابة الصحيحة في السجلات/التشخيص.
            return "Question{" + points + "pts, \"" + text + "\" " + options + "}";
        }
    }

    /**
     * عرض آمن للجمهور/جهاز المستقبِل: نص وخيارات ونقاط فقط، بلا إجابة
     * صحيحة ولا تلميح. {@link #getRevealedCorrectIndex()} يعيد -1 حتى
     * يكشف المضيف الإجابة، وعندها فقط يحمل مؤشرها.
     */
    public static final class PublicQuestion {
        private final String text;
        private final List<String> options;
        private final int points;
        private final int revealedCorrectIndex;

        private PublicQuestion(Question q, boolean revealed) {
            this.text = q.text;
            this.options = q.options;
            this.points = q.points;
            this.revealedCorrectIndex = revealed ? q.correctIndex : -1;
        }

        public String getText() { return text; }
        public List<String> getOptions() { return options; }
        public int getPoints() { return points; }
        public boolean isRevealed() { return revealedCorrectIndex >= 0; }
        /** مؤشر الإجابة بعد الكشف فقط، أو -1 قبله. */
        public int getRevealedCorrectIndex() { return revealedCorrectIndex; }

        @Override public String toString() {
            return "PublicQuestion{" + points + "pts, \"" + text + "\" " + options + "}";
        }
    }

    /** فريق ونقاطه. النقاط تُغيَّر عبر المحرك فقط. */
    public static final class Team {
        private final String name;
        private int score;

        private Team(String name) { this.name = name; }

        public String getName() { return name; }
        public int getScore() { return score; }

        @Override public String toString() { return name + ": " + score; }
    }

    private final List<Question> questions = new ArrayList<Question>();
    private final Map<String, Team> teams = new LinkedHashMap<String, Team>();
    private final Set<Integer> revealed = new HashSet<Integer>();
    private final Set<Integer> awarded = new HashSet<Integer>();
    /** أسئلة مقفلة: مُنحت أو كُشفت إجابتها؛ لا نقاط ولا إجابات بعدها. */
    private final Set<Integer> locked = new HashSet<Integer>();
    /** محاولات كل سؤال بحسب اسم الفريق: محاولة واحدة لكل فريق. */
    private final Map<Integer, Set<String>> attempts =
            new LinkedHashMap<Integer, Set<String>>();
    private int currentIndex = -1;

    // العدّاد التنازلي (بالثواني). المضيف يستدعي tickSecond() كل ثانية.
    private int timerDurationSeconds = 30;
    private int remainingSeconds = 30;
    private boolean timerRunning = false;

    public QuizEngine() { }

    public QuizEngine(List<Question> initialQuestions) {
        addQuestions(initialQuestions);
    }

    // ---------------------------------------------------------------- الأسئلة

    public void addQuestion(Question question) {
        if (question == null) throw new IllegalArgumentException("question == null");
        if (questions.size() >= MAX_QUESTIONS) {
            throw new IllegalArgumentException("too many questions: " + MAX_QUESTIONS);
        }
        questions.add(question);
        if (currentIndex < 0) currentIndex = 0;
    }

    public void addQuestions(List<Question> toAdd) {
        if (toAdd == null) throw new IllegalArgumentException("questions == null");
        List<Question> copy = new ArrayList<Question>();
        for (Question q : toAdd) {
            if (q == null) throw new IllegalArgumentException("question == null");
            if (copy.size() >= MAX_QUESTIONS) {
                throw new IllegalArgumentException("too many questions: " + MAX_QUESTIONS);
            }
            copy.add(q);
        }
        if (questions.size() + copy.size() > MAX_QUESTIONS) {
            throw new IllegalArgumentException("too many questions: " + MAX_QUESTIONS);
        }
        for (Question q : copy) addQuestion(q);
    }

    public void clearQuestions() {
        questions.clear();
        revealed.clear();
        awarded.clear();
        locked.clear();
        attempts.clear();
        currentIndex = -1;
        resetTimer();
    }

    public int size() { return questions.size(); }
    public boolean isEmpty() { return questions.isEmpty(); }
    public List<Question> getQuestions() {
        return Collections.unmodifiableList(new ArrayList<Question>(questions));
    }

    /** مؤشر السؤال الحالي بدءًا من 0، أو -1 إذا لا أسئلة. */
    public int getCurrentIndex() { return currentIndex; }

    /** السؤال الحالي، أو null إذا لا أسئلة. */
    public Question current() {
        return currentIndex < 0 ? null : questions.get(currentIndex);
    }

    /** العرض الآمن للسؤال الحالي للجمهور، أو null إذا لا أسئلة. */
    public PublicQuestion currentPublic() {
        Question q = current();
        return q == null ? null : new PublicQuestion(q, isRevealed());
    }

    /** عروض آمنة لكل الأسئلة (بلا إجابات قبل كشف كل سؤال). */
    public List<PublicQuestion> getPublicQuestions() {
        List<PublicQuestion> out = new ArrayList<PublicQuestion>(questions.size());
        for (int i = 0; i < questions.size(); i++) {
            out.add(new PublicQuestion(questions.get(i), revealed.contains(i)));
        }
        return Collections.unmodifiableList(out);
    }

    private Question requireCurrent() {
        Question q = current();
        if (q == null) throw new IllegalStateException("no questions");
        return q;
    }

    // ---------------------------------------------------------------- التنقّل

    public boolean hasNext() { return currentIndex >= 0 && currentIndex < questions.size() - 1; }
    public boolean hasPrevious() { return currentIndex > 0; }

    /** ينتقل للسؤال التالي ويعيد ضبط العدّاد. يعيد false عند آخر سؤال. */
    public boolean next() {
        if (!hasNext()) return false;
        currentIndex++;
        resetTimer();
        return true;
    }

    /** ينتقل للسؤال السابق ويعيد ضبط العدّاد. يعيد false عند أول سؤال. */
    public boolean previous() {
        if (!hasPrevious()) return false;
        currentIndex--;
        resetTimer();
        return true;
    }

    public void goTo(int index) {
        if (index < 0 || index >= questions.size()) {
            throw new IndexOutOfBoundsException(
                    "index " + index + " of " + questions.size() + " questions");
        }
        currentIndex = index;
        resetTimer();
    }

    /** نص التقدم مثل "3/10"، أو "0/0" إذا لا أسئلة. */
    public String getProgressText() {
        return (currentIndex + 1) + "/" + questions.size();
    }

    // ------------------------------------------------------- الإجابة والتلميح

    /**
     * فحص إجابة بعد الكشف/القفل فقط. قبل ذلك يرمي IllegalStateException
     * حتى لا يكون أوراكل تخمين يكشف الصحيحة بمحاولات متكررة؛ مسار
     * الإجابة أثناء اللعب هو {@link #answerForTeam(String, int)}.
     */
    public boolean checkAnswer(int choiceIndex) {
        Question q = requireCurrent();
        if (!locked.contains(currentIndex)) {
            throw new IllegalStateException(
                    "answer is not revealed yet; use answerForTeam");
        }
        return q.isCorrect(choiceIndex);
    }

    /** يكشف إجابة السؤال الحالي ويعيد مؤشرها (بدءًا من 0). حالة الكشف تبقى لكل سؤال. */
    public int revealAnswer() {
        Question q = requireCurrent();
        revealed.add(currentIndex);
        locked.add(currentIndex); // بعد الكشف لا نقاط ولا إجابات
        return q.getCorrectIndex();
    }

    /** إخفاء بصري فقط: لا يفتح القفل ولا يعيد حق النقاط/الإجابة. */
    public void hideAnswer() {
        requireCurrent();
        revealed.remove(currentIndex);
    }

    public boolean isRevealed() {
        return currentIndex >= 0 && revealed.contains(currentIndex);
    }

    public boolean isRevealed(int index) { return revealed.contains(index); }

    /** هل السؤال الحالي مقفل (مُنح أو كُشف) فلا يقبل إجابة/نقاطًا؟ */
    public boolean isCurrentLocked() {
        return currentIndex >= 0 && locked.contains(currentIndex);
    }

    public boolean isLocked(int index) { return locked.contains(index); }

    /** هل استنفد هذا الفريق محاولته الوحيدة على السؤال الحالي؟ */
    public boolean hasTeamAttemptedCurrent(String teamName) {
        if (teamName == null || currentIndex < 0) return false;
        Set<String> tried = attempts.get(currentIndex);
        return tried != null && tried.contains(teamName.trim());
    }

    /** تلميح السؤال الحالي (قد يكون فارغًا). */
    public String currentHint() { return requireCurrent().getHint(); }

    // ---------------------------------------------------------------- العدّاد

    /** يضبط مدة العدّاد لكل سؤال (ثوانٍ، 0 = بلا عدّاد) ويعيد ضبطه موقوفًا. */
    public void setTimerDurationSeconds(int seconds) {
        if (seconds < 0 || seconds > MAX_TIMER_SECONDS) {
            throw new IllegalArgumentException(
                    "seconds out of range 0.." + MAX_TIMER_SECONDS + ": " + seconds);
        }
        timerDurationSeconds = seconds;
        resetTimer();
    }

    public int getTimerDurationSeconds() { return timerDurationSeconds; }
    public int getRemainingSeconds() { return remainingSeconds; }
    public boolean isTimerRunning() { return timerRunning; }
    public boolean isTimeUp() { return timerDurationSeconds > 0 && remainingSeconds <= 0; }

    public void startTimer() { if (timerDurationSeconds > 0 && remainingSeconds > 0) timerRunning = true; }
    public void pauseTimer() { timerRunning = false; }

    /** يعيد العدّاد إلى مدته الكاملة ويوقفه. يُستدعى تلقائيًا عند التنقّل. */
    public void resetTimer() {
        remainingSeconds = timerDurationSeconds;
        timerRunning = false;
    }

    /**
     * ينقص ثانية واحدة إن كان العدّاد يعمل، ويوقف عند الصفر.
     * يعيد الثواني المتبقية. المضيف يستدعيه مرة كل ثانية.
     */
    public int tickSecond() {
        if (timerRunning && remainingSeconds > 0) {
            remainingSeconds--;
            if (remainingSeconds == 0) timerRunning = false;
        }
        return remainingSeconds;
    }

    // ------------------------------------------------------------- الفرق والنقاط

    /** يضيف فريقًا (أو يعيد الموجود بنفس الاسم). */
    public Team addTeam(String name) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("team name must not be blank");
        }
        String key = name.trim();
        if (key.length() > MAX_TEAM_NAME_CHARS) {
            throw new IllegalArgumentException("team name too long: " + key.length());
        }
        Team team = teams.get(key);
        if (team == null) {
            if (teams.size() >= MAX_TEAMS) {
                throw new IllegalArgumentException("too many teams: " + MAX_TEAMS);
            }
            team = new Team(key);
            teams.put(key, team);
        }
        return team;
    }

    public boolean removeTeam(String name) { return name != null && teams.remove(name.trim()) != null; }
    public Team getTeam(String name) { return name == null ? null : teams.get(name.trim()); }
    public List<Team> getTeams() {
        return Collections.unmodifiableList(new ArrayList<Team>(teams.values()));
    }

    /**
     * تعديل يدوي من المضيف (قد يكون سالبًا للخصم) بحدود صلبة:
     * |delta| ≤ {@link #MAX_POINTS_DELTA} والمجموع ضمن ±{@link #MAX_SCORE}.
     * عند الرفض لا يتغيّر شيء ولا يُنشأ فريق جديد.
     */
    public int addPoints(String teamName, int delta) {
        if (delta > MAX_POINTS_DELTA || delta < -MAX_POINTS_DELTA) {
            throw new IllegalArgumentException(
                    "points delta out of range: " + delta);
        }
        if (teamName == null || teamName.trim().isEmpty()
                || teamName.trim().length() > MAX_TEAM_NAME_CHARS) {
            throw new IllegalArgumentException("team name must not be blank or too long");
        }
        Team existing = teams.get(teamName.trim());
        long next = (long) (existing == null ? 0 : existing.score) + delta;
        if (next > MAX_SCORE || next < -MAX_SCORE) {
            throw new IllegalArgumentException("score out of range: " + next);
        }
        Team team = addTeam(teamName);
        team.score = (int) next;
        return team.score;
    }

    /** جولة جديدة: تصفير النقاط وفتح كل الأسئلة (كشف/قفل/محاولات). */
    public void resetScores() {
        for (Team team : teams.values()) team.score = 0;
        awarded.clear();
        revealed.clear();
        locked.clear();
        attempts.clear();
    }

    /**
     * يمنح نقاط السؤال الحالي لفريق. كل سؤال يُمنح مرة واحدة فقط
     * (حتى تُصفَّر النقاط أو تُخلط الأسئلة).
     * يعيد النقاط الممنوحة، أو 0 إن كان السؤال قد مُنح من قبل.
     */
    public int awardCurrentQuestionTo(String teamName) {
        Question q = requireCurrent();
        addTeam(teamName); // validate before consuming the award
        if (locked.contains(currentIndex) || awarded.contains(currentIndex)) return 0;
        if (isTimeUp()) return 0; // انتهى الوقت: لا نقاط بعدها
        addPoints(teamName, q.getPoints());
        awarded.add(currentIndex);
        locked.add(currentIndex);
        return q.getPoints();
    }

    public boolean isCurrentAwarded() {
        return currentIndex >= 0 && awarded.contains(currentIndex);
    }

    /**
     * إجابة فريق على السؤال الحالي: إن صحّت، يكشف الإجابة ويمنح النقاط
     * (مرة واحدة للسؤال) ويعيد true؛ وإن أخطأت يعيد false دون نقاط أو كشف.
     */
    public boolean answerForTeam(String teamName, int choiceIndex) {
        Question q = requireCurrent();
        if (choiceIndex < 0 || choiceIndex >= q.getOptions().size()) {
            throw new IllegalArgumentException(
                    "choiceIndex out of range: " + choiceIndex);
        }
        if (teamName == null || teamName.trim().isEmpty()
                || teamName.trim().length() > MAX_TEAM_NAME_CHARS) {
            throw new IllegalArgumentException("team name must not be blank or too long");
        }
        String key = teamName.trim();
        // تحقق مسبق حتى لا تُستهلك المحاولة عند رفض إداري (سقف فرق/نقاط).
        Team existing = teams.get(key);
        if (existing == null && teams.size() >= MAX_TEAMS) {
            throw new IllegalArgumentException("too many teams: " + MAX_TEAMS);
        }
        if (existing != null
                && (long) existing.score + q.getPoints() > MAX_SCORE) {
            throw new IllegalArgumentException("score out of range");
        }
        if (locked.contains(currentIndex) || isTimeUp()) return false;
        Set<String> tried = attempts.get(currentIndex);
        if (tried != null && tried.contains(key)) return false; // محاولة واحدة
        if (tried == null) {
            tried = new HashSet<String>();
            attempts.put(currentIndex, tried);
        }
        tried.add(key);
        if (!q.isCorrect(choiceIndex)) return false;
        // صحيحة: منح مرة واحدة ثم كشف وقفل. addTeam داخل المنح يتحقق
        // من سقف الفرق قبل استهلاك المنح.
        int granted = awardCurrentQuestionTo(key);
        revealAnswer();
        return granted > 0;
    }

    /** الفرق مرتبة تنازليًا بالنقاط، وعند التعادل أبجديًا بالاسم. */
    public List<Team> getRanking() {
        List<Team> ranking = new ArrayList<Team>(teams.values());
        Collections.sort(ranking, new Comparator<Team>() {
            @Override public int compare(Team a, Team b) {
                int byScore = Integer.compare(b.score, a.score);
                return byScore != 0 ? byScore : a.name.compareTo(b.name);
            }
        });
        return Collections.unmodifiableList(ranking);
    }

    /** الفريق المتصدر، أو null إذا لا فرق. */
    public Team leader() {
        List<Team> ranking = getRanking();
        return ranking.isEmpty() ? null : ranking.get(0);
    }

    // ------------------------------------------------------------------- الخلط

    /**
     * يخلط ترتيب الأسئلة ببذرة: نفس البذرة ونفس الأسئلة تعطي نفس الترتيب دائمًا.
     * يعيد المؤشر للأول ويمسح حالتي الكشف والمنح، ويعيد ضبط العدّاد.
     */
    public void shuffleQuestions(long seed) {
        Collections.shuffle(questions, new Random(seed));
        afterShuffle();
    }

    /**
     * يخلط خيارات كل سؤال ببذرة (مع تحديث مؤشر الإجابة الصحيحة)،
     * دون تغيير ترتيب الأسئلة. نفس البذرة تعطي نفس النتيجة دائمًا.
     */
    public void shuffleOptions(long seed) {
        Random random = new Random(seed);
        for (int i = 0; i < questions.size(); i++) {
            Question q = questions.get(i);
            // خلط المؤشرات (لا النصوص) حتى تبقى الإجابة الصحيحة دقيقة
            // حتى لو تكرر نص خيارين.
            List<Integer> order = new ArrayList<Integer>();
            for (int j = 0; j < q.getOptions().size(); j++) order.add(j);
            Collections.shuffle(order, random);
            List<String> options = new ArrayList<String>(order.size());
            int newCorrect = -1;
            for (int j = 0; j < order.size(); j++) {
                options.add(q.getOptions().get(order.get(j)));
                if (order.get(j) == q.getCorrectIndex()) newCorrect = j;
            }
            questions.set(i, new Question(q.getText(), options,
                    newCorrect, q.getHint(), q.getPoints()));
        }
        // Question order unchanged: keep index/revealed/awarded, reset timer only.
        resetTimer();
    }

    /** يخلط الأسئلة والخيارات معًا ببذرة واحدة. */
    public void shuffle(long seed) {
        shuffleQuestions(seed);
        shuffleOptions(seed + 1);
    }

    private void afterShuffle() {
        revealed.clear();
        awarded.clear();
        locked.clear();
        attempts.clear();
        currentIndex = questions.isEmpty() ? -1 : 0;
        resetTimer();
    }

    // ------------------------------------------------------- التصدير/الاستيراد

    /** يصدّر الأسئلة نصًا: سطر لكل سؤال بالصيغة الموثقة أعلى الكلاس. */
    public String exportText() {
        StringBuilder sb = new StringBuilder();
        for (Question q : questions) {
            sb.append(q.getPoints()).append('|')
              .append(q.getCorrectIndex() + 1).append('|')
              .append(escape(q.getText()));
            for (int i = 0; i < 4; i++) {
                sb.append('|');
                if (i < q.getOptions().size()) sb.append(escape(q.getOptions().get(i)));
            }
            sb.append('|').append(escape(q.getHint())).append('\n');
        }
        return sb.toString();
    }

    /** يستورد أسئلة من نص بالصيغة الموثقة ويضيفها. يعيد عدد الأسئلة المستوردة. */
    public int importText(String text) {
        List<Question> parsed = parseQuestions(text);
        addQuestions(parsed);
        return parsed.size();
    }

    /** ينشئ محركًا جديدًا من نص بالصيغة الموثقة. */
    public static QuizEngine fromText(String text) {
        QuizEngine engine = new QuizEngine();
        engine.importText(text);
        return engine;
    }

    /**
     * يحلّل نصًا بالصيغة الموثقة إلى قائمة أسئلة.
     * يرمي IllegalArgumentException مع رقم السطر عند أي سطر خاطئ.
     */
    public static List<Question> parseQuestions(String text) {
        if (text == null) throw new IllegalArgumentException("text == null");
        if (text.length() > 1000000) throw new IllegalArgumentException("import text too large");
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        List<Question> result = new ArrayList<Question>();
        String[] lines = text.split("\r\n|\r|\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (result.size() >= MAX_QUESTIONS) throw new IllegalArgumentException("too many questions");
            try {
                // نحلّل السطر كما هو (دون قصّ) حتى تبقى مسافات الحقول محفوظة.
                result.add(parseLine(lines[i]));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "line " + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        return result;
    }

    private static Question parseLine(String line) {
        List<String> fields = splitEscaped(line);
        if (fields.size() < 5 || fields.size() > 8) {
            throw new IllegalArgumentException(
                    "expected 5 to 8 fields separated by |, got " + fields.size());
        }
        int points = parseInt(fields.get(0), "points");
        int correctOneBased = parseInt(fields.get(1), "correct");
        String questionText = fields.get(2);

        List<String> options = new ArrayList<String>();
        String hint = "";
        if (fields.size() == 8) {
            // الصيغة الكاملة: option3/option4 قد يفرغان، والحقل الأخير تلميح.
            for (int i = 3; i <= 6; i++) {
                String option = fields.get(i);
                if (option.isEmpty()) {
                    for (int j = i + 1; j <= 6; j++) {
                        if (!fields.get(j).isEmpty()) {
                            throw new IllegalArgumentException(
                                    "empty option before a non-empty option");
                        }
                    }
                    break;
                }
                options.add(option);
            }
            hint = fields.get(7);
        } else {
            // الصيغة المختصرة: كل ما بعد السؤال خيارات، وبدون تلميح.
            for (int i = 3; i < fields.size(); i++) options.add(fields.get(i));
        }
        return new Question(questionText, options, correctOneBased - 1, hint, points);
    }

    private static int parseInt(String value, String fieldName) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    fieldName + " is not a number: \"" + value + "\"", e);
        }
    }

    private static String escape(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '|':  sb.append("\\|");  break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                default:   sb.append(c);
            }
        }
        return sb.toString();
    }

    private static List<String> splitEscaped(String line) {
        List<String> fields = new ArrayList<String>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                char next = line.charAt(++i);
                switch (next) {
                    case '|':  current.append('|');  break;
                    case '\\': current.append('\\'); break;
                    case 'n':  current.append('\n'); break;
                    case 'r':  current.append('\r'); break;
                    default:
                        throw new IllegalArgumentException(
                                "unknown escape sequence: \\" + next);
                }
            } else if (c == '\\') {
                throw new IllegalArgumentException("incomplete escape sequence at end of field");
            } else if (c == '|') {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        fields.add(current.toString());
        return fields;
    }
}
