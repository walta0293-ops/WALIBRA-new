package com.walibra.local;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.Arrays;
import java.util.Locale;
import java.math.BigInteger;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.DateTimeException;
import java.util.Base64;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import java.util.regex.PatternSyntaxException;

/**
 * MiniPython: a small, safe, partial interpreter for a subset of Python 3,
 * written in pure Java (no Android APIs, no real file/network/reflection).
 *
 * Supported: print/input (from a pre-supplied input list only), assignment,
 * unpacking and augmented assignment to names/indexes/attributes, arithmetic
 * and bitwise operators, comparisons (incl. chained, in, is), and/or/not,
 * ternary expressions, strings/f-strings, lists/tuples/dicts/sets with
 * indexing, slicing and common methods, comprehensions (list/dict/set and
 * generator expressions, materialised), if/elif/else, for/while (+else),
 * break/continue/pass, def/lambda with defaults, *args, **kwargs, keyword
 * arguments and recursion, simple classes (single inheritance, __init__,
 * __str__/__repr__/__eq__/__len__/__add__, super()), try/except/else/finally,
 * raise/assert/del/global/nonlocal, with (context managers; open() is an
 * in-memory virtual file only), and safe simulated offline imports of a wide
 * slice of the standard library: math, random (deterministically seeded),
 * statistics, time (virtual clock; sleep() never really sleeps), json, re
 * (bounded, catastrophic patterns rejected), datetime, collections,
 * itertools, string, textwrap, fractions, decimal (partial), heapq, bisect,
 * operator, unicodedata (partial), calendar, copy, pprint, html, base64,
 * hashlib, functools, array, pathlib (pure paths only), urllib.parse
 * (parsing/quoting only, no network), contextlib and fnmatch. These are
 * bounded pure-Java simulations, not CPython and not PyPI: partial modules
 * report unsupported pieces as Arabic errors instead of mis-running them. Builtins include len, range, enumerate, zip, sorted,
 * reversed, min, max, sum, any, all, map, filter, iter, next, isinstance,
 * type, str/int/float/bool/list/dict/set/tuple, abs, round, repr, chr, ord,
 * divmod, pow, format, callable, getattr/hasattr/setattr and the common
 * exception types.
 *
 * Not supported (reported as an Arabic error, never silently mis-run):
 * imports other than the simulated modules above, real files/network,
 * triple-quoted strings, async/yield, multiple inheritance.
 *
 * Safety limits: code size, executed steps, wall-clock time, output size,
 * loop iterations, recursion depth, string length, collection size, trace
 * size, input count/size and virtual file size are all bounded. Limit
 * errors are fatal: user try/except cannot catch and loop around them.
 * Dunder access is limited to methods the program itself defined (plus
 * __enter__/__exit__ on virtual files); there is no __class__/__dict__/
 * __globals__ escape hatch.
 *
 * {@link #run(String)} returns everything the program printed. On error it
 * returns the output produced so far followed by an Arabic error line of
 * the form "خطأ في السطر N: ...". It never throws.
 */
public final class MiniPython {

    public static final int MAX_CODE_CHARS = 20000;
    public static final int MAX_STEPS = 100000;
    public static final long MAX_TIME_MS = 2000;
    public static final int MAX_OUTPUT_CHARS = 10000;
    public static final int MAX_LOOP_ITERATIONS = 10000;
    public static final int MAX_CALL_DEPTH = 64;
    public static final int MAX_STRING_CHARS = 10000;
    public static final int MAX_COLLECTION_SIZE = 10000;
    public static final int MAX_TRACE_STEPS = 10000;
    public static final int MAX_INPUTS = 1000;
    public static final int MAX_VIRTUAL_FILES = 20;
    public static final int MAX_VIRTUAL_FILE_CHARS = 10000;
    public static final double MAX_VIRTUAL_SLEEP_SECONDS = 3600.0;
    public static final long DEFAULT_RANDOM_SEED = 42L;

    private MiniPython() { }

    // ------------------------------------------------------------ public API

    /** Cooperative stop flag: call {@link #stop()} from another thread. */
    public static final class CancellationToken {
        private volatile boolean stopped = false;
        public void stop() { stopped = true; }
        public void cancel() { stop(); }
        public boolean isStopped() { return stopped; }
        public boolean isCancelled() { return stopped; }
    }

    /** Run options. Limits can only be lowered, never raised past the caps. */
    public static final class Options {
        private List<String> inputs = null;
        private boolean trace = false;
        private CancellationToken stopToken = null;
        private long randomSeed = DEFAULT_RANDOM_SEED;
        private int maxSteps = 0;
        private long maxTimeMs = 0;

        public Options inputs(List<String> inputs) { this.inputs = inputs; return this; }
        public Options trace(boolean trace) { this.trace = trace; return this; }
        public Options stopToken(CancellationToken token) { this.stopToken = token; return this; }
        public Options randomSeed(long seed) { this.randomSeed = seed; return this; }
        public Options maxSteps(int maxSteps) { this.maxSteps = maxSteps; return this; }
        public Options maxTimeMs(long maxTimeMs) { this.maxTimeMs = maxTimeMs; return this; }
    }

    /** One traced line: snapshot taken just before the line executes. */
    public static final class TraceStep {
        private final int line;
        private final Map<String, String> variables;
        private final String output;
        private final int callDepth;
        TraceStep(int line, Map<String, String> variables, String output, int callDepth) {
            this.line = line;
            this.variables = Collections.unmodifiableMap(new LinkedHashMap<String, String>(variables));
            this.output = output;
            this.callDepth = callDepth;
        }
        public int line() { return line; }
        /** Variable name to repr-formatted value (truncated), globals + locals. */
        public Map<String, String> variables() { return variables; }
        public String output() { return output; }
        public int callDepth() { return callDepth; }
    }

    /** Full outcome of a run. {@link #output()} includes any Arabic error line. */
    public static final class Result {
        private final String output;
        private final String error;
        private final boolean stopped;
        private final List<TraceStep> trace;
        private final Map<String, String> variables;
        private final int inputsConsumed;
        Result(String output, String error, boolean stopped, List<TraceStep> trace,
               Map<String, String> variables, int inputsConsumed) {
            this.output = output;
            this.error = error;
            this.stopped = stopped;
            this.trace = Collections.unmodifiableList(new ArrayList<TraceStep>(trace));
            this.variables = Collections.unmodifiableMap(new LinkedHashMap<String, String>(variables));
            this.inputsConsumed = inputsConsumed;
        }
        public String output() { return output; }
        /** Arabic error line (without trailing newline), or null on success. */
        public String error() { return error; }
        public boolean isSuccess() { return error == null && !stopped; }
        public boolean isStopped() { return stopped; }
        public List<TraceStep> trace() { return trace; }
        /** Final global variables, name to repr-formatted value. */
        public Map<String, String> variables() { return variables; }
        public int inputsConsumed() { return inputsConsumed; }
    }

    /**
     * Step-by-step execution on a background thread. The session starts
     * paused just before the first line; {@link #next()} executes that line
     * and pauses before the following one (or finishes). {@link #stop()}
     * aborts promptly whether paused or running. Paused time does not count
     * against the wall-clock limit. Always {@link #close()} when done.
     */
    public static final class StepSession implements AutoCloseable {
        private final Interp interp;
        private final StepGate gate;
        private final Thread thread;
        private volatile Result result = null;

        private StepSession(String code, Options options) {
            Options opts = new Options();
            if (options != null) {
                opts.inputs = options.inputs;
                opts.stopToken = options.stopToken;
                opts.randomSeed = options.randomSeed;
                opts.maxSteps = options.maxSteps;
                opts.maxTimeMs = options.maxTimeMs;
            }
            opts.trace = true;
            if (opts.stopToken == null) opts.stopToken = new CancellationToken();
            this.gate = new StepGate(opts.stopToken);
            this.interp = new Interp(opts, gate);
            final String src = code;
            final Options o = opts;
            this.thread = new Thread(new Runnable() {
                public void run() {
                    result = execute(src, o, interp, gate);
                    gate.finish();
                }
            }, "minipython-step");
            this.thread.setDaemon(true);
            this.thread.start();
            gate.awaitFirstPause();
        }

        /** Line about to execute, or -1 when finished. */
        public int currentLine() {
            TraceStep s = gate.currentStep();
            return (s == null || isFinished()) ? -1 : s.line();
        }
        public Map<String, String> variables() {
            if (isFinished() && result != null) return result.variables();
            TraceStep s = gate.currentStep();
            return s == null ? Collections.<String, String>emptyMap() : s.variables();
        }
        public String output() {
            if (isFinished() && result != null) return result.output();
            synchronized (interp.out) { return interp.out.toString(); }
        }
        public boolean isFinished() { return gate.isFinished(); }
        public boolean isStopped() { return result != null && result.isStopped(); }
        public String error() { return result == null ? null : result.error(); }
        public Result result() { return result; }
        public List<TraceStep> trace() {
            synchronized (interp.trace) { return new ArrayList<TraceStep>(interp.trace); }
        }
        /** Executes the current line; returns true if paused at a next line. */
        public boolean next() { return gate.advance(); }
        public void stop() {
            interp.token.stop();
            gate.wake();
            try { thread.join(2000); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        public void close() { if (!isFinished()) stop(); }
    }

    /** Runs {@code code} and returns its printed output (plus an Arabic error line on failure). */
    public static String run(String code) {
        return run(code, new Options()).output();
    }

    /** Runs {@code code} with pre-supplied lines for input(). */
    public static String run(String code, List<String> inputs) {
        return run(code, new Options().inputs(inputs)).output();
    }

    public static Result run(String code, Options options) {
        Options opts = options == null ? new Options() : options;
        return execute(code, opts, new Interp(opts, null), null);
    }

    public static StepSession stepSession(String code) {
        return new StepSession(code, new Options());
    }

    public static StepSession stepSession(String code, Options options) {
        return new StepSession(code, options);
    }

    private static Result execute(String code, Options opts, Interp interp, StepGate gate) {
        String error = null;
        boolean stopped = false;
        if (code == null || code.trim().isEmpty()) {
            if (code == null) {
                error = "خطأ: لا يوجد كود لتشغيله";
                interp.writeRaw(error + "\n");
            }
            return finishResult(interp, error, false);
        }
        if (code.length() > MAX_CODE_CHARS) {
            error = "خطأ: الكود أطول من الحد المسموح (" + MAX_CODE_CHARS + " حرف)";
            interp.writeRaw(error + "\n");
            return finishResult(interp, error, false);
        }
        try {
            List<Line> lines = preprocess(code);
            Parser parser = new Parser(lines);
            List<Stmt> program = parser.parseProgram();
            Env global = new Env(null);
            interp.global = global;
            for (Stmt s : program) s.exec(interp, global);
        } catch (StopSignal s) {
            stopped = true;
            error = "أُوقف التشغيل";
            appendLine(interp.out, error);
        } catch (MiniError e) {
            error = errorLine(e);
            appendLine(interp.out, error);
        } catch (ReturnSignal r) {
            error = errorLine(new MiniError(r.line, "لا يمكن استخدام return خارج دالة"));
            appendLine(interp.out, error);
        } catch (BreakSignal b) {
            error = errorLine(new MiniError(b.line, "لا يمكن استخدام break خارج حلقة"));
            appendLine(interp.out, error);
        } catch (ContinueSignal c) {
            error = errorLine(new MiniError(c.line, "لا يمكن استخدام continue خارج حلقة"));
            appendLine(interp.out, error);
        } catch (StackOverflowError e) {
            error = errorLine(new MiniError(0, "تجاوز حد عمق الاستدعاء (تكرار ذاتي عميق جدًا)"));
            appendLine(interp.out, error);
        } catch (RuntimeException e) {
            error = errorLine(new MiniError(0, "خطأ داخلي غير متوقع في المفسر"));
            appendLine(interp.out, error);
        }
        return finishResult(interp, error, stopped);
    }

    private static Result finishResult(Interp interp, String error, boolean stopped) {
        Map<String, String> vars = interp.global == null
                ? Collections.<String, String>emptyMap()
                : snapshotVars(interp, interp.global, true);
        String out;
        synchronized (interp.out) { out = interp.out.toString(); }
        List<TraceStep> trace;
        synchronized (interp.trace) { trace = new ArrayList<TraceStep>(interp.trace); }
        return new Result(out, error, stopped, trace, vars, interp.inputIdx);
    }

    private static String errorLine(MiniError e) {
        return e.line > 0 ? "خطأ في السطر " + e.line + ": " + e.getMessage()
                : "خطأ: " + e.getMessage();
    }

    private static void appendLine(StringBuilder out, String line) {
        synchronized (out) {
            if (out.length() > MAX_OUTPUT_CHARS - 200) {
                out.setLength(Math.max(0, MAX_OUTPUT_CHARS - 200));
            }
            if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append('\n');
            out.append(line).append('\n');
        }
    }

    // ---------------------------------------------------------------- errors

    private static final class MiniError extends RuntimeException {
        final int line;
        final String pyType;
        final boolean fatal;
        Object pyValue; // user exception instance, when raised from one
        MiniError(int line, String message) { this(line, "Exception", message, false); }
        MiniError(int line, String pyType, String message) { this(line, pyType, message, false); }
        MiniError(int line, String pyType, String message, boolean fatal) {
            super(message); this.line = line; this.pyType = pyType; this.fatal = fatal;
        }
    }

    private static MiniError limitError(int line, String message) {
        return new MiniError(line, "MemoryError", message, true);
    }

    private static final class StopSignal extends RuntimeException { }

    private static final class ReturnSignal extends RuntimeException {
        final Object value; final int line;
        ReturnSignal(Object value, int line) { this.value = value; this.line = line; }
    }

    private static final class BreakSignal extends RuntimeException {
        final int line;
        BreakSignal(int line) { this.line = line; }
    }

    private static final class ContinueSignal extends RuntimeException {
        final int line;
        ContinueSignal(int line) { this.line = line; }
    }

    // ------------------------------------------------------------ interpreter

    private static final class Frame {
        final Object self; // PyInstance, or PyClass inside a classmethod
        final PyClass ownerClass;
        Frame(Object self, PyClass ownerClass) { this.self = self; this.ownerClass = ownerClass; }
    }

    private static final class StepGate {
        private final CancellationToken token;
        private boolean paused = false;
        private boolean released = false;
        private boolean finished = false;
        private int seq = 0;
        private TraceStep current = null;
        StepGate(CancellationToken token) { this.token = token; }

        synchronized void pauseAt(TraceStep step) {
            current = step;
            paused = true;
            released = false;
            seq++;
            notifyAll();
            while (!released && !token.isStopped()) {
                try { wait(); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            paused = false;
        }
        synchronized void awaitFirstPause() {
            while (!paused && !finished) {
                try { wait(); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        synchronized boolean advance() {
            if (finished) return false;
            int old = seq;
            released = true;
            notifyAll();
            while (!finished && !(paused && seq > old)) {
                try { wait(); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return paused && !finished;
        }
        synchronized void finish() { finished = true; paused = false; notifyAll(); }
        synchronized void wake() { notifyAll(); }
        synchronized boolean isFinished() { return finished; }
        synchronized TraceStep currentStep() { return current; }
    }

    private static final class Interp {
        final StringBuilder out = new StringBuilder();
        final List<String> inputs = new ArrayList<String>();
        final CancellationToken token;
        final boolean traceEnabled;
        final List<TraceStep> trace = new ArrayList<TraceStep>();
        final StepGate gate;
        final Random random;
        final Map<String, PyModule> modules = new HashMap<String, PyModule>();
        final Map<String, StringBuilder> virtualFiles = new LinkedHashMap<String, StringBuilder>();
        final Deque<MiniError> currentExceptions = new ArrayDeque<MiniError>();
        final Deque<Frame> frames = new ArrayDeque<Frame>();
        final int maxSteps;
        final long maxTimeMs;
        Env global;
        int steps = 0;
        int callDepth = 0;
        int inputIdx = 0;
        int formatDepth = 0;
        double virtualTime = 0.0;
        PyDecimalContext decimalContext = new PyDecimalContext();
        final Deque<PyDecimalContext> decimalContextStack =
                new ArrayDeque<PyDecimalContext>();
        final Map<String, PyPattern> regexCache =
                new LinkedHashMap<String, PyPattern>();
        int calendarFirstWeekday = 0;
        long deadlineNanos;

        Interp(Options opts, StepGate gate) {
            this.gate = gate;
            this.traceEnabled = opts.trace || gate != null;
            this.token = opts.stopToken == null ? new CancellationToken() : opts.stopToken;
            this.random = new Random(opts.randomSeed);
            this.maxSteps = opts.maxSteps > 0 ? Math.min(MAX_STEPS, opts.maxSteps) : MAX_STEPS;
            this.maxTimeMs = opts.maxTimeMs > 0 ? Math.min(MAX_TIME_MS, opts.maxTimeMs) : MAX_TIME_MS;
            this.deadlineNanos = System.nanoTime() + maxTimeMs * 1000000L;
            if (opts.inputs != null) {
                for (String in : opts.inputs) {
                    if (inputs.size() >= MAX_INPUTS) break;
                    String v = in == null ? "" : in;
                    if (v.length() > MAX_STRING_CHARS) v = v.substring(0, MAX_STRING_CHARS);
                    inputs.add(v);
                }
            }
        }

        void step(int line) { step(line, 1); }
        void step(int line, int cost) {
            if (token.isStopped()) throw new StopSignal();
            steps += Math.max(1, cost);
            if (steps > maxSteps) {
                throw limitError(line, "تجاوز حد الخطوات المسموح (" + maxSteps + ")، ربما حلقة لا نهائية");
            }
            if ((steps & 255) < Math.max(1, cost) && System.nanoTime() > deadlineNanos) {
                throw limitError(line, "تجاوز حد الوقت المسموح (" + maxTimeMs + " مللي ثانية)");
            }
        }

        void writeRaw(String s) { synchronized (out) { out.append(s); } }

        void write(String s, int line) {
            synchronized (out) {
                if (out.length() + s.length() > MAX_OUTPUT_CHARS) {
                    int room = MAX_OUTPUT_CHARS - out.length();
                    if (room > 0) out.append(s.substring(0, room));
                    throw limitError(line, "تجاوز حد المخرجات المسموح (" + MAX_OUTPUT_CHARS + " حرف)");
                }
                out.append(s);
            }
        }

        void tracePoint(int line, Env env) {
            if (!traceEnabled) return;
            if (token.isStopped()) throw new StopSignal();
            TraceStep step;
            synchronized (trace) {
                String outSoFar;
                synchronized (out) {
                    outSoFar = out.length() > 4000
                            ? out.substring(0, 4000) : out.toString();
                }
                step = new TraceStep(line, snapshotVars(this, env, false), outSoFar, callDepth);
                if (trace.size() < MAX_TRACE_STEPS) trace.add(step);
            }
            if (gate != null) {
                long start = System.nanoTime();
                gate.pauseAt(step);
                deadlineNanos += System.nanoTime() - start;
                if (token.isStopped()) throw new StopSignal();
            }
        }
    }

    private static Map<String, String> snapshotVars(Interp interp, Env env, boolean globalsOnly) {
        List<Env> chain = new ArrayList<Env>();
        for (Env e = env; e != null; e = e.parent) {
            chain.add(e);
            if (globalsOnly) break;
        }
        Collections.reverse(chain);
        Map<String, String> vars = new LinkedHashMap<String, String>();
        int budget = 4000;
        for (Env e : chain) {
            for (Map.Entry<String, Object> en : e.vars.entrySet()) {
                if (vars.size() >= 200 && !vars.containsKey(en.getKey())) continue;
                String v = reprSafe(en.getValue(), 0,
                        Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()));
                if (v.length() > 200) v = v.substring(0, 197) + "...";
                if (!vars.containsKey(en.getKey())) {
                    budget -= en.getKey().length() + v.length();
                    if (budget < 0) continue;
                }
                vars.put(en.getKey(), v);
            }
        }
        return vars;
    }

    private static final class Env {
        final Map<String, Object> vars = new LinkedHashMap<String, Object>();
        final Env parent;
        final boolean isClass;
        final Set<String> globalNames = new LinkedHashSet<String>();
        final Set<String> nonlocalNames = new LinkedHashSet<String>();
        Env(Env parent) { this(parent, false); }
        Env(Env parent, boolean isClass) { this.parent = parent; this.isClass = isClass; }

        Object get(String name, int line) {
            for (Env e = this; e != null; e = e.parent) {
                if (e.vars.containsKey(name)) return e.vars.get(name);
            }
            throw new MiniError(line, "NameError", "المتغير «" + name + "» غير معرّف");
        }

        boolean has(String name) {
            for (Env e = this; e != null; e = e.parent) {
                if (e.vars.containsKey(name)) return true;
            }
            return false;
        }

        Env root() {
            Env e = this;
            while (e.parent != null) e = e.parent;
            return e;
        }

        void assign(String name, Object value, int line) {
            if (globalNames.contains(name)) {
                root().vars.put(name, value);
                return;
            }
            if (nonlocalNames.contains(name)) {
                for (Env e = parent; e != null; e = e.parent) {
                    if (e.vars.containsKey(name)) { e.vars.put(name, value); return; }
                }
                throw new MiniError(line, "NameError",
                        "لا يوجد متغير «" + name + "» في النطاق الخارجي لإسناده بـ nonlocal");
            }
            vars.put(name, value);
        }
    }

    // ---------------------------------------------------------------- values

    private static class PyList {
        final List<Object> items = new ArrayList<Object>();
        PyList() { }
        PyList(List<Object> src) { items.addAll(src); }
    }

    private static class PyTuple {
        final List<Object> items;
        PyTuple(List<Object> src) { items = new ArrayList<Object>(src); }
    }

    private static class PyDict {
        final List<Object> keys = new ArrayList<Object>();
        final List<Object> values = new ArrayList<Object>();
        final Map<Object, Integer> index = new HashMap<Object, Integer>();
        int size() { return keys.size(); }
        boolean containsKey(Object key, int line) {
            return index.containsKey(normalizeKey(key, line));
        }
        Object get(Object key, int line) {
            Integer i = index.get(normalizeKey(key, line));
            return i == null ? null : values.get(i);
        }
        boolean has(Object key, int line) {
            return index.containsKey(normalizeKey(key, line));
        }
        void put(Object key, Object value, int line) {
            Object nk = normalizeKey(key, line);
            Integer i = index.get(nk);
            if (i == null) {
                checkCollectionSize(keys.size() + 1, line);
                index.put(nk, keys.size());
                keys.add(key);
                values.add(value);
            } else {
                values.set(i, value);
            }
        }
        Object remove(Object key, int line) {
            Object nk = normalizeKey(key, line);
            Integer i = index.get(nk);
            if (i == null) return null;
            Object old = values.get(i);
            keys.remove((int) i);
            values.remove((int) i);
            index.clear();
            for (int j = 0; j < keys.size(); j++) index.put(normalizeKey(keys.get(j), line), j);
            return old;
        }
        void clear() { keys.clear(); values.clear(); index.clear(); }
        PyDict copy() {
            PyDict d = new PyDict();
            for (int i = 0; i < keys.size(); i++) d.put(keys.get(i), values.get(i), 0);
            return d;
        }
    }

    private static final class PySet {
        final List<Object> elems = new ArrayList<Object>();
        final Set<Object> normalized = new LinkedHashSet<Object>();
        boolean add(Object v, int line) {
            Object nk = normalizeKey(v, line);
            if (normalized.contains(nk)) return false;
            checkCollectionSize(elems.size() + 1, line);
            normalized.add(nk);
            elems.add(v);
            return true;
        }
        boolean contains(Object v, int line) {
            return normalized.contains(normalizeKey(v, line));
        }
        boolean remove(Object v, int line) {
            Object nk = normalizeKey(v, line);
            if (!normalized.remove(nk)) return false;
            for (int i = 0; i < elems.size(); i++) {
                Object ek = normalizeKey(elems.get(i), line);
                if (ek == null ? nk == null : ek.equals(nk)) { elems.remove(i); break; }
            }
            return true;
        }
        void clear() { elems.clear(); normalized.clear(); }
    }

    private static final class PyRange {
        final long start; final long stop; final long step;
        PyRange(long start, long stop, long step) {
            this.start = start; this.stop = stop; this.step = step;
        }
        long size() {
            if (step > 0) {
                if (stop <= start) return 0;
                long diff = stop - start;
                if (diff < 0) return Long.MAX_VALUE;
                return (diff - 1) / step + 1;
            }
            if (start <= stop) return 0;
            long diff = start - stop;
            if (diff < 0) return Long.MAX_VALUE;
            return (diff - 1) / (-step) + 1;
        }
        boolean containsLong(long v) {
            if (step > 0 ? (v < start || v >= stop) : (v > start || v <= stop)) return false;
            return (v - start) % step == 0;
        }
    }

    private static final class PyModule {
        final String name;
        final Map<String, Object> members = new LinkedHashMap<String, Object>();
        PyModule(String name) { this.name = name; }
    }

    /** Builtin function, module function, or bound builtin method. */
    private static final class BuiltinFn {
        final String id;       // e.g. "print", "math.sqrt", "method:append"
        final String display;
        final Object receiver; // for bound methods, else null
        BuiltinFn(String id, String display, Object receiver) {
            this.id = id; this.display = display; this.receiver = receiver;
        }
    }

    private static final class FunctionDef {
        final String name;
        final List<String> params;
        final List<Expr> defaults; // parallel, null = required
        final List<Boolean> kwOnly;
        final String varArg;
        final String kwArg;
        final List<Stmt> body;     // null for lambda
        final Expr lambdaBody;     // null for def
        final int line;
        FunctionDef(String name, List<String> params, List<Expr> defaults,
                    List<Boolean> kwOnly, String varArg, String kwArg,
                    List<Stmt> body, Expr lambdaBody, int line) {
            this.name = name; this.params = params; this.defaults = defaults;
            this.kwOnly = kwOnly; this.varArg = varArg; this.kwArg = kwArg;
            this.body = body; this.lambdaBody = lambdaBody; this.line = line;
        }
    }

    private static final class PyFunction {
        final FunctionDef def;
        final Env closure;
        PyClass ownerClass; // set when defined as a method
        PyFunction(FunctionDef def, Env closure) { this.def = def; this.closure = closure; }
    }

    private static final class BoundMethod {
        final PyFunction fn;
        final Object self; // PyInstance, or PyClass for classmethods
        BoundMethod(PyFunction fn, Object self) { this.fn = fn; this.self = self; }
    }

    private static final class PyProperty {
        final PyFunction getter;
        final PyFunction setter;
        PyProperty(PyFunction getter, PyFunction setter) {
            this.getter = getter; this.setter = setter;
        }
    }

    private static final class PyStaticMethod {
        final PyFunction fn;
        PyStaticMethod(PyFunction fn) { this.fn = fn; }
    }

    private static final class PyClassMethod {
        final PyFunction fn;
        PyClassMethod(PyFunction fn) { this.fn = fn; }
    }

    private static final class PyClass {
        final String name;
        String nativeId; // non-null for simulated stdlib types
        final Map<String, Object> attrs;
        final Object base; // PyClass, PyType, or null
        PyClass(String name, Map<String, Object> attrs, Object base) {
            this.name = name; this.attrs = attrs; this.base = base;
        }
        Object lookup(String attr) {
            Object[] found = lookupWithOwner(attr);
            return found == null ? null : found[0];
        }
        Object[] lookupWithOwner(String attr) {
            for (PyClass c = this; c != null; c = c.base instanceof PyClass ? (PyClass) c.base : null) {
                if (c.attrs.containsKey(attr)) return new Object[]{c.attrs.get(attr), c};
            }
            return null;
        }
        boolean hasAttr(String attr) {
            for (PyClass c = this; c != null; c = c.base instanceof PyClass ? (PyClass) c.base : null) {
                if (c.attrs.containsKey(attr)) return true;
            }
            return false;
        }
        boolean isSubclassOf(Object other) {
            for (Object c = this; c != null; ) {
                if (c == other) return true;
                if (c instanceof PyClass) c = ((PyClass) c).base;
                else break;
            }
            return false;
        }
        boolean isExceptionClass() {
            for (Object c = this; c != null; ) {
                if (c instanceof PyType && isExceptionTypeName(((PyType) c).name)) return true;
                if (c instanceof PyClass) c = ((PyClass) c).base;
                else break;
            }
            return false;
        }
    }

    private static final class PyInstance {
        final PyClass klass;
        final Map<String, Object> fields = new LinkedHashMap<String, Object>();
        PyInstance(PyClass klass) { this.klass = klass; }
    }

    private static final class PyType {
        final String name;
        PyType(String name) { this.name = name; }
    }

    private static final Map<String, PyType> TYPES = new HashMap<String, PyType>();
    static {
        String[] names = {"int", "float", "bool", "str", "list", "dict", "set", "tuple",
                "range", "type", "NoneType", "object", "Exception", "BaseException",
                "ValueError", "TypeError", "NameError", "IndexError", "KeyError",
                "AttributeError", "ZeroDivisionError", "ArithmeticError", "LookupError",
                "RuntimeError", "RecursionError", "StopIteration", "EOFError",
                "ImportError", "ModuleNotFoundError", "AssertionError", "MemoryError",
                "OverflowError", "FileNotFoundError", "OSError", "NotImplementedError",
                "bytes", "bytearray", "UnicodeEncodeError", "UnicodeDecodeError"};
        for (String n : names) TYPES.put(n, new PyType(n));
    }

    private static boolean isExceptionTypeName(String name) {
        return name.endsWith("Error") || "Exception".equals(name)
                || "BaseException".equals(name) || "StopIteration".equals(name)
                || "KeyboardInterrupt".equals(name);
    }

    private static final class PyException {
        final String type;
        final String message;
        final PyTuple args;
        PyException(String type, String message, PyTuple args) {
            this.type = type; this.message = message; this.args = args;
        }
    }

    private static final class SuperProxy {
        final Object self;
        final PyClass startFrom; // search begins at this class's base
        SuperProxy(Object self, PyClass startFrom) {
            this.self = self; this.startFrom = startFrom;
        }
    }

    private static final class VirtualFile {
        final String name;
        final String mode;
        final StringBuilder content;
        int pos = 0;
        boolean closed = false;
        VirtualFile(String name, String mode, StringBuilder content) {
            this.name = name; this.mode = mode; this.content = content;
        }
    }

    private static final Object ELLIPSIS = new Object();

    private static void checkCollectionSize(int size, int line) {
        if (size > MAX_COLLECTION_SIZE) {
            throw limitError(line, "تجاوز حد حجم المجموعة المسموح (" + MAX_COLLECTION_SIZE + " عنصر)");
        }
    }

    private static void checkStringLength(String s, int line) {
        if (s.length() > MAX_STRING_CHARS) {
            throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
        }
    }

    /** Canonical dict-key/set-element form: 1 == True == 1.0 in Python. */
    private static Object normalizeKey(Object v, int line) {
        Object nativeKey = nativeNormalizeKey(v, line);
        if (nativeKey != NOT_HANDLED) return nativeKey;
        if (v == null || v instanceof String) return v;
        if (v instanceof Boolean) return (Boolean) v ? 1L : 0L;
        if (v instanceof Long) return v;
        if (v instanceof Double) {
            double d = (Double) v;
            if (d == Math.floor(d) && Double.isFinite(d)
                    && d >= -9.223372036854776E18 && d < 9.223372036854776E18) return (long) d;
            return v;
        }
        if (v instanceof PyTuple) {
            List<Object> parts = new ArrayList<Object>();
            for (Object e : ((PyTuple) v).items) parts.add(normalizeKey(e, line));
            return new TupleKey(parts);
        }
        if (v instanceof PyList || v instanceof PyDict || v instanceof PySet) {
            throw new MiniError(line, "TypeError",
                    "النوع " + typeName(v) + " غير قابل للاستخدام مفتاحًا أو عنصر مجموعة");
        }
        return new IdentityKey(v);
    }

    private static final class TupleKey {
        final List<Object> parts;
        TupleKey(List<Object> parts) { this.parts = parts; }
        public boolean equals(Object o) {
            return o instanceof TupleKey && parts.equals(((TupleKey) o).parts);
        }
        public int hashCode() { return parts.hashCode(); }
    }

    private static final class IdentityKey {
        final Object ref;
        IdentityKey(Object ref) { this.ref = ref; }
        public boolean equals(Object o) {
            return o instanceof IdentityKey && ((IdentityKey) o).ref == ref;
        }
        public int hashCode() { return System.identityHashCode(ref); }
    }

    private static boolean isNumber(Object v) {
        return v instanceof Long || v instanceof Double || v instanceof Boolean;
    }

    private static double toDouble(Object v) {
        if (v instanceof Boolean) return (Boolean) v ? 1.0 : 0.0;
        return ((Number) v).doubleValue();
    }

    private static long toLong(Object v, int line, String what) {
        if (v instanceof Boolean) return (Boolean) v ? 1L : 0L;
        if (v instanceof Long) return (Long) v;
        if (v instanceof Double) {
            double d = (Double) v;
            if (d == Math.floor(d) && Double.isFinite(d)
                    && d >= -9.223372036854776E18 && d < 9.223372036854776E18) return (long) d;
        }
        throw new MiniError(line, "TypeError", what + " يجب أن يكون عددًا صحيحًا");
    }

    private static long strictLong(Object v, int line, String what) {
        if (v instanceof Double) {
            throw new MiniError(line, "TypeError", what + " يجب أن يكون عددًا صحيحًا");
        }
        return toLong(v, line, what);
    }

    private static String typeName(Object v) {
        String nativeName = nativeTypeName(v);
        if (nativeName != null) return nativeName;
        if (v == null) return "NoneType";
        if (v instanceof Boolean) return "bool";
        if (v instanceof Long) return "int";
        if (v instanceof Double) return "float";
        if (v instanceof String) return "str";
        if (v instanceof PyList) return "list";
        if (v instanceof PyTuple) return "tuple";
        if (v instanceof PyDict) return "dict";
        if (v instanceof PySet) return "set";
        if (v instanceof PyRange) return "range";
        if (v instanceof PyModule) return "module";
        if (v instanceof PyFunction || v instanceof BuiltinFn || v instanceof BoundMethod) return "function";
        if (v instanceof PyClass || v instanceof PyType) return "type";
        if (v instanceof PyInstance) return ((PyInstance) v).klass.name;
        if (v instanceof PyException) return ((PyException) v).type;
        if (v instanceof VirtualFile) return "TextIOWrapper";
        if (v instanceof IteratorValue) return "iterator";
        if (v instanceof PyProperty) return "property";
        if (v == ELLIPSIS) return "ellipsis";
        return "object";
    }

    private static Object typeOf(Object v) {
        Object nativeType = nativeTypeOf(v);
        if (nativeType != null) return nativeType;
        if (v instanceof PyInstance) return ((PyInstance) v).klass;
        PyType t = TYPES.get(typeName(v));
        return t == null ? TYPES.get("object") : t;
    }

    private static boolean truthy(Interp interp, Object v, int line) {
        if (v instanceof PyFraction || v instanceof PyDecimal
                || v instanceof PyTimeDelta || v instanceof PyBytes
                || v instanceof PyArray || v instanceof PyChainMap) {
            return nativeTruthy(v);
        }
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Long) return (Long) v != 0L;
        if (v instanceof Double) return (Double) v != 0.0;
        if (v instanceof String) return !((String) v).isEmpty();
        if (v instanceof PyList) return !((PyList) v).items.isEmpty();
        if (v instanceof PyTuple) return !((PyTuple) v).items.isEmpty();
        if (v instanceof PyDict) return ((PyDict) v).size() > 0;
        if (v instanceof PySet) return !((PySet) v).elems.isEmpty();
        if (v instanceof PyRange) return ((PyRange) v).size() > 0;
        if (v instanceof PyInstance) {
            PyInstance inst = (PyInstance) v;
            if (inst.klass.hasAttr("__bool__")) {
                Object r = callMethod(interp, inst, "__bool__", noArgs(), noKwargs(), line);
                return truthy(interp, r, line);
            }
            if (inst.klass.hasAttr("__len__")) {
                Object r = callMethod(interp, inst, "__len__", noArgs(), noKwargs(), line);
                return strictLong(r, line, "نتيجة __len__") != 0;
            }
            return true;
        }
        return true;
    }

    private static List<Object> noArgs() { return new ArrayList<Object>(); }
    private static Map<String, Object> noKwargs() { return new LinkedHashMap<String, Object>(); }

    private static String formatDouble(double d) {
        if (Double.isNaN(d)) return "nan";
        if (Double.isInfinite(d)) return d > 0 ? "inf" : "-inf";
        if (d == 0.0) return Double.doubleToRawLongBits(d) < 0 ? "-0.0" : "0.0";
        String s = Double.toString(d);
        int eAt = s.indexOf('E');
        if (eAt >= 0) {
            String mantissa = s.substring(0, eAt);
            int exp = Integer.parseInt(s.substring(eAt + 1));
            if (mantissa.indexOf('.') < 0) mantissa += ".0";
            String expText = String.valueOf(Math.abs(exp));
            if (expText.length() < 2) expText = "0" + expText;
            return mantissa + "e" + (exp < 0 ? "-" : "+") + expText;
        }
        if (s.indexOf('.') < 0) s += ".0";
        return s;
    }

    /** Python str(v). May run user __str__ for instances. */
    private static String format(Interp interp, Object v, int line) {
        String nativeText = nativeFormat(interp, v, line);
        if (nativeText != null) return nativeText;
        if (v == null) return "None";
        if (v instanceof Boolean) return (Boolean) v ? "True" : "False";
        if (v instanceof Long) return v.toString();
        if (v instanceof Double) return formatDouble((Double) v);
        if (v instanceof String) return (String) v;
        if (v instanceof PyException) return ((PyException) v).message;
        if (v instanceof PyInstance) {
            PyInstance inst = (PyInstance) v;
            if (inst.klass.hasAttr("__str__")) {
                if (++interp.formatDepth > 32) {
                    interp.formatDepth--;
                    throw limitError(line, "تجاوز حد عمق التحويل إلى نص");
                }
                try {
                    Object r = callMethod(interp, inst, "__str__", noArgs(), noKwargs(), line);
                    if (!(r instanceof String)) {
                        throw new MiniError(line, "TypeError", "__str__ يجب أن تعيد نصًا");
                    }
                    checkStringLength((String) r, line);
                    return (String) r;
                } finally {
                    interp.formatDepth--;
                }
            }
            if (inst.klass.isExceptionClass()) {
                Object msg = inst.fields.get("args");
                if (msg instanceof PyTuple && !((PyTuple) msg).items.isEmpty()) {
                    return format(interp, ((PyTuple) msg).items.get(0), line);
                }
                return "";
            }
            return repr(interp, v, line);
        }
        return repr(interp, v, line);
    }

    /** Python repr(v), with cycle and size guards. */
    private static String repr(Interp interp, Object v, int line) {
        StringBuilder sb = new StringBuilder();
        reprInto(interp, v, line, 0,
                Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()), sb);
        if (sb.length() > MAX_STRING_CHARS) {
            throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
        }
        return sb.toString();
    }

    private static void reprInto(Interp interp, Object v, int line, int depth,
                                 Set<Object> seen, StringBuilder sb) {
        if (sb.length() > MAX_STRING_CHARS) return;
        if (isNativeValue(v) || v instanceof PyNamedTuple) {
            nativeReprInto(interp, v, line, depth, seen, sb);
            return;
        }
        if (v == null) { sb.append("None"); return; }
        if (v instanceof Boolean) { sb.append((Boolean) v ? "True" : "False"); return; }
        if (v instanceof Long) { sb.append(v); return; }
        if (v instanceof Double) { sb.append(formatDouble((Double) v)); return; }
        if (v instanceof String) { sb.append(quoteString((String) v)); return; }
        if (v == ELLIPSIS) { sb.append("Ellipsis"); return; }
        if (v instanceof PyRange) {
            PyRange r = (PyRange) v;
            sb.append("range(").append(r.start).append(", ").append(r.stop);
            if (r.step != 1) sb.append(", ").append(r.step);
            sb.append(")");
            return;
        }
        if (v instanceof PyModule) {
            sb.append("<module '").append(((PyModule) v).name).append("'>");
            return;
        }
        if (v instanceof PyClass) {
            sb.append("<class '").append(((PyClass) v).name).append("'>");
            return;
        }
        if (v instanceof PyType) {
            sb.append("<class '").append(((PyType) v).name).append("'>");
            return;
        }
        if (v instanceof PyFunction) {
            sb.append("<function ").append(((PyFunction) v).def.name).append(">");
            return;
        }
        if (v instanceof BoundMethod) {
            sb.append("<bound method ").append(((BoundMethod) v).fn.def.name).append(">");
            return;
        }
        if (v instanceof BuiltinFn) {
            sb.append("<built-in function ").append(((BuiltinFn) v).display).append(">");
            return;
        }
        if (v instanceof PyException) {
            PyException e = (PyException) v;
            sb.append(e.type).append("(");
            if (!e.args.items.isEmpty()) reprInto(interp, e.args.items.get(0), line, depth + 1, seen, sb);
            sb.append(")");
            return;
        }
        if (v instanceof IteratorValue) { sb.append("<iterator>"); return; }
        if (v instanceof PyProperty) { sb.append("<property>"); return; }
        if (v instanceof SuperProxy) { sb.append("<super>"); return; }
        if (v instanceof VirtualFile) {
            VirtualFile f = (VirtualFile) v;
            sb.append("<ملف افتراضي '").append(f.name).append("' mode='").append(f.mode).append("'>");
            return;
        }
        if (depth > 64) { sb.append("..."); return; }
        if (v instanceof PyList || v instanceof PyTuple || v instanceof PyDict || v instanceof PySet) {
            if (!seen.add(v)) {
                sb.append(v instanceof PyList ? "[...]" : v instanceof PyDict ? "{...}" : "...");
                return;
            }
            try {
                if (v instanceof PyList) {
                    sb.append('[');
                    List<Object> items = ((PyList) v).items;
                    for (int i = 0; i < items.size(); i++) {
                        if (i > 0) sb.append(", ");
                        reprInto(interp, items.get(i), line, depth + 1, seen, sb);
                        if (sb.length() > MAX_STRING_CHARS) return;
                    }
                    sb.append(']');
                } else if (v instanceof PyTuple) {
                    List<Object> items = ((PyTuple) v).items;
                    sb.append('(');
                    for (int i = 0; i < items.size(); i++) {
                        if (i > 0) sb.append(", ");
                        reprInto(interp, items.get(i), line, depth + 1, seen, sb);
                        if (sb.length() > MAX_STRING_CHARS) return;
                    }
                    if (items.size() == 1) sb.append(',');
                    sb.append(')');
                } else if (v instanceof PyDict) {
                    PyDict d = (PyDict) v;
                    sb.append('{');
                    for (int i = 0; i < d.size(); i++) {
                        if (i > 0) sb.append(", ");
                        reprInto(interp, d.keys.get(i), line, depth + 1, seen, sb);
                        sb.append(": ");
                        reprInto(interp, d.values.get(i), line, depth + 1, seen, sb);
                        if (sb.length() > MAX_STRING_CHARS) return;
                    }
                    sb.append('}');
                } else {
                    PySet s = (PySet) v;
                    if (s.elems.isEmpty()) { sb.append("set()"); return; }
                    sb.append('{');
                    for (int i = 0; i < s.elems.size(); i++) {
                        if (i > 0) sb.append(", ");
                        reprInto(interp, s.elems.get(i), line, depth + 1, seen, sb);
                        if (sb.length() > MAX_STRING_CHARS) return;
                    }
                    sb.append('}');
                }
            } finally {
                seen.remove(v);
            }
            return;
        }
        if (v instanceof PyInstance) {
            PyInstance inst = (PyInstance) v;
            if (inst.klass.hasAttr("__repr__")) {
                if (++interp.formatDepth > 32) {
                    interp.formatDepth--;
                    throw limitError(line, "تجاوز حد عمق التحويل إلى نص");
                }
                try {
                    Object r = callMethod(interp, inst, "__repr__", noArgs(), noKwargs(), line);
                    if (!(r instanceof String)) {
                        throw new MiniError(line, "TypeError", "__repr__ يجب أن تعيد نصًا");
                    }
                    sb.append((String) r);
                } finally {
                    interp.formatDepth--;
                }
                return;
            }
            sb.append('<').append(inst.klass.name).append(" object>");
            return;
        }
        sb.append(String.valueOf(v));
    }

    private static String quoteString(String s) {
        StringBuilder sb = new StringBuilder();
        sb.append('\'');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\'': sb.append("\\'"); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\t': sb.append("\\t"); break;
                case '\r': sb.append("\\r"); break;
                default: sb.append(c);
            }
        }
        sb.append('\'');
        return sb.toString();
    }

    /** Structural repr without running user code (trace snapshots). */
    private static String reprSafe(Object v, int depth, Set<Object> seen) {
        if (isNativeValue(v) || v instanceof PyNamedTuple) {
            try {
                StringBuilder sb = new StringBuilder();
                nativeReprInto(null, v, 0, depth, seen, sb);
                return sb.toString();
            } catch (RuntimeException e) {
                return "<" + typeName(v) + ">";
            }
        }
        if (v instanceof PyInstance) {
            PyInstance inst = (PyInstance) v;
            if (depth > 4 || !seen.add(v)) return "<" + inst.klass.name + " object>";
            try {
                StringBuilder sb = new StringBuilder();
                sb.append('<').append(inst.klass.name);
                int shown = 0;
                for (Map.Entry<String, Object> e : inst.fields.entrySet()) {
                    if (++shown > 8) { sb.append(", ..."); break; }
                    sb.append(shown == 1 ? " " : ", ").append(e.getKey()).append('=')
                            .append(reprSafe(e.getValue(), depth + 1, seen));
                }
                sb.append('>');
                return sb.toString();
            } finally {
                seen.remove(v);
            }
        }
        if (v instanceof PyList || v instanceof PyTuple || v instanceof PyDict || v instanceof PySet) {
            if (depth > 6) return "...";
            if (!seen.add(v)) return "...";
            try {
                StringBuilder sb = new StringBuilder();
                if (v instanceof PyList || v instanceof PyTuple) {
                    List<Object> items = v instanceof PyList
                            ? ((PyList) v).items : ((PyTuple) v).items;
                    sb.append(v instanceof PyList ? '[' : '(');
                    int limit = Math.min(items.size(), 20);
                    for (int i = 0; i < limit; i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(reprSafe(items.get(i), depth + 1, seen));
                    }
                    if (items.size() > limit) sb.append(", ...");
                    if (v instanceof PyTuple && items.size() == 1) sb.append(',');
                    sb.append(v instanceof PyList ? ']' : ')');
                } else if (v instanceof PyDict) {
                    PyDict d = (PyDict) v;
                    sb.append('{');
                    int limit = Math.min(d.size(), 20);
                    for (int i = 0; i < limit; i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(reprSafe(d.keys.get(i), depth + 1, seen)).append(": ")
                                .append(reprSafe(d.values.get(i), depth + 1, seen));
                    }
                    if (d.size() > limit) sb.append(", ...");
                    sb.append('}');
                } else {
                    PySet s = (PySet) v;
                    if (s.elems.isEmpty()) return "set()";
                    sb.append('{');
                    int limit = Math.min(s.elems.size(), 20);
                    for (int i = 0; i < limit; i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(reprSafe(s.elems.get(i), depth + 1, seen));
                    }
                    if (s.elems.size() > limit) sb.append(", ...");
                    sb.append('}');
                }
                return sb.toString();
            } finally {
                seen.remove(v);
            }
        }
        if (v instanceof String) return quoteString((String) v);
        if (v == null) return "None";
        if (v instanceof Boolean) return (Boolean) v ? "True" : "False";
        if (v instanceof Double) return formatDouble((Double) v);
        if (v instanceof PyModule) return "<module '" + ((PyModule) v).name + "'>";
        if (v instanceof PyClass) return "<class '" + ((PyClass) v).name + "'>";
        if (v instanceof PyType) return "<class '" + ((PyType) v).name + "'>";
        if (v instanceof PyFunction) return "<function " + ((PyFunction) v).def.name + ">";
        if (v instanceof PyRange) {
            PyRange r = (PyRange) v;
            return "range(" + r.start + ", " + r.stop + (r.step != 1 ? ", " + r.step : "") + ")";
        }
        if (v instanceof IteratorValue) return "<iterator>";
        if (v instanceof PyException) return ((PyException) v).type + "("
                + (((PyException) v).args.items.isEmpty() ? ""
                        : reprSafe(((PyException) v).args.items.get(0), depth + 1, seen)) + ")";
        return String.valueOf(v);
    }

    private static boolean valuesEqual(Interp interp, Object a, Object b, int line) {
        return valuesEqual(interp, a, b, line, 0);
    }

    private static boolean valuesEqual(Interp interp, Object a, Object b, int line, int depth) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        Boolean nativeEq = nativeEquals(interp, a, b, line);
        if (nativeEq != null) return nativeEq;
        if (depth > 64) throw limitError(line, "تجاوز حد عمق المقارنة");
        if (a instanceof PyInstance && ((PyInstance) a).klass.hasAttr("__eq__")) {
            Object r = callMethod(interp, (PyInstance) a, "__eq__",
                    singleArg(b), noKwargs(), line);
            return truthy(interp, r, line);
        }
        if (b instanceof PyInstance && ((PyInstance) b).klass.hasAttr("__eq__")) {
            Object r = callMethod(interp, (PyInstance) b, "__eq__",
                    singleArg(a), noKwargs(), line);
            return truthy(interp, r, line);
        }
        if (isNumber(a) && isNumber(b)) {
            if (!(a instanceof Double) && !(b instanceof Double)) {
                return toLong(a, line, "العدد") == toLong(b, line, "العدد");
            }
            return toDouble(a) == toDouble(b);
        }
        if (a instanceof PyList && b instanceof PyList) {
            return listEqual(interp, ((PyList) a).items, ((PyList) b).items, line, depth);
        }
        if (a instanceof PyTuple && b instanceof PyTuple) {
            return listEqual(interp, ((PyTuple) a).items, ((PyTuple) b).items, line, depth);
        }
        if (a instanceof PyDict && b instanceof PyDict) {
            PyDict da = (PyDict) a, db = (PyDict) b;
            if (da.size() != db.size()) return false;
            for (int i = 0; i < da.size(); i++) {
                if (!db.has(da.keys.get(i), line)) return false;
                if (!valuesEqual(interp, da.values.get(i), db.get(da.keys.get(i), line),
                        line, depth + 1)) return false;
            }
            return true;
        }
        if (a instanceof PySet && b instanceof PySet) {
            PySet sa = (PySet) a, sb = (PySet) b;
            if (sa.elems.size() != sb.elems.size()) return false;
            for (Object e : sa.elems) if (!sb.contains(e, line)) return false;
            return true;
        }
        if (a instanceof PyRange && b instanceof PyRange) {
            PyRange ra = (PyRange) a, rb = (PyRange) b;
            if (ra.size() != rb.size()) return false;
            if (ra.size() == 0) return true;
            if (ra.start != rb.start) return false;
            return ra.size() == 1 || ra.step == rb.step;
        }
        if (a instanceof PyException && b instanceof PyException) return a == b;
        return a.equals(b);
    }

    private static List<Object> singleArg(Object v) {
        List<Object> args = new ArrayList<Object>();
        args.add(v);
        return args;
    }

    private static boolean listEqual(Interp interp, List<Object> a, List<Object> b,
                                     int line, int depth) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            interp.step(line);
            if (!valuesEqual(interp, a.get(i), b.get(i), line, depth + 1)) return false;
        }
        return true;
    }

    private static int compareValues(Interp interp, Object a, Object b, int line) {
        return compareValues(interp, a, b, line, 0);
    }

    private static int compareValues(Interp interp, Object a, Object b, int line, int depth) {
        if (depth > 64) throw limitError(line, "تجاوز حد عمق المقارنة");
        Integer nativeCmp = nativeCompare(interp, a, b, line);
        if (nativeCmp != null) return nativeCmp;
        if (a instanceof PyInstance) {
            PyInstance inst = (PyInstance) a;
            String dunder = inst.klass.hasAttr("__lt__") ? "__lt__"
                    : inst.klass.hasAttr("__le__") ? "__le__" : null;
            if (dunder != null) {
                Object r = callMethod(interp, inst, dunder, singleArg(b), noKwargs(), line);
                boolean less = truthy(interp, r, line);
                if ("__lt__".equals(dunder)) {
                    if (less) return -1;
                    return valuesEqual(interp, a, b, line, depth + 1) ? 0 : 1;
                }
                if (!less) return 1;
                return valuesEqual(interp, a, b, line, depth + 1) ? 0 : -1;
            }
        }
        if (isNumber(a) && isNumber(b)) {
            boolean aLong = !(a instanceof Double), bLong = !(b instanceof Double);
            if (aLong && bLong) {
                return Long.compare(toLong(a, line, "العدد"), toLong(b, line, "العدد"));
            }
            return Double.compare(toDouble(a), toDouble(b));
        }
        if (a instanceof String && b instanceof String) {
            return ((String) a).compareTo((String) b);
        }
        List<Object> la = sequenceItems(a), lb = sequenceItems(b);
        if (la != null && lb != null && sameSequenceKind(a, b)) {
            int n = Math.min(la.size(), lb.size());
            for (int i = 0; i < n; i++) {
                interp.step(line);
                if (!valuesEqual(interp, la.get(i), lb.get(i), line, depth + 1)) {
                    return compareValues(interp, la.get(i), lb.get(i), line, depth + 1);
                }
            }
            return Integer.compare(la.size(), lb.size());
        }
        throw new MiniError(line, "TypeError",
                "لا يمكن مقارنة " + typeName(a) + " مع " + typeName(b));
    }

    private static List<Object> sequenceItems(Object v) {
        if (v instanceof PyList) return ((PyList) v).items;
        if (v instanceof PyTuple) return ((PyTuple) v).items;
        return null;
    }

    private static boolean sameSequenceKind(Object a, Object b) {
        return (a instanceof PyList && b instanceof PyList)
                || (a instanceof PyTuple && b instanceof PyTuple);
    }

    private static boolean containsValue(Interp interp, Object container, Object item, int line) {
        Boolean nativeContains = nativeContains(interp, container, item, line);
        if (nativeContains != null) return nativeContains;
        if (container instanceof String) {
            if (!(item instanceof String)) {
                throw new MiniError(line, "TypeError", "العضوية في نص تحتاج نصًا");
            }
            interp.step(line, 1 + ((String) container).length() / 100);
            return ((String) container).contains((String) item);
        }
        if (container instanceof PyDict) return ((PyDict) container).has(item, line);
        if (container instanceof PySet) return ((PySet) container).contains(item, line);
        if (container instanceof PyRange) {
            if (!isNumber(item) || item instanceof Double) return false;
            return ((PyRange) container).containsLong(toLong(item, line, "العدد"));
        }
        List<Object> items = null;
        if (container instanceof PyList) items = ((PyList) container).items;
        else if (container instanceof PyTuple) items = ((PyTuple) container).items;
        if (items != null) {
            for (Object e : items) {
                interp.step(line);
                if (valuesEqual(interp, e, item, line)) return true;
            }
            return false;
        }
        if (container instanceof PyInstance
                && ((PyInstance) container).klass.hasAttr("__contains__")) {
            Object r = callMethod(interp, (PyInstance) container, "__contains__",
                    singleArg(item), noKwargs(), line);
            return truthy(interp, r, line);
        }
        throw new MiniError(line, "TypeError",
                "لا يمكن فحص العضوية في " + typeName(container));
    }

    private static Object arithmetic(Interp interp, String op, Object a, Object b, int line) {
        // user-defined operators
        String dunder = null;
        if ("+".equals(op)) dunder = "__add__";
        else if ("-".equals(op)) dunder = "__sub__";
        else if ("*".equals(op)) dunder = "__mul__";
        else if ("/".equals(op)) dunder = "__truediv__";
        else if ("//".equals(op)) dunder = "__floordiv__";
        else if ("%".equals(op)) dunder = "__mod__";
        else if ("**".equals(op)) dunder = "__pow__";
        if (dunder != null) {
            if (a instanceof PyInstance && ((PyInstance) a).klass.hasAttr(dunder)) {
                return callMethod(interp, (PyInstance) a, dunder, singleArg(b), noKwargs(), line);
            }
            String rdunder = "__r" + dunder.substring(2);
            if (b instanceof PyInstance && ((PyInstance) b).klass.hasAttr(rdunder)) {
                return callMethod(interp, (PyInstance) b, rdunder, singleArg(a), noKwargs(), line);
            }
        }
        Object nativeResult = nativeArithmetic(interp, op, a, b, line);
        if (nativeResult != NOT_HANDLED) return nativeResult;
        if ("+".equals(op) && a instanceof String && b instanceof String) {
            String r = (String) a + (String) b;
            checkStringLength(r, line);
            interp.step(line, 1 + r.length() / 100);
            return r;
        }
        if ("+".equals(op) && a instanceof PyList && b instanceof PyList) {
            int size = ((PyList) a).items.size() + ((PyList) b).items.size();
            checkCollectionSize(size, line);
            interp.step(line, size);
            PyList r = new PyList(((PyList) a).items);
            r.items.addAll(((PyList) b).items);
            return r;
        }
        if ("+".equals(op) && a instanceof PyTuple && b instanceof PyTuple) {
            int size = ((PyTuple) a).items.size() + ((PyTuple) b).items.size();
            checkCollectionSize(size, line);
            interp.step(line, size);
            List<Object> items = new ArrayList<Object>(((PyTuple) a).items);
            items.addAll(((PyTuple) b).items);
            return new PyTuple(items);
        }
        if ("*".equals(op) && isRepeatable(a) && isNumber(b) && !(b instanceof Double)) {
            return repeatSequence(interp, a, toLong(b, line, "عدد التكرار"), line);
        }
        if ("*".equals(op) && isRepeatable(b) && isNumber(a) && !(a instanceof Double)) {
            return repeatSequence(interp, b, toLong(a, line, "عدد التكرار"), line);
        }
        if (a instanceof PySet && b instanceof PySet) {
            return setOperation(interp, op, (PySet) a, (PySet) b, line);
        }
        if ("|".equals(op) && a instanceof PyDict && b instanceof PyDict) {
            PyDict r = ((PyDict) a).copy();
            PyDict other = (PyDict) b;
            interp.step(line, other.size());
            for (int i = 0; i < other.size(); i++) r.put(other.keys.get(i), other.values.get(i), line);
            return r;
        }
        if ("%".equals(op) && a instanceof String) {
            return percentFormat(interp, (String) a, b, line);
        }
        if (isBitwise(op)) {
            if (a instanceof Boolean && b instanceof Boolean
                    && ("&".equals(op) || "|".equals(op) || "^".equals(op))) {
                boolean x = (Boolean) a, y = (Boolean) b;
                if ("&".equals(op)) return x & y;
                if ("|".equals(op)) return x | y;
                return x ^ y;
            }
            if (!isNumber(a) || !isNumber(b) || a instanceof Double || b instanceof Double) {
                throw new MiniError(line, "TypeError", "لا يمكن تنفيذ العملية " + op + " بين "
                        + typeName(a) + " و " + typeName(b));
            }
            long x = toLong(a, line, "العدد");
            long y = toLong(b, line, "العدد");
            if ("&".equals(op)) return x & y;
            if ("|".equals(op)) return x | y;
            if ("^".equals(op)) return x ^ y;
            if (y < 0) throw new MiniError(line, "ValueError", "عدد الإزاحة لا يمكن أن يكون سالبًا");
            if (y > 62) throw new MiniError(line, "OverflowError", "العدد كبير جدًا على هذا المفسر الجزئي");
            if ("<<".equals(op)) {
                long r = x << y;
                if (y > 0 && (r >> y) != x) {
                    throw new MiniError(line, "OverflowError", "العدد كبير جدًا على هذا المفسر الجزئي");
                }
                return r;
            }
            return x >> y;
        }
        if (!isNumber(a) || !isNumber(b)) {
            throw new MiniError(line, "TypeError", "لا يمكن تنفيذ العملية " + op + " بين "
                    + typeName(a) + " و " + typeName(b));
        }
        boolean bothLong = !(a instanceof Double) && !(b instanceof Double);
        if (bothLong && !"/".equals(op)) {
            long x = toLong(a, line, "العدد");
            long y = toLong(b, line, "العدد");
            try {
                if ("+".equals(op)) return Math.addExact(x, y);
                if ("-".equals(op)) return Math.subtractExact(x, y);
                if ("*".equals(op)) return Math.multiplyExact(x, y);
                if ("//".equals(op)) {
                    if (y == 0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                    if (x == Long.MIN_VALUE && y == -1) {
                        throw new MiniError(line, "OverflowError", "العدد كبير جدًا على هذا المفسر الجزئي");
                    }
                    return Math.floorDiv(x, y);
                }
                if ("%".equals(op)) {
                    if (y == 0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر (باقي القسمة)");
                    return Math.floorMod(x, y);
                }
                if ("**".equals(op)) {
                    if (x == 0 && y < 0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                    if (y < 0) return Math.pow(x, y);
                    if (x == 0) return y == 0 ? 1L : 0L;
                    if (x == 1) return 1L;
                    if (x == -1) return (y % 2 == 0) ? 1L : -1L;
                    if (y > 63) throw new MiniError(line, "OverflowError", "العدد كبير جدًا على هذا المفسر الجزئي");
                    long r = 1;
                    for (long i = 0; i < y; i++) r = Math.multiplyExact(r, x);
                    return r;
                }
            } catch (ArithmeticException e) {
                throw new MiniError(line, "OverflowError", "العدد كبير جدًا على هذا المفسر الجزئي");
            }
        }
        double x = toDouble(a);
        double y = toDouble(b);
        if ("+".equals(op)) return x + y;
        if ("-".equals(op)) return x - y;
        if ("*".equals(op)) return x * y;
        if ("/".equals(op)) {
            if (y == 0.0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
            return x / y;
        }
        if ("//".equals(op)) {
            if (y == 0.0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
            return Math.floor(x / y);
        }
        if ("%".equals(op)) {
            if (y == 0.0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر (باقي القسمة)");
            return x - Math.floor(x / y) * y;
        }
        if ("**".equals(op)) {
            double r = Math.pow(x, y);
            if (Double.isNaN(r) && !Double.isNaN(x) && !Double.isNaN(y)) {
                throw new MiniError(line, "ValueError", "نتيجة مركبة غير مدعومة");
            }
            return r;
        }
        throw new MiniError(line, "عملية غير مدعومة: " + op);
    }

    private static boolean isBitwise(String op) {
        return "&".equals(op) || "|".equals(op) || "^".equals(op)
                || "<<".equals(op) || ">>".equals(op);
    }

    private static boolean isRepeatable(Object v) {
        return v instanceof String || v instanceof PyList || v instanceof PyTuple;
    }

    private static Object repeatSequence(Interp interp, Object seq, long n, int line) {
        if (seq instanceof String) {
            String s = (String) seq;
            if (n <= 0 || s.isEmpty()) return "";
            if (n > MAX_STRING_CHARS || s.length() * n > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            interp.step(line, 1 + (int) (s.length() * n) / 100);
            StringBuilder sb = new StringBuilder();
            for (long i = 0; i < n; i++) sb.append(s);
            return sb.toString();
        }
        List<Object> items = seq instanceof PyList ? ((PyList) seq).items : ((PyTuple) seq).items;
        if (n <= 0 || items.isEmpty()) {
            return seq instanceof PyList ? new PyList() : new PyTuple(new ArrayList<Object>());
        }
        long size = (long) items.size() * n;
        if (size > MAX_COLLECTION_SIZE) {
            throw limitError(line, "تجاوز حد حجم المجموعة المسموح (" + MAX_COLLECTION_SIZE + " عنصر)");
        }
        interp.step(line, (int) size);
        List<Object> out = new ArrayList<Object>();
        for (long i = 0; i < n; i++) out.addAll(items);
        return seq instanceof PyList ? new PyList(out) : new PyTuple(out);
    }

    private static Object setOperation(Interp interp, String op, PySet a, PySet b, int line) {
        PySet r = new PySet();
        interp.step(line, a.elems.size() + b.elems.size());
        if ("|".equals(op)) {
            for (Object e : a.elems) r.add(e, line);
            for (Object e : b.elems) r.add(e, line);
            return r;
        }
        if ("&".equals(op)) {
            for (Object e : a.elems) if (b.contains(e, line)) r.add(e, line);
            return r;
        }
        if ("-".equals(op)) {
            for (Object e : a.elems) if (!b.contains(e, line)) r.add(e, line);
            return r;
        }
        if ("^".equals(op)) {
            for (Object e : a.elems) if (!b.contains(e, line)) r.add(e, line);
            for (Object e : b.elems) if (!a.contains(e, line)) r.add(e, line);
            return r;
        }
        throw new MiniError(line, "TypeError", "لا يمكن تنفيذ العملية " + op + " بين مجموعتين");
    }

    private static String percentFormat(Interp interp, String fmt, Object arg, int line) {
        List<Object> args = arg instanceof PyTuple
                ? ((PyTuple) arg).items : singleArg(arg);
        StringBuilder sb = new StringBuilder();
        int argIdx = 0;
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c != '%') { sb.append(c); continue; }
            if (i + 1 < fmt.length() && fmt.charAt(i + 1) == '%') {
                sb.append('%');
                i++;
                continue;
            }
            int j = i + 1;
            StringBuilder spec = new StringBuilder();
            while (j < fmt.length() && "0123456789.-+ ".indexOf(fmt.charAt(j)) >= 0) {
                spec.append(fmt.charAt(j));
                j++;
            }
            if (j >= fmt.length() || argIdx >= args.size()) {
                throw new MiniError(line, "TypeError", "وسائط تنسيق % غير كافية");
            }
            char conv = fmt.charAt(j);
            Object v = args.get(argIdx++);
            String piece;
            if (conv == 's') piece = format(interp, v, line);
            else if (conv == 'r') piece = repr(interp, v, line);
            else if (conv == 'd' || conv == 'i') {
                if (!isNumber(v)) throw new MiniError(line, "TypeError", "%d يحتاج عددًا");
                piece = String.valueOf((long) toDouble(v));
            } else if (conv == 'f' || conv == 'e' || conv == 'g') {
                if (!isNumber(v)) throw new MiniError(line, "TypeError", "%" + conv + " يحتاج عددًا");
                piece = formatWithSpec(interp, v, spec.toString() + conv, line);
            } else {
                throw new MiniError(line, "ValueError", "تنسيق %" + conv + " غير مدعوم");
            }
            sb.append(piece);
            if (sb.length() > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            i = j;
        }
        return sb.toString();
    }

    /** Minimal format-spec support: [fill/align][width][.precision][fFeEgG%ds]. */
    private static String formatWithSpec(Interp interp, Object v, String spec, int line) {
        if (spec == null || spec.isEmpty()) return format(interp, v, line);
        if ((v instanceof PyFraction || v instanceof PyDecimal)
                && spec.matches(".*[feFgG%]$")) {
            return formatWithSpec(interp, numericToDouble(v, line), spec, line);
        }
        if (spec.startsWith("%") && (v instanceof PyDate || v instanceof PyDateTime
                || v instanceof PyTimeOfDay)) {
            LocalDate d = v instanceof PyDateTime ? ((PyDateTime) v).dt.toLocalDate()
                    : v instanceof PyDate ? ((PyDate) v).date : LocalDate.of(1900, 1, 1);
            LocalTime t = v instanceof PyDateTime ? ((PyDateTime) v).dt.toLocalTime()
                    : v instanceof PyTimeOfDay ? ((PyTimeOfDay) v).time : LocalTime.MIDNIGHT;
            return strftimeFormat(spec, d, t, 0, line);
        }
        String s = spec;
        char align = 0;
        char fill = ' ';
        if (s.length() >= 2 && "<>^=".indexOf(s.charAt(1)) >= 0) {
            fill = s.charAt(0);
            align = s.charAt(1);
            s = s.substring(2);
        } else if (!s.isEmpty() && "<>^=".indexOf(s.charAt(0)) >= 0) {
            align = s.charAt(0);
            s = s.substring(1);
        }
        boolean zeroPad = false;
        if (s.startsWith("0") && s.length() > 1 && Character.isDigit(s.charAt(1))) {
            zeroPad = true;
            s = s.substring(1);
        }
        int width = 0;
        int i = 0;
        while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
        if (i > 0) {
            if (i > 6) {
                throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            width = Integer.parseInt(s.substring(0, i));
            if (width > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            s = s.substring(i);
        }
        int precision = -1;
        if (s.startsWith(".")) {
            int j = 1;
            while (j < s.length() && Character.isDigit(s.charAt(j))) j++;
            if (j == 1) throw new MiniError(line, "ValueError", "مواصفة تنسيق غير صالحة: " + spec);
            precision = j - 1 > 6 ? 100 : Integer.parseInt(s.substring(1, j));
            if (precision > 100) precision = 100;
            s = s.substring(j);
        }
        String type = s;
        String core;
        if (type.isEmpty()) {
            if (precision >= 0 && isNumber(v)) {
                core = String.format(java.util.Locale.US, "%." + precision + "f", toDouble(v));
            } else {
                core = format(interp, v, line);
                if (precision >= 0 && core.length() > precision) core = core.substring(0, precision);
            }
        } else if ("f".equals(type) || "F".equals(type)) {
            if (!isNumber(v)) throw new MiniError(line, "TypeError", "تنسيق f يحتاج عددًا");
            core = String.format(java.util.Locale.US, "%." + (precision < 0 ? 6 : precision) + "f",
                    toDouble(v));
        } else if ("e".equals(type) || "E".equals(type)) {
            if (!isNumber(v)) throw new MiniError(line, "TypeError", "تنسيق e يحتاج عددًا");
            core = String.format(java.util.Locale.US, "%." + (precision < 0 ? 6 : precision) + type,
                    toDouble(v));
        } else if ("g".equals(type) || "G".equals(type)) {
            if (!isNumber(v)) throw new MiniError(line, "TypeError", "تنسيق g يحتاج عددًا");
            core = String.format(java.util.Locale.US,
                    "%." + (precision < 0 ? 6 : Math.max(1, precision)) + type, toDouble(v));
            if (core.contains(".") && !core.contains("e") && !core.contains("E")) {
                while (core.endsWith("0")) core = core.substring(0, core.length() - 1);
                if (core.endsWith(".")) core = core.substring(0, core.length() - 1);
            }
        } else if ("%".equals(type)) {
            if (!isNumber(v)) throw new MiniError(line, "TypeError", "تنسيق % يحتاج عددًا");
            core = String.format(java.util.Locale.US, "%." + (precision < 0 ? 6 : precision) + "f%%",
                    toDouble(v) * 100.0);
        } else if ("d".equals(type) || "i".equals(type)) {
            if (!isNumber(v)) throw new MiniError(line, "TypeError", "تنسيق d يحتاج عددًا");
            core = String.valueOf(strictLong(v instanceof Double
                    ? (long) toDouble(v) : v, line, "العدد"));
        } else if ("s".equals(type)) {
            core = format(interp, v, line);
            if (precision >= 0 && core.length() > precision) core = core.substring(0, precision);
        } else {
            throw new MiniError(line, "ValueError", "مواصفة تنسيق غير مدعومة: " + spec);
        }
        if (core.length() >= width) return core;
        int pad = width - core.length();
        if (align == 0) align = isNumber(v) ? '>' : '<';
        if (zeroPad && align == '>' && isNumber(v)) {
            boolean neg = core.startsWith("-");
            String zeros = repeatChar('0', pad);
            return neg ? "-" + zeros + core.substring(1) : zeros + core;
        }
        String padding = repeatChar(fill, pad);
        if (align == '<') return core + padding;
        if (align == '^') {
            int left = pad / 2;
            return repeatChar(fill, left) + core + repeatChar(fill, pad - left);
        }
        return padding + core;
    }

    private static String repeatChar(char c, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(c);
        return sb.toString();
    }

    // -------------------------------------------------------------- iteration

    private interface PyIterator {
        boolean hasNext(Interp interp, int line);
        Object next(Interp interp, int line);
    }

    private static final class IteratorValue {
        final PyIterator iterator;
        IteratorValue(PyIterator iterator) { this.iterator = iterator; }
    }

    private static PyIterator getIterator(Interp interp, Object v, int line) {
        if (v instanceof IteratorValue) return ((IteratorValue) v).iterator;
        if (v instanceof PyRange) {
            final PyRange r = (PyRange) v;
            return new PyIterator() {
                long current = r.start;
                public boolean hasNext(Interp interp, int line) {
                    return r.step > 0 ? current < r.stop : current > r.stop;
                }
                public Object next(Interp interp, int line) {
                    long value = current;
                    if (r.step > 0 && current > Long.MAX_VALUE - r.step) current = r.stop;
                    else if (r.step < 0 && current < Long.MIN_VALUE - r.step) current = r.stop;
                    else current += r.step;
                    return value;
                }
            };
        }
        if (v instanceof String) {
            final String str = (String) v;
            return new PyIterator() {
                int offset = 0;
                public boolean hasNext(Interp interp, int line) { return offset < str.length(); }
                public Object next(Interp interp, int line) {
                    int cp = str.codePointAt(offset);
                    offset += Character.charCount(cp);
                    return new String(Character.toChars(cp));
                }
            };
        }
        final List<Object> snapshot;
        List<Object> nativeItems = nativeIterableItems(v, line);
        if (nativeItems != null) snapshot = nativeItems;
        else if (v instanceof PyList) snapshot = ((PyList) v).items; // live, like Python
        else if (v instanceof PyTuple) snapshot = ((PyTuple) v).items;
        else if (v instanceof PyDict) snapshot = new ArrayList<Object>(((PyDict) v).keys);
        else if (v instanceof PySet) snapshot = new ArrayList<Object>(((PySet) v).elems);
        else if (v instanceof PyInstance
                && ((PyInstance) v).klass.hasAttr("__iter__")) {
            Object r = callMethod(interp, (PyInstance) v, "__iter__", noArgs(), noKwargs(), line);
            if (r == v) {
                throw new MiniError(line, "TypeError",
                        "__iter__ يجب أن تعيد كائنًا قابلًا للتكرار مختلفًا في هذا المفسر الجزئي");
            }
            return getIterator(interp, r, line);
        } else {
            throw new MiniError(line, "TypeError",
                    "النوع " + typeName(v) + " غير قابل للتكرار عليه");
        }
        return new PyIterator() {
            int idx = 0;
            public boolean hasNext(Interp interp, int line) { return idx < snapshot.size(); }
            public Object next(Interp interp, int line) { return snapshot.get(idx++); }
        };
    }

    /** Materialises an iterable, bounded by the collection cap. */
    private static List<Object> materialize(Interp interp, Object v, int line) {
        if (v instanceof PyRange) {
            long size = ((PyRange) v).size();
            if (size > MAX_COLLECTION_SIZE) {
                throw limitError(line, "تجاوز حد حجم المجموعة المسموح (" + MAX_COLLECTION_SIZE + " عنصر)");
            }
        }
        PyIterator it = getIterator(interp, v, line);
        List<Object> out = new ArrayList<Object>();
        while (it.hasNext(interp, line)) {
            interp.step(line);
            out.add(it.next(interp, line));
            checkCollectionSize(out.size(), line);
        }
        return out;
    }

    private static int lengthOf(Interp interp, Object v, int line) {
        Integer nativeLen = nativeLength(v, line);
        if (nativeLen != null) return nativeLen;
        if (v instanceof String) {
            String s = (String) v;
            return s.codePointCount(0, s.length());
        }
        if (v instanceof PyList) return ((PyList) v).items.size();
        if (v instanceof PyTuple) return ((PyTuple) v).items.size();
        if (v instanceof PyDict) return ((PyDict) v).size();
        if (v instanceof PySet) return ((PySet) v).elems.size();
        if (v instanceof PyRange) {
            long size = ((PyRange) v).size();
            if (size > Integer.MAX_VALUE) {
                throw new MiniError(line, "OverflowError", "العدد كبير جدًا على هذا المفسر الجزئي");
            }
            return (int) size;
        }
        if (v instanceof PyInstance && ((PyInstance) v).klass.hasAttr("__len__")) {
            Object r = callMethod(interp, (PyInstance) v, "__len__", noArgs(), noKwargs(), line);
            long n = strictLong(r, line, "نتيجة __len__");
            if (n < 0 || n > Integer.MAX_VALUE) {
                throw new MiniError(line, "ValueError", "__len__ يجب أن تعيد عددًا غير سالب");
            }
            return (int) n;
        }
        throw new MiniError(line, "TypeError",
                "len() لا تعمل على " + typeName(v));
    }

    private static int normalizeIndex(long idx, int size, int line, String what) {
        long i = idx < 0 ? idx + size : idx;
        if (i < 0 || i >= size) {
            throw new MiniError(line, "IndexError", what + " خارج النطاق");
        }
        return (int) i;
    }

    private static Object getItem(Interp interp, Object obj, Object key, int line) {
        Object nativeItem = nativeGetItem(interp, obj, key, line);
        if (nativeItem != NOT_HANDLED) return nativeItem;
        if (obj instanceof PyDict) {
            PyDict d = (PyDict) obj;
            if (!d.has(key, line)) {
                throw new MiniError(line, "KeyError",
                        "المفتاح " + reprSafe(key, 0,
                                Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()))
                                + " غير موجود في القاموس");
            }
            return d.get(key, line);
        }
        if (obj instanceof String) {
            String s = (String) obj;
            int[] cps = s.codePoints().toArray();
            int i = normalizeIndex(strictLong(key, line, "الفهرس"), cps.length, line, "فهرس النص");
            return new String(Character.toChars(cps[i]));
        }
        List<Object> items = sequenceItems(obj);
        if (items != null) {
            int i = normalizeIndex(strictLong(key, line, "الفهرس"), items.size(), line, "الفهرس");
            return items.get(i);
        }
        if (obj instanceof PyRange) {
            PyRange r = (PyRange) obj;
            long size = r.size();
            long idx = strictLong(key, line, "الفهرس");
            long i = idx < 0 ? idx + size : idx;
            if (i < 0 || i >= size) throw new MiniError(line, "IndexError", "الفهرس خارج النطاق");
            return r.start + i * r.step;
        }
        if (obj instanceof PyInstance
                && ((PyInstance) obj).klass.hasAttr("__getitem__")) {
            return callMethod(interp, (PyInstance) obj, "__getitem__",
                    singleArg(key), noKwargs(), line);
        }
        throw new MiniError(line, "TypeError",
                "النوع " + typeName(obj) + " لا يدعم الفهرسة");
    }

    private static void setItem(Interp interp, Object obj, Object key, Object value, int line) {
        if (nativeSetItem(interp, obj, key, value, line)) return;
        if (obj instanceof PyList) {
            List<Object> items = ((PyList) obj).items;
            int i = normalizeIndex(strictLong(key, line, "الفهرس"), items.size(), line, "الفهرس");
            items.set(i, value);
            return;
        }
        if (obj instanceof PyDict) {
            ((PyDict) obj).put(key, value, line);
            return;
        }
        if (obj instanceof PyInstance
                && ((PyInstance) obj).klass.hasAttr("__setitem__")) {
            List<Object> args = new ArrayList<Object>();
            args.add(key);
            args.add(value);
            callMethod(interp, (PyInstance) obj, "__setitem__", args, noKwargs(), line);
            return;
        }
        throw new MiniError(line, "TypeError",
                "النوع " + typeName(obj) + " لا يدعم الإسناد بالفهرس");
    }

    private static void delItem(Interp interp, Object obj, Object key, int line) {
        if (nativeDelItem(interp, obj, key, line)) return;
        if (obj instanceof PyList) {
            List<Object> items = ((PyList) obj).items;
            int i = normalizeIndex(strictLong(key, line, "الفهرس"), items.size(), line, "الفهرس");
            items.remove(i);
            return;
        }
        if (obj instanceof PyDict) {
            PyDict d = (PyDict) obj;
            if (!d.has(key, line)) {
                throw new MiniError(line, "KeyError", "المفتاح غير موجود في القاموس");
            }
            d.remove(key, line);
            return;
        }
        throw new MiniError(line, "TypeError",
                "النوع " + typeName(obj) + " لا يدعم الحذف بالفهرس");
    }

    /** Slice bounds resolved against a size; returns indices to take. */
    private static List<Integer> sliceIndices(int size, Long start, Long stop, Long step,
                                              int line) {
        long st = step == null ? 1 : step;
        if (st == 0) throw new MiniError(line, "ValueError", "خطوة الشريحة لا يمكن أن تكون صفرًا");
        List<Integer> indices = new ArrayList<Integer>();
        if (st > 0) {
            long from = start == null ? 0 : (start < 0 ? Math.max(0, start + size)
                    : Math.min(start, size));
            long to = stop == null ? size : (stop < 0 ? Math.max(0, stop + size)
                    : Math.min(stop, size));
            for (long i = from; i < to; i += st) indices.add((int) i);
        } else {
            long from = start == null ? size - 1 : (start < 0 ? start + size
                    : Math.min(start, size - 1));
            long to = stop == null ? -1 : (stop < 0 ? stop + size : Math.min(stop, size - 1));
            for (long i = from; i > to; i += st) {
                if (i >= 0 && i < size) indices.add((int) i);
            }
        }
        return indices;
    }

    private static Object getSlice(Interp interp, Object obj, Long start, Long stop,
                                   Long step, int line) {
        Object nativeSlice = nativeGetSlice(interp, obj, start, stop, step, line);
        if (nativeSlice != NOT_HANDLED) return nativeSlice;
        if (obj instanceof String) {
            int[] cps = ((String) obj).codePoints().toArray();
            StringBuilder sb = new StringBuilder();
            for (int i : sliceIndices(cps.length, start, stop, step, line)) {
                sb.appendCodePoint(cps[i]);
            }
            return sb.toString();
        }
        if (obj instanceof PyList) {
            List<Object> items = ((PyList) obj).items;
            PyList r = new PyList();
            for (int i : sliceIndices(items.size(), start, stop, step, line)) {
                r.items.add(items.get(i));
            }
            interp.step(line, Math.max(1, r.items.size()));
            return r;
        }
        if (obj instanceof PyTuple) {
            List<Object> items = ((PyTuple) obj).items;
            List<Object> out = new ArrayList<Object>();
            for (int i : sliceIndices(items.size(), start, stop, step, line)) {
                out.add(items.get(i));
            }
            return new PyTuple(out);
        }
        if (obj instanceof PyRange) {
            PyRange r = (PyRange) obj;
            long size = r.size();
            if (size > MAX_COLLECTION_SIZE) {
                throw limitError(line, "تجاوز حد حجم المجموعة المسموح (" + MAX_COLLECTION_SIZE + " عنصر)");
            }
            List<Object> out = new ArrayList<Object>();
            for (int i : sliceIndices((int) size, start, stop, step, line)) {
                out.add(r.start + (long) i * r.step);
            }
            return new PyList(out);
        }
        throw new MiniError(line, "TypeError",
                "النوع " + typeName(obj) + " لا يدعم الشرائح");
    }

    // ------------------------------------------------------------ attributes

    private static final String[] LIST_METHODS = {"append", "extend", "insert", "remove",
            "pop", "clear", "index", "count", "sort", "reverse", "copy"};
    private static final String[] TUPLE_METHODS = {"index", "count"};
    private static final String[] DICT_METHODS = {"get", "keys", "values", "items",
            "update", "pop", "setdefault", "clear", "copy"};
    private static final String[] SET_METHODS = {"add", "remove", "discard", "clear",
            "union", "intersection", "difference", "symmetric_difference", "copy",
            "issubset", "issuperset", "isdisjoint", "update"};
    private static final String[] STR_METHODS = {"upper", "lower", "title", "capitalize",
            "swapcase", "strip", "lstrip", "rstrip", "split", "rsplit", "join", "replace",
            "startswith", "endswith", "find", "rfind", "index", "count", "isdigit",
            "isalpha", "isalnum", "isspace", "isupper", "islower", "format", "center",
            "ljust", "rjust", "zfill", "partition", "splitlines"};
    private static final String[] FILE_METHODS = {"read", "readline", "readlines", "write",
            "close", "seek", "tell", "__enter__", "__exit__"};

    private static boolean inArray(String[] arr, String name) {
        for (String s : arr) if (s.equals(name)) return true;
        return false;
    }

    private static Object unwrapClassAttr(Object attr, Object self, PyClass owner,
                                          Interp interp, int line, boolean viaInstance) {
        if (attr instanceof PyFunction) {
            PyFunction fn = (PyFunction) attr;
            if (fn.ownerClass == null) fn.ownerClass = owner;
            return viaInstance ? new BoundMethod(fn, self) : fn;
        }
        if (attr instanceof PyStaticMethod) {
            PyFunction fn = ((PyStaticMethod) attr).fn;
            if (fn.ownerClass == null) fn.ownerClass = owner;
            return fn;
        }
        if (attr instanceof PyClassMethod) {
            PyFunction fn = ((PyClassMethod) attr).fn;
            if (fn.ownerClass == null) fn.ownerClass = owner;
            Object cls = self instanceof PyInstance ? ((PyInstance) self).klass : self;
            return new BoundMethod(fn, cls == null ? owner : cls);
        }
        if (attr instanceof PyProperty) {
            PyProperty prop = (PyProperty) attr;
            if (!viaInstance) return prop;
            if (prop.getter == null) {
                throw new MiniError(line, "AttributeError", "خاصية بلا قارئ (getter)");
            }
            if (prop.getter.ownerClass == null) prop.getter.ownerClass = owner;
            return callUserFunction(interp, prop.getter, self, noArgs(), noKwargs(), line);
        }
        return attr;
    }

    private static Object getAttr(Interp interp, Object obj, String name, int line) {
        if (obj instanceof PyClass && ((PyClass) obj).nativeId != null) {
            Object classAttr = nativeClassAttr(((PyClass) obj).nativeId, name, line);
            if (classAttr != NOT_HANDLED) return classAttr;
        } else {
            Object nativeAttr = nativeGetAttr(interp, obj, name, line);
            if (nativeAttr != NOT_HANDLED) return nativeAttr;
        }
        if (obj instanceof PyModule) {
            PyModule m = (PyModule) obj;
            if (m.members.containsKey(name)) return m.members.get(name);
            throw new MiniError(line, "AttributeError",
                    "الوحدة «" + m.name + "» ليس فيها «" + name + "»");
        }
        if (obj instanceof PyInstance) {
            PyInstance inst = (PyInstance) obj;
            Object[] found = inst.klass.lookupWithOwner(name);
            if (found != null && found[0] instanceof PyProperty) {
                return unwrapClassAttr(found[0], inst, (PyClass) found[1], interp, line, true);
            }
            if (inst.fields.containsKey(name)) return inst.fields.get(name);
            if (found != null) {
                return unwrapClassAttr(found[0], inst, (PyClass) found[1], interp, line, true);
            }
            throw new MiniError(line, "AttributeError",
                    "الكائن من فئة «" + inst.klass.name + "» ليس فيه «" + name + "»");
        }
        if (obj instanceof SuperProxy) {
            SuperProxy sp = (SuperProxy) obj;
            Object base = sp.startFrom == null ? null : sp.startFrom.base;
            while (base instanceof PyClass) {
                PyClass bc = (PyClass) base;
                if (bc.attrs.containsKey(name)) {
                    return unwrapClassAttr(bc.attrs.get(name), sp.self, bc,
                            interp, line, true);
                }
                base = bc.base;
            }
            if (base instanceof PyType && isExceptionTypeName(((PyType) base).name)
                    && "__init__".equals(name)) {
                return new BuiltinFn("exception-init", "__init__", sp.self);
            }
            throw new MiniError(line, "AttributeError",
                    "لا يوجد «" + name + "» في الفئة الأب");
        }
        if (obj instanceof PyClass) {
            PyClass c = (PyClass) obj;
            Object[] found = c.lookupWithOwner(name);
            if (found != null) {
                return unwrapClassAttr(found[0], c, (PyClass) found[1], interp, line, false);
            }
            if ("__name__".equals(name)) return c.name;
            throw new MiniError(line, "AttributeError",
                    "الفئة «" + c.name + "» ليس فيها «" + name + "»");
        }
        if (obj instanceof PyType) {
            if ("__name__".equals(name)) return ((PyType) obj).name;
            throw new MiniError(line, "AttributeError",
                    "النوع «" + ((PyType) obj).name + "» ليس فيه «" + name + "»");
        }
        if (obj instanceof PyFunction) {
            if ("__name__".equals(name)) return ((PyFunction) obj).def.name;
            throw new MiniError(line, "AttributeError", "الدالة ليس فيها «" + name + "»");
        }
        if (obj instanceof PyException) {
            PyException e = (PyException) obj;
            if ("args".equals(name)) return e.args;
            throw new MiniError(line, "AttributeError", "الاستثناء ليس فيه «" + name + "»");
        }
        if (obj instanceof PyRange) {
            PyRange r = (PyRange) obj;
            if ("start".equals(name)) return r.start;
            if ("stop".equals(name)) return r.stop;
            if ("step".equals(name)) return r.step;
            if ("index".equals(name) || "count".equals(name)) {
                return new BuiltinFn("method:" + name, name, obj);
            }
            throw new MiniError(line, "AttributeError", "range ليس فيه «" + name + "»");
        }
        String[] methods = null;
        if (obj instanceof PyList) methods = LIST_METHODS;
        else if (obj instanceof PyTuple) methods = TUPLE_METHODS;
        else if (obj instanceof PyDict) methods = DICT_METHODS;
        else if (obj instanceof PySet) methods = SET_METHODS;
        else if (obj instanceof String) methods = STR_METHODS;
        else if (obj instanceof VirtualFile) {
            if ("closed".equals(name)) return ((VirtualFile) obj).closed;
            if ("name".equals(name)) return ((VirtualFile) obj).name;
            if ("mode".equals(name)) return ((VirtualFile) obj).mode;
            methods = FILE_METHODS;
        }
        if (methods != null && inArray(methods, name)) {
            return new BuiltinFn("method:" + name, name, obj);
        }
        throw new MiniError(line, "AttributeError",
                "النوع " + typeName(obj) + " ليس فيه «" + name + "»");
    }

    private static boolean hasAttr(Interp interp, Object obj, String name, int line) {
        try {
            getAttr(interp, obj, name, line);
            return true;
        } catch (MiniError e) {
            if ("AttributeError".equals(e.pyType)) return false;
            throw e;
        }
    }

    private static void setAttr(Interp interp, Object obj, String name, Object value, int line) {
        if (nativeSetAttr(obj, name, value, line)) return;
        if (obj instanceof PyInstance) {
            PyInstance inst = (PyInstance) obj;
            Object[] found = inst.klass.lookupWithOwner(name);
            if (found != null && found[0] instanceof PyProperty) {
                PyProperty prop = (PyProperty) found[0];
                if (prop.setter == null) {
                    throw new MiniError(line, "AttributeError",
                            "الخاصية «" + name + "» للقراءة فقط");
                }
                if (prop.setter.ownerClass == null) {
                    prop.setter.ownerClass = (PyClass) found[1];
                }
                callUserFunction(interp, prop.setter, inst, singleArg(value),
                        noKwargs(), line);
                return;
            }
            inst.fields.put(name, value);
            return;
        }
        if (obj instanceof PyClass) {
            ((PyClass) obj).attrs.put(name, value);
            if (value instanceof PyFunction) ((PyFunction) value).ownerClass = (PyClass) obj;
            return;
        }
        throw new MiniError(line, "AttributeError",
                "لا يمكن إسناد خاصية على " + typeName(obj));
    }

    private static Object callMethod(Interp interp, PyInstance inst, String name,
                                     List<Object> args, Map<String, Object> kwargs, int line) {
        Object attr = getAttr(interp, inst, name, line);
        return callValue(interp, attr, args, kwargs, line);
    }

    // --------------------------------------------------------------- calling

    private static Object callValue(Interp interp, Object callee, List<Object> args,
                                    Map<String, Object> kwargs, int line) {
        interp.step(line);
        Object nativeCall = nativeCallValue(interp, callee, args, kwargs, line);
        if (nativeCall != NOT_HANDLED) return nativeCall;
        if (callee instanceof PyFunction) {
            return callUserFunction(interp, (PyFunction) callee, null, args, kwargs, line);
        }
        if (callee instanceof BoundMethod) {
            BoundMethod bm = (BoundMethod) callee;
            return callUserFunction(interp, bm.fn, bm.self, args, kwargs, line);
        }
        if (callee instanceof BuiltinFn) {
            return callBuiltin(interp, (BuiltinFn) callee, args, kwargs, line);
        }
        if (callee instanceof PyClass) {
            return instantiate(interp, (PyClass) callee, args, kwargs, line);
        }
        if (callee instanceof PyType) {
            return callTypeConstructor(interp, (PyType) callee, args, kwargs, line);
        }
        if (callee instanceof PyInstance
                && ((PyInstance) callee).klass.hasAttr("__call__")) {
            return callMethod(interp, (PyInstance) callee, "__call__", args, kwargs, line);
        }
        throw new MiniError(line, "TypeError",
                "النوع " + typeName(callee) + " غير قابل للاستدعاء");
    }

    private static Object callUserFunction(Interp interp, PyFunction fn, Object self,
                                           List<Object> args, Map<String, Object> kwargs,
                                           int line) {
        FunctionDef def = fn.def;
        if (interp.callDepth >= MAX_CALL_DEPTH) {
            throw new MiniError(line, "RecursionError",
                    "تجاوز حد عمق الاستدعاء (" + MAX_CALL_DEPTH + ")، ربما تكرار ذاتي لا نهائي");
        }
        List<Object> positional = new ArrayList<Object>();
        if (self != null) positional.add(self);
        positional.addAll(args);
        Env local = new Env(fn.closure);
        interp.callDepth++;
        boolean pushedFrame = false;
        try {
            bindArguments(interp, fn, local, positional, kwargs, line);
            if (self != null) {
                interp.frames.push(new Frame(self, fn.ownerClass));
                pushedFrame = true;
            }
            if (def.lambdaBody != null) {
                return def.lambdaBody.eval(interp, local);
            }
            for (Stmt s : def.body) s.exec(interp, local);
        } catch (ReturnSignal r) {
            return r.value;
        } catch (BreakSignal b) {
            throw new MiniError(b.line, "لا يمكن استخدام break خارج حلقة داخل الدالة");
        } catch (ContinueSignal c) {
            throw new MiniError(c.line, "لا يمكن استخدام continue خارج حلقة داخل الدالة");
        } finally {
            if (pushedFrame) interp.frames.pop();
            interp.callDepth--;
        }
        return null;
    }

    private static void bindArguments(Interp interp, PyFunction fn, Env local,
                                      List<Object> positional, Map<String, Object> kwargs,
                                      int line) {
        FunctionDef def = fn.def;
        int positionalParams = 0;
        for (int i = 0; i < def.params.size(); i++) {
            if (!def.kwOnly.get(i)) positionalParams++;
        }
        if (positional.size() > positionalParams && def.varArg == null) {
            throw new MiniError(line, "TypeError", "الدالة «" + def.name + "» تأخذ "
                    + positionalParams + " وسيطًا كحد أقصى، ووصلها " + positional.size());
        }
        Map<String, Object> remainingKwargs = new LinkedHashMap<String, Object>(kwargs);
        int posIdx = 0;
        for (int i = 0; i < def.params.size(); i++) {
            String param = def.params.get(i);
            if (!def.kwOnly.get(i) && posIdx < positional.size()) {
                if (remainingKwargs.containsKey(param)) {
                    throw new MiniError(line, "TypeError",
                            "الوسيط «" + param + "» وصل مرتين إلى «" + def.name + "»");
                }
                local.vars.put(param, positional.get(posIdx++));
            } else if (remainingKwargs.containsKey(param)) {
                local.vars.put(param, remainingKwargs.remove(param));
            } else if (def.defaults.get(i) != null) {
                local.vars.put(param, def.defaults.get(i).eval(interp, fn.closure));
            } else {
                throw new MiniError(line, "TypeError",
                        "ينقص وسيط «" + param + "» عند استدعاء «" + def.name + "»");
            }
        }
        if (def.varArg != null) {
            List<Object> extra = new ArrayList<Object>();
            while (posIdx < positional.size()) extra.add(positional.get(posIdx++));
            local.vars.put(def.varArg, new PyTuple(extra));
        }
        if (def.kwArg != null) {
            PyDict dict = new PyDict();
            for (Map.Entry<String, Object> e : remainingKwargs.entrySet()) {
                dict.put(e.getKey(), e.getValue(), line);
            }
            local.vars.put(def.kwArg, dict);
        } else if (!remainingKwargs.isEmpty()) {
            String first = remainingKwargs.keySet().iterator().next();
            throw new MiniError(line, "TypeError",
                    "الدالة «" + def.name + "» لا تعرف الوسيط المسمى «" + first + "»");
        }
    }

    private static Object instantiate(Interp interp, PyClass klass, List<Object> args,
                                      Map<String, Object> kwargs, int line) {
        PyInstance inst = new PyInstance(klass);
        if (klass.hasAttr("__init__")) {
            Object init = klass.lookup("__init__");
            if (init instanceof PyFunction) {
                Object r = callUserFunction(interp, (PyFunction) init, inst, args, kwargs, line);
                if (r != null) {
                    throw new MiniError(line, "TypeError", "__init__ يجب أن تعيد None");
                }
            } else {
                callValue(interp, init, args, kwargs, line);
            }
        } else if (!args.isEmpty() || !kwargs.isEmpty()) {
            if (klass.isExceptionClass()) {
                inst.fields.put("args", new PyTuple(args));
            } else {
                throw new MiniError(line, "TypeError",
                        "الفئة «" + klass.name + "» لا تأخذ وسائط عند الإنشاء (لا توجد __init__)");
            }
        }
        if (klass.isExceptionClass() && !inst.fields.containsKey("args")) {
            inst.fields.put("args", new PyTuple(args));
        }
        return inst;
    }

    private static Object callTypeConstructor(Interp interp, PyType type, List<Object> args,
                                              Map<String, Object> kwargs, int line) {
        String name = type.name;
        if (isExceptionTypeName(name)) {
            String message = args.isEmpty() ? "" : format(interp, args.get(0), line);
            return new PyException(name, message, new PyTuple(args));
        }
        if ("object".equals(name)) {
            throw new MiniError(line, "TypeError", "إنشاء object مباشرة غير مدعوم هنا");
        }
        // Constructors share the builtin implementations.
        return callBuiltin(interp, new BuiltinFn(name, name, null), args, kwargs, line);
    }

    private static boolean isBuiltinName(String name) {
        String[] builtins = {"print", "input", "len", "range", "enumerate", "zip", "sorted",
                "reversed", "min", "max", "sum", "any", "all", "map", "filter", "iter",
                "next", "abs", "round", "repr", "type", "isinstance", "callable", "getattr",
                "hasattr", "setattr", "chr", "ord", "divmod", "pow", "format", "open",
                "super", "hash", "id", "property", "staticmethod", "classmethod"};
        for (String b : builtins) if (b.equals(name)) return true;
        return false;
    }

    private static Object builtinValue(String name) {
        if (TYPES.containsKey(name) && !"type".equals(name)) return TYPES.get(name);
        return new BuiltinFn(name, name, null);
    }

    private static void needArgs(String name, List<Object> args, int n, int line) {
        if (args.size() != n) {
            throw new MiniError(line, "TypeError",
                    name + "() تأخذ " + n + " وسيطًا، ووصلها " + args.size());
        }
    }

    private static void needArgsRange(String name, List<Object> args, int min, int max, int line) {
        if (args.size() < min || args.size() > max) {
            throw new MiniError(line, "TypeError", name + "() تأخذ من " + min + " إلى "
                    + max + " وسيطًا، ووصلها " + args.size());
        }
    }

    private static void noKwargs(String name, Map<String, Object> kwargs, int line,
                                 String... allowed) {
        for (String k : kwargs.keySet()) {
            boolean ok = false;
            for (String a : allowed) if (a.equals(k)) ok = true;
            if (!ok) {
                throw new MiniError(line, "TypeError",
                        name + "() لا تعرف الوسيط المسمى «" + k + "»");
            }
        }
    }

    private static Object callBuiltin(Interp interp, BuiltinFn fn, List<Object> args,
                                      Map<String, Object> kwargs, int line) {
        String id = fn.id;
        if (id.startsWith("native:")) {
            return callNativeClassMethod(interp, id.substring(7), args, kwargs, line);
        }
        if (id.startsWith("method:")) {
            return callBuiltinMethod(interp, fn.receiver, id.substring(7), args, kwargs, line);
        }
        int dot = id.lastIndexOf('.');
        if (dot > 0) {
            return callModuleFunction(interp, id.substring(0, dot), id.substring(dot + 1),
                    args, kwargs, line);
        }
        if ("exception-init".equals(id)) {
            PyInstance self = (PyInstance) fn.receiver;
            self.fields.put("args", new PyTuple(args));
            return null;
        }
        String name = id;
        Object nativeBuiltin = nativeBuiltinCall(interp, name, args, kwargs, line);
        if (nativeBuiltin != NOT_HANDLED) return nativeBuiltin;

        if ("print".equals(name)) {
            noKwargs(name, kwargs, line, "sep", "end");
            String sep = kwargs.containsKey("sep") ? stringArg(kwargs.get("sep"), line, "sep") : " ";
            String end = kwargs.containsKey("end") ? stringArg(kwargs.get("end"), line, "end") : "\n";
            for (int i = 0; i < args.size(); i++) {
                interp.step(line);
                if (i > 0) interp.write(sep, line);
                interp.write(format(interp, args.get(i), line), line);
            }
            interp.write(end, line);
            return null;
        }
        if ("input".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 0, 1, line);
            if (!args.isEmpty()) interp.write(format(interp, args.get(0), line), line);
            if (interp.inputIdx >= interp.inputs.size()) {
                throw new MiniError(line, "EOFError",
                        "input() غير مدعومة بدون قائمة مدخلات مسبقة (انتهت المدخلات المسبقة)");
            }
            return interp.inputs.get(interp.inputIdx++);
        }
        if ("len".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            return (long) lengthOf(interp, args.get(0), line);
        }
        if ("range".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 3, line);
            long start = args.size() == 1 ? 0 : strictLong(args.get(0), line, "وسيط range");
            long stop = strictLong(args.get(args.size() == 1 ? 0 : 1), line, "وسيط range");
            long step = args.size() == 3 ? strictLong(args.get(2), line, "وسيط range") : 1;
            if (step == 0) throw new MiniError(line, "ValueError", "خطوة range لا يمكن أن تكون صفرًا");
            return new PyRange(start, stop, step);
        }
        if ("enumerate".equals(name)) {
            noKwargs(name, kwargs, line, "start");
            needArgsRange(name, args, 1, 2, line);
            final PyIterator inner = getIterator(interp, args.get(0), line);
            final long[] counter = new long[]{
                    args.size() == 2 ? strictLong(args.get(1), line, "start")
                            : kwargs.containsKey("start")
                                    ? strictLong(kwargs.get("start"), line, "start") : 0};
            return new IteratorValue(new PyIterator() {
                public boolean hasNext(Interp i, int l) { return inner.hasNext(i, l); }
                public Object next(Interp i, int l) {
                    List<Object> pair = new ArrayList<Object>();
                    pair.add(counter[0]++);
                    pair.add(inner.next(i, l));
                    return new PyTuple(pair);
                }
            });
        }
        if ("zip".equals(name)) {
            noKwargs(name, kwargs, line);
            final List<PyIterator> iterators = new ArrayList<PyIterator>();
            for (Object a : args) iterators.add(getIterator(interp, a, line));
            return new IteratorValue(new PyIterator() {
                public boolean hasNext(Interp i, int l) {
                    if (iterators.isEmpty()) return false;
                    for (PyIterator it : iterators) if (!it.hasNext(i, l)) return false;
                    return true;
                }
                public Object next(Interp i, int l) {
                    List<Object> tuple = new ArrayList<Object>();
                    for (PyIterator it : iterators) tuple.add(it.next(i, l));
                    return new PyTuple(tuple);
                }
            });
        }
        if ("iter".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            return new IteratorValue(getIterator(interp, args.get(0), line));
        }
        if ("next".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 2, line);
            if (!(args.get(0) instanceof IteratorValue)) {
                throw new MiniError(line, "TypeError",
                        "next() تحتاج مكرِّرًا من iter() أو enumerate() أو zip()");
            }
            PyIterator it = ((IteratorValue) args.get(0)).iterator;
            if (it.hasNext(interp, line)) return it.next(interp, line);
            if (args.size() == 2) return args.get(1);
            throw new MiniError(line, "StopIteration", "انتهى المكرِّر");
        }
        if ("sorted".equals(name)) {
            noKwargs(name, kwargs, line, "key", "reverse");
            needArgs(name, args, 1, line);
            List<Object> items = materialize(interp, args.get(0), line);
            sortItems(interp, items, kwargs.get("key"),
                    kwargs.containsKey("reverse") && truthy(interp, kwargs.get("reverse"), line),
                    line);
            return new PyList(items);
        }
        if ("reversed".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            List<Object> items = materialize(interp, args.get(0), line);
            Collections.reverse(items);
            return new PyList(items);
        }
        if ("min".equals(name) || "max".equals(name)) {
            noKwargs(name, kwargs, line, "key", "default");
            if (args.isEmpty()) {
                throw new MiniError(line, "TypeError", name + "() تحتاج وسيطًا واحدًا على الأقل");
            }
            List<Object> items = args.size() == 1
                    ? materialize(interp, args.get(0), line) : new ArrayList<Object>(args);
            if (items.isEmpty()) {
                if (kwargs.containsKey("default")) return kwargs.get("default");
                throw new MiniError(line, "ValueError", name + "() على مجموعة فارغة");
            }
            Object keyFn = kwargs.get("key");
            Object best = items.get(0);
            Object bestKey = keyFn == null ? best
                    : callValue(interp, keyFn, singleArg(best), noKwargs(), line);
            for (int i = 1; i < items.size(); i++) {
                interp.step(line);
                Object itemKey = keyFn == null ? items.get(i)
                        : callValue(interp, keyFn, singleArg(items.get(i)), noKwargs(), line);
                int c = compareValues(interp, itemKey, bestKey, line);
                if (("min".equals(name) && c < 0) || ("max".equals(name) && c > 0)) {
                    best = items.get(i);
                    bestKey = itemKey;
                }
            }
            return best;
        }
        if ("sum".equals(name)) {
            noKwargs(name, kwargs, line, "start");
            needArgsRange(name, args, 1, 2, line);
            Object total = args.size() == 2 ? args.get(1)
                    : kwargs.containsKey("start") ? kwargs.get("start") : 0L;
            PyIterator it = getIterator(interp, args.get(0), line);
            int count = 0;
            while (it.hasNext(interp, line)) {
                interp.step(line);
                checkCollectionSize(++count, line);
                total = arithmetic(interp, "+", total, it.next(interp, line), line);
            }
            return total;
        }
        if ("any".equals(name) || "all".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            PyIterator it = getIterator(interp, args.get(0), line);
            int count = 0;
            while (it.hasNext(interp, line)) {
                interp.step(line);
                checkCollectionSize(++count, line);
                boolean t = truthy(interp, it.next(interp, line), line);
                if ("any".equals(name) && t) return true;
                if ("all".equals(name) && !t) return false;
            }
            return "all".equals(name);
        }
        if ("map".equals(name) || "filter".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 2, line);
            List<Object> items = materialize(interp, args.get(1), line);
            PyList out = new PyList();
            for (Object item : items) {
                interp.step(line);
                if ("map".equals(name)) {
                    out.items.add(callValue(interp, args.get(0), singleArg(item),
                            noKwargs(), line));
                } else if (args.get(0) == null
                        ? truthy(interp, item, line)
                        : truthy(interp, callValue(interp, args.get(0), singleArg(item),
                                noKwargs(), line), line)) {
                    out.items.add(item);
                }
            }
            return out;
        }
        if ("str".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 0, 1, line);
            return args.isEmpty() ? "" : format(interp, args.get(0), line);
        }
        if ("repr".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            return repr(interp, args.get(0), line);
        }
        if ("bool".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 0, 1, line);
            return !args.isEmpty() && truthy(interp, args.get(0), line);
        }
        if ("int".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 0, 2, line);
            if (args.isEmpty()) return 0L;
            Object v = args.get(0);
            if (v instanceof String) {
                String text = ((String) v).trim().replace("_", "");
                int base = args.size() == 2
                        ? (int) strictLong(args.get(1), line, "أساس العدد") : 10;
                try {
                    if (base == 0) {
                        if (text.startsWith("0x") || text.startsWith("0X")
                                || text.startsWith("-0x") || text.startsWith("+0x")) base = 16;
                        else if (text.startsWith("0b") || text.startsWith("-0b")) base = 2;
                        else if (text.startsWith("0o") || text.startsWith("-0o")) base = 8;
                        else base = 10;
                    }
                    String digits = text;
                    boolean neg = digits.startsWith("-");
                    String unsigned = (neg || digits.startsWith("+"))
                            ? digits.substring(1) : digits;
                    if ((base == 16 && (unsigned.startsWith("0x") || unsigned.startsWith("0X")))
                            || (base == 2 && unsigned.startsWith("0b"))
                            || (base == 8 && unsigned.startsWith("0o"))) {
                        unsigned = unsigned.substring(2);
                    }
                    long parsed = Long.parseLong(unsigned, base);
                    return neg ? -parsed : parsed;
                } catch (NumberFormatException e) {
                    String shown = text.length() > 40 ? text.substring(0, 40) + "…" : text;
                    throw new MiniError(line, "ValueError",
                            "لا يمكن تحويل النص «" + shown + "» إلى عدد صحيح");
                }
            }
            if (isNumber(v)) {
                double d = toDouble(v);
                if (!Double.isFinite(d) || d >= 9.223372036854776E18
                        || d < -9.223372036854776E18) {
                    throw new MiniError(line, "OverflowError",
                            "العدد خارج نطاق الأعداد الصحيحة المدعومة");
                }
                return (long) d;
            }
            throw new MiniError(line, "TypeError",
                    "لا يمكن تحويل " + typeName(v) + " إلى عدد صحيح");
        }
        if ("float".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 0, 1, line);
            if (args.isEmpty()) return 0.0;
            Object v = args.get(0);
            if (v instanceof String) {
                String text = ((String) v).trim().toLowerCase(java.util.Locale.US);
                if ("inf".equals(text) || "+inf".equals(text) || "infinity".equals(text)) {
                    return Double.POSITIVE_INFINITY;
                }
                if ("-inf".equals(text) || "-infinity".equals(text)) {
                    return Double.NEGATIVE_INFINITY;
                }
                if ("nan".equals(text)) return Double.NaN;
                try {
                    return Double.parseDouble(text.replace("_", ""));
                } catch (NumberFormatException e) {
                    throw new MiniError(line, "ValueError",
                            "لا يمكن تحويل النص «" + v + "» إلى عدد عشري");
                }
            }
            if (isNumber(v)) return toDouble(v);
            throw new MiniError(line, "TypeError",
                    "لا يمكن تحويل " + typeName(v) + " إلى عدد عشري");
        }
        if ("list".equals(name) || "tuple".equals(name) || "set".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 0, 1, line);
            List<Object> items = args.isEmpty()
                    ? new ArrayList<Object>() : materialize(interp, args.get(0), line);
            if ("list".equals(name)) return new PyList(items);
            if ("tuple".equals(name)) return new PyTuple(items);
            PySet set = new PySet();
            for (Object item : items) set.add(item, line);
            return set;
        }
        if ("dict".equals(name)) {
            PyDict dict = new PyDict();
            needArgsRange(name, args, 0, 1, line);
            if (!args.isEmpty()) {
                if (args.get(0) instanceof PyDict) {
                    PyDict src = (PyDict) args.get(0);
                    for (int i = 0; i < src.size(); i++) {
                        dict.put(src.keys.get(i), src.values.get(i), line);
                    }
                } else {
                    for (Object pair : materialize(interp, args.get(0), line)) {
                        List<Object> kv = materialize(interp, pair, line);
                        if (kv.size() != 2) {
                            throw new MiniError(line, "ValueError",
                                    "كل عنصر في dict() يجب أن يكون زوجًا (مفتاح، قيمة)");
                        }
                        dict.put(kv.get(0), kv.get(1), line);
                    }
                }
            }
            for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                dict.put(e.getKey(), e.getValue(), line);
            }
            return dict;
        }
        if ("abs".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            Object v = args.get(0);
            if (v instanceof PyInstance && ((PyInstance) v).klass.hasAttr("__abs__")) {
                return callMethod(interp, (PyInstance) v, "__abs__", noArgs(), noKwargs(), line);
            }
            if (!isNumber(v)) throw new MiniError(line, "TypeError", "abs() تعمل على الأعداد فقط");
            if (v instanceof Double) return Math.abs((Double) v);
            long lv = toLong(v, line, "العدد");
            if (lv == Long.MIN_VALUE) {
                throw new MiniError(line, "OverflowError", "العدد كبير جدًا");
            }
            return Math.abs(lv);
        }
        if ("round".equals(name)) {
            noKwargs(name, kwargs, line, "ndigits");
            needArgsRange(name, args, 1, 2, line);
            if (!isNumber(args.get(0))) {
                throw new MiniError(line, "TypeError", "round() تأخذ عددًا وعدد خانات اختياريًا");
            }
            double d = toDouble(args.get(0));
            boolean hasDigits = args.size() == 2 || kwargs.containsKey("ndigits");
            if (!hasDigits) return (long) Math.rint(d);
            Object digitsArg = args.size() == 2 ? args.get(1) : kwargs.get("ndigits");
            long digits = Math.max(-15, Math.min(15,
                    strictLong(digitsArg, line, "عدد الخانات")));
            double factor = Math.pow(10, digits);
            return Math.rint(d * factor) / factor;
        }
        if ("type".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            return typeOf(args.get(0));
        }
        if ("isinstance".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 2, line);
            return isInstance(interp, args.get(0), args.get(1), line);
        }
        if ("callable".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            Object v = args.get(0);
            return v instanceof PyFunction || v instanceof BuiltinFn
                    || v instanceof BoundMethod || v instanceof PyClass || v instanceof PyType
                    || (v instanceof PyInstance && ((PyInstance) v).klass.hasAttr("__call__"));
        }
        if ("getattr".equals(name) || "hasattr".equals(name) || "setattr".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 2, 3, line);
            String attr = stringArg(args.get(1), line, "اسم الخاصية");
            if ("hasattr".equals(name)) return hasAttr(interp, args.get(0), attr, line);
            if ("setattr".equals(name)) {
                needArgs(name, args, 3, line);
                setAttr(interp, args.get(0), attr, args.get(2), line);
                return null;
            }
            try {
                return getAttr(interp, args.get(0), attr, line);
            } catch (MiniError e) {
                if ("AttributeError".equals(e.pyType) && args.size() == 3) return args.get(2);
                throw e;
            }
        }
        if ("chr".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            long cp = strictLong(args.get(0), line, "رمز الحرف");
            if (cp < 0 || cp > 0x10FFFF) {
                throw new MiniError(line, "ValueError", "رمز الحرف خارج النطاق");
            }
            return new String(Character.toChars((int) cp));
        }
        if ("ord".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            String s = stringArg(args.get(0), line, "وسيط ord");
            if (s.codePointCount(0, s.length()) != 1) {
                throw new MiniError(line, "TypeError", "ord() تأخذ حرفًا واحدًا");
            }
            return (long) s.codePointAt(0);
        }
        if ("divmod".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 2, line);
            List<Object> pair = new ArrayList<Object>();
            pair.add(arithmetic(interp, "//", args.get(0), args.get(1), line));
            pair.add(arithmetic(interp, "%", args.get(0), args.get(1), line));
            return new PyTuple(pair);
        }
        if ("pow".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 2, 3, line);
            Object r = arithmetic(interp, "**", args.get(0), args.get(1), line);
            if (args.size() == 3) r = arithmetic(interp, "%", r, args.get(2), line);
            return r;
        }
        if ("format".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 2, line);
            String spec = args.size() == 2 ? stringArg(args.get(1), line, "مواصفة التنسيق") : "";
            return formatWithSpec(interp, args.get(0), spec, line);
        }
        if ("hash".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            Object nk = normalizeKey(args.get(0), line);
            return nk == null ? 0L : (long) nk.hashCode();
        }
        if ("id".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            return (long) System.identityHashCode(args.get(0));
        }
        if ("super".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            if (interp.frames.isEmpty()) {
                throw new MiniError(line, "RuntimeError",
                        "super() تعمل فقط داخل طريقة في فئة");
            }
            Frame frame = interp.frames.peek();
            return new SuperProxy(frame.self, frame.ownerClass);
        }
        if ("open".equals(name)) {
            return openVirtualFile(interp, args, kwargs, line);
        }
        if ("property".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 2, line);
            if (!(args.get(0) instanceof PyFunction)
                    || (args.size() == 2 && !(args.get(1) instanceof PyFunction))) {
                throw new MiniError(line, "TypeError", "property تحتاج دالة قارئة وكاتبة اختيارية");
            }
            return new PyProperty((PyFunction) args.get(0),
                    args.size() == 2 ? (PyFunction) args.get(1) : null);
        }
        if ("staticmethod".equals(name) || "classmethod".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            if (!(args.get(0) instanceof PyFunction)) {
                throw new MiniError(line, "TypeError", name + " تحتاج دالة");
            }
            return "staticmethod".equals(name)
                    ? new PyStaticMethod((PyFunction) args.get(0))
                    : new PyClassMethod((PyFunction) args.get(0));
        }
        throw new MiniError(line, "NameError",
                "الدالة «" + name + "» غير مدعومة في هذا المفسر الجزئي");
    }

    private static String stringArg(Object v, int line, String what) {
        if (!(v instanceof String)) {
            throw new MiniError(line, "TypeError", what + " يجب أن يكون نصًا");
        }
        return (String) v;
    }

    private static boolean isInstance(Interp interp, Object v, Object typeArg, int line) {
        if (typeArg instanceof PyTuple) {
            for (Object t : ((PyTuple) typeArg).items) {
                if (isInstance(interp, v, t, line)) return true;
            }
            return false;
        }
        Boolean nativeInst = nativeIsInstance(v, typeArg);
        if (nativeInst != null) return nativeInst;
        if (typeArg instanceof PyClass) {
            return v instanceof PyInstance
                    && ((PyInstance) v).klass.isSubclassOf(typeArg);
        }
        if (typeArg instanceof PyType) {
            String tn = ((PyType) typeArg).name;
            if ("object".equals(tn)) return true;
            if (v instanceof PyInstance) {
                return isExceptionTypeName(tn)
                        && ((PyInstance) v).klass.isSubclassOf(typeArg);
            }
            if ("int".equals(tn)) return v instanceof Long || v instanceof Boolean;
            if ("float".equals(tn)) return v instanceof Double;
            if ("bool".equals(tn)) return v instanceof Boolean;
            if ("str".equals(tn)) return v instanceof String;
            if ("list".equals(tn)) return v instanceof PyList && !(v instanceof PyDeque);
            if ("dict".equals(tn)) return v instanceof PyDict;
            if ("set".equals(tn)) return v instanceof PySet;
            if ("tuple".equals(tn)) return v instanceof PyTuple;
            if ("range".equals(tn)) return v instanceof PyRange;
            if ("NoneType".equals(tn)) return v == null;
            if ("type".equals(tn)) return v instanceof PyClass || v instanceof PyType;
            if (v instanceof PyException) {
                return exceptionTypeMatches(((PyException) v).type, tn);
            }
            return false;
        }
        throw new MiniError(line, "TypeError", "الوسيط الثاني لـ isinstance يجب أن يكون نوعًا");
    }

    private static boolean exceptionTypeMatches(String actual, String wanted) {
        if (actual.equals(wanted)) return true;
        if ("BaseException".equals(wanted) || "Exception".equals(wanted)) {
            return isExceptionTypeName(actual);
        }
        if ("ArithmeticError".equals(wanted)) {
            return "ZeroDivisionError".equals(actual) || "OverflowError".equals(actual);
        }
        if ("LookupError".equals(wanted)) {
            return "IndexError".equals(actual) || "KeyError".equals(actual);
        }
        if ("OSError".equals(wanted)) return "FileNotFoundError".equals(actual);
        return false;
    }

    private static void sortItems(final Interp interp, List<Object> items, Object keyFn,
                                  boolean reverse, final int line) {
        final List<Object[]> pairs = new ArrayList<Object[]>();
        for (int i = 0; i < items.size(); i++) {
            interp.step(line);
            Object key = keyFn == null ? items.get(i)
                    : callValue(interp, keyFn, singleArg(items.get(i)), noKwargs(), line);
            pairs.add(new Object[]{key, items.get(i), i});
        }
        interp.step(line, Math.max(1, items.size()));
        final boolean rev = reverse;
        Collections.sort(pairs, new Comparator<Object[]>() {
            public int compare(Object[] a, Object[] b) {
                int c = compareValues(interp, a[0], b[0], line);
                if (c != 0) return rev ? -c : c;
                return Integer.compare((Integer) a[2], (Integer) b[2]);
            }
        });
        items.clear();
        for (Object[] pair : pairs) items.add(pair[1]);
    }

    private static Object openVirtualFile(Interp interp, List<Object> args,
                                          Map<String, Object> kwargs, int line) {
        noKwargs("open", kwargs, line, "mode");
        needArgsRange("open", args, 1, 2, line);
        String path = stringArg(args.get(0), line, "اسم الملف");
        String mode = args.size() == 2 ? stringArg(args.get(1), line, "وضع الفتح")
                : kwargs.containsKey("mode") ? stringArg(kwargs.get("mode"), line, "وضع الفتح")
                        : "r";
        if (path.isEmpty() || path.length() > 200) {
            throw new MiniError(line, "ValueError", "اسم ملف افتراضي غير صالح");
        }
        if (!"r".equals(mode) && !"w".equals(mode) && !"a".equals(mode)
                && !"r+".equals(mode) && !"w+".equals(mode) && !"a+".equals(mode)) {
            throw new MiniError(line, "ValueError",
                    "وضع الفتح «" + mode + "» غير مدعوم؛ الملفات هنا افتراضية في الذاكرة فقط (r/w/a)");
        }
        StringBuilder content = interp.virtualFiles.get(path);
        if (content == null) {
            if ("r".equals(mode) || "r+".equals(mode)) {
                throw new MiniError(line, "FileNotFoundError",
                        "الملف الافتراضي «" + path + "» غير موجود");
            }
            if (interp.virtualFiles.size() >= MAX_VIRTUAL_FILES) {
                throw limitError(line, "تجاوز حد عدد الملفات الافتراضية (" + MAX_VIRTUAL_FILES + ")");
            }
            content = new StringBuilder();
            interp.virtualFiles.put(path, content);
        }
        if (mode.startsWith("w")) content.setLength(0);
        VirtualFile file = new VirtualFile(path, mode, content);
        if (mode.startsWith("a")) file.pos = content.length();
        return file;
    }

    private static Object callBuiltinMethod(Interp interp, Object receiver, String name,
                                            List<Object> args, Map<String, Object> kwargs,
                                            int line) {
        if (isNativeValue(receiver) || receiver instanceof PyNamedTuple
                || receiver instanceof Long || receiver instanceof Double
                || receiver instanceof Boolean
                || (receiver instanceof String && nameIn(name, "encode", "format_map",
                        "removeprefix", "removesuffix", "casefold", "expandtabs",
                        "isidentifier", "isprintable", "isdecimal", "isnumeric",
                        "translate", "maketrans", "isascii"))
                || (receiver instanceof PySet && nameIn(name, "pop",
                        "intersection_update", "difference_update",
                        "symmetric_difference_update"))
                || (receiver instanceof PyDict && "popitem".equals(name))) {
            return nativeMethodCall(interp, receiver, name, args, kwargs, line);
        }
        if (receiver instanceof PyList) return listMethod(interp, (PyList) receiver, name, args, kwargs, line);
        if (receiver instanceof PyTuple) return tupleMethod(interp, (PyTuple) receiver, name, args, kwargs, line);
        if (receiver instanceof PyDict) return dictMethod(interp, (PyDict) receiver, name, args, kwargs, line);
        if (receiver instanceof PySet) return setMethod(interp, (PySet) receiver, name, args, kwargs, line);
        if (receiver instanceof String) return strMethod(interp, (String) receiver, name, args, kwargs, line);
        if (receiver instanceof VirtualFile) return fileMethod(interp, (VirtualFile) receiver, name, args, kwargs, line);
        if (receiver instanceof PyRange) {
            PyRange r = (PyRange) receiver;
            needArgs(name, args, 1, line);
            long v = strictLong(args.get(0), line, "القيمة");
            if ("count".equals(name)) return r.containsLong(v) ? 1L : 0L;
            if (!r.containsLong(v)) {
                throw new MiniError(line, "ValueError", v + " غير موجود في range");
            }
            return (v - r.start) / r.step;
        }
        throw new MiniError(line, "AttributeError",
                "النوع " + typeName(receiver) + " ليس فيه طريقة «" + name + "»");
    }

    private static Object listMethod(Interp interp, PyList list, String name,
                                     List<Object> args, Map<String, Object> kwargs, int line) {
        List<Object> items = list.items;
        if ("append".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            checkCollectionSize(items.size() + 1, line);
            items.add(args.get(0));
            return null;
        }
        if ("extend".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            List<Object> extra = materialize(interp, args.get(0), line);
            checkCollectionSize(items.size() + extra.size(), line);
            items.addAll(extra);
            return null;
        }
        if ("insert".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 2, line);
            long idx = strictLong(args.get(0), line, "الفهرس");
            int i = idx < 0 ? (int) Math.max(0, idx + items.size())
                    : (int) Math.min(idx, items.size());
            checkCollectionSize(items.size() + 1, line);
            items.add(i, args.get(1));
            return null;
        }
        if ("remove".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            for (int i = 0; i < items.size(); i++) {
                interp.step(line);
                if (valuesEqual(interp, items.get(i), args.get(0), line)) {
                    items.remove(i);
                    return null;
                }
            }
            throw new MiniError(line, "ValueError", "القيمة غير موجودة في القائمة");
        }
        if ("pop".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 0, 1, line);
            if (items.isEmpty()) throw new MiniError(line, "IndexError", "pop من قائمة فارغة");
            int i = args.isEmpty() ? items.size() - 1
                    : normalizeIndex(strictLong(args.get(0), line, "الفهرس"),
                            items.size(), line, "الفهرس");
            return items.remove(i);
        }
        if ("clear".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            items.clear();
            return null;
        }
        if ("index".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 3, line);
            int from = args.size() >= 2
                    ? (int) Math.max(0, strictLong(args.get(1), line, "الفهرس") < 0
                            ? strictLong(args.get(1), line, "الفهرس") + items.size()
                            : strictLong(args.get(1), line, "الفهرس")) : 0;
            int to = args.size() >= 3
                    ? (int) Math.min(items.size(), strictLong(args.get(2), line, "الفهرس") < 0
                            ? strictLong(args.get(2), line, "الفهرس") + items.size()
                            : strictLong(args.get(2), line, "الفهرس")) : items.size();
            for (int i = from; i < to; i++) {
                interp.step(line);
                if (valuesEqual(interp, items.get(i), args.get(0), line)) return (long) i;
            }
            throw new MiniError(line, "ValueError", "القيمة غير موجودة في القائمة");
        }
        if ("count".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 1, line);
            long count = 0;
            for (Object item : items) {
                interp.step(line);
                if (valuesEqual(interp, item, args.get(0), line)) count++;
            }
            return count;
        }
        if ("sort".equals(name)) {
            noKwargs(name, kwargs, line, "key", "reverse");
            needArgs(name, args, 0, line);
            sortItems(interp, items, kwargs.get("key"),
                    kwargs.containsKey("reverse") && truthy(interp, kwargs.get("reverse"), line),
                    line);
            return null;
        }
        if ("reverse".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            Collections.reverse(items);
            return null;
        }
        if ("copy".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            interp.step(line, Math.max(1, items.size()));
            return new PyList(items);
        }
        throw new MiniError(line, "AttributeError", "list ليس فيها طريقة «" + name + "»");
    }

    private static Object tupleMethod(Interp interp, PyTuple tuple, String name,
                                      List<Object> args, Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        needArgs(name, args, 1, line);
        if ("count".equals(name)) {
            long count = 0;
            for (Object item : tuple.items) {
                interp.step(line);
                if (valuesEqual(interp, item, args.get(0), line)) count++;
            }
            return count;
        }
        for (int i = 0; i < tuple.items.size(); i++) {
            interp.step(line);
            if (valuesEqual(interp, tuple.items.get(i), args.get(0), line)) return (long) i;
        }
        throw new MiniError(line, "ValueError", "القيمة غير موجودة في المجموعة المرتبة");
    }

    private static Object dictMethod(Interp interp, PyDict dict, String name,
                                     List<Object> args, Map<String, Object> kwargs, int line) {
        if ("get".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 2, line);
            if (dict.has(args.get(0), line)) return dict.get(args.get(0), line);
            return args.size() == 2 ? args.get(1) : null;
        }
        if ("keys".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            return new PyList(dict.keys);
        }
        if ("values".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            return new PyList(dict.values);
        }
        if ("items".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            PyList out = new PyList();
            for (int i = 0; i < dict.size(); i++) {
                List<Object> pair = new ArrayList<Object>();
                pair.add(dict.keys.get(i));
                pair.add(dict.values.get(i));
                out.items.add(new PyTuple(pair));
            }
            return out;
        }
        if ("update".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            if (!args.isEmpty()) {
                if (args.get(0) instanceof PyDict) {
                    PyDict src = (PyDict) args.get(0);
                    interp.step(line, Math.max(1, src.size()));
                    for (int i = 0; i < src.size(); i++) {
                        dict.put(src.keys.get(i), src.values.get(i), line);
                    }
                } else {
                    for (Object pair : materialize(interp, args.get(0), line)) {
                        List<Object> kv = materialize(interp, pair, line);
                        if (kv.size() != 2) {
                            throw new MiniError(line, "ValueError",
                                    "كل عنصر في update يجب أن يكون زوجًا");
                        }
                        dict.put(kv.get(0), kv.get(1), line);
                    }
                }
            }
            for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                dict.put(e.getKey(), e.getValue(), line);
            }
            return null;
        }
        if ("pop".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 2, line);
            if (!dict.has(args.get(0), line)) {
                if (args.size() == 2) return args.get(1);
                throw new MiniError(line, "KeyError", "المفتاح غير موجود في القاموس");
            }
            return dict.remove(args.get(0), line);
        }
        if ("setdefault".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgsRange(name, args, 1, 2, line);
            if (dict.has(args.get(0), line)) return dict.get(args.get(0), line);
            Object value = args.size() == 2 ? args.get(1) : null;
            dict.put(args.get(0), value, line);
            return value;
        }
        if ("clear".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            dict.clear();
            return null;
        }
        if ("copy".equals(name)) {
            noKwargs(name, kwargs, line);
            needArgs(name, args, 0, line);
            interp.step(line, Math.max(1, dict.size()));
            return dict.copy();
        }
        throw new MiniError(line, "AttributeError", "dict ليس فيها طريقة «" + name + "»");
    }

    private static Object setMethod(Interp interp, PySet set, String name,
                                    List<Object> args, Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("add".equals(name)) {
            needArgs(name, args, 1, line);
            set.add(args.get(0), line);
            return null;
        }
        if ("remove".equals(name) || "discard".equals(name)) {
            needArgs(name, args, 1, line);
            boolean removed = set.remove(args.get(0), line);
            if (!removed && "remove".equals(name)) {
                throw new MiniError(line, "KeyError", "العنصر غير موجود في المجموعة");
            }
            return null;
        }
        if ("clear".equals(name)) {
            needArgs(name, args, 0, line);
            set.clear();
            return null;
        }
        if ("copy".equals(name)) {
            needArgs(name, args, 0, line);
            PySet copy = new PySet();
            for (Object e : set.elems) copy.add(e, line);
            return copy;
        }
        if ("update".equals(name)) {
            for (Object a : args) {
                for (Object e : materialize(interp, a, line)) set.add(e, line);
            }
            return null;
        }
        if ("union".equals(name) || "intersection".equals(name)
                || "difference".equals(name) || "symmetric_difference".equals(name)) {
            PySet result = new PySet();
            for (Object e : set.elems) result.add(e, line);
            for (Object a : args) {
                PySet other = toPySet(interp, a, line);
                String op = "union".equals(name) ? "|"
                        : "intersection".equals(name) ? "&"
                        : "difference".equals(name) ? "-" : "^";
                result = (PySet) setOperation(interp, op, result, other, line);
            }
            return result;
        }
        if ("issubset".equals(name) || "issuperset".equals(name) || "isdisjoint".equals(name)) {
            needArgs(name, args, 1, line);
            PySet other = toPySet(interp, args.get(0), line);
            if ("issubset".equals(name)) {
                for (Object e : set.elems) if (!other.contains(e, line)) return false;
                return true;
            }
            if ("issuperset".equals(name)) {
                for (Object e : other.elems) if (!set.contains(e, line)) return false;
                return true;
            }
            for (Object e : set.elems) if (other.contains(e, line)) return false;
            return true;
        }
        throw new MiniError(line, "AttributeError", "set ليس فيها طريقة «" + name + "»");
    }

    private static PySet toPySet(Interp interp, Object v, int line) {
        if (v instanceof PySet) return (PySet) v;
        PySet set = new PySet();
        for (Object e : materialize(interp, v, line)) set.add(e, line);
        return set;
    }

    private static Object strMethod(Interp interp, String s, String name,
                                    List<Object> args, Map<String, Object> kwargs, int line) {
        interp.step(line, 1 + s.length() / 100);
        if ("upper".equals(name)) { needArgs(name, args, 0, line); return s.toUpperCase(); }
        if ("lower".equals(name)) { needArgs(name, args, 0, line); return s.toLowerCase(); }
        if ("swapcase".equals(name)) {
            needArgs(name, args, 0, line);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                sb.append(Character.isUpperCase(c) ? Character.toLowerCase(c)
                        : Character.toUpperCase(c));
            }
            return sb.toString();
        }
        if ("capitalize".equals(name)) {
            needArgs(name, args, 0, line);
            if (s.isEmpty()) return s;
            return s.substring(0, 1).toUpperCase() + s.substring(1).toLowerCase();
        }
        if ("title".equals(name)) {
            needArgs(name, args, 0, line);
            StringBuilder sb = new StringBuilder();
            boolean startWord = true;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (Character.isLetter(c)) {
                    sb.append(startWord ? Character.toUpperCase(c) : Character.toLowerCase(c));
                    startWord = false;
                } else {
                    sb.append(c);
                    startWord = true;
                }
            }
            return sb.toString();
        }
        if ("strip".equals(name) || "lstrip".equals(name) || "rstrip".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            String chars = args.isEmpty() || args.get(0) == null
                    ? null : stringArg(args.get(0), line, "وسيط " + name);
            int from = 0, to = s.length();
            if (!"rstrip".equals(name)) {
                while (from < to && (chars == null
                        ? Character.isWhitespace(s.charAt(from))
                        : chars.indexOf(s.charAt(from)) >= 0)) from++;
            }
            if (!"lstrip".equals(name)) {
                while (to > from && (chars == null
                        ? Character.isWhitespace(s.charAt(to - 1))
                        : chars.indexOf(s.charAt(to - 1)) >= 0)) to--;
            }
            return s.substring(from, to);
        }
        if ("split".equals(name) || "rsplit".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            String sep = args.isEmpty() || args.get(0) == null
                    ? null : stringArg(args.get(0), line, "فاصل التقسيم");
            long maxSplit = args.size() == 2 ? strictLong(args.get(1), line, "عدد التقسيمات") : -1;
            if (sep != null && sep.isEmpty()) {
                throw new MiniError(line, "ValueError", "فاصل التقسيم لا يمكن أن يكون فارغًا");
            }
            List<String> parts = new ArrayList<String>();
            if (sep == null) {
                String trimmed = s.trim();
                if (!trimmed.isEmpty()) {
                    for (String p : trimmed.split("\\s+")) parts.add(p);
                }
                if (maxSplit >= 0 && parts.size() > maxSplit + 1) {
                    // Re-split honouring maxsplit from the correct side.
                    parts = splitWhitespace(s, (int) maxSplit, "rsplit".equals(name));
                }
            } else if ("rsplit".equals(name) && maxSplit >= 0) {
                String rest = s;
                List<String> tail = new ArrayList<String>();
                long splits = 0;
                int at;
                while (splits < maxSplit && (at = rest.lastIndexOf(sep)) >= 0) {
                    tail.add(0, rest.substring(at + sep.length()));
                    rest = rest.substring(0, at);
                    splits++;
                }
                parts.add(rest);
                parts.addAll(tail);
            } else {
                String rest = s;
                long splits = 0;
                int at;
                while ((maxSplit < 0 || splits < maxSplit) && (at = rest.indexOf(sep)) >= 0) {
                    parts.add(rest.substring(0, at));
                    rest = rest.substring(at + sep.length());
                    splits++;
                }
                parts.add(rest);
            }
            checkCollectionSize(parts.size(), line);
            PyList out = new PyList();
            out.items.addAll(parts);
            return out;
        }
        if ("splitlines".equals(name)) {
            needArgs(name, args, 0, line);
            PyList out = new PyList();
            if (!s.isEmpty()) {
                for (String p : s.split("\r\n|\r|\n", -1)) out.items.add(p);
                if (s.endsWith("\n") || s.endsWith("\r")) {
                    out.items.remove(out.items.size() - 1);
                }
            }
            return out;
        }
        if ("join".equals(name)) {
            needArgs(name, args, 1, line);
            List<Object> items = materialize(interp, args.get(0), line);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.size(); i++) {
                if (!(items.get(i) instanceof String)) {
                    throw new MiniError(line, "TypeError", "join() تحتاج عناصر نصية");
                }
                if (i > 0) sb.append(s);
                sb.append((String) items.get(i));
                if (sb.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
                }
            }
            return sb.toString();
        }
        if ("replace".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            String old = stringArg(args.get(0), line, "النص القديم");
            String replacement = stringArg(args.get(1), line, "النص الجديد");
            long count = args.size() == 3 ? strictLong(args.get(2), line, "عدد الاستبدالات") : -1;
            if (old.isEmpty()) return s;
            StringBuilder sb = new StringBuilder();
            String rest = s;
            long done = 0;
            int at;
            while ((count < 0 || done < count) && (at = rest.indexOf(old)) >= 0) {
                sb.append(rest.substring(0, at)).append(replacement);
                rest = rest.substring(at + old.length());
                done++;
                if (sb.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
                }
            }
            sb.append(rest);
            checkStringLength(sb.toString(), line);
            return sb.toString();
        }
        if ("startswith".equals(name) || "endswith".equals(name)) {
            needArgs(name, args, 1, line);
            List<Object> prefixes = args.get(0) instanceof PyTuple
                    ? ((PyTuple) args.get(0)).items : singleArg(args.get(0));
            for (Object p : prefixes) {
                String prefix = stringArg(p, line, "وسيط " + name);
                if ("startswith".equals(name) ? s.startsWith(prefix) : s.endsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
        if ("find".equals(name) || "rfind".equals(name) || "index".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            String sub = stringArg(args.get(0), line, "النص المطلوب");
            int from = args.size() >= 2
                    ? clampSliceBound(strictLong(args.get(1), line, "البداية"), s.length()) : 0;
            int to = args.size() >= 3
                    ? clampSliceBound(strictLong(args.get(2), line, "النهاية"), s.length())
                    : s.length();
            String window = s.substring(Math.min(from, to), to);
            int at = "rfind".equals(name) ? window.lastIndexOf(sub) : window.indexOf(sub);
            if (at < 0) {
                if ("index".equals(name)) {
                    throw new MiniError(line, "ValueError", "النص غير موجود");
                }
                return -1L;
            }
            return (long) (from + at);
        }
        if ("count".equals(name)) {
            needArgs(name, args, 1, line);
            String sub = stringArg(args.get(0), line, "النص المطلوب");
            if (sub.isEmpty()) return (long) s.length() + 1;
            long count = 0;
            int at = 0;
            while ((at = s.indexOf(sub, at)) >= 0) {
                count++;
                at += sub.length();
            }
            return count;
        }
        if ("isdigit".equals(name) || "isalpha".equals(name) || "isalnum".equals(name)
                || "isspace".equals(name) || "isupper".equals(name) || "islower".equals(name)) {
            needArgs(name, args, 0, line);
            if (s.isEmpty()) return false;
            boolean hasCased = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if ("isdigit".equals(name) && !Character.isDigit(c)) return false;
                if ("isalpha".equals(name) && !Character.isLetter(c)) return false;
                if ("isalnum".equals(name) && !Character.isLetterOrDigit(c)) return false;
                if ("isspace".equals(name) && !Character.isWhitespace(c)) return false;
                if ("isupper".equals(name)) {
                    if (Character.isLowerCase(c)) return false;
                    if (Character.isUpperCase(c)) hasCased = true;
                }
                if ("islower".equals(name)) {
                    if (Character.isUpperCase(c)) return false;
                    if (Character.isLowerCase(c)) hasCased = true;
                }
            }
            if ("isupper".equals(name) || "islower".equals(name)) return hasCased;
            return true;
        }
        if ("format".equals(name)) {
            return stringFormat(interp, s, args, kwargs, line);
        }
        if ("center".equals(name) || "ljust".equals(name) || "rjust".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            long width = strictLong(args.get(0), line, "العرض");
            if (width > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            String fill = args.size() == 2 ? stringArg(args.get(1), line, "حرف الحشو") : " ";
            if (fill.length() != 1) {
                throw new MiniError(line, "TypeError", "حرف الحشو يجب أن يكون حرفًا واحدًا");
            }
            if (s.length() >= width) return s;
            int pad = (int) width - s.length();
            if ("ljust".equals(name)) return s + repeatChar(fill.charAt(0), pad);
            if ("rjust".equals(name)) return repeatChar(fill.charAt(0), pad) + s;
            int left = pad / 2 + (pad % 2);
            return repeatChar(fill.charAt(0), left) + s + repeatChar(fill.charAt(0), pad - left);
        }
        if ("zfill".equals(name)) {
            needArgs(name, args, 1, line);
            long width = strictLong(args.get(0), line, "العرض");
            if (width > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            if (s.length() >= width) return s;
            int pad = (int) width - s.length();
            if (s.startsWith("-") || s.startsWith("+")) {
                return s.charAt(0) + repeatChar('0', pad) + s.substring(1);
            }
            return repeatChar('0', pad) + s;
        }
        if ("partition".equals(name)) {
            needArgs(name, args, 1, line);
            String sep = stringArg(args.get(0), line, "الفاصل");
            if (sep.isEmpty()) throw new MiniError(line, "ValueError", "الفاصل فارغ");
            int at = s.indexOf(sep);
            List<Object> parts = new ArrayList<Object>();
            if (at < 0) {
                parts.add(s); parts.add(""); parts.add("");
            } else {
                parts.add(s.substring(0, at));
                parts.add(sep);
                parts.add(s.substring(at + sep.length()));
            }
            return new PyTuple(parts);
        }
        throw new MiniError(line, "AttributeError", "str ليس فيها طريقة «" + name + "»");
    }

    private static int clampSliceBound(long v, int size) {
        if (v < 0) return (int) Math.max(0, v + size);
        return (int) Math.min(v, size);
    }

    private static List<String> splitWhitespace(String s, int maxSplit, boolean fromRight) {
        List<String> parts = new ArrayList<String>();
        String rest = s.trim();
        if (fromRight) {
            List<String> tail = new ArrayList<String>();
            for (int i = 0; i < maxSplit; i++) {
                int at = -1;
                for (int j = rest.length() - 1; j >= 0; j--) {
                    if (Character.isWhitespace(rest.charAt(j))) { at = j; break; }
                }
                if (at < 0) break;
                tail.add(0, rest.substring(at + 1));
                rest = rest.substring(0, at).trim();
            }
            if (!rest.isEmpty()) parts.add(rest);
            parts.addAll(tail);
        } else {
            for (int i = 0; i < maxSplit; i++) {
                int at = -1;
                for (int j = 0; j < rest.length(); j++) {
                    if (Character.isWhitespace(rest.charAt(j))) { at = j; break; }
                }
                if (at < 0) break;
                parts.add(rest.substring(0, at));
                rest = rest.substring(at).trim();
            }
            if (!rest.isEmpty()) parts.add(rest);
        }
        return parts;
    }

    private static String stringFormat(Interp interp, String fmt, List<Object> args,
                                       Map<String, Object> kwargs, int line) {
        StringBuilder sb = new StringBuilder();
        int autoIdx = 0;
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c == '{' && i + 1 < fmt.length() && fmt.charAt(i + 1) == '{') {
                sb.append('{');
                i++;
                continue;
            }
            if (c == '}' && i + 1 < fmt.length() && fmt.charAt(i + 1) == '}') {
                sb.append('}');
                i++;
                continue;
            }
            if (c != '{') { sb.append(c); continue; }
            int close = fmt.indexOf('}', i + 1);
            if (close < 0) throw new MiniError(line, "ValueError", "قوس تنسيق غير مغلق");
            String inside = fmt.substring(i + 1, close);
            String field = inside;
            String spec = "";
            int colon = inside.indexOf(':');
            if (colon >= 0) {
                field = inside.substring(0, colon);
                spec = inside.substring(colon + 1);
            }
            Object value;
            if (field.isEmpty()) {
                if (autoIdx >= args.size()) {
                    throw new MiniError(line, "IndexError", "وسائط format غير كافية");
                }
                value = args.get(autoIdx++);
            } else if (isAllDigits(field)) {
                int idx = field.length() > 9 ? Integer.MAX_VALUE : Integer.parseInt(field);
                if (idx >= args.size()) {
                    throw new MiniError(line, "IndexError", "وسائط format غير كافية");
                }
                value = args.get(idx);
            } else {
                if (!kwargs.containsKey(field)) {
                    throw new MiniError(line, "KeyError", "المفتاح «" + field + "» غير موجود");
                }
                value = kwargs.get(field);
            }
            sb.append(formatWithSpec(interp, value, spec, line));
            if (sb.length() > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            i = close;
        }
        return sb.toString();
    }

    private static boolean isAllDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    private static Object fileMethod(Interp interp, VirtualFile file, String name,
                                     List<Object> args, Map<String, Object> kwargs, int line) {
        if ("__enter__".equals(name)) {
            needArgs(name, args, 0, line);
            return file;
        }
        if ("__exit__".equals(name)) {
            file.closed = true;
            return false;
        }
        if ("close".equals(name)) {
            needArgs(name, args, 0, line);
            file.closed = true;
            return null;
        }
        if (file.closed) {
            throw new MiniError(line, "ValueError", "الملف الافتراضي مغلق");
        }
        boolean readable = file.mode.contains("r") || file.mode.contains("+");
        boolean writable = file.mode.contains("w") || file.mode.contains("a")
                || file.mode.contains("+");
        if ("write".equals(name)) {
            needArgs(name, args, 1, line);
            if (!writable) throw new MiniError(line, "OSError", "الملف مفتوح للقراءة فقط");
            String text = stringArg(args.get(0), line, "نص الكتابة");
            int newLength = Math.max(file.content.length(), file.pos + text.length());
            if (newLength > MAX_VIRTUAL_FILE_CHARS) {
                throw limitError(line, "تجاوز حد حجم الملف الافتراضي (" + MAX_VIRTUAL_FILE_CHARS + " حرف)");
            }
            while (file.content.length() < file.pos) file.content.append(' ');
            file.content.replace(file.pos, Math.min(file.content.length(),
                    file.pos + text.length()), text);
            file.pos += text.length();
            return (long) text.length();
        }
        if ("read".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            if (!readable) throw new MiniError(line, "OSError", "الملف مفتوح للكتابة فقط");
            int remaining = file.content.length() - file.pos;
            int count = args.isEmpty() ? remaining
                    : (int) Math.min(remaining,
                            Math.max(0, strictLong(args.get(0), line, "عدد الأحرف")));
            String text = file.content.substring(file.pos, file.pos + count);
            file.pos += count;
            return text;
        }
        if ("readline".equals(name)) {
            needArgs(name, args, 0, line);
            if (!readable) throw new MiniError(line, "OSError", "الملف مفتوح للكتابة فقط");
            if (file.pos >= file.content.length()) return "";
            int nl = file.content.indexOf("\n", file.pos);
            int end = nl < 0 ? file.content.length() : nl + 1;
            String text = file.content.substring(file.pos, end);
            file.pos = end;
            return text;
        }
        if ("readlines".equals(name)) {
            needArgs(name, args, 0, line);
            PyList out = new PyList();
            while (true) {
                String lineText = (String) fileMethod(interp, file, "readline",
                        noArgs(), noKwargs(), line);
                if (lineText.isEmpty()) break;
                out.items.add(lineText);
                checkCollectionSize(out.items.size(), line);
            }
            return out;
        }
        if ("seek".equals(name)) {
            needArgs(name, args, 1, line);
            long pos = strictLong(args.get(0), line, "الموضع");
            file.pos = (int) Math.max(0, Math.min(pos, file.content.length()));
            return (long) file.pos;
        }
        if ("tell".equals(name)) {
            needArgs(name, args, 0, line);
            return (long) file.pos;
        }
        throw new MiniError(line, "AttributeError", "الملف ليس فيه طريقة «" + name + "»");
    }

    // ------------------------------------------------- simulated safe modules

    private static boolean isAllowedModule(String name) {
        return isAllowedModuleName(name);
    }

    private static PyModule getModule(Interp interp, String name, int line) {
        if (!isAllowedModule(name)) {
            throw new MiniError(line, "ModuleNotFoundError",
                    "استيراد «" + name + "» غير مدعومة في هذا المفسر الجزئي؛ "
                            + "المدعوم فقط: " + SUPPORTED_MODULES_TEXT);
        }
        PyModule module = interp.modules.get(name);
        if (module != null) return module;
        module = buildModule(interp, name, line);
        interp.modules.put(name, module);
        return module;
    }

    private static void addModuleFns(PyModule module, String... names) {
        for (String n : names) {
            module.members.put(n, new BuiltinFn(module.name + "." + n, n, null));
        }
    }

    private static double numericArg(Object v, int line, String what) {
        if (v instanceof PyFraction || v instanceof PyDecimal) {
            return numericToDouble(v, line);
        }
        if (!isNumber(v)) {
            throw new MiniError(line, "TypeError", what + " يجب أن يكون عددًا");
        }
        return toDouble(v);
    }

    private static Object callModuleFunction(Interp interp, String module, String name,
                                             List<Object> args, Map<String, Object> kwargs,
                                             int line) {
        return dispatchModuleFunction(interp, module, name, args, kwargs, line);
    }

    private static Object mathFunction(Interp interp, String name, List<Object> args,
                                       Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line, "rel_tol", "abs_tol", "start");
        if ("gcd".equals(name) || "lcm".equals(name)) {
            long result = "gcd".equals(name) ? 0 : 1;
            for (Object a : args) {
                long raw = strictLong(a, line, "وسيط " + name);
                if (raw == Long.MIN_VALUE) {
                    throw new MiniError(line, "OverflowError", "العدد كبير جدًا");
                }
                long v = Math.abs(raw);
                if ("gcd".equals(name)) {
                    result = gcd(result, v);
                } else {
                    if (v == 0 || result == 0) { result = 0; continue; }
                    try {
                        result = Math.multiplyExact(result / gcd(result, v), v);
                    } catch (ArithmeticException e) {
                        throw new MiniError(line, "OverflowError", "العدد كبير جدًا");
                    }
                }
            }
            return result;
        }
        if ("factorial".equals(name)) {
            needArgs(name, args, 1, line);
            long n = strictLong(args.get(0), line, "وسيط factorial");
            if (n < 0) throw new MiniError(line, "ValueError", "factorial لعدد سالب");
            if (n > 20) {
                throw new MiniError(line, "OverflowError",
                        "العدد كبير جدًا على هذا المفسر الجزئي (factorial حتى 20)");
            }
            long r = 1;
            for (long i = 2; i <= n; i++) r *= i;
            return r;
        }
        if ("isqrt".equals(name)) {
            needArgs(name, args, 1, line);
            long n = strictLong(args.get(0), line, "وسيط isqrt");
            if (n < 0) throw new MiniError(line, "ValueError", "isqrt لعدد سالب");
            long r = (long) Math.sqrt((double) n);
            while (r + 1 <= n / (r + 1)) r++;
            while (r > 0 && r > n / r) r--;
            return r;
        }
        if ("prod".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            Object result = args.size() == 2 ? args.get(1)
                    : kwargs.containsKey("start") ? kwargs.get("start") : 1L;
            for (Object item : materialize(interp, args.get(0), line)) {
                result = arithmetic(interp, "*", result, item, line);
            }
            return result;
        }
        if ("fsum".equals(name)) {
            needArgs(name, args, 1, line);
            double total = 0;
            for (Object item : materialize(interp, args.get(0), line)) {
                total += numericArg(item, line, "عنصر fsum");
            }
            return total;
        }
        if ("dist".equals(name)) {
            needArgs(name, args, 2, line);
            List<Object> p = materialize(interp, args.get(0), line);
            List<Object> q = materialize(interp, args.get(1), line);
            if (p.size() != q.size()) {
                throw new MiniError(line, "ValueError", "النقطتان مختلفتا الأبعاد");
            }
            double sum = 0;
            for (int i = 0; i < p.size(); i++) {
                double d = numericArg(p.get(i), line, "إحداثي") - numericArg(q.get(i), line, "إحداثي");
                sum += d * d;
            }
            return Math.sqrt(sum);
        }
        if ("hypot".equals(name)) {
            double sum = 0;
            for (Object a : args) {
                double v = numericArg(a, line, "وسيط hypot");
                sum += v * v;
            }
            return Math.sqrt(sum);
        }
        if ("isclose".equals(name)) {
            needArgs(name, args, 2, line);
            double a = numericArg(args.get(0), line, "وسيط isclose");
            double b = numericArg(args.get(1), line, "وسيط isclose");
            double relTol = kwargs.containsKey("rel_tol")
                    ? numericArg(kwargs.get("rel_tol"), line, "rel_tol") : 1e-9;
            double absTol = kwargs.containsKey("abs_tol")
                    ? numericArg(kwargs.get("abs_tol"), line, "abs_tol") : 0.0;
            if (a == b) return true;
            if (Double.isInfinite(a) || Double.isInfinite(b)
                    || Double.isNaN(a) || Double.isNaN(b)) return false;
            return Math.abs(a - b) <= Math.max(relTol * Math.max(Math.abs(a), Math.abs(b)), absTol);
        }
        if ("pow".equals(name) || "atan2".equals(name) || "fmod".equals(name)
                || "remainder".equals(name) || "copysign".equals(name)) {
            needArgs(name, args, 2, line);
            double x = numericArg(args.get(0), line, "وسيط " + name);
            double y = numericArg(args.get(1), line, "وسيط " + name);
            if ("pow".equals(name)) {
                if (x == 0 && y < 0) throw new MiniError(line, "ValueError", "math domain error");
                double r = Math.pow(x, y);
                if (Double.isNaN(r)) throw new MiniError(line, "ValueError", "math domain error");
                return r;
            }
            if ("atan2".equals(name)) return Math.atan2(x, y);
            if ("fmod".equals(name)) {
                if (y == 0) throw new MiniError(line, "ValueError", "math domain error");
                return x % y;
            }
            if ("remainder".equals(name)) {
                if (y == 0) throw new MiniError(line, "ValueError", "math domain error");
                return Math.IEEEremainder(x, y);
            }
            return Math.copySign(x, y);
        }
        if ("log".equals(name) && args.size() == 2) {
            double x = numericArg(args.get(0), line, "وسيط log");
            double base = numericArg(args.get(1), line, "أساس log");
            if (x <= 0 || base <= 0 || base == 1) {
                throw new MiniError(line, "ValueError", "math domain error");
            }
            return Math.log(x) / Math.log(base);
        }
        needArgs(name, args, 1, line);
        Object arg = args.get(0);
        if ("floor".equals(name) || "ceil".equals(name) || "trunc".equals(name)) {
            double x = numericArg(arg, line, "وسيط " + name);
            if (!Double.isFinite(x)) {
                throw new MiniError(line, "OverflowError", "لا يمكن تحويل ما لا نهاية إلى عدد صحيح");
            }
            double r = "floor".equals(name) ? Math.floor(x)
                    : "ceil".equals(name) ? Math.ceil(x)
                    : (x < 0 ? Math.ceil(x) : Math.floor(x));
            if (r >= 9.223372036854776E18 || r < -9.223372036854776E18) {
                throw new MiniError(line, "OverflowError", "العدد كبير جدًا");
            }
            return (long) r;
        }
        if ("isfinite".equals(name)) return Double.isFinite(numericArg(arg, line, "وسيط isfinite"));
        if ("isinf".equals(name)) return Double.isInfinite(numericArg(arg, line, "وسيط isinf"));
        if ("isnan".equals(name)) return Double.isNaN(numericArg(arg, line, "وسيط isnan"));
        double x = numericArg(arg, line, "وسيط " + name);
        double result;
        if ("sqrt".equals(name)) {
            if (x < 0) throw new MiniError(line, "ValueError", "math domain error");
            result = Math.sqrt(x);
        } else if ("fabs".equals(name)) result = Math.abs(x);
        else if ("exp".equals(name)) result = Math.exp(x);
        else if ("log".equals(name) || "log2".equals(name) || "log10".equals(name)) {
            if (x <= 0) throw new MiniError(line, "ValueError", "math domain error");
            result = "log".equals(name) ? Math.log(x)
                    : "log2".equals(name) ? Math.log(x) / Math.log(2) : Math.log10(x);
        } else if ("sin".equals(name)) result = Math.sin(x);
        else if ("cos".equals(name)) result = Math.cos(x);
        else if ("tan".equals(name)) result = Math.tan(x);
        else if ("asin".equals(name)) {
            if (x < -1 || x > 1) throw new MiniError(line, "ValueError", "math domain error");
            result = Math.asin(x);
        } else if ("acos".equals(name)) {
            if (x < -1 || x > 1) throw new MiniError(line, "ValueError", "math domain error");
            result = Math.acos(x);
        } else if ("atan".equals(name)) result = Math.atan(x);
        else if ("sinh".equals(name)) result = Math.sinh(x);
        else if ("cosh".equals(name)) result = Math.cosh(x);
        else if ("tanh".equals(name)) result = Math.tanh(x);
        else if ("degrees".equals(name)) result = Math.toDegrees(x);
        else if ("radians".equals(name)) result = Math.toRadians(x);
        else throw new MiniError(line, "AttributeError", "math ليس فيها «" + name + "»");
        return result;
    }

    private static long gcd(long a, long b) {
        a = Math.abs(a);
        b = Math.abs(b);
        while (b != 0) {
            long t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    private static Object randomFunction(Interp interp, String name, List<Object> args,
                                         Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line, "k", "mu", "sigma");
        Random random = interp.random;
        if ("seed".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            long seed = DEFAULT_RANDOM_SEED;
            if (!args.isEmpty() && args.get(0) != null) {
                Object v = args.get(0);
                if (isNumber(v) && !(v instanceof Double)) seed = toLong(v, line, "بذرة seed");
                else seed = format(interp, v, line).hashCode();
            }
            random.setSeed(seed);
            return null;
        }
        if ("random".equals(name)) {
            needArgs(name, args, 0, line);
            return random.nextDouble();
        }
        if ("randint".equals(name)) {
            needArgs(name, args, 2, line);
            long low = strictLong(args.get(0), line, "حد randint");
            long high = strictLong(args.get(1), line, "حد randint");
            if (high < low) {
                throw new MiniError(line, "ValueError", "نطاق randint فارغ");
            }
            long span = high - low;
            if (span < 0 || span > 1000000000L) {
                throw new MiniError(line, "OverflowError", "نطاق randint كبير جدًا هنا");
            }
            return low + random.nextInt((int) span + 1);
        }
        if ("randrange".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            long start = args.size() == 1 ? 0 : strictLong(args.get(0), line, "وسيط randrange");
            long stop = strictLong(args.get(args.size() == 1 ? 0 : 1), line, "وسيط randrange");
            long step = args.size() == 3 ? strictLong(args.get(2), line, "وسيط randrange") : 1;
            if (step == 0) throw new MiniError(line, "ValueError", "خطوة randrange صفر");
            long size = new PyRange(start, stop, step).size();
            if (size == 0) throw new MiniError(line, "ValueError", "نطاق randrange فارغ");
            if (size > 1000000000L) {
                throw new MiniError(line, "OverflowError", "نطاق randrange كبير جدًا هنا");
            }
            return start + (long) random.nextInt((int) size) * step;
        }
        if ("uniform".equals(name)) {
            needArgs(name, args, 2, line);
            double a = numericArg(args.get(0), line, "حد uniform");
            double b = numericArg(args.get(1), line, "حد uniform");
            return a + (b - a) * random.nextDouble();
        }
        if ("choice".equals(name)) {
            needArgs(name, args, 1, line);
            List<Object> items = materialize(interp, args.get(0), line);
            if (items.isEmpty()) {
                throw new MiniError(line, "IndexError", "choice من مجموعة فارغة");
            }
            return items.get(random.nextInt(items.size()));
        }
        if ("choices".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            List<Object> items = materialize(interp, args.get(0), line);
            if (items.isEmpty()) {
                throw new MiniError(line, "IndexError", "choices من مجموعة فارغة");
            }
            long k = args.size() == 2 ? strictLong(args.get(1), line, "k")
                    : kwargs.containsKey("k") ? strictLong(kwargs.get("k"), line, "k") : 1;
            if (k < 0) throw new MiniError(line, "ValueError", "k سالب");
            checkCollectionSize((int) Math.min(k, Integer.MAX_VALUE), line);
            PyList out = new PyList();
            for (long i = 0; i < k; i++) {
                interp.step(line);
                out.items.add(items.get(random.nextInt(items.size())));
            }
            return out;
        }
        if ("shuffle".equals(name)) {
            needArgs(name, args, 1, line);
            if (!(args.get(0) instanceof PyList)) {
                throw new MiniError(line, "TypeError", "shuffle تعمل على قائمة");
            }
            List<Object> items = ((PyList) args.get(0)).items;
            interp.step(line, Math.max(1, items.size()));
            for (int i = items.size() - 1; i > 0; i--) {
                int j = random.nextInt(i + 1);
                Object tmp = items.get(i);
                items.set(i, items.get(j));
                items.set(j, tmp);
            }
            return null;
        }
        if ("sample".equals(name)) {
            needArgsRange(name, args, 2, 2, line);
            List<Object> items = materialize(interp, args.get(0), line);
            long k = strictLong(args.get(1), line, "k");
            if (k < 0 || k > items.size()) {
                throw new MiniError(line, "ValueError", "حجم sample أكبر من المجموعة");
            }
            List<Object> pool = new ArrayList<Object>(items);
            PyList out = new PyList();
            for (long i = 0; i < k; i++) {
                interp.step(line);
                out.items.add(pool.remove(random.nextInt(pool.size())));
            }
            return out;
        }
        if ("gauss".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            double mu = args.size() >= 1 ? numericArg(args.get(0), line, "mu")
                    : kwargs.containsKey("mu") ? numericArg(kwargs.get("mu"), line, "mu") : 0.0;
            double sigma = args.size() >= 2 ? numericArg(args.get(1), line, "sigma")
                    : kwargs.containsKey("sigma") ? numericArg(kwargs.get("sigma"), line, "sigma") : 1.0;
            return mu + sigma * random.nextGaussian();
        }
        if ("getrandbits".equals(name)) {
            needArgs(name, args, 1, line);
            long bits = strictLong(args.get(0), line, "عدد البتات");
            if (bits < 0 || bits > 62) {
                throw new MiniError(line, "ValueError", "عدد البتات خارج النطاق المدعوم");
            }
            if (bits == 0) return 0L;
            return random.nextLong() >>> (64 - bits);
        }
        throw new MiniError(line, "AttributeError", "random ليس فيها «" + name + "»");
    }

    private static List<Double> numericData(Interp interp, Object v, int line, String name) {
        List<Object> items = materialize(interp, v, line);
        if (items.isEmpty()) {
            throw new MiniError(line, "ValueError", name + " على بيانات فارغة");
        }
        List<Double> data = new ArrayList<Double>();
        for (Object item : items) data.add(numericArg(item, line, "عنصر البيانات"));
        return data;
    }

    private static Object statisticsFunction(Interp interp, String name, List<Object> args,
                                             Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        needArgs(name, args, 1, line);
        List<Object> rawItems = materialize(interp, args.get(0), line);
        if ("mode".equals(name) || "multimode".equals(name)) {
            if (rawItems.isEmpty()) {
                throw new MiniError(line, "ValueError", name + " على بيانات فارغة");
            }
            Map<Object, Integer> counts = new LinkedHashMap<Object, Integer>();
            Map<Object, Object> originals = new LinkedHashMap<Object, Object>();
            for (Object item : rawItems) {
                Object key = normalizeKey(item, line);
                Integer count = counts.get(key);
                counts.put(key, count == null ? 1 : count + 1);
                if (!originals.containsKey(key)) originals.put(key, item);
            }
            int best = 0;
            for (int count : counts.values()) best = Math.max(best, count);
            if ("mode".equals(name)) {
                for (Map.Entry<Object, Integer> e : counts.entrySet()) {
                    if (e.getValue() == best) return originals.get(e.getKey());
                }
            }
            PyList out = new PyList();
            for (Map.Entry<Object, Integer> e : counts.entrySet()) {
                if (e.getValue() == best) out.items.add(originals.get(e.getKey()));
            }
            return out;
        }
        List<Double> data = numericData(interp, args.get(0), line, name);
        List<Object[]> sortedPairs = new ArrayList<Object[]>();
        for (int i = 0; i < rawItems.size(); i++) {
            sortedPairs.add(new Object[]{data.get(i), rawItems.get(i)});
        }
        Collections.sort(sortedPairs, new Comparator<Object[]>() {
            public int compare(Object[] a, Object[] b) {
                return Double.compare((Double) a[0], (Double) b[0]);
            }
        });
        List<Double> sorted = new ArrayList<Double>();
        for (Object[] pair : sortedPairs) sorted.add((Double) pair[0]);
        double sum = 0;
        for (double d : data) sum += d;
        double mean = sum / data.size();
        if ("mean".equals(name) || "fmean".equals(name)) {
            if ("mean".equals(name)) {
                boolean allLong = true;
                long longSum = 0;
                for (Object item : rawItems) {
                    if (item instanceof Double) { allLong = false; break; }
                    try {
                        longSum = Math.addExact(longSum, toLong(item, line, "عنصر البيانات"));
                    } catch (ArithmeticException e) {
                        allLong = false;
                        break;
                    }
                }
                if (allLong && longSum % rawItems.size() == 0) {
                    return longSum / rawItems.size();
                }
            }
            return mean;
        }
        if ("median".equals(name) || "median_low".equals(name) || "median_high".equals(name)) {
            int mid = sorted.size() / 2;
            if (sorted.size() % 2 == 1) {
                return sortedPairs.get(mid)[1];
            }
            if ("median_low".equals(name)) return sortedPairs.get(mid - 1)[1];
            if ("median_high".equals(name)) return sortedPairs.get(mid)[1];
            return (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
        }
        if ("harmonic_mean".equals(name)) {
            double reciprocalSum = 0;
            for (double d : data) {
                if (d <= 0) {
                    throw new MiniError(line, "ValueError",
                            "harmonic_mean يحتاج قيمًا موجبة");
                }
                reciprocalSum += 1.0 / d;
            }
            return data.size() / reciprocalSum;
        }
        if ("geometric_mean".equals(name)) {
            double logSum = 0;
            for (double d : data) {
                if (d <= 0) {
                    throw new MiniError(line, "ValueError",
                            "geometric_mean يحتاج قيمًا موجبة");
                }
                logSum += Math.log(d);
            }
            return Math.exp(logSum / data.size());
        }
        boolean sample = "stdev".equals(name) || "variance".equals(name);
        if (sample && data.size() < 2) {
            throw new MiniError(line, "ValueError",
                    name + " يحتاج قيمتين على الأقل");
        }
        double squared = 0;
        for (double d : data) squared += (d - mean) * (d - mean);
        double variance = squared / (sample ? data.size() - 1 : data.size());
        if ("variance".equals(name) || "pvariance".equals(name)) return variance;
        if ("stdev".equals(name) || "pstdev".equals(name)) return Math.sqrt(variance);
        throw new MiniError(line, "AttributeError", "statistics ليس فيها «" + name + "»");
    }

    private static Object timeFunction(Interp interp, String name, List<Object> args,
                                       Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("sleep".equals(name)) {
            needArgs(name, args, 1, line);
            double seconds = numericArg(args.get(0), line, "مدة sleep");
            if (seconds < 0) {
                throw new MiniError(line, "ValueError", "مدة sleep لا يمكن أن تكون سالبة");
            }
            if (interp.virtualTime + seconds > MAX_VIRTUAL_SLEEP_SECONDS) {
                throw limitError(line, "تجاوز حد النوم الافتراضي المسموح ("
                        + (long) MAX_VIRTUAL_SLEEP_SECONDS + " ثانية)");
            }
            // Virtual clock only: never really sleeps.
            interp.virtualTime += seconds;
            interp.step(line, 1 + (int) Math.min(1000, seconds));
            return null;
        }
        needArgs(name, args, 0, line);
        if ("time".equals(name) || "monotonic".equals(name)
                || "perf_counter".equals(name) || "process_time".equals(name)) {
            return interp.virtualTime;
        }
        throw new MiniError(line, "AttributeError", "time ليس فيها «" + name + "»");
    }

    // ---------------------------------------------------------- expressions

    private static abstract class Expr {
        final int line;
        Expr(int line) { this.line = line; }
        abstract Object eval(Interp interp, Env env);
    }

    private static final class Literal extends Expr {
        final Object value;
        Literal(Object value, int line) { super(line); this.value = value; }
        Object eval(Interp interp, Env env) { return value; }
    }

    private static final class Var extends Expr {
        final String name;
        Var(String name, int line) { super(line); this.name = name; }
        Object eval(Interp interp, Env env) {
            if (env.has(name)) return env.get(name, line);
            if (isBuiltinName(name) || TYPES.containsKey(name)) return builtinValue(name);
            throw new MiniError(line, "NameError", "المتغير «" + name + "» غير معرّف");
        }
    }

    private static final class Unary extends Expr {
        final String op; final Expr inner;
        Unary(String op, Expr inner, int line) { super(line); this.op = op; this.inner = inner; }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            Object v = inner.eval(interp, env);
            if ("not".equals(op)) return !truthy(interp, v, line);
            if ("~".equals(op)) {
                if (!isNumber(v) || v instanceof Double) {
                    throw new MiniError(line, "TypeError", "لا يمكن تطبيق ~ على " + typeName(v));
                }
                return ~toLong(v, line, "العدد");
            }
            if (v instanceof PyInstance) {
                String dunder = "-".equals(op) ? "__neg__" : "__pos__";
                if (((PyInstance) v).klass.hasAttr(dunder)) {
                    return callMethod(interp, (PyInstance) v, dunder, noArgs(), noKwargs(), line);
                }
            }
            Object nativeUnaryResult = nativeUnary(op, v, line);
            if (nativeUnaryResult != NOT_HANDLED) return nativeUnaryResult;
            if (!isNumber(v)) {
                throw new MiniError(line, "TypeError",
                        "لا يمكن تطبيق " + op + " على " + typeName(v));
            }
            if ("-".equals(op)) {
                if (v instanceof Double) return -(Double) v;
                try { return Math.negateExact(toLong(v, line, "العدد")); }
                catch (ArithmeticException e) {
                    throw new MiniError(line, "OverflowError", "العدد كبير جدًا");
                }
            }
            return v instanceof Boolean ? toLong(v, line, "العدد") : v;
        }
    }

    private static final class Binary extends Expr {
        final String op; final Expr left; final Expr right;
        Binary(String op, Expr left, Expr right, int line) {
            super(line); this.op = op; this.left = left; this.right = right;
        }
        Object eval(Interp interp, Env env) {
            interp.step(line, "**".equals(op) ? 20 : 1);
            if ("and".equals(op)) {
                Object l = left.eval(interp, env);
                return truthy(interp, l, line) ? right.eval(interp, env) : l;
            }
            if ("or".equals(op)) {
                Object l = left.eval(interp, env);
                return truthy(interp, l, line) ? l : right.eval(interp, env);
            }
            Object l = left.eval(interp, env);
            Object r = right.eval(interp, env);
            return applyBinary(interp, op, l, r, line);
        }
    }

    private static Object applyBinary(Interp interp, String op, Object l, Object r, int line) {
        if ("==".equals(op)) return valuesEqual(interp, l, r, line);
        if ("!=".equals(op)) {
            if (l instanceof PyInstance && ((PyInstance) l).klass.hasAttr("__ne__")) {
                return truthy(interp, callMethod(interp, (PyInstance) l, "__ne__",
                        singleArg(r), noKwargs(), line), line);
            }
            return !valuesEqual(interp, l, r, line);
        }
        if ("<".equals(op) || "<=".equals(op) || ">".equals(op) || ">=".equals(op)) {
            if (l instanceof PySet && r instanceof PySet) {
                PySet a = (PySet) l, b = (PySet) r;
                boolean subset = true;
                for (Object e : a.elems) if (!b.contains(e, line)) subset = false;
                boolean superset = true;
                for (Object e : b.elems) if (!a.contains(e, line)) superset = false;
                if ("<=".equals(op)) return subset;
                if (">=".equals(op)) return superset;
                if ("<".equals(op)) return subset && a.elems.size() < b.elems.size();
                return superset && a.elems.size() > b.elems.size();
            }
            int c = compareValues(interp, l, r, line);
            if ("<".equals(op)) return c < 0;
            if ("<=".equals(op)) return c <= 0;
            if (">".equals(op)) return c > 0;
            return c >= 0;
        }
        if ("in".equals(op)) return containsValue(interp, r, l, line);
        if ("not in".equals(op)) return !containsValue(interp, r, l, line);
        if ("is".equals(op) || "is not".equals(op)) {
            boolean same = l == r
                    || (isNumber(l) && isNumber(r) && valuesEqual(interp, l, r, line))
                    || (l instanceof String && l.equals(r));
            return "is".equals(op) ? same : !same;
        }
        return arithmetic(interp, op, l, r, line);
    }

    private static final class ChainedComparison extends Expr {
        final List<Expr> operands;
        final List<String> ops;
        ChainedComparison(List<Expr> operands, List<String> ops, int line) {
            super(line); this.operands = operands; this.ops = ops;
        }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            Object left = operands.get(0).eval(interp, env);
            for (int i = 0; i < ops.size(); i++) {
                Object right = operands.get(i + 1).eval(interp, env);
                if (!truthy(interp, applyBinary(interp, ops.get(i), left, right, line), line)) {
                    return false;
                }
                left = right;
            }
            return true;
        }
    }

    private static final class Ternary extends Expr {
        final Expr value; final Expr condition; final Expr alternative;
        Ternary(Expr value, Expr condition, Expr alternative, int line) {
            super(line); this.value = value; this.condition = condition;
            this.alternative = alternative;
        }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            return truthy(interp, condition.eval(interp, env), line)
                    ? value.eval(interp, env) : alternative.eval(interp, env);
        }
    }

    private static final class FString extends Expr {
        final List<Object> parts; // String, or Object[]{Expr, conversion, spec}
        FString(List<Object> parts, int line) { super(line); this.parts = parts; }
        Object eval(Interp interp, Env env) {
            StringBuilder sb = new StringBuilder();
            for (Object p : parts) {
                interp.step(line);
                String part;
                if (p instanceof Object[]) {
                    Object[] spec = (Object[]) p;
                    Object value = ((Expr) spec[0]).eval(interp, env);
                    String conversion = (String) spec[1];
                    String formatSpec = (String) spec[2];
                    if ("r".equals(conversion)) part = repr(interp, value, line);
                    else if ("s".equals(conversion)) part = format(interp, value, line);
                    else if (formatSpec != null && !formatSpec.isEmpty()) {
                        part = formatWithSpec(interp, value, formatSpec, line);
                    } else {
                        part = format(interp, value, line);
                    }
                    if (("r".equals(conversion) || "s".equals(conversion))
                            && formatSpec != null && !formatSpec.isEmpty()) {
                        part = formatWithSpec(interp, part, formatSpec, line);
                    }
                } else {
                    part = (String) p;
                }
                if (sb.length() + part.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
                }
                sb.append(part);
            }
            return sb.toString();
        }
    }

    private static final class CallArg {
        final Expr expr;
        final String keyword; // null = positional
        final boolean starred;
        final boolean kwStarred;
        CallArg(Expr expr, String keyword, boolean starred, boolean kwStarred) {
            this.expr = expr; this.keyword = keyword;
            this.starred = starred; this.kwStarred = kwStarred;
        }
    }

    private static final class Call extends Expr {
        final Expr callee;
        final List<CallArg> args;
        Call(Expr callee, List<CallArg> args, int line) {
            super(line); this.callee = callee; this.args = args;
        }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            Object fn;
            if (callee instanceof Var) {
                String name = ((Var) callee).name;
                if (!env.has(name) && !isBuiltinName(name) && !TYPES.containsKey(name)) {
                    throw new MiniError(line, "NameError",
                            "الدالة «" + name + "» غير معرّفة");
                }
                fn = callee.eval(interp, env);
            } else {
                fn = callee.eval(interp, env);
            }
            List<Object> positional = new ArrayList<Object>();
            Map<String, Object> kwargs = new LinkedHashMap<String, Object>();
            for (CallArg arg : args) {
                if (arg.starred) {
                    positional.addAll(materialize(interp, arg.expr.eval(interp, env), line));
                    checkCollectionSize(positional.size(), line);
                } else if (arg.kwStarred) {
                    Object dictValue = arg.expr.eval(interp, env);
                    if (!(dictValue instanceof PyDict)) {
                        throw new MiniError(line, "TypeError", "** تحتاج قاموسًا");
                    }
                    PyDict dict = (PyDict) dictValue;
                    for (int i = 0; i < dict.size(); i++) {
                        if (!(dict.keys.get(i) instanceof String)) {
                            throw new MiniError(line, "TypeError",
                                    "مفاتيح ** يجب أن تكون نصوصًا");
                        }
                        String key = (String) dict.keys.get(i);
                        if (kwargs.containsKey(key)) {
                            throw new MiniError(line, "TypeError",
                                    "الوسيط المسمى «" + key + "» مكرر");
                        }
                        kwargs.put(key, dict.values.get(i));
                    }
                } else if (arg.keyword != null) {
                    if (kwargs.containsKey(arg.keyword)) {
                        throw new MiniError(line, "TypeError",
                                "الوسيط المسمى «" + arg.keyword + "» مكرر");
                    }
                    kwargs.put(arg.keyword, arg.expr.eval(interp, env));
                } else {
                    positional.add(arg.expr.eval(interp, env));
                }
            }
            return callValue(interp, fn, positional, kwargs, line);
        }
    }

    private static final class Attr extends Expr {
        final Expr obj; final String name;
        Attr(Expr obj, String name, int line) { super(line); this.obj = obj; this.name = name; }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            return getAttr(interp, obj.eval(interp, env), name, line);
        }
    }

    private static final class Index extends Expr {
        final Expr obj; final Expr key;
        Index(Expr obj, Expr key, int line) { super(line); this.obj = obj; this.key = key; }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            return getItem(interp, obj.eval(interp, env), key.eval(interp, env), line);
        }
    }

    private static final class Slice extends Expr {
        final Expr obj; final Expr start; final Expr stop; final Expr step;
        Slice(Expr obj, Expr start, Expr stop, Expr step, int line) {
            super(line); this.obj = obj; this.start = start; this.stop = stop; this.step = step;
        }
        Long bound(Interp interp, Env env, Expr expr) {
            if (expr == null) return null;
            Object v = expr.eval(interp, env);
            if (v == null) return null;
            return strictLong(v, line, "حد الشريحة");
        }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            return getSlice(interp, obj.eval(interp, env), bound(interp, env, start),
                    bound(interp, env, stop), bound(interp, env, step), line);
        }
    }

    private static final class DisplayElement {
        final Expr expr;
        final boolean starred;
        DisplayElement(Expr expr, boolean starred) { this.expr = expr; this.starred = starred; }
    }

    private static final class ListDisplay extends Expr {
        final List<DisplayElement> elements;
        final boolean tuple;
        ListDisplay(List<DisplayElement> elements, boolean tuple, int line) {
            super(line); this.elements = elements; this.tuple = tuple;
        }
        Object eval(Interp interp, Env env) {
            List<Object> items = new ArrayList<Object>();
            for (DisplayElement element : elements) {
                interp.step(line);
                if (element.starred) {
                    items.addAll(materialize(interp, element.expr.eval(interp, env), line));
                } else {
                    items.add(element.expr.eval(interp, env));
                }
                checkCollectionSize(items.size(), line);
            }
            return tuple ? new PyTuple(items) : new PyList(items);
        }
    }

    private static final class SetDisplay extends Expr {
        final List<DisplayElement> elements;
        SetDisplay(List<DisplayElement> elements, int line) { super(line); this.elements = elements; }
        Object eval(Interp interp, Env env) {
            PySet set = new PySet();
            for (DisplayElement element : elements) {
                interp.step(line);
                if (element.starred) {
                    for (Object item : materialize(interp, element.expr.eval(interp, env), line)) {
                        set.add(item, line);
                    }
                } else {
                    set.add(element.expr.eval(interp, env), line);
                }
            }
            return set;
        }
    }

    private static final class DictDisplay extends Expr {
        final List<Expr[]> pairs; // {key, value}; key null = **value
        DictDisplay(List<Expr[]> pairs, int line) { super(line); this.pairs = pairs; }
        Object eval(Interp interp, Env env) {
            PyDict dict = new PyDict();
            for (Expr[] pair : pairs) {
                interp.step(line);
                if (pair[0] == null) {
                    Object value = pair[1].eval(interp, env);
                    if (!(value instanceof PyDict)) {
                        throw new MiniError(line, "TypeError", "** في القاموس تحتاج قاموسًا");
                    }
                    PyDict other = (PyDict) value;
                    for (int i = 0; i < other.size(); i++) {
                        dict.put(other.keys.get(i), other.values.get(i), line);
                    }
                } else {
                    dict.put(pair[0].eval(interp, env), pair[1].eval(interp, env), line);
                }
            }
            return dict;
        }
    }

    private static final class CompClause {
        final Target target;
        final Expr iterable;
        final List<Expr> conditions;
        CompClause(Target target, Expr iterable, List<Expr> conditions) {
            this.target = target; this.iterable = iterable; this.conditions = conditions;
        }
    }

    private static final class Comprehension extends Expr {
        final String kind; // list, set, dict, gen
        final Expr keyExpr;
        final Expr valueExpr;
        final List<CompClause> clauses;
        Comprehension(String kind, Expr keyExpr, Expr valueExpr,
                      List<CompClause> clauses, int line) {
            super(line); this.kind = kind; this.keyExpr = keyExpr;
            this.valueExpr = valueExpr; this.clauses = clauses;
        }
        Object eval(Interp interp, Env env) {
            Env local = new Env(env);
            List<Object> listOut = new ArrayList<Object>();
            PySet setOut = new PySet();
            PyDict dictOut = new PyDict();
            evalClause(interp, local, 0, listOut, setOut, dictOut);
            if ("set".equals(kind)) return setOut;
            if ("dict".equals(kind)) return dictOut;
            return new PyList(listOut);
        }
        private void evalClause(Interp interp, Env local, int clauseIdx,
                                List<Object> listOut, PySet setOut, PyDict dictOut) {
            if (clauseIdx >= clauses.size()) {
                interp.step(line);
                if ("dict".equals(kind)) {
                    dictOut.put(keyExpr.eval(interp, local),
                            valueExpr.eval(interp, local), line);
                } else if ("set".equals(kind)) {
                    setOut.add(valueExpr.eval(interp, local), line);
                } else {
                    listOut.add(valueExpr.eval(interp, local));
                    checkCollectionSize(listOut.size(), line);
                }
                return;
            }
            CompClause clause = clauses.get(clauseIdx);
            PyIterator it = getIterator(interp, clause.iterable.eval(interp, local), line);
            int iterations = 0;
            while (it.hasNext(interp, line)) {
                interp.step(line);
                if (++iterations > MAX_LOOP_ITERATIONS) {
                    throw limitError(line, "تجاوز حد تكرار الحلقة المسموح ("
                            + MAX_LOOP_ITERATIONS + " مرة)");
                }
                clause.target.assign(interp, local, it.next(interp, line), line);
                boolean ok = true;
                for (Expr condition : clause.conditions) {
                    if (!truthy(interp, condition.eval(interp, local), line)) {
                        ok = false;
                        break;
                    }
                }
                if (ok) evalClause(interp, local, clauseIdx + 1, listOut, setOut, dictOut);
            }
        }
    }

    private static final class Lambda extends Expr {
        final FunctionDef def;
        Lambda(FunctionDef def, int line) { super(line); this.def = def; }
        Object eval(Interp interp, Env env) {
            return new PyFunction(def, env);
        }
    }

    // --------------------------------------------------------------- targets

    private static abstract class Target {
        abstract void assign(Interp interp, Env env, Object value, int line);
        void delete(Interp interp, Env env, int line) {
            throw new MiniError(line, "TypeError", "لا يمكن حذف هذا الهدف");
        }
    }

    private static final class NameTarget extends Target {
        final String name;
        NameTarget(String name) { this.name = name; }
        void assign(Interp interp, Env env, Object value, int line) {
            env.assign(name, value, line);
        }
        void delete(Interp interp, Env env, int line) {
            Env scope = env.globalNames.contains(name) ? env.root() : env;
            if (scope.vars.remove(name) == null && !scope.vars.containsKey(name)) {
                throw new MiniError(line, "NameError",
                        "المتغير «" + name + "» غير معرّف لحذفه");
            }
        }
    }

    private static final class TupleTarget extends Target {
        final List<Target> targets;
        final int starredIndex;
        TupleTarget(List<Target> targets, int starredIndex) {
            this.targets = targets; this.starredIndex = starredIndex;
        }
        void assign(Interp interp, Env env, Object value, int line) {
            List<Object> items = materialize(interp, value, line);
            if (starredIndex < 0) {
                if (items.size() != targets.size()) {
                    throw new MiniError(line, "ValueError", items.size() > targets.size()
                            ? "قيم كثيرة جدًا لفكّها (المتوقع " + targets.size() + ")"
                            : "قيم قليلة جدًا لفكّها (المتوقع " + targets.size() + ")");
                }
                for (int i = 0; i < targets.size(); i++) {
                    targets.get(i).assign(interp, env, items.get(i), line);
                }
                return;
            }
            int fixed = targets.size() - 1;
            if (items.size() < fixed) {
                throw new MiniError(line, "ValueError", "قيم قليلة جدًا لفكّها");
            }
            for (int i = 0; i < starredIndex; i++) {
                targets.get(i).assign(interp, env, items.get(i), line);
            }
            int tailCount = targets.size() - starredIndex - 1;
            List<Object> starred = new ArrayList<Object>(
                    items.subList(starredIndex, items.size() - tailCount));
            targets.get(starredIndex).assign(interp, env, new PyList(starred), line);
            for (int i = 0; i < tailCount; i++) {
                targets.get(starredIndex + 1 + i).assign(interp, env,
                        items.get(items.size() - tailCount + i), line);
            }
        }
        void delete(Interp interp, Env env, int line) {
            for (Target t : targets) t.delete(interp, env, line);
        }
    }

    private static final class IndexTarget extends Target {
        final Expr obj; final Expr key;
        IndexTarget(Expr obj, Expr key) { this.obj = obj; this.key = key; }
        void assign(Interp interp, Env env, Object value, int line) {
            setItem(interp, obj.eval(interp, env), key.eval(interp, env), value, line);
        }
        void delete(Interp interp, Env env, int line) {
            delItem(interp, obj.eval(interp, env), key.eval(interp, env), line);
        }
        Object get(Interp interp, Env env, int line) {
            return getItem(interp, obj.eval(interp, env), key.eval(interp, env), line);
        }
    }

    private static final class SliceTarget extends Target {
        final Expr obj; final Slice slice;
        SliceTarget(Expr obj, Slice slice) { this.obj = obj; this.slice = slice; }
        void assign(Interp interp, Env env, Object value, int line) {
            Object container = obj.eval(interp, env);
            if (!(container instanceof PyList)) {
                throw new MiniError(line, "TypeError",
                        "الإسناد لشريحة يعمل على القوائم فقط");
            }
            List<Object> items = ((PyList) container).items;
            List<Integer> indices = sliceIndices(items.size(),
                    slice.bound(interp, env, slice.start),
                    slice.bound(interp, env, slice.stop),
                    slice.bound(interp, env, slice.step), line);
            List<Object> newItems = materialize(interp, value, line);
            Long stepValue = slice.bound(interp, env, slice.step);
            if (stepValue != null && stepValue != 1) {
                if (newItems.size() != indices.size()) {
                    throw new MiniError(line, "ValueError",
                            "حجم الشريحة الممتدة لا يطابق القيم");
                }
                for (int i = 0; i < indices.size(); i++) {
                    items.set(indices.get(i), newItems.get(i));
                }
                return;
            }
            int from = indices.isEmpty()
                    ? (int) Math.min(items.size(), Math.max(0,
                            slice.bound(interp, env, slice.start) == null ? 0
                                    : slice.bound(interp, env, slice.start) < 0
                                            ? slice.bound(interp, env, slice.start) + items.size()
                                            : slice.bound(interp, env, slice.start)))
                    : indices.get(0);
            int to = indices.isEmpty() ? from : indices.get(indices.size() - 1) + 1;
            List<Object> merged = new ArrayList<Object>();
            merged.addAll(items.subList(0, from));
            merged.addAll(newItems);
            merged.addAll(items.subList(to, items.size()));
            checkCollectionSize(merged.size(), line);
            items.clear();
            items.addAll(merged);
        }
        void delete(Interp interp, Env env, int line) {
            Object container = obj.eval(interp, env);
            if (!(container instanceof PyList)) {
                throw new MiniError(line, "TypeError", "حذف شريحة يعمل على القوائم فقط");
            }
            List<Object> items = ((PyList) container).items;
            List<Integer> indices = sliceIndices(items.size(),
                    slice.bound(interp, env, slice.start),
                    slice.bound(interp, env, slice.stop),
                    slice.bound(interp, env, slice.step), line);
            Collections.sort(indices, Collections.reverseOrder());
            for (int i : indices) items.remove(i);
        }
    }

    private static final class AttrTarget extends Target {
        final Expr obj; final String name;
        AttrTarget(Expr obj, String name) { this.obj = obj; this.name = name; }
        void assign(Interp interp, Env env, Object value, int line) {
            setAttr(interp, obj.eval(interp, env), name, value, line);
        }
        void delete(Interp interp, Env env, int line) {
            Object target = obj.eval(interp, env);
            if (target instanceof PyInstance
                    && ((PyInstance) target).fields.remove(name) != null) return;
            if (target instanceof PyInstance
                    && ((PyInstance) target).fields.containsKey(name)) {
                ((PyInstance) target).fields.remove(name);
                return;
            }
            throw new MiniError(line, "AttributeError", "الخاصية «" + name + "» غير موجودة");
        }
        Object get(Interp interp, Env env, int line) {
            return getAttr(interp, obj.eval(interp, env), name, line);
        }
    }

    // ----------------------------------------------------------- statements

    private static abstract class Stmt {
        final int line;
        Stmt(int line) { this.line = line; }
        final void exec(Interp interp, Env env) {
            if (traceable()) interp.tracePoint(line, env);
            execInternal(interp, env);
        }
        boolean traceable() { return true; }
        abstract void execInternal(Interp interp, Env env);
    }

    private static final class BlockStmt extends Stmt {
        final List<Stmt> stmts;
        BlockStmt(List<Stmt> stmts, int line) { super(line); this.stmts = stmts; }
        boolean traceable() { return false; }
        void execInternal(Interp interp, Env env) {
            for (Stmt s : stmts) s.exec(interp, env);
        }
    }

    private static void execBody(Interp interp, Env env, List<Stmt> body) {
        for (Stmt s : body) s.exec(interp, env);
    }

    private static final class ExprStmt extends Stmt {
        final Expr expr;
        ExprStmt(Expr expr, int line) { super(line); this.expr = expr; }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            expr.eval(interp, env);
        }
    }

    private static final class AssignStmt extends Stmt {
        final List<Target> targets;
        final String augOp; // null = plain =
        final Expr expr;
        AssignStmt(List<Target> targets, String augOp, Expr expr, int line) {
            super(line); this.targets = targets; this.augOp = augOp; this.expr = expr;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            Object value = expr.eval(interp, env);
            if (augOp != null) {
                Target target = targets.get(0);
                Object current;
                if (target instanceof NameTarget) {
                    current = env.get(((NameTarget) target).name, line);
                } else if (target instanceof IndexTarget) {
                    current = ((IndexTarget) target).get(interp, env, line);
                } else if (target instanceof AttrTarget) {
                    current = ((AttrTarget) target).get(interp, env, line);
                } else {
                    throw new MiniError(line, "TypeError", "هدف إسناد مركّب غير صالح");
                }
                // In-place semantics for list += / set |= etc.
                if ("+".equals(augOp) && current instanceof PyList) {
                    List<Object> extra = materialize(interp, value, line);
                    checkCollectionSize(((PyList) current).items.size() + extra.size(), line);
                    ((PyList) current).items.addAll(extra);
                    if (current instanceof PyDeque) trimDeque((PyDeque) current);
                    return;
                }
                if (current instanceof PySet && value instanceof PySet
                        && ("|".equals(augOp) || "&".equals(augOp)
                                || "-".equals(augOp) || "^".equals(augOp))) {
                    PySet result = (PySet) setOperation(interp, augOp,
                            (PySet) current, (PySet) value, line);
                    ((PySet) current).clear();
                    for (Object e : result.elems) ((PySet) current).add(e, line);
                    return;
                }
                if ("|".equals(augOp) && current instanceof PyDict && value instanceof PyDict) {
                    PyDict other = (PyDict) value;
                    for (int i = 0; i < other.size(); i++) {
                        ((PyDict) current).put(other.keys.get(i), other.values.get(i), line);
                    }
                    return;
                }
                value = arithmetic(interp, augOp, current, value, line);
                target.assign(interp, env, value, line);
                return;
            }
            for (Target target : targets) target.assign(interp, env, value, line);
        }
    }

    private static final class IfStmt extends Stmt {
        final List<Expr> conditions; // null entry = else branch
        final List<List<Stmt>> bodies;
        IfStmt(List<Expr> conditions, List<List<Stmt>> bodies, int line) {
            super(line); this.conditions = conditions; this.bodies = bodies;
        }
        void execInternal(Interp interp, Env env) {
            for (int i = 0; i < conditions.size(); i++) {
                interp.step(line);
                Expr cond = conditions.get(i);
                if (cond == null || truthy(interp, cond.eval(interp, env), line)) {
                    execBody(interp, env, bodies.get(i));
                    return;
                }
            }
        }
    }

    private static final class WhileStmt extends Stmt {
        final Expr condition; final List<Stmt> body; final List<Stmt> elseBody;
        WhileStmt(Expr condition, List<Stmt> body, List<Stmt> elseBody, int line) {
            super(line); this.condition = condition; this.body = body; this.elseBody = elseBody;
        }
        void execInternal(Interp interp, Env env) {
            int iterations = 0;
            boolean broke = false;
            while (truthy(interp, condition.eval(interp, env), line)) {
                interp.step(line);
                if (++iterations > MAX_LOOP_ITERATIONS) {
                    throw limitError(line, "تجاوز حد تكرار الحلقة المسموح ("
                            + MAX_LOOP_ITERATIONS + " مرة)");
                }
                try {
                    execBody(interp, env, body);
                } catch (BreakSignal b) {
                    broke = true;
                    break;
                } catch (ContinueSignal c) {
                    // next iteration
                }
            }
            if (!broke && elseBody != null) execBody(interp, env, elseBody);
        }
    }

    private static final class ForStmt extends Stmt {
        final Target target; final Expr iterable;
        final List<Stmt> body; final List<Stmt> elseBody;
        ForStmt(Target target, Expr iterable, List<Stmt> body, List<Stmt> elseBody, int line) {
            super(line); this.target = target; this.iterable = iterable;
            this.body = body; this.elseBody = elseBody;
        }
        void execInternal(Interp interp, Env env) {
            PyIterator it = getIterator(interp, iterable.eval(interp, env), line);
            int iterations = 0;
            boolean broke = false;
            while (it.hasNext(interp, line)) {
                if (++iterations > MAX_LOOP_ITERATIONS) {
                    throw limitError(line, "تجاوز حد تكرار الحلقة المسموح ("
                            + MAX_LOOP_ITERATIONS + " مرة)");
                }
                interp.step(line);
                target.assign(interp, env, it.next(interp, line), line);
                try {
                    execBody(interp, env, body);
                } catch (BreakSignal b) {
                    broke = true;
                    break;
                } catch (ContinueSignal c) {
                    // next iteration
                }
            }
            if (!broke && elseBody != null) execBody(interp, env, elseBody);
        }
    }

    private static final class DefStmt extends Stmt {
        final FunctionDef def;
        DefStmt(FunctionDef def, int line) { super(line); this.def = def; }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            Env closure = env.isClass && env.parent != null ? env.parent : env;
            env.vars.put(def.name, new PyFunction(def, closure));
        }
    }

    private static final class DecoratedStmt extends Stmt {
        final List<Expr> decorators;
        final Stmt inner;
        final String name;
        DecoratedStmt(List<Expr> decorators, Stmt inner, String name, int line) {
            super(line); this.decorators = decorators; this.inner = inner;
            this.name = name;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            List<Object> evaluated = new ArrayList<Object>();
            for (Expr decorator : decorators) {
                evaluated.add(decorator.eval(interp, env));
            }
            inner.exec(interp, env);
            Object value = env.vars.get(name);
            for (int i = evaluated.size() - 1; i >= 0; i--) {
                value = callValue(interp, evaluated.get(i), singleArg(value),
                        noKwargs(), line);
            }
            env.vars.put(name, value);
        }
    }

    private static final class ClassStmt extends Stmt {
        final String name;
        final Expr baseExpr; // may be null
        final List<Stmt> body;
        ClassStmt(String name, Expr baseExpr, List<Stmt> body, int line) {
            super(line); this.name = name; this.baseExpr = baseExpr; this.body = body;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            Object base = null;
            if (baseExpr != null) {
                base = baseExpr.eval(interp, env);
                if (!(base instanceof PyClass) && !(base instanceof PyType)) {
                    throw new MiniError(line, "TypeError",
                            "الفئة الأب يجب أن تكون فئة");
                }
                if (base instanceof PyType && !"object".equals(((PyType) base).name)
                        && !isExceptionTypeName(((PyType) base).name)) {
                    throw new MiniError(line, "TypeError",
                            "الوراثة من النوع «" + ((PyType) base).name
                                    + "» غير مدعومة في هذا المفسر الجزئي");
                }
            }
            Env classEnv = new Env(env, true);
            execBody(interp, classEnv, body);
            PyClass klass = new PyClass(name,
                    new LinkedHashMap<String, Object>(classEnv.vars), base);
            for (Object attr : klass.attrs.values()) {
                if (attr instanceof PyFunction) ((PyFunction) attr).ownerClass = klass;
                else if (attr instanceof PyStaticMethod) {
                    ((PyStaticMethod) attr).fn.ownerClass = klass;
                } else if (attr instanceof PyClassMethod) {
                    ((PyClassMethod) attr).fn.ownerClass = klass;
                } else if (attr instanceof PyProperty) {
                    PyProperty prop = (PyProperty) attr;
                    if (prop.getter != null) prop.getter.ownerClass = klass;
                    if (prop.setter != null) prop.setter.ownerClass = klass;
                }
            }
            env.assign(name, klass, line);
        }
    }

    private static final class ImportStmt extends Stmt {
        final List<String[]> imports; // {module, alias}
        ImportStmt(List<String[]> imports, int line) { super(line); this.imports = imports; }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            for (String[] imp : imports) {
                String moduleName = imp[0];
                int dot = moduleName.indexOf('.');
                if (dot > 0 && imp[1].equals(moduleName.substring(0, dot))) {
                    getModule(interp, moduleName, line);
                    env.assign(imp[1],
                            getModule(interp, moduleName.substring(0, dot), line), line);
                } else {
                    env.assign(imp[1], getModule(interp, moduleName, line), line);
                }
            }
        }
    }

    private static final class FromImportStmt extends Stmt {
        final String module;
        final List<String[]> names; // {name, alias}; name "*" = all
        FromImportStmt(String module, List<String[]> names, int line) {
            super(line); this.module = module; this.names = names;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            PyModule mod = getModule(interp, module, line);
            for (String[] pair : names) {
                if ("*".equals(pair[0])) {
                    for (Map.Entry<String, Object> e : mod.members.entrySet()) {
                        env.assign(e.getKey(), e.getValue(), line);
                    }
                } else {
                    if (!mod.members.containsKey(pair[0])) {
                        throw new MiniError(line, "ImportError",
                                "لا يمكن استيراد «" + pair[0] + "» من «" + module + "»");
                    }
                    env.assign(pair[1], mod.members.get(pair[0]), line);
                }
            }
        }
    }

    private static final class TryStmt extends Stmt {
        static final class Handler {
            final Expr typeExpr; // null = bare except
            final String asName;
            final List<Stmt> body;
            Handler(Expr typeExpr, String asName, List<Stmt> body) {
                this.typeExpr = typeExpr; this.asName = asName; this.body = body;
            }
        }
        final List<Stmt> body;
        final List<Handler> handlers;
        final List<Stmt> elseBody;
        final List<Stmt> finallyBody;
        TryStmt(List<Stmt> body, List<Handler> handlers, List<Stmt> elseBody,
                List<Stmt> finallyBody, int line) {
            super(line); this.body = body; this.handlers = handlers;
            this.elseBody = elseBody; this.finallyBody = finallyBody;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            MiniError caught = null;
            boolean completed = false;
            try {
                try {
                    execBody(interp, env, body);
                    completed = true;
                } catch (MiniError e) {
                    if (e.fatal) throw e;
                    Handler matched = null;
                    for (Handler handler : handlers) {
                        if (handlerMatches(interp, env, handler, e)) {
                            matched = handler;
                            break;
                        }
                    }
                    if (matched == null) throw e;
                    caught = e;
                    interp.currentExceptions.push(e);
                    try {
                        if (matched.asName != null) {
                            env.assign(matched.asName, exceptionValue(e), line);
                        }
                        execBody(interp, env, matched.body);
                    } finally {
                        interp.currentExceptions.pop();
                        if (matched.asName != null) {
                            if (env.globalNames.contains(matched.asName)) {
                                env.root().vars.remove(matched.asName);
                            } else {
                                env.vars.remove(matched.asName);
                            }
                        }
                    }
                }
                if (completed && elseBody != null) execBody(interp, env, elseBody);
            } finally {
                if (finallyBody != null) execBody(interp, env, finallyBody);
            }
        }
        private Object exceptionValue(MiniError e) {
            if (e.pyValue != null) return e.pyValue;
            List<Object> args = new ArrayList<Object>();
            if (e.getMessage() != null && !e.getMessage().isEmpty()) args.add(e.getMessage());
            return new PyException(e.pyType, e.getMessage(), new PyTuple(args));
        }
        private boolean handlerMatches(Interp interp, Env env, Handler handler, MiniError e) {
            if (handler.typeExpr == null) return true;
            Object typeValue = handler.typeExpr.eval(interp, env);
            return typeMatches(typeValue, e, line);
        }
        private boolean typeMatches(Object typeValue, MiniError e, int line) {
            if (typeValue instanceof PyTuple) {
                for (Object t : ((PyTuple) typeValue).items) {
                    if (typeMatches(t, e, line)) return true;
                }
                return false;
            }
            if (typeValue instanceof PyType) {
                return exceptionTypeMatches(e.pyType, ((PyType) typeValue).name);
            }
            if (typeValue instanceof PyClass) {
                if (e.pyValue instanceof PyInstance) {
                    return ((PyInstance) e.pyValue).klass.isSubclassOf(typeValue);
                }
                return ((PyClass) typeValue).name.equals(e.pyType);
            }
            throw new MiniError(line, "TypeError",
                    "except تحتاج نوع استثناء");
        }
    }

    private static final class WithStmt extends Stmt {
        final List<Expr> managers;
        final List<Target> targets; // parallel, may contain null
        final List<Stmt> body;
        WithStmt(List<Expr> managers, List<Target> targets, List<Stmt> body, int line) {
            super(line); this.managers = managers; this.targets = targets; this.body = body;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            execWith(interp, env, 0);
        }
        private void execWith(Interp interp, Env env, int idx) {
            if (idx >= managers.size()) {
                execBody(interp, env, body);
                return;
            }
            Object manager = managers.get(idx).eval(interp, env);
            Object enterFn;
            Object exitFn;
            try {
                enterFn = getAttr(interp, manager, "__enter__", line);
                exitFn = getAttr(interp, manager, "__exit__", line);
            } catch (MiniError e) {
                throw new MiniError(line, "AttributeError",
                        "كائن with يحتاج طريقتي __enter__ و __exit__");
            }
            Object entered = callValue(interp, enterFn, noArgs(), noKwargs(), line);
            if (targets.get(idx) != null) {
                targets.get(idx).assign(interp, env, entered, line);
            }
            Throwable pending = null;
            try {
                execWith(interp, env, idx + 1);
            } catch (RuntimeException | Error t) {
                pending = t;
            }
            List<Object> exitArgs = new ArrayList<Object>();
            if (pending instanceof MiniError && !((MiniError) pending).fatal) {
                MiniError e = (MiniError) pending;
                exitArgs.add(TYPES.containsKey(e.pyType) ? TYPES.get(e.pyType) : TYPES.get("Exception"));
                Object value = e.pyValue != null ? e.pyValue
                        : new PyException(e.pyType, e.getMessage(),
                                new PyTuple(singleArg(e.getMessage())));
                exitArgs.add(value);
                exitArgs.add(null);
                Object suppress = callValue(interp, exitFn, exitArgs, noKwargs(), line);
                if (truthy(interp, suppress, line)) return;
                throw (MiniError) pending;
            }
            exitArgs.add(null);
            exitArgs.add(null);
            exitArgs.add(null);
            callValue(interp, exitFn, exitArgs, noKwargs(), line);
            if (pending instanceof RuntimeException) throw (RuntimeException) pending;
            if (pending instanceof Error) throw (Error) pending;
        }
    }

    private static final class RaiseStmt extends Stmt {
        final Expr expr; // may be null = re-raise
        RaiseStmt(Expr expr, int line) { super(line); this.expr = expr; }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            if (expr == null) {
                if (interp.currentExceptions.isEmpty()) {
                    throw new MiniError(line, "RuntimeError",
                            "لا يوجد استثناء نشط لإعادة رفعه بـ raise");
                }
                throw interp.currentExceptions.peek();
            }
            Object value = expr.eval(interp, env);
            throw toMiniError(interp, value, line);
        }
    }

    private static MiniError toMiniError(Interp interp, Object value, int line) {
        if (value instanceof PyException) {
            PyException e = (PyException) value;
            MiniError error = new MiniError(line, e.type, e.message);
            error.pyValue = e;
            return error;
        }
        if (value instanceof PyType && isExceptionTypeName(((PyType) value).name)) {
            return new MiniError(line, ((PyType) value).name, "");
        }
        if (value instanceof PyClass && ((PyClass) value).isExceptionClass()) {
            Object instance = instantiate(interp, (PyClass) value, noArgs(), noKwargs(), line);
            return toMiniError(interp, instance, line);
        }
        if (value instanceof PyInstance
                && ((PyInstance) value).klass.isExceptionClass()) {
            PyInstance inst = (PyInstance) value;
            String message = format(interp, inst, line);
            MiniError error = new MiniError(line, inst.klass.name, message);
            error.pyValue = inst;
            return error;
        }
        throw new MiniError(line, "TypeError",
                "raise تحتاج استثناءً، لا " + typeName(value));
    }

    private static final class AssertStmt extends Stmt {
        final Expr condition;
        final Expr message;
        AssertStmt(Expr condition, Expr message, int line) {
            super(line); this.condition = condition; this.message = message;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            if (!truthy(interp, condition.eval(interp, env), line)) {
                String text = message == null ? ""
                        : format(interp, message.eval(interp, env), line);
                throw new MiniError(line, "AssertionError", text);
            }
        }
    }

    private static final class DelStmt extends Stmt {
        final List<Target> targets;
        DelStmt(List<Target> targets, int line) { super(line); this.targets = targets; }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            for (Target target : targets) target.delete(interp, env, line);
        }
    }

    private static final class ScopeStmt extends Stmt {
        final String kind; // global / nonlocal
        final List<String> names;
        ScopeStmt(String kind, List<String> names, int line) {
            super(line); this.kind = kind; this.names = names;
        }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            if ("global".equals(kind)) env.globalNames.addAll(names);
            else env.nonlocalNames.addAll(names);
        }
    }

    private static final class ReturnStmt extends Stmt {
        final Expr expr;
        ReturnStmt(Expr expr, int line) { super(line); this.expr = expr; }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            throw new ReturnSignal(expr == null ? null : expr.eval(interp, env), line);
        }
    }

    private static final class FlowStmt extends Stmt {
        final String kind;
        FlowStmt(String kind, int line) { super(line); this.kind = kind; }
        void execInternal(Interp interp, Env env) {
            interp.step(line);
            if ("break".equals(kind)) throw new BreakSignal(line);
            if ("continue".equals(kind)) throw new ContinueSignal(line);
        }
    }

    // --------------------------------------------------------- preprocessing

    private static final class Line {
        final int indent; final String text; final int no;
        Line(int indent, String text, int no) { this.indent = indent; this.text = text; this.no = no; }
    }

    private static List<Line> preprocess(String code) {
        if (hasTripleQuote(code)) {
            throw new MiniError(0, "SyntaxError", "النصوص الثلاثية غير مدعومة في هذا المفسر الجزئي");
        }
        String[] rawLines = code.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<Line> lines = new ArrayList<Line>();
        int i = 0;
        while (i < rawLines.length) {
            int startNo = i + 1;
            String text = stripComment(rawLines[i].replace("\t", "    "));
            while ((bracketDepth(text) > 0 || text.trim().endsWith("\\"))
                    && i + 1 < rawLines.length) {
                if (text.trim().endsWith("\\")) {
                    text = text.substring(0, text.lastIndexOf('\\'));
                }
                i++;
                text = text + " " + stripComment(rawLines[i].replace("\t", "    ")).trim();
            }
            i++;
            String noComment = text;
            if (noComment.trim().isEmpty()) continue;
            int indent = 0;
            while (indent < noComment.length() && noComment.charAt(indent) == ' ') indent++;
            lines.add(new Line(indent, noComment.trim(), startNo));
        }
        if (!lines.isEmpty()) {
            int min = Integer.MAX_VALUE;
            for (Line l : lines) min = Math.min(min, l.indent);
            if (min > 0) {
                List<Line> shifted = new ArrayList<Line>();
                for (Line l : lines) shifted.add(new Line(l.indent - min, l.text, l.no));
                lines = shifted;
            }
        }
        return lines;
    }

    private static boolean hasTripleQuote(String code) {
        char quote = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                else if (c == '\n') quote = 0;
            } else if (c == '#') {
                while (i < code.length() && code.charAt(i) != '\n') i++;
            } else if (c == '\'' || c == '"') {
                if (i + 2 < code.length() && code.charAt(i + 1) == c
                        && code.charAt(i + 2) == c) return true;
                quote = c;
            }
        }
        return false;
    }

    private static String stripComment(String s) {
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '#') {
                return s.substring(0, i);
            }
        }
        return s;
    }

    private static int bracketDepth(String s) {
        String t = stripComment(s);
        char quote = 0;
        int depth = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
        }
        return depth;
    }

    private static int topLevelIndexOf(String s, char target) {
        char quote = 0;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == target && depth == 0) return i;
        }
        return -1;
    }

    private static List<String> splitTopLevel(String s, char delimiter) {
        List<String> parts = new ArrayList<String>();
        char quote = 0;
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == delimiter && depth == 0) {
                parts.add(s.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(s.substring(start));
        return parts;
    }

    /** Index of a top-level keyword surrounded by non-name characters, or -1. */
    private static int topLevelKeywordIndex(String s, String keyword) {
        char quote = 0;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (depth == 0 && s.startsWith(keyword, i)) {
                boolean beforeOk = i == 0 || !(Character.isLetterOrDigit(s.charAt(i - 1))
                        || s.charAt(i - 1) == '_');
                int after = i + keyword.length();
                boolean afterOk = after >= s.length()
                        || !(Character.isLetterOrDigit(s.charAt(after))
                                || s.charAt(after) == '_');
                if (beforeOk && afterOk) return i;
            }
        }
        return -1;
    }

    private static boolean isName(String s) {
        if (s.isEmpty()) return false;
        char first = s.charAt(0);
        if (!(Character.isLetter(first) || first == '_')) return false;
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    private static boolean isKeyword(String s) {
        String[] kw = {"if", "elif", "else", "for", "while", "def", "return", "break",
                "continue", "pass", "and", "or", "not", "in", "True", "False", "None",
                "import", "from", "class", "try", "except", "finally", "with", "lambda",
                "global", "nonlocal", "del", "assert", "raise", "yield", "async", "await",
                "as", "is"};
        for (String k : kw) if (k.equals(s)) return true;
        return false;
    }

    // --------------------------------------------------------------- parser

    private static final class Parser {
        final List<Line> lines;
        int idx = 0;
        int depth = 0;
        Parser(List<Line> lines) { this.lines = lines; }

        List<Stmt> parseProgram() {
            if (lines.isEmpty()) return new ArrayList<Stmt>();
            List<Stmt> stmts = parseBlock(lines.get(0).indent);
            if (idx < lines.size()) {
                throw new MiniError(lines.get(idx).no, "SyntaxError", "مسافة بادئة غير متوقعة");
            }
            return stmts;
        }

        private List<Stmt> parseBlock(int indent) {
            List<Stmt> stmts = new ArrayList<Stmt>();
            while (idx < lines.size()) {
                Line l = lines.get(idx);
                if (l.indent < indent) break;
                if (l.indent > indent) {
                    throw new MiniError(l.no, "SyntaxError",
                            "مسافة بادئة زائدة غير متوقعة، راجع محاذاة هذا السطر");
                }
                stmts.add(parseStatement());
            }
            return stmts;
        }

        private List<Stmt> parseBody(Line header, String inline) {
            if (++depth > 100) {
                throw new MiniError(header.no, "SyntaxError", "تداخل الكتل عميق جدًا");
            }
            try {
                if (inline != null && !inline.trim().isEmpty()) {
                    List<Stmt> one = new ArrayList<Stmt>();
                    one.add(parseStatementText(inline.trim(), header.no, header.indent + 4));
                    return one;
                }
                if (idx >= lines.size() || lines.get(idx).indent <= header.indent) {
                    throw new MiniError(header.no, "SyntaxError",
                            "يُتوقع كتلة مُزاحة بمسافات بعد هذا السطر");
                }
                return parseBlock(lines.get(idx).indent);
            } finally {
                depth--;
            }
        }

        private Stmt parseStatement() {
            Line l = lines.get(idx);
            idx++;
            return parseStatementText(l.text, l.no, l.indent);
        }

        private boolean nextIsKeywordAt(int indent, String keyword) {
            return idx < lines.size() && lines.get(idx).indent == indent
                    && keyword.equals(firstWord(lines.get(idx).text));
        }

        private Stmt parseStatementText(String text, int no, int indent) {
            String first = firstWord(text);

            if ("if".equals(first)) return parseIf(text, no, indent);
            if ("elif".equals(first) || "else".equals(first)
                    || "except".equals(first) || "finally".equals(first)) {
                throw new MiniError(no, "SyntaxError",
                        "«" + first + "» دون كتلة مطابقة قبلها");
            }
            if ("while".equals(first)) {
                String[] h = splitHeader(text, no);
                String condText = h[0].substring("while".length()).trim();
                if (condText.isEmpty()) throw new MiniError(no, "SyntaxError", "ينقص شرط حلقة while");
                Expr cond = parseExpr(condText, no);
                List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
                List<Stmt> elseBody = parseLoopElse(indent);
                return new WhileStmt(cond, body, elseBody, no);
            }
            if ("for".equals(first)) {
                String[] h = splitHeader(text, no);
                String head = h[0].trim();
                String rest = head.substring("for".length()).trim();
                int inAt = topLevelKeywordIndex(rest, "in");
                if (inAt <= 0) {
                    throw new MiniError(no, "SyntaxError",
                            "صيغة for غير صحيحة، مثال: for i in range(5):");
                }
                String targetText = rest.substring(0, inAt).trim();
                String iterText = rest.substring(inAt + 2).trim();
                if (iterText.isEmpty()) {
                    throw new MiniError(no, "SyntaxError", "ينقص ما تدور عليه حلقة for");
                }
                Target target = parseTargetText(targetText, no);
                Expr iterable = parseExpr(iterText, no);
                List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
                List<Stmt> elseBody = parseLoopElse(indent);
                return new ForStmt(target, iterable, body, elseBody, no);
            }
            if ("def".equals(first)) return parseDef(text, no, indent);
            if ("class".equals(first)) return parseClass(text, no, indent);
            if ("try".equals(first)) return parseTry(text, no, indent);
            if ("with".equals(first)) return parseWith(text, no, indent);
            if ("import".equals(first)) return parseImport(text, no);
            if ("from".equals(first)) return parseFromImport(text, no);
            if ("return".equals(first)) {
                String rest = text.substring("return".length()).trim();
                return new ReturnStmt(rest.isEmpty() ? null : parseTupleExpr(rest, no), no);
            }
            if ("raise".equals(first)) {
                String rest = text.substring("raise".length()).trim();
                if (rest.isEmpty()) return new RaiseStmt(null, no);
                int fromAt = topLevelKeywordIndex(rest, "from");
                if (fromAt > 0) rest = rest.substring(0, fromAt).trim();
                return new RaiseStmt(parseExpr(rest, no), no);
            }
            if ("assert".equals(first)) {
                String rest = text.substring("assert".length()).trim();
                List<String> parts = splitTopLevel(rest, ',');
                Expr condition = parseExpr(parts.get(0).trim(), no);
                Expr message = parts.size() > 1
                        ? parseExpr(joinFrom(parts, 1), no) : null;
                return new AssertStmt(condition, message, no);
            }
            if ("del".equals(first)) {
                String rest = text.substring("del".length()).trim();
                List<Target> targets = new ArrayList<Target>();
                for (String part : splitTopLevel(rest, ',')) {
                    if (!part.trim().isEmpty()) targets.add(parseTargetText(part.trim(), no));
                }
                if (targets.isEmpty()) {
                    throw new MiniError(no, "SyntaxError", "del تحتاج هدفًا");
                }
                return new DelStmt(targets, no);
            }
            if ("global".equals(first) || "nonlocal".equals(first)) {
                String rest = text.substring(first.length()).trim();
                List<String> names = new ArrayList<String>();
                for (String part : splitTopLevel(rest, ',')) {
                    String name = part.trim();
                    if (!isName(name) || isKeyword(name)) {
                        throw new MiniError(no, "SyntaxError",
                                "اسم غير صالح بعد " + first + ": «" + name + "»");
                    }
                    names.add(name);
                }
                return new ScopeStmt(first, names, no);
            }
            if ("break".equals(text) || "continue".equals(text) || "pass".equals(text)) {
                return new FlowStmt(text, no);
            }
            if (isUnsupportedKeyword(first)) {
                throw new MiniError(no, "SyntaxError",
                        "«" + first + "» غير مدعومة في هذا المفسر الجزئي");
            }
            if (text.startsWith("@")) {
                List<Expr> decorators = new ArrayList<Expr>();
                decorators.add(parseExpr(text.substring(1).trim(), no));
                while (idx < lines.size() && lines.get(idx).indent == indent
                        && lines.get(idx).text.startsWith("@")) {
                    Line decoratorLine = lines.get(idx);
                    idx++;
                    decorators.add(parseExpr(
                            decoratorLine.text.substring(1).trim(), decoratorLine.no));
                    if (decorators.size() > 20) {
                        throw new MiniError(no, "SyntaxError", "مزخرفات كثيرة جدًا");
                    }
                }
                if (idx >= lines.size() || lines.get(idx).indent != indent
                        || !("def".equals(firstWord(lines.get(idx).text))
                                || "class".equals(firstWord(lines.get(idx).text)))) {
                    throw new MiniError(no, "SyntaxError",
                            "المزخرف يجب أن يسبق def أو class مباشرة");
                }
                Line innerLine = lines.get(idx);
                idx++;
                Stmt inner = parseStatementText(innerLine.text, innerLine.no, indent);
                String innerName = inner instanceof DefStmt
                        ? ((DefStmt) inner).def.name : ((ClassStmt) inner).name;
                return new DecoratedStmt(decorators, inner, innerName, no);
            }

            List<String> parts = splitTopLevel(text, ';');
            if (parts.size() > 1) {
                List<Stmt> stmts = new ArrayList<Stmt>();
                for (String p : parts) {
                    if (!p.trim().isEmpty()) stmts.add(parseStatementText(p.trim(), no, indent));
                }
                return new BlockStmt(stmts, no);
            }

            // Annotated assignment: name: type [= value]
            if (isName(first)) {
                String afterName = text.substring(first.length()).trim();
                if (afterName.startsWith(":") && !afterName.startsWith("::")) {
                    String rest = afterName.substring(1);
                    int eq = assignmentIndex(rest);
                    if (eq < 0) {
                        return new FlowStmt("pass", no);
                    }
                    String rhs = rest.substring(eq + 1).trim();
                    if (rhs.isEmpty()) {
                        throw new MiniError(no, "SyntaxError", "ينقص التعبير بعد علامة الإسناد");
                    }
                    List<Target> targets = new ArrayList<Target>();
                    targets.add(new NameTarget(first));
                    return new AssignStmt(targets, null, parseTupleExpr(rhs, no), no);
                }
            }

            int augAt = augmentedAssignIndex(text);
            if (augAt > 0) {
                String lhs = text.substring(0, augAt).trim();
                int eqAt = text.indexOf('=', augAt);
                String op = text.substring(augAt, eqAt);
                String rhs = text.substring(eqAt + 1).trim();
                if (rhs.isEmpty()) {
                    throw new MiniError(no, "SyntaxError", "ينقص التعبير بعد علامة الإسناد");
                }
                List<Target> targets = new ArrayList<Target>();
                targets.add(parseTargetText(lhs, no));
                return new AssignStmt(targets, op, parseTupleExpr(rhs, no), no);
            }

            List<Integer> equals = assignmentIndices(text);
            if (!equals.isEmpty()) {
                // Multiple assignment only if every intermediate segment is a target.
                List<Target> targets = new ArrayList<Target>();
                boolean ok = true;
                int start = 0;
                for (int eq : equals) {
                    String segment = text.substring(start, eq).trim();
                    try {
                        targets.add(parseTargetText(segment, no));
                    } catch (MiniError e) {
                        ok = false;
                        break;
                    }
                    start = eq + 1;
                }
                if (ok) {
                    String rhs = text.substring(equals.get(equals.size() - 1) + 1).trim();
                    if (rhs.isEmpty()) {
                        throw new MiniError(no, "SyntaxError",
                                "ينقص التعبير بعد علامة الإسناد");
                    }
                    return new AssignStmt(targets, null, parseTupleExpr(rhs, no), no);
                }
                if (equals.size() == 1) {
                    throw new MiniError(no, "SyntaxError",
                            "هدف الإسناد غير صالح: «"
                                    + text.substring(0, equals.get(0)).trim() + "»");
                }
                // e.g. f = lambda x=1: x — later '=' signs belong to the RHS.
                // Try the longest target list whose RHS still parses.
                MiniError lastError = null;
                for (int k = equals.size() - 1; k >= 1; k--) {
                    try {
                        List<Target> some = new ArrayList<Target>();
                        int segStart = 0;
                        for (int j = 0; j < k; j++) {
                            some.add(parseTargetText(
                                    text.substring(segStart, equals.get(j)).trim(), no));
                            segStart = equals.get(j) + 1;
                        }
                        String rhs = text.substring(equals.get(k - 1) + 1).trim();
                        if (rhs.isEmpty()) continue;
                        return new AssignStmt(some, null, parseTupleExpr(rhs, no), no);
                    } catch (MiniError e) {
                        lastError = e;
                    }
                }
                throw lastError;
            }

            return new ExprStmt(parseTupleExpr(text, no), no);
        }

        private String joinFrom(List<String> parts, int from) {
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < parts.size(); i++) {
                if (i > from) sb.append(',');
                sb.append(parts.get(i));
            }
            return sb.toString().trim();
        }

        private List<Stmt> parseLoopElse(int indent) {
            if (nextIsKeywordAt(indent, "else")) {
                Line elseLine = lines.get(idx);
                idx++;
                String[] h = splitHeader(elseLine.text, elseLine.no);
                if (!h[0].trim().equals("else")) {
                    throw new MiniError(elseLine.no, "SyntaxError",
                            "صيغة else غير صحيحة، تُكتب: else:");
                }
                return parseBody(elseLine, h[1]);
            }
            return null;
        }

        private Stmt parseIf(String text, int no, int indent) {
            List<Expr> conditions = new ArrayList<Expr>();
            List<List<Stmt>> bodies = new ArrayList<List<Stmt>>();
            String[] h = splitHeader(text, no);
            String condText = h[0].substring("if".length()).trim();
            if (condText.isEmpty()) throw new MiniError(no, "SyntaxError", "ينقص شرط if");
            conditions.add(parseExpr(condText, no));
            bodies.add(parseBody(new Line(indent, text, no), h[1]));

            while (idx < lines.size() && lines.get(idx).indent == indent) {
                Line next = lines.get(idx);
                String w = firstWord(next.text);
                if ("elif".equals(w)) {
                    idx++;
                    String[] eh = splitHeader(next.text, next.no);
                    String ec = eh[0].substring("elif".length()).trim();
                    if (ec.isEmpty()) throw new MiniError(next.no, "SyntaxError", "ينقص شرط elif");
                    conditions.add(parseExpr(ec, next.no));
                    bodies.add(parseBody(next, eh[1]));
                } else if ("else".equals(w)) {
                    idx++;
                    String[] eh = splitHeader(next.text, next.no);
                    if (!eh[0].trim().equals("else")) {
                        throw new MiniError(next.no, "SyntaxError",
                                "صيغة else غير صحيحة، تُكتب: else:");
                    }
                    conditions.add(null);
                    bodies.add(parseBody(next, eh[1]));
                    break;
                } else {
                    break;
                }
            }
            return new IfStmt(conditions, bodies, no);
        }

        private Stmt parseTry(String text, int no, int indent) {
            String[] h = splitHeader(text, no);
            if (!h[0].trim().equals("try")) {
                throw new MiniError(no, "SyntaxError", "صيغة try غير صحيحة، تُكتب: try:");
            }
            List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
            List<TryStmt.Handler> handlers = new ArrayList<TryStmt.Handler>();
            List<Stmt> elseBody = null;
            List<Stmt> finallyBody = null;
            while (idx < lines.size() && lines.get(idx).indent == indent) {
                Line next = lines.get(idx);
                String w = firstWord(next.text);
                if ("except".equals(w)) {
                    if (elseBody != null || finallyBody != null) {
                        throw new MiniError(next.no, "SyntaxError",
                                "except بعد else/finally غير صالحة");
                    }
                    idx++;
                    String[] eh = splitHeader(next.text, next.no);
                    String head = eh[0].trim().substring("except".length()).trim();
                    Expr typeExpr = null;
                    String asName = null;
                    if (!head.isEmpty()) {
                        int asAt = topLevelKeywordIndex(head, "as");
                        if (asAt > 0) {
                            asName = head.substring(asAt + 2).trim();
                            head = head.substring(0, asAt).trim();
                            if (!isName(asName) || isKeyword(asName)) {
                                throw new MiniError(next.no, "SyntaxError",
                                        "اسم غير صالح بعد as: «" + asName + "»");
                            }
                        }
                        typeExpr = parseExpr(head, next.no);
                    }
                    List<Stmt> handlerBody = parseBody(next, eh[1]);
                    handlers.add(new TryStmt.Handler(typeExpr, asName, handlerBody));
                } else if ("else".equals(w)) {
                    if (handlers.isEmpty()) {
                        throw new MiniError(next.no, "SyntaxError",
                                "else في try تحتاج except قبلها");
                    }
                    idx++;
                    String[] eh = splitHeader(next.text, next.no);
                    if (!eh[0].trim().equals("else")) {
                        throw new MiniError(next.no, "SyntaxError", "صيغة else غير صحيحة");
                    }
                    elseBody = parseBody(next, eh[1]);
                } else if ("finally".equals(w)) {
                    idx++;
                    String[] eh = splitHeader(next.text, next.no);
                    if (!eh[0].trim().equals("finally")) {
                        throw new MiniError(next.no, "SyntaxError", "صيغة finally غير صحيحة");
                    }
                    finallyBody = parseBody(next, eh[1]);
                    break;
                } else {
                    break;
                }
            }
            if (handlers.isEmpty() && finallyBody == null) {
                throw new MiniError(no, "SyntaxError",
                        "try تحتاج except أو finally بعدها");
            }
            return new TryStmt(body, handlers, elseBody, finallyBody, no);
        }

        private Stmt parseWith(String text, int no, int indent) {
            String[] h = splitHeader(text, no);
            String head = h[0].trim().substring("with".length()).trim();
            if (head.isEmpty()) {
                throw new MiniError(no, "SyntaxError", "with تحتاج مدير سياق");
            }
            List<Expr> managers = new ArrayList<Expr>();
            List<Target> targets = new ArrayList<Target>();
            for (String part : splitTopLevel(head, ',')) {
                String item = part.trim();
                if (item.isEmpty()) continue;
                int asAt = topLevelKeywordIndex(item, "as");
                if (asAt > 0) {
                    managers.add(parseExpr(item.substring(0, asAt).trim(), no));
                    targets.add(parseTargetText(item.substring(asAt + 2).trim(), no));
                } else {
                    managers.add(parseExpr(item, no));
                    targets.add(null);
                }
            }
            List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
            return new WithStmt(managers, targets, body, no);
        }

        private Stmt parseImport(String text, int no) {
            String rest = text.substring("import".length()).trim();
            if (rest.isEmpty()) throw new MiniError(no, "SyntaxError", "import تحتاج اسم وحدة");
            List<String[]> imports = new ArrayList<String[]>();
            for (String part : splitTopLevel(rest, ',')) {
                String item = part.trim();
                int asAt = topLevelKeywordIndex(item, "as");
                String module = asAt > 0 ? item.substring(0, asAt).trim() : item;
                String alias = asAt > 0 ? item.substring(asAt + 2).trim()
                        : module.contains(".")
                                ? module.substring(0, module.indexOf('.')) : module;
                boolean moduleOk = true;
                for (String segment : module.split("\\.")) {
                    if (!isName(segment)) moduleOk = false;
                }
                if (!moduleOk || !isName(alias) || isKeyword(alias)) {
                    throw new MiniError(no, "SyntaxError",
                            "صيغة import غير صحيحة: «" + item + "»");
                }
                imports.add(new String[]{module, alias});
            }
            return new ImportStmt(imports, no);
        }

        private Stmt parseFromImport(String text, int no) {
            String rest = text.substring("from".length()).trim();
            int importAt = topLevelKeywordIndex(rest, "import");
            if (importAt <= 0) {
                throw new MiniError(no, "SyntaxError",
                        "صيغة from غير صحيحة، مثال: from math import sqrt");
            }
            String module = rest.substring(0, importAt).trim();
            String namesText = rest.substring(importAt + "import".length()).trim();
            if (namesText.startsWith("(") && namesText.endsWith(")")) {
                namesText = namesText.substring(1, namesText.length() - 1);
            }
            boolean moduleOk = true;
            for (String segment : module.split("\\.")) {
                if (!isName(segment)) moduleOk = false;
            }
            if (!moduleOk) {
                throw new MiniError(no, "SyntaxError", "اسم وحدة غير صالح: «" + module + "»");
            }
            List<String[]> names = new ArrayList<String[]>();
            for (String part : splitTopLevel(namesText, ',')) {
                String item = part.trim();
                if (item.isEmpty()) continue;
                if ("*".equals(item)) {
                    names.add(new String[]{"*", "*"});
                    continue;
                }
                int asAt = topLevelKeywordIndex(item, "as");
                String name = asAt > 0 ? item.substring(0, asAt).trim() : item;
                String alias = asAt > 0 ? item.substring(asAt + 2).trim() : name;
                if (!isName(name) || !isName(alias) || isKeyword(alias)) {
                    throw new MiniError(no, "SyntaxError",
                            "صيغة from import غير صحيحة: «" + item + "»");
                }
                names.add(new String[]{name, alias});
            }
            if (names.isEmpty()) {
                throw new MiniError(no, "SyntaxError", "from import تحتاج اسمًا");
            }
            return new FromImportStmt(module, names, no);
        }

        private Stmt parseClass(String text, int no, int indent) {
            String[] h = splitHeader(text, no);
            String head = h[0].trim().substring("class".length()).trim();
            int open = head.indexOf('(');
            String name;
            Expr baseExpr = null;
            if (open >= 0) {
                name = head.substring(0, open).trim();
                int close = matchingParen(head, open);
                if (close < 0) {
                    throw new MiniError(no, "SyntaxError", "ينقص قوس إغلاق في تعريف الفئة");
                }
                String baseText = head.substring(open + 1, close).trim();
                if (!baseText.isEmpty()) {
                    if (splitTopLevel(baseText, ',').size() > 1) {
                        throw new MiniError(no, "SyntaxError",
                                "الوراثة المتعددة غير مدعومة في هذا المفسر الجزئي");
                    }
                    baseExpr = parseExpr(baseText, no);
                }
            } else {
                name = head;
            }
            if (!isName(name) || isKeyword(name)) {
                throw new MiniError(no, "SyntaxError", "اسم الفئة «" + name + "» غير صالح");
            }
            List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
            return new ClassStmt(name, baseExpr, body, no);
        }

        private Stmt parseDef(String text, int no, int indent) {
            String[] h = splitHeader(text, no);
            String head = h[0].trim();
            int open = head.indexOf('(');
            if (open < 0) {
                throw new MiniError(no, "SyntaxError",
                        "صيغة def غير صحيحة، مثال: def add(a, b):");
            }
            int close = matchingParen(head, open);
            if (close < 0) {
                throw new MiniError(no, "SyntaxError", "ينقص قوس إغلاق في تعريف الدالة");
            }
            String name = head.substring("def".length(), open).trim();
            if (!isName(name) || isKeyword(name)) {
                throw new MiniError(no, "SyntaxError", "اسم الدالة «" + name + "» غير صالح");
            }
            String paramsText = head.substring(open + 1, close);
            FunctionDef def = parseParams(name, paramsText, no, null);
            List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
            FunctionDef withBody = new FunctionDef(def.name, def.params, def.defaults,
                    def.kwOnly, def.varArg, def.kwArg, body, null, no);
            return new DefStmt(withBody, no);
        }

        private int matchingParen(String s, int open) {
            char quote = 0;
            int depth = 0;
            for (int i = open; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
            return -1;
        }

        private String[] splitHeader(String text, int no) {
            int colon = topLevelIndexOf(text, ':');
            if (colon < 0) {
                throw new MiniError(no, "SyntaxError", "ينقص «:» في نهاية هذا السطر");
            }
            return new String[]{text.substring(0, colon), text.substring(colon + 1)};
        }

        private static String firstWord(String text) {
            int i = 0;
            while (i < text.length()
                    && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i++;
            return text.substring(0, i);
        }

        private static boolean isUnsupportedKeyword(String w) {
            String[] kw = {"yield", "async", "await"};
            for (String k : kw) if (k.equals(w)) return true;
            return false;
        }

        private static int assignmentIndex(String s) {
            List<Integer> all = assignmentIndices(s);
            return all.isEmpty() ? -1 : all.get(0);
        }

        private static List<Integer> assignmentIndices(String s) {
            List<Integer> result = new ArrayList<Integer>();
            char quote = 0;
            int depth = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') depth--;
                else if (c == '=' && depth == 0) {
                    char prev = i > 0 ? s.charAt(i - 1) : 0;
                    char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
                    if (next == '=' || prev == '=' || prev == '!' || prev == '<' || prev == '>'
                            || prev == '+' || prev == '-' || prev == '*' || prev == '/'
                            || prev == '%' || prev == '&' || prev == '|' || prev == '^'
                            || prev == ':') {
                        continue;
                    }
                    result.add(i);
                }
            }
            return result;
        }

        private static int augmentedAssignIndex(String s) {
            String[] ops = {"**=", "//=", "<<=", ">>=", "+=", "-=", "*=", "/=", "%=",
                    "&=", "|=", "^="};
            char quote = 0;
            int depth = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') depth--;
                else if (depth == 0) {
                    for (String op : ops) {
                        if (s.startsWith(op, i)) return i;
                    }
                }
            }
            return -1;
        }

        private Expr parseExpr(String text, int no) {
            ExprParser ep = new ExprParser(tokenize(text, no), no);
            Expr e = ep.parseExpression();
            ep.expectEnd();
            return e;
        }

        private Expr parseTupleExpr(String text, int no) {
            ExprParser ep = new ExprParser(tokenize(text, no), no);
            Expr e = ep.parseTupleOrExpression();
            ep.expectEnd();
            return e;
        }

        private Target parseTargetText(String text, int no) {
            ExprParser ep = new ExprParser(tokenize(text, no), no);
            Target target = ep.parseTarget();
            ep.expectEnd();
            return target;
        }
    }

    // ---------------------------------------------------- expression parser

    private static final class Tok {
        final String kind; // NUM, STR, FSTR, NAME, OP, EOF
        final String text;
        final Object value;
        Tok(String kind, String text, Object value) {
            this.kind = kind; this.text = text; this.value = value;
        }
    }

    private static List<Tok> tokenize(String s, int line) {
        List<Tok> toks = new ArrayList<Tok>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }

            // string with optional f/r prefix
            int prefixLen = 0;
            boolean isFString = false;
            boolean isRaw = false;
            boolean isBytes = false;
            if ((c == 'f' || c == 'F' || c == 'r' || c == 'R'
                    || c == 'b' || c == 'B')
                    && i + 1 < s.length()
                    && (s.charAt(i + 1) == '\'' || s.charAt(i + 1) == '"'
                            || ((s.charAt(i + 1) == 'f' || s.charAt(i + 1) == 'F'
                                    || s.charAt(i + 1) == 'r' || s.charAt(i + 1) == 'R'
                                    || s.charAt(i + 1) == 'b' || s.charAt(i + 1) == 'B')
                                    && i + 2 < s.length()
                                    && (s.charAt(i + 2) == '\'' || s.charAt(i + 2) == '"')))) {
                prefixLen = (s.charAt(i + 1) == '\'' || s.charAt(i + 1) == '"') ? 1 : 2;
                String prefix = s.substring(i, i + prefixLen).toLowerCase();
                isFString = prefix.contains("f");
                isRaw = prefix.contains("r");
                isBytes = prefix.contains("b");
                if (isFString && isBytes) {
                    throw new MiniError(line, "SyntaxError",
                            "لا يمكن الجمع بين بادئة f و b");
                }
            }
            if (prefixLen > 0 || c == '\'' || c == '"') {
                char q = s.charAt(i + prefixLen);
                int j = i + prefixLen + 1;
                StringBuilder raw = new StringBuilder();
                boolean closed = false;
                while (j < s.length()) {
                    char d = s.charAt(j);
                    if (d == '\\' && j + 1 < s.length() && !isRaw) {
                        raw.append(d).append(s.charAt(j + 1));
                        j += 2;
                    } else if (d == q) {
                        closed = true;
                        j++;
                        break;
                    } else {
                        raw.append(d);
                        j++;
                    }
                }
                if (!closed) {
                    throw new MiniError(line, "SyntaxError",
                            "نص غير مغلق، ينقص علامة التنصيص");
                }
                if (isFString) {
                    toks.add(new Tok("FSTR", raw.toString(), isRaw ? "raw" : ""));
                } else if (isBytes) {
                    String value = isRaw ? raw.toString() : unescape(raw.toString());
                    checkStringLength(value, line);
                    byte[] data = new byte[value.length()];
                    for (int k = 0; k < value.length(); k++) {
                        char ch = value.charAt(k);
                        if (ch > 255) {
                            throw new MiniError(line, "SyntaxError",
                                    "حرفيات bytes لا تقبل إلا أحرف ASCII");
                        }
                        data[k] = (byte) ch;
                    }
                    toks.add(new Tok("BYTES", value, new PyBytes(data)));
                } else {
                    String value = isRaw ? raw.toString() : unescape(raw.toString());
                    checkStringLength(value, line);
                    toks.add(new Tok("STR", value, value));
                }
                i = j;
                continue;
            }

            // number
            if (Character.isDigit(c) || (c == '.' && i + 1 < s.length()
                    && Character.isDigit(s.charAt(i + 1)))) {
                if (c == '0' && i + 1 < s.length()
                        && "xXbBoO".indexOf(s.charAt(i + 1)) >= 0) {
                    char kind = Character.toLowerCase(s.charAt(i + 1));
                    int base = kind == 'x' ? 16 : kind == 'b' ? 2 : 8;
                    int j = i + 2;
                    while (j < s.length()
                            && (Character.digit(s.charAt(j), base) >= 0
                                    || s.charAt(j) == '_')) j++;
                    String digits = s.substring(i + 2, j).replace("_", "");
                    if (digits.isEmpty()) {
                        throw new MiniError(line, "SyntaxError", "عدد غير صالح");
                    }
                    try {
                        toks.add(new Tok("NUM", digits, Long.parseLong(digits, base)));
                    } catch (NumberFormatException e) {
                        throw new MiniError(line, "SyntaxError",
                                "العدد كبير جدًا على هذا المفسر الجزئي");
                    }
                    i = j;
                    continue;
                }
                int j = i;
                boolean dot = false;
                while (j < s.length()) {
                    char d = s.charAt(j);
                    if (Character.isDigit(d) || d == '_') { j++; }
                    else if (d == '.' && !dot
                            && !(j + 1 < s.length() && s.charAt(j + 1) == '.')) {
                        dot = true; j++;
                    } else if ((d == 'e' || d == 'E') && j + 1 < s.length()
                            && (Character.isDigit(s.charAt(j + 1))
                            || s.charAt(j + 1) == '+' || s.charAt(j + 1) == '-')) {
                        dot = true;
                        j += 2;
                        while (j < s.length()
                                && (Character.isDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
                        break;
                    } else break;
                }
                String num = s.substring(i, j).replace("_", "");
                try {
                    if (dot) {
                        toks.add(new Tok("NUM", num, Double.parseDouble(num)));
                    } else {
                        try {
                            toks.add(new Tok("NUM", num, Long.parseLong(num)));
                        } catch (NumberFormatException big) {
                            toks.add(new Tok("NUM", num, Double.parseDouble(num)));
                        }
                    }
                } catch (NumberFormatException e) {
                    throw new MiniError(line, "SyntaxError", "عدد غير صالح: " + num);
                }
                i = j;
                continue;
            }

            // name
            if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < s.length()
                        && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
                String name = s.substring(i, j);
                toks.add(new Tok("NAME", name, name));
                i = j;
                continue;
            }

            if (s.startsWith("...", i)) {
                toks.add(new Tok("OP", "...", "..."));
                i += 3;
                continue;
            }
            String[] multi = {"**", "//", "==", "!=", "<=", ">=", "<<", ">>", "->", ":="};
            boolean matched = false;
            for (String op : multi) {
                if (s.startsWith(op, i)) {
                    if (":=".equals(op)) {
                        throw new MiniError(line, "SyntaxError",
                                "عامل Walrus (:=) غير مدعوم في هذا المفسر الجزئي");
                    }
                    toks.add(new Tok("OP", op, op));
                    i += op.length();
                    matched = true;
                    break;
                }
            }
            if (matched) continue;
            if ("+-*/%<>=(),:[]{}.;&|^~".indexOf(c) >= 0) {
                toks.add(new Tok("OP", String.valueOf(c), String.valueOf(c)));
                i++;
                continue;
            }
            throw new MiniError(line, "SyntaxError", "رمز غير متوقع: «" + c + "»");
        }
        toks.add(new Tok("EOF", "", null));
        return toks;
    }

    private static String unescape(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char n = raw.charAt(++i);
                switch (n) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case '\\': sb.append('\\'); break;
                    case '\'': sb.append('\''); break;
                    case '"': sb.append('"'); break;
                    case '0': sb.append('\0'); break;
                    case 'a': sb.append('\u0007'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'v': sb.append('\u000b'); break;
                    case 'u':
                        if (i + 4 < raw.length()) {
                            try {
                                sb.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException e) {
                                sb.append("\\u");
                            }
                        } else {
                            sb.append("\\u");
                        }
                        break;
                    default:
                        sb.append('\\').append(n);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Parses a parameter list (def or lambda) from its source text. */
    private static FunctionDef parseParams(String name, String paramsText, int line,
                                           Expr lambdaBody) {
        ExprParser ep = new ExprParser(tokenize(paramsText, line), line);
        return ep.parseParameterList(name, lambdaBody);
    }

    private static final class ExprParser {
        final List<Tok> toks;
        final int line;
        int pos = 0;
        int depth = 0;
        ExprParser(List<Tok> toks, int line) { this.toks = toks; this.line = line; }

        Tok peek() { return toks.get(pos); }
        Tok peekAt(int offset) {
            return toks.get(Math.min(pos + offset, toks.size() - 1));
        }
        Tok next() { return toks.get(pos++); }
        boolean isOp(String op) { return "OP".equals(peek().kind) && op.equals(peek().text); }
        boolean isName(String n) { return "NAME".equals(peek().kind) && n.equals(peek().text); }
        boolean eatOp(String op) {
            if (isOp(op)) { pos++; return true; }
            return false;
        }
        void expectOp(String op, String message) {
            if (!eatOp(op)) throw new MiniError(line, "SyntaxError", message);
        }

        void expectEnd() {
            if (!"EOF".equals(peek().kind)) {
                throw new MiniError(line, "SyntaxError",
                        "جزء زائد غير مفهوم في نهاية التعبير: «" + peek().text + "»");
            }
        }

        private void enterDepth() {
            if (++depth > 200) {
                throw new MiniError(line, "SyntaxError", "التعبير متداخل بعمق زائد");
            }
        }
        private void exitDepth() { depth--; }

        Expr parseTupleOrExpression() {
            Expr first = parseStarredOrExpression();
            if (!isOp(",")) return first;
            List<DisplayElement> elements = new ArrayList<DisplayElement>();
            elements.add(toDisplayElement(first));
            while (eatOp(",")) {
                if ("EOF".equals(peek().kind)) break;
                elements.add(toDisplayElement(parseStarredOrExpression()));
            }
            return new ListDisplay(elements, true, line);
        }

        private DisplayElement toDisplayElement(Expr expr) {
            if (expr instanceof StarredExpr) {
                return new DisplayElement(((StarredExpr) expr).inner, true);
            }
            return new DisplayElement(expr, false);
        }

        Expr parseStarredOrExpression() {
            if (eatOp("*")) return new StarredExpr(parseExpression(), line);
            return parseExpression();
        }

        Expr parseExpression() {
            enterDepth();
            try {
                if (isName("lambda")) return parseLambda();
                Expr value = parseOr();
                if (isName("if")) {
                    next();
                    Expr condition = parseOr();
                    if (!isName("else")) {
                        throw new MiniError(line, "SyntaxError",
                                "التعبير الشرطي يحتاج else");
                    }
                    next();
                    Expr alternative = parseExpression();
                    return new Ternary(value, condition, alternative, line);
                }
                return value;
            } finally {
                exitDepth();
            }
        }

        private Expr parseLambda() {
            next(); // lambda
            // Collect parameter tokens up to the top-level ':'
            int start = pos;
            int bracket = 0;
            while (!"EOF".equals(peek().kind)) {
                if (bracket == 0 && isOp(":")) break;
                if (isOp("(") || isOp("[") || isOp("{")) bracket++;
                else if (isOp(")") || isOp("]") || isOp("}")) bracket--;
                pos++;
            }
            if (!isOp(":")) {
                throw new MiniError(line, "SyntaxError", "lambda تحتاج «:» بعد وسائطها");
            }
            List<Tok> paramToks = new ArrayList<Tok>(toks.subList(start, pos));
            paramToks.add(new Tok("EOF", "", null));
            pos++; // ':'
            Expr body = parseExpression();
            ExprParser paramParser = new ExprParser(paramToks, line);
            FunctionDef def = paramParser.parseParameterList("<lambda>", body);
            return new Lambda(def, line);
        }

        FunctionDef parseParameterList(String name, Expr lambdaBody) {
            List<String> params = new ArrayList<String>();
            List<Expr> defaults = new ArrayList<Expr>();
            List<Boolean> kwOnly = new ArrayList<Boolean>();
            String varArg = null;
            String kwArg = null;
            boolean seenDefault = false;
            boolean afterVarArg = false;
            while (!"EOF".equals(peek().kind) && !isOp(")")) {
                if (eatOp("/")) {
                    if (!eatOp(",")) break;
                    continue;
                }
                if (eatOp("*")) {
                    if (eatOp("*")) {
                        // handled below as **name; unreachable because ** is one token
                    }
                    if ("NAME".equals(peek().kind) && !isKeyword(peek().text)) {
                        if (varArg != null) {
                            throw new MiniError(line, "SyntaxError", "*args مكررة");
                        }
                        varArg = next().text;
                    }
                    afterVarArg = true;
                } else if (eatOp("**")) {
                    if (!"NAME".equals(peek().kind) || isKeyword(peek().text)) {
                        throw new MiniError(line, "SyntaxError", "** تحتاج اسمًا");
                    }
                    kwArg = next().text;
                } else {
                    if (kwArg != null) {
                        throw new MiniError(line, "SyntaxError",
                                "لا وسائط بعد **kwargs");
                    }
                    if (!"NAME".equals(peek().kind) || isKeyword(peek().text)) {
                        throw new MiniError(line, "SyntaxError",
                                "اسم وسيط غير صالح: «" + peek().text + "»");
                    }
                    String param = next().text;
                    if (params.contains(param) || param.equals(varArg)
                            || param.equals(kwArg)) {
                        throw new MiniError(line, "SyntaxError",
                                "الوسيط «" + param + "» مكرر في تعريف الدالة");
                    }
                    if (eatOp(":")) {
                        // annotation: skip an expression without consuming ',' or '='
                        parseOr();
                    }
                    Expr defaultExpr = null;
                    if (eatOp("=")) {
                        defaultExpr = parseExpression();
                        if (!afterVarArg) seenDefault = true;
                    } else if (seenDefault && !afterVarArg) {
                        throw new MiniError(line, "SyntaxError",
                                "الوسيط بلا قيمة افتراضية لا يأتي بعد وسيط له قيمة افتراضية");
                    }
                    params.add(param);
                    defaults.add(defaultExpr);
                    kwOnly.add(afterVarArg);
                }
                if (!eatOp(",")) break;
            }
            expectEndOrParen();
            return new FunctionDef(name, params, defaults, kwOnly, varArg, kwArg,
                    null, lambdaBody, line);
        }

        private void expectEndOrParen() {
            if (!"EOF".equals(peek().kind) && !isOp(")")) {
                throw new MiniError(line, "SyntaxError",
                        "جزء زائد غير مفهوم في وسائط الدالة: «" + peek().text + "»");
            }
        }

        Expr parseOr() {
            Expr left = parseAnd();
            while (isName("or")) {
                next();
                left = new Binary("or", left, parseAnd(), line);
            }
            return left;
        }

        Expr parseAnd() {
            Expr left = parseNot();
            while (isName("and")) {
                next();
                left = new Binary("and", left, parseNot(), line);
            }
            return left;
        }

        Expr parseNot() {
            if (isName("not")
                    && !("NAME".equals(peekAt(1).kind) && "in".equals(peekAt(1).text))) {
                next();
                enterDepth();
                try {
                    return new Unary("not", parseNot(), line);
                } finally {
                    exitDepth();
                }
            }
            return parseComparison();
        }

        Expr parseComparison() {
            Expr left = parseBitOr();
            List<Expr> operands = null;
            List<String> ops = null;
            while (true) {
                String op = null;
                if ("OP".equals(peek().kind) && isComparison(peek().text)) {
                    op = next().text;
                } else if (isName("in")) {
                    next();
                    op = "in";
                } else if (isName("is")) {
                    next();
                    if (isName("not")) {
                        next();
                        op = "is not";
                    } else {
                        op = "is";
                    }
                } else if (isName("not")
                        && "NAME".equals(peekAt(1).kind) && "in".equals(peekAt(1).text)) {
                    next();
                    next();
                    op = "not in";
                } else {
                    break;
                }
                Expr right = parseBitOr();
                if (operands == null) {
                    operands = new ArrayList<Expr>();
                    ops = new ArrayList<String>();
                    operands.add(left);
                }
                ops.add(op);
                operands.add(right);
            }
            if (operands == null) return left;
            if (ops.size() == 1) return new Binary(ops.get(0), left, operands.get(1), line);
            return new ChainedComparison(operands, ops, line);
        }

        private boolean isComparison(String op) {
            return "==".equals(op) || "!=".equals(op) || "<".equals(op)
                    || "<=".equals(op) || ">".equals(op) || ">=".equals(op);
        }

        Expr parseBitOr() {
            Expr left = parseBitXor();
            while (isOp("|")) {
                next();
                left = new Binary("|", left, parseBitXor(), line);
            }
            return left;
        }

        Expr parseBitXor() {
            Expr left = parseBitAnd();
            while (isOp("^")) {
                next();
                left = new Binary("^", left, parseBitAnd(), line);
            }
            return left;
        }

        Expr parseBitAnd() {
            Expr left = parseShift();
            while (isOp("&")) {
                next();
                left = new Binary("&", left, parseShift(), line);
            }
            return left;
        }

        Expr parseShift() {
            Expr left = parseAdditive();
            while (isOp("<<") || isOp(">>")) {
                String op = next().text;
                left = new Binary(op, left, parseAdditive(), line);
            }
            return left;
        }

        Expr parseAdditive() {
            Expr left = parseTerm();
            while (isOp("+") || isOp("-")) {
                String op = next().text;
                left = new Binary(op, left, parseTerm(), line);
            }
            return left;
        }

        Expr parseTerm() {
            Expr left = parseUnary();
            while (isOp("*") || isOp("/") || isOp("//") || isOp("%")) {
                String op = next().text;
                left = new Binary(op, left, parseUnary(), line);
            }
            return left;
        }

        Expr parseUnary() {
            if (isOp("-") || isOp("+") || isOp("~")) {
                String op = next().text;
                enterDepth();
                try {
                    return new Unary(op, parseUnary(), line);
                } finally {
                    exitDepth();
                }
            }
            return parsePower();
        }

        Expr parsePower() {
            Expr base = parsePostfix();
            if (isOp("**")) {
                next();
                enterDepth();
                try {
                    return new Binary("**", base, parseUnary(), line);
                } finally {
                    exitDepth();
                }
            }
            return base;
        }

        Expr parsePostfix() {
            Expr expr = parseAtom();
            while (true) {
                if (eatOp(".")) {
                    if (!"NAME".equals(peek().kind)) {
                        throw new MiniError(line, "SyntaxError",
                                "ينقص اسم الخاصية بعد النقطة");
                    }
                    String attr = next().text;
                    expr = new Attr(expr, attr, line);
                } else if (isOp("(")) {
                    next();
                    List<CallArg> args = parseCallArgs();
                    expectOp(")", "ينقص قوس إغلاق «)» بعد وسائط الدالة");
                    expr = new Call(expr, args, line);
                } else if (eatOp("[")) {
                    expr = parseSubscript(expr);
                    expectOp("]", "ينقص قوس إغلاق «]»");
                } else {
                    break;
                }
            }
            return expr;
        }

        private List<CallArg> parseCallArgs() {
            List<CallArg> args = new ArrayList<CallArg>();
            if (isOp(")")) return args;
            boolean seenKeyword = false;
            while (true) {
                if (eatOp("**")) {
                    seenKeyword = true;
                    args.add(new CallArg(parseExpression(), null, false, true));
                } else if (eatOp("*")) {
                    if (seenKeyword) {
                        throw new MiniError(line, "SyntaxError",
                                "وسيط موضعي بعد وسيط مسمى");
                    }
                    args.add(new CallArg(parseExpression(), null, true, false));
                } else if ("NAME".equals(peek().kind) && !isKeyword(peek().text)
                        && "OP".equals(peekAt(1).kind) && "=".equals(peekAt(1).text)) {
                    String keyword = next().text;
                    next(); // =
                    seenKeyword = true;
                    args.add(new CallArg(parseExpression(), keyword, false, false));
                } else {
                    if (seenKeyword) {
                        throw new MiniError(line, "SyntaxError",
                                "وسيط موضعي بعد وسيط مسمى");
                    }
                    Expr arg = parseExpression();
                    if (isName("for")) {
                        // generator expression as sole argument: sum(x for x in y)
                        List<CompClause> clauses = parseCompClauses();
                        arg = new Comprehension("gen", null, arg, clauses, line);
                    }
                    args.add(new CallArg(arg, null, false, false));
                }
                if (eatOp(",")) {
                    if (isOp(")")) break;
                    continue;
                }
                break;
            }
            return args;
        }

        private Expr parseSubscript(Expr obj) {
            Expr start = null;
            boolean isSlice = false;
            if (!isOp(":")) {
                start = parseTupleOrExpression();
            }
            if (eatOp(":")) {
                isSlice = true;
                Expr stop = null;
                Expr step = null;
                if (!isOp(":") && !isOp("]")) stop = parseExpression();
                if (eatOp(":")) {
                    if (!isOp("]")) step = parseExpression();
                }
                return new Slice(obj, start, stop, step, line);
            }
            if (start == null) {
                throw new MiniError(line, "SyntaxError", "فهرس فارغ");
            }
            return new Index(obj, start, line);
        }

        List<CompClause> parseCompClauses() {
            List<CompClause> clauses = new ArrayList<CompClause>();
            while (isName("for")) {
                next();
                Target target = parseTarget();
                if (!isName("in")) {
                    throw new MiniError(line, "SyntaxError",
                            "صيغة comprehension غير صحيحة، مثال: [x for x in items]");
                }
                next();
                Expr iterable = parseOr();
                List<Expr> conditions = new ArrayList<Expr>();
                while (isName("if")) {
                    next();
                    conditions.add(parseOr());
                }
                clauses.add(new CompClause(target, iterable, conditions));
            }
            return clauses;
        }

        Target parseTarget() {
            if (eatOp("*")) {
                Target inner = parseTarget();
                if (!(inner instanceof NameTarget)) {
                    throw new MiniError(line, "SyntaxError",
                            "هدف * يجب أن يكون اسم متغير");
                }
                List<Target> one = new ArrayList<Target>();
                one.add(inner);
                return new TupleTarget(one, 0);
            }
            if (eatOp("(") || eatOp("[")) {
                boolean bracket = toks.get(pos - 1).text.equals("[");
                String close = bracket ? "]" : ")";
                if (isOp(close)) {
                    next();
                    return new TupleTarget(new ArrayList<Target>(), -1);
                }
                List<Target> targets = new ArrayList<Target>();
                int starredIndex = -1;
                while (true) {
                    if (eatOp("*")) {
                        if (starredIndex >= 0) {
                            throw new MiniError(line, "SyntaxError",
                                    "أكثر من هدف * واحد في الفك");
                        }
                        starredIndex = targets.size();
                        targets.add(parseTarget());
                    } else {
                        targets.add(parseTarget());
                    }
                    if (eatOp(",")) {
                        if (isOp(close)) break;
                        continue;
                    }
                    break;
                }
                expectOp(close, "ينقص قوس إغلاق في هدف الإسناد");
                if (targets.size() == 1 && starredIndex < 0 && !bracket) {
                    return targets.get(0);
                }
                return new TupleTarget(targets, starredIndex);
            }
            // name / index / attribute target, or comma-separated names
            Target first = parseSingleTarget();
            if (!isOp(",")) return first;
            List<Target> targets = new ArrayList<Target>();
            targets.add(first);
            int starredIndex = -1;
            while (eatOp(",")) {
                if ("EOF".equals(peek().kind) || isName("in") || isOp(")") || isOp("]")) {
                    break;
                }
                if (eatOp("*")) {
                    if (starredIndex >= 0) {
                        throw new MiniError(line, "SyntaxError", "أكثر من هدف * واحد في الفك");
                    }
                    starredIndex = targets.size();
                    targets.add(parseSingleTarget());
                } else {
                    targets.add(parseSingleTarget());
                }
            }
            return new TupleTarget(targets, starredIndex);
        }

        private Target parseSingleTarget() {
            if (!"NAME".equals(peek().kind) || isKeyword(peek().text)) {
                throw new MiniError(line, "SyntaxError",
                        "هدف إسناد غير صالح: «" + peek().text + "»");
            }
            Expr expr = new Var(next().text, line);
            while (true) {
                if (eatOp(".")) {
                    if (!"NAME".equals(peek().kind)) {
                        throw new MiniError(line, "SyntaxError", "ينقص اسم الخاصية بعد النقطة");
                    }
                    expr = new Attr(expr, next().text, line);
                } else if (eatOp("[")) {
                    expr = parseSubscript(expr);
                    expectOp("]", "ينقص قوس إغلاق «]»");
                } else {
                    break;
                }
            }
            if (expr instanceof Var) return new NameTarget(((Var) expr).name);
            if (expr instanceof Attr) {
                return new AttrTarget(((Attr) expr).obj, ((Attr) expr).name);
            }
            if (expr instanceof Index) {
                return new IndexTarget(((Index) expr).obj, ((Index) expr).key);
            }
            if (expr instanceof Slice) {
                return new SliceTarget(((Slice) expr).obj, (Slice) expr);
            }
            throw new MiniError(line, "SyntaxError", "هدف إسناد غير صالح");
        }

        Expr parseAtom() {
            enterDepth();
            try {
                Tok t = next();
                if ("NUM".equals(t.kind)) {
                    return new Literal(t.value, line);
                }
                if ("STR".equals(t.kind)) {
                    StringBuilder sb = new StringBuilder((String) t.value);
                    while ("STR".equals(peek().kind)) {
                        sb.append((String) next().value);
                        checkStringLength(sb.toString(), line);
                    }
                    if ("BYTES".equals(peek().kind)) {
                        throw new MiniError(line, "SyntaxError",
                                "لا يمكن لصق نص مع bytes");
                    }
                    return new Literal(sb.toString(), line);
                }
                if ("BYTES".equals(t.kind)) {
                    byte[] data = ((PyBytes) t.value).data;
                    while ("BYTES".equals(peek().kind)) {
                        byte[] more = ((PyBytes) next().value).data;
                        byte[] joined = new byte[data.length + more.length];
                        System.arraycopy(data, 0, joined, 0, data.length);
                        System.arraycopy(more, 0, joined, data.length, more.length);
                        data = joined;
                        checkCollectionSize(data.length, line);
                    }
                    if ("STR".equals(peek().kind)) {
                        throw new MiniError(line, "SyntaxError",
                                "لا يمكن لصق bytes مع نص");
                    }
                    return new Literal(new PyBytes(data), line);
                }
                if ("FSTR".equals(t.kind)) {
                    return parseFString(t.text, "raw".equals(t.value));
                }
                if ("OP".equals(t.kind) && "(".equals(t.text)) {
                    if (eatOp(")")) {
                        return new ListDisplay(new ArrayList<DisplayElement>(), true, line);
                    }
                    Expr first = parseStarredOrExpression();
                    if (isName("for")) {
                        List<CompClause> clauses = parseCompClauses();
                        expectOp(")", "ينقص قوس إغلاق «)»");
                        return new Comprehension("gen", null, first, clauses, line);
                    }
                    if (eatOp(",")) {
                        List<DisplayElement> elements = new ArrayList<DisplayElement>();
                        elements.add(toDisplayElement(first));
                        while (!isOp(")")) {
                            elements.add(toDisplayElement(parseStarredOrExpression()));
                            if (!eatOp(",")) break;
                        }
                        expectOp(")", "ينقص قوس إغلاق «)»");
                        return new ListDisplay(elements, true, line);
                    }
                    expectOp(")", "ينقص قوس إغلاق «)»");
                    return first;
                }
                if ("OP".equals(t.kind) && "[".equals(t.text)) {
                    if (eatOp("]")) {
                        return new ListDisplay(new ArrayList<DisplayElement>(), false, line);
                    }
                    Expr first = parseStarredOrExpression();
                    if (isName("for")) {
                        List<CompClause> clauses = parseCompClauses();
                        expectOp("]", "ينقص قوس إغلاق «]»");
                        return new Comprehension("list", null, first, clauses, line);
                    }
                    List<DisplayElement> elements = new ArrayList<DisplayElement>();
                    elements.add(toDisplayElement(first));
                    while (eatOp(",")) {
                        if (isOp("]")) break;
                        elements.add(toDisplayElement(parseStarredOrExpression()));
                    }
                    expectOp("]", "ينقص قوس إغلاق «]»");
                    return new ListDisplay(elements, false, line);
                }
                if ("OP".equals(t.kind) && "{".equals(t.text)) {
                    return parseBraceDisplay();
                }
                if ("OP".equals(t.kind) && "...".equals(t.text)) {
                    return new Literal(ELLIPSIS, line);
                }
                if ("NAME".equals(t.kind)) {
                    if ("True".equals(t.text)) return new Literal(Boolean.TRUE, line);
                    if ("False".equals(t.text)) return new Literal(Boolean.FALSE, line);
                    if ("None".equals(t.text)) return new Literal(null, line);
                    if (isKeyword(t.text)) {
                        throw new MiniError(line, "SyntaxError",
                                "«" + t.text + "» غير مدعومة هنا في هذا المفسر الجزئي");
                    }
                    return new Var(t.text, line);
                }
                if ("EOF".equals(t.kind)) {
                    throw new MiniError(line, "SyntaxError", "تعبير ناقص في نهاية السطر");
                }
                throw new MiniError(line, "SyntaxError",
                        "رمز غير متوقع في التعبير: «" + t.text + "»");
            } finally {
                exitDepth();
            }
        }

        private Expr parseBraceDisplay() {
            if (eatOp("}")) {
                return new DictDisplay(new ArrayList<Expr[]>(), line);
            }
            if (eatOp("**")) {
                List<Expr[]> pairs = new ArrayList<Expr[]>();
                pairs.add(new Expr[]{null, parseExpression()});
                while (eatOp(",")) {
                    if (isOp("}")) break;
                    if (eatOp("**")) {
                        pairs.add(new Expr[]{null, parseExpression()});
                    } else {
                        Expr key = parseExpression();
                        expectOp(":", "ينقص «:» في القاموس");
                        pairs.add(new Expr[]{key, parseExpression()});
                    }
                }
                expectOp("}", "ينقص قوس إغلاق «}»");
                return new DictDisplay(pairs, line);
            }
            Expr first = parseStarredOrExpression();
            if (eatOp(":")) {
                Expr value = parseExpression();
                if (isName("for")) {
                    List<CompClause> clauses = parseCompClauses();
                    expectOp("}", "ينقص قوس إغلاق «}»");
                    return new Comprehension("dict", first, value, clauses, line);
                }
                List<Expr[]> pairs = new ArrayList<Expr[]>();
                pairs.add(new Expr[]{first, value});
                while (eatOp(",")) {
                    if (isOp("}")) break;
                    if (eatOp("**")) {
                        pairs.add(new Expr[]{null, parseExpression()});
                    } else {
                        Expr key = parseExpression();
                        expectOp(":", "ينقص «:» في القاموس");
                        pairs.add(new Expr[]{key, parseExpression()});
                    }
                }
                expectOp("}", "ينقص قوس إغلاق «}»");
                return new DictDisplay(pairs, line);
            }
            if (isName("for")) {
                List<CompClause> clauses = parseCompClauses();
                expectOp("}", "ينقص قوس إغلاق «}»");
                return new Comprehension("set", null, first, clauses, line);
            }
            List<DisplayElement> elements = new ArrayList<DisplayElement>();
            elements.add(toDisplayElement(first));
            while (eatOp(",")) {
                if (isOp("}")) break;
                elements.add(toDisplayElement(parseStarredOrExpression()));
            }
            expectOp("}", "ينقص قوس إغلاق «}»");
            return new SetDisplay(elements, line);
        }

        private Expr parseFString(String raw, boolean isRaw) {
            List<Object> parts = new ArrayList<Object>();
            StringBuilder literal = new StringBuilder();
            int i = 0;
            while (i < raw.length()) {
                char c = raw.charAt(i);
                if (c == '{' && i + 1 < raw.length() && raw.charAt(i + 1) == '{') {
                    literal.append('{');
                    i += 2;
                } else if (c == '}' && i + 1 < raw.length() && raw.charAt(i + 1) == '}') {
                    literal.append('}');
                    i += 2;
                } else if (c == '{') {
                    int close = findFStringClose(raw, i);
                    if (close < 0) {
                        throw new MiniError(line, "SyntaxError",
                                "قوس «{» غير مغلق في النص المنسق f-string");
                    }
                    String inside = raw.substring(i + 1, close);
                    // Split conversion (!r/!s) and format spec (:...) at top level.
                    String exprText = inside;
                    String conversion = null;
                    String formatSpec = null;
                    int splitAt = fStringSplitIndex(inside);
                    if (splitAt >= 0) {
                        exprText = inside.substring(0, splitAt);
                        String rest = inside.substring(splitAt);
                        if (rest.startsWith("!")) {
                            if (rest.length() < 2
                                    || "rsa".indexOf(rest.charAt(1)) < 0) {
                                throw new MiniError(line, "SyntaxError",
                                        "تحويل f-string غير صالح");
                            }
                            conversion = rest.substring(1, 2);
                            rest = rest.substring(2);
                        }
                        if (rest.startsWith(":")) {
                            formatSpec = rest.substring(1);
                        } else if (!rest.isEmpty()) {
                            throw new MiniError(line, "SyntaxError",
                                    "تنسيق f-string غير صالح");
                        }
                    }
                    exprText = exprText.trim();
                    if (exprText.isEmpty()) {
                        throw new MiniError(line, "SyntaxError",
                                "تعبير فارغ داخل f-string");
                    }
                    if (literal.length() > 0) {
                        parts.add(isRaw ? literal.toString() : unescape(literal.toString()));
                        literal.setLength(0);
                    }
                    ExprParser sub = new ExprParser(tokenize(exprText, line), line);
                    Expr e = sub.parseExpression();
                    sub.expectEnd();
                    parts.add(new Object[]{e, conversion, formatSpec});
                    i = close + 1;
                } else {
                    literal.append(c);
                    i++;
                }
            }
            if (literal.length() > 0) {
                parts.add(isRaw ? literal.toString() : unescape(literal.toString()));
            }
            return new FString(parts, line);
        }

        private int findFStringClose(String raw, int open) {
            int depth = 0;
            char quote = 0;
            for (int i = open; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (c == '{' || c == '[' || c == '(') depth++;
                else if (c == '}' || c == ']' || c == ')') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
            return -1;
        }

        private int fStringSplitIndex(String inside) {
            int depth = 0;
            char quote = 0;
            for (int i = 0; i < inside.length(); i++) {
                char c = inside.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (c == '{' || c == '[' || c == '(') depth++;
                else if (c == '}' || c == ']' || c == ')') depth--;
                else if (depth == 0 && c == ':') {
                    // Slice colon inside [] is at depth>0; a bare ':' starts the spec
                    // unless it belongs to a lambda or dict, which need brackets here.
                    return i;
                } else if (depth == 0 && c == '!' && i + 1 < inside.length()
                        && "rsa".indexOf(inside.charAt(i + 1)) >= 0
                        && (i + 2 >= inside.length() || inside.charAt(i + 2) == ':'
                                || inside.charAt(i + 2) == '}')) {
                    return i;
                }
            }
            return -1;
        }
    }

    private static final class StarredExpr extends Expr {
        final Expr inner;
        StarredExpr(Expr inner, int line) { super(line); this.inner = inner; }
        Object eval(Interp interp, Env env) {
            throw new MiniError(line, "SyntaxError", "استخدام * خارج سياق الفك");
        }
    }
    // ------------------------------------------- expanded offline libraries
    // Safe, bounded, pure-Java simulations of a wide slice of the Python
    // standard library. No network, no real files, no reflection, no
    // process/thread creation. Every container/string/regex/JSON/decimal
    // operation is size- and step-bounded like the rest of MiniPython.

    private static final String SUPPORTED_MODULES_TEXT =
            "math و random و statistics و time و json و re و datetime و collections"
            + " و itertools و string و textwrap و fractions و decimal و heapq و bisect"
            + " و operator و unicodedata و calendar و copy و pprint و html و base64"
            + " و hashlib و functools و array و pathlib و urllib.parse و contextlib"
            + " و fnmatch (محاكاة آمنة دون نت)";

    private static class PyCounter extends PyDict { }
    private static class PyDefaultDict extends PyDict { Object factory; }
    private static class PyOrderedDict extends PyDict { }
    private static class PyDeque extends PyList {
        Integer maxlen;
        PyDeque() { super(); }
        PyDeque(List<Object> src, Integer maxlen) { super(src); this.maxlen = maxlen; }
    }
    private static class PyNamedTuple extends PyTuple {
        final String typeName;
        final List<String> fields;
        PyClass klass;
        PyNamedTuple(String typeName, List<String> fields, List<Object> src) {
            super(src); this.typeName = typeName; this.fields = fields;
        }
    }
    private static final class PyChainMap {
        final List<PyDict> maps = new ArrayList<PyDict>();
    }
    private static final class PyFraction {
        final BigInteger num; final BigInteger den;
        PyFraction(BigInteger num, BigInteger den) { this.num = num; this.den = den; }
    }
    private static final class PyDecimal {
        final BigDecimal value;
        PyDecimal(BigDecimal value) { this.value = value; }
    }
    private static final class PyDecimalContext {
        int prec = 28;
        RoundingMode rounding = RoundingMode.HALF_EVEN;
        String roundingName = "ROUND_HALF_EVEN";
    }
    private static final class PyDate {
        final LocalDate date;
        PyDate(LocalDate date) { this.date = date; }
    }
    private static final class PyDateTime {
        final LocalDateTime dt;
        final Integer tzOffsetMinutes;
        final String tzName;
        PyDateTime(LocalDateTime dt, Integer tzOffsetMinutes, String tzName) {
            this.dt = dt; this.tzOffsetMinutes = tzOffsetMinutes; this.tzName = tzName;
        }
    }
    private static final class PyTimeOfDay {
        final LocalTime time;
        final Integer tzOffsetMinutes;
        final String tzName;
        PyTimeOfDay(LocalTime time, Integer tzOffsetMinutes, String tzName) {
            this.time = time; this.tzOffsetMinutes = tzOffsetMinutes; this.tzName = tzName;
        }
    }
    private static final class PyTimeDelta {
        final BigInteger micros; // signed total microseconds
        PyTimeDelta(BigInteger micros) { this.micros = micros; }
    }
    private static final class PyTimezone {
        final int offsetMinutes; final String name;
        PyTimezone(int offsetMinutes, String name) {
            this.offsetMinutes = offsetMinutes; this.name = name;
        }
    }
    private static final class PyPattern {
        final String pattern; final Pattern compiled; final long flags;
        final List<String> groupNames;
        PyPattern(String pattern, Pattern compiled, long flags, List<String> groupNames) {
            this.pattern = pattern; this.compiled = compiled; this.flags = flags;
            this.groupNames = groupNames;
        }
    }
    private static final class PyMatch {
        final PyPattern pattern; final String input; final Matcher matcher;
        final int pos; final int endpos;
        PyMatch(PyPattern pattern, String input, Matcher matcher, int pos, int endpos) {
            this.pattern = pattern; this.input = input; this.matcher = matcher;
            this.pos = pos; this.endpos = endpos;
        }
    }
    private static final class PyTemplate {
        final String template;
        PyTemplate(String template) { this.template = template; }
    }
    private static final class PyTextWrapper {
        int width = 70;
        String initialIndent = "";
        String subsequentIndent = "";
        boolean expandTabs = true;
        boolean replaceWhitespace = true;
        boolean fixSentenceEndings = false;
        boolean breakLongWords = true;
        boolean dropWhitespace = true;
        boolean breakOnHyphens = true;
        int tabsize = 8;
        Integer maxLines;
        String placeholder = " [...]";
    }
    private static class PyBytes {
        byte[] data;
        PyBytes(byte[] data) { this.data = data; }
    }
    private static final class PyByteArray extends PyBytes {
        PyByteArray(byte[] data) { super(data); }
    }
    private static final class PyArray {
        final String typecode;
        final List<Object> items = new ArrayList<Object>();
        PyArray(String typecode) { this.typecode = typecode; }
    }
    private static final class PyHash {
        final String algo; final StringBuilder data = new StringBuilder();
        PyHash(String algo) { this.algo = algo; }
    }
    private static final class PyPurePath {
        final String path; final boolean windows;
        PyPurePath(String path, boolean windows) { this.path = path; this.windows = windows; }
    }
    private static final class PyPartial {
        final Object func; final List<Object> args; final Map<String, Object> kwargs;
        PyPartial(Object func, List<Object> args, Map<String, Object> kwargs) {
            this.func = func; this.args = args; this.kwargs = kwargs;
        }
    }
    private static final class PyLruCache {
        final Object func; final Integer maxsize;
        final LinkedHashMap<Object, Object> cache = new LinkedHashMap<Object, Object>();
        long hits = 0; long misses = 0;
        PyLruCache(Object func, Integer maxsize) { this.func = func; this.maxsize = maxsize; }
    }
    private static final class PyGetter {
        final String kind; // item, attr, method
        final List<Object> keys;
        final List<Object> callArgs;
        final Map<String, Object> callKwargs;
        PyGetter(String kind, List<Object> keys, List<Object> callArgs,
                 Map<String, Object> callKwargs) {
            this.kind = kind; this.keys = keys;
            this.callArgs = callArgs; this.callKwargs = callKwargs;
        }
    }
    private static final class PyCmpKey {
        final Object value; final Object cmp;
        PyCmpKey(Object value, Object cmp) { this.value = value; this.cmp = cmp; }
    }
    private static final class PyContextManager {
        final String kind; // suppress, closing, nullcontext, decimal-local
        final List<Object> types;
        final Object value;
        final PyDecimalContext savedContext;
        PyContextManager(String kind, List<Object> types, Object value,
                         PyDecimalContext savedContext) {
            this.kind = kind; this.types = types; this.value = value;
            this.savedContext = savedContext;
        }
    }

    private static final Map<String, PyClass> NATIVE_TYPES =
            new LinkedHashMap<String, PyClass>();
    private static PyClass nativeType(String id, String name, Object base,
                                      String... classMethods) {
        Map<String, Object> attrs = new LinkedHashMap<String, Object>();
        for (String m : classMethods) {
            attrs.put(m, new BuiltinFn("native:" + id + "." + m, m, null));
        }
        PyClass klass = new PyClass(name, attrs, base);
        klass.nativeId = id;
        NATIVE_TYPES.put(id, klass);
        return klass;
    }
    static {
        nativeType("Counter", "Counter", TYPES.get("dict"));
        nativeType("defaultdict", "defaultdict", TYPES.get("dict"));
        nativeType("OrderedDict", "OrderedDict", TYPES.get("dict"));
        nativeType("deque", "deque", TYPES.get("object"));
        nativeType("ChainMap", "ChainMap", TYPES.get("object"));
        nativeType("Fraction", "Fraction", TYPES.get("object"),
                "from_float", "from_decimal");
        nativeType("Decimal", "Decimal", TYPES.get("object"),
                "from_float", "from_number");
        nativeType("date", "date", TYPES.get("object"),
                "today", "fromisoformat", "fromordinal", "fromtimestamp");
        nativeType("datetime", "datetime", NATIVE_TYPES.get("date"),
                "now", "today", "utcnow", "fromisoformat", "fromtimestamp",
                "utcfromtimestamp", "strptime", "combine", "fromordinal");
        nativeType("time", "time", TYPES.get("object"), "fromisoformat");
        nativeType("timedelta", "timedelta", TYPES.get("object"));
        nativeType("timezone", "timezone", TYPES.get("object"));
        nativeType("Pattern", "Pattern", TYPES.get("object"));
        nativeType("Match", "Match", TYPES.get("object"));
        nativeType("Template", "Template", TYPES.get("object"));
        nativeType("TextWrapper", "TextWrapper", TYPES.get("object"));
        nativeType("array", "array", TYPES.get("object"));
        nativeType("PurePath", "PurePath", TYPES.get("object"));
        nativeType("PurePosixPath", "PurePosixPath", NATIVE_TYPES.get("PurePath"));
        nativeType("PureWindowsPath", "PureWindowsPath", NATIVE_TYPES.get("PurePath"));
        nativeType("JSONDecodeError", "JSONDecodeError", TYPES.get("ValueError"));
        nativeType("PatternError", "PatternError", TYPES.get("Exception"));
        nativeType("DecimalException", "DecimalException", TYPES.get("ArithmeticError"));
        nativeType("InvalidOperation", "InvalidOperation",
                NATIVE_TYPES.get("DecimalException"));
        nativeType("DivisionByZero", "DivisionByZero",
                NATIVE_TYPES.get("DecimalException"));
        nativeType("InvalidContext", "InvalidContext",
                NATIVE_TYPES.get("DecimalException"));
        nativeType("Context", "Context", TYPES.get("object"));
        nativeType("partial", "partial", TYPES.get("object"));
    }

    private static boolean isNativeValue(Object v) {
        return v instanceof PyCounter || v instanceof PyDefaultDict
                || v instanceof PyOrderedDict || v instanceof PyDeque
                || v instanceof PyChainMap || v instanceof PyFraction
                || v instanceof PyDecimal || v instanceof PyDate
                || v instanceof PyDateTime || v instanceof PyTimeOfDay
                || v instanceof PyTimeDelta || v instanceof PyTimezone
                || v instanceof PyPattern || v instanceof PyMatch
                || v instanceof PyTemplate || v instanceof PyTextWrapper
                || v instanceof PyBytes || v instanceof PyArray
                || v instanceof PyHash || v instanceof PyPurePath
                || v instanceof PyPartial || v instanceof PyLruCache
                || v instanceof PyGetter || v instanceof PyCmpKey
                || v instanceof PyContextManager || v instanceof PyDecimalContext;
    }

    private static String nativeTypeName(Object v) {
        if (v instanceof PyCounter) return "Counter";
        if (v instanceof PyDefaultDict) return "defaultdict";
        if (v instanceof PyOrderedDict) return "OrderedDict";
        if (v instanceof PyDeque) return "deque";
        if (v instanceof PyNamedTuple) return ((PyNamedTuple) v).typeName;
        if (v instanceof PyChainMap) return "ChainMap";
        if (v instanceof PyFraction) return "Fraction";
        if (v instanceof PyDecimal) return "Decimal";
        if (v instanceof PyDateTime) return "datetime";
        if (v instanceof PyDate) return "date";
        if (v instanceof PyTimeOfDay) return "time";
        if (v instanceof PyTimeDelta) return "timedelta";
        if (v instanceof PyTimezone) return "timezone";
        if (v instanceof PyPattern) return "Pattern";
        if (v instanceof PyMatch) return "Match";
        if (v instanceof PyTemplate) return "Template";
        if (v instanceof PyTextWrapper) return "TextWrapper";
        if (v instanceof PyByteArray) return "bytearray";
        if (v instanceof PyBytes) return "bytes";
        if (v instanceof PyArray) return "array";
        if (v instanceof PyHash) return "hash";
        if (v instanceof PyPurePath) return ((PyPurePath) v).windows
                ? "PureWindowsPath" : "PurePosixPath";
        if (v instanceof PyPartial) return "partial";
        if (v instanceof PyLruCache) return "function";
        if (v instanceof PyGetter) return "operator." + ((PyGetter) v).kind + "getter";
        if (v instanceof PyDecimalContext) return "Context";
        return null;
    }

    private static Object nativeTypeOf(Object v) {
        if (v instanceof PyNamedTuple && ((PyNamedTuple) v).klass != null) {
            return ((PyNamedTuple) v).klass;
        }
        String name = nativeTypeName(v);
        if (name != null && NATIVE_TYPES.containsKey(name)) return NATIVE_TYPES.get(name);
        if (v instanceof PyBytes) return TYPES.get(v instanceof PyByteArray
                ? "bytearray" : "bytes");
        return null;
    }

    private static boolean nativeTruthy(Object v) {
        if (v instanceof PyFraction) return ((PyFraction) v).num.signum() != 0;
        if (v instanceof PyDecimal) return ((PyDecimal) v).value.signum() != 0;
        if (v instanceof PyTimeDelta) return ((PyTimeDelta) v).micros.signum() != 0;
        if (v instanceof PyBytes) return ((PyBytes) v).data.length > 0;
        if (v instanceof PyArray) return !((PyArray) v).items.isEmpty();
        if (v instanceof PyChainMap) {
            for (PyDict m : ((PyChainMap) v).maps) if (m.size() > 0) return true;
            return false;
        }
        return true;
    }

    // ------------------------------------------------ numeric helpers
    private static boolean isNumericValue(Object v) {
        return isNumber(v) || v instanceof PyFraction || v instanceof PyDecimal;
    }

    private static double numericToDouble(Object v, int line) {
        if (isNumber(v)) return toDouble(v);
        if (v instanceof PyFraction) {
            PyFraction f = (PyFraction) v;
            return f.num.doubleValue() / f.den.doubleValue();
        }
        if (v instanceof PyDecimal) return ((PyDecimal) v).value.doubleValue();
        throw new MiniError(line, "TypeError", "يجب أن يكون عددًا، لا " + typeName(v));
    }

    private static void checkBigInteger(BigInteger v, int line) {
        if (v.bitLength() > 8192) {
            throw limitError(line, "تجاوز حد حجم العدد الكبير المسموح في المكتبات المضمّنة");
        }
    }

    private static PyFraction makeFraction(BigInteger num, BigInteger den, int line) {
        if (den.signum() == 0) {
            throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر (مقام الكسر صفر)");
        }
        checkBigInteger(num, line);
        checkBigInteger(den, line);
        if (den.signum() < 0) { num = num.negate(); den = den.negate(); }
        BigInteger g = num.gcd(den);
        if (!g.equals(BigInteger.ZERO) && !g.equals(BigInteger.ONE)) {
            num = num.divide(g);
            den = den.divide(g);
        }
        return new PyFraction(num, den);
    }

    private static PyFraction fractionFromDecimal(BigDecimal d, int line) {
        int scale = d.scale();
        BigInteger unscaled = d.unscaledValue();
        if (scale >= 0) {
            return makeFraction(unscaled, BigInteger.TEN.pow(scale), line);
        }
        return makeFraction(unscaled.multiply(BigInteger.TEN.pow(-scale)),
                BigInteger.ONE, line);
    }

    private static PyFraction toFraction(Object v, int line) {
        if (v instanceof PyFraction) return (PyFraction) v;
        if (v instanceof Boolean) return makeFraction(
                BigInteger.valueOf((Boolean) v ? 1 : 0), BigInteger.ONE, line);
        if (v instanceof Long) return makeFraction(
                BigInteger.valueOf((Long) v), BigInteger.ONE, line);
        if (v instanceof Double) {
            double d = (Double) v;
            if (!Double.isFinite(d)) {
                throw new MiniError(line, "ValueError",
                        "لا يمكن تحويل ما لا نهاية أو NaN إلى Fraction");
            }
            return fractionFromDecimal(new BigDecimal(d), line);
        }
        if (v instanceof PyDecimal) return fractionFromDecimal(((PyDecimal) v).value, line);
        throw new MiniError(line, "TypeError",
                "لا يمكن تحويل " + typeName(v) + " إلى Fraction");
    }

    private static BigDecimal decimalFromString(String text, int line) {
        String t = text.trim().replace("_", "");
        String lower = t.toLowerCase(Locale.US);
        if (lower.equals("inf") || lower.equals("+inf") || lower.equals("infinity")
                || lower.equals("+infinity") || lower.equals("-inf")
                || lower.equals("-infinity") || lower.startsWith("nan")) {
            throw new MiniError(line, "InvalidOperation",
                    "Decimal لما لا نهاية وNaN غير مدعوم في هذه المحاكاة الجزئية");
        }
        if (t.length() > 200) {
            throw limitError(line, "تجاوز حد طول نص Decimal المسموح (200 حرف)");
        }
        try {
            BigDecimal d = new BigDecimal(t);
            if (d.precision() > 200 || Math.abs(d.scale()) > 200) {
                throw limitError(line, "تجاوز حد دقة Decimal المسموح");
            }
            return d;
        } catch (NumberFormatException e) {
            throw new MiniError(line, "InvalidOperation",
                    "نص Decimal غير صالح: «" + (t.length() > 40 ? t.substring(0, 40) + "…" : t) + "»");
        }
    }

    private static MathContext decimalContext(Interp interp) {
        PyDecimalContext c = interp.decimalContext;
        return new MathContext(Math.max(1, Math.min(100, c.prec)), c.rounding);
    }

    private static PyDecimal checkedDecimal(BigDecimal d, int line) {
        if (d.precision() > 500 || Math.abs(d.scale()) > 500) {
            throw limitError(line, "تجاوز حد دقة Decimal المسموح");
        }
        return new PyDecimal(d);
    }

    private static String fractionString(PyFraction f) {
        if (f.den.equals(BigInteger.ONE)) return f.num.toString();
        return f.num + "/" + f.den;
    }

    private static String decimalString(BigDecimal d) {
        return d.toString();
    }

    private static int compareNumeric(Interp interp, Object a, Object b, int line) {
        // Exact comparison across int/float/Fraction/Decimal where possible.
        boolean aFloat = a instanceof Double, bFloat = b instanceof Double;
        if (aFloat || bFloat) {
            double x = numericToDouble(a, line), y = numericToDouble(b, line);
            if (Double.isNaN(x) || Double.isNaN(y)) {
                throw new MiniError(line, "ValueError", "لا يمكن ترتيب NaN");
            }
            return Double.compare(x, y);
        }
        PyFraction fa = toFraction(a, line), fb = toFraction(b, line);
        BigInteger left = fa.num.multiply(fb.den);
        BigInteger right = fb.num.multiply(fa.den);
        checkBigInteger(left, line);
        checkBigInteger(right, line);
        return left.compareTo(right);
    }

    private static boolean numericEqual(Interp interp, Object a, Object b, int line) {
        if ((a instanceof Double && Double.isNaN((Double) a))
                || (b instanceof Double && Double.isNaN((Double) b))) return false;
        try {
            return compareNumeric(interp, a, b, line) == 0;
        } catch (MiniError e) {
            if (e.fatal) throw e;
            return false;
        }
    }

    // ------------------------------------------------ repr / format helpers
    private static String bytesRepr(byte[] data, boolean bytearray) {
        StringBuilder sb = new StringBuilder();
        sb.append(bytearray ? "bytearray(b'" : "b'");
        for (byte raw : data) {
            int b = raw & 0xFF;
            if (b == '\'') sb.append("\\'");
            else if (b == '\\') sb.append("\\\\");
            else if (b == '\n') sb.append("\\n");
            else if (b == '\r') sb.append("\\r");
            else if (b == '\t') sb.append("\\t");
            else if (b >= 32 && b < 127) sb.append((char) b);
            else {
                sb.append("\\x");
                String hex = Integer.toHexString(b);
                if (hex.length() < 2) sb.append('0');
                sb.append(hex);
            }
        }
        sb.append(bytearray ? "')" : "'");
        return sb.toString();
    }

    private static byte[] stringToBytes(String s, String encoding, int line) {
        String enc = encoding == null ? "utf-8" : encoding.toLowerCase(Locale.US);
        try {
            if (enc.equals("utf-8") || enc.equals("utf8")) {
                return s.getBytes(StandardCharsets.UTF_8);
            }
            if (enc.equals("ascii") || enc.equals("us-ascii")) {
                for (int i = 0; i < s.length(); i++) {
                    if (s.charAt(i) > 127) {
                        throw new MiniError(line, "UnicodeEncodeError",
                                "حرف خارج ASCII لا يُرمّز بـ ascii");
                    }
                }
                return s.getBytes(StandardCharsets.US_ASCII);
            }
            if (enc.equals("latin-1") || enc.equals("latin1") || enc.equals("iso-8859-1")) {
                return s.getBytes(StandardCharsets.ISO_8859_1);
            }
            if (enc.equals("utf-16") || enc.equals("utf-16-le")) {
                return s.getBytes(StandardCharsets.UTF_16LE);
            }
            if (enc.equals("utf-16-be")) return s.getBytes(StandardCharsets.UTF_16BE);
        } catch (MiniError e) {
            throw e;
        }
        throw new MiniError(line, "LookupError",
                "الترميز «" + encoding + "» غير مدعوم؛ المدعوم: utf-8 و ascii و latin-1 و utf-16");
    }

    private static String bytesToString(byte[] data, String encoding, int line) {
        String enc = encoding == null ? "utf-8" : encoding.toLowerCase(Locale.US);
        if (enc.equals("utf-8") || enc.equals("utf8")) {
            return new String(data, StandardCharsets.UTF_8);
        }
        if (enc.equals("ascii") || enc.equals("us-ascii")) {
            for (byte b : data) {
                if ((b & 0xFF) > 127) {
                    throw new MiniError(line, "UnicodeDecodeError",
                            "بايت خارج ASCII لا يُفك بـ ascii");
                }
            }
            return new String(data, StandardCharsets.US_ASCII);
        }
        if (enc.equals("latin-1") || enc.equals("latin1") || enc.equals("iso-8859-1")) {
            return new String(data, StandardCharsets.ISO_8859_1);
        }
        if (enc.equals("utf-16") || enc.equals("utf-16-le")) {
            return new String(data, StandardCharsets.UTF_16LE);
        }
        if (enc.equals("utf-16-be")) return new String(data, StandardCharsets.UTF_16BE);
        throw new MiniError(line, "LookupError",
                "الترميز «" + encoding + "» غير مدعوم؛ المدعوم: utf-8 و ascii و latin-1 و utf-16");
    }

    private static PyBytes toBytesValue(Interp interp, Object v, int line) {
        if (v instanceof PyBytes) return (PyBytes) v;
        if (v instanceof String) {
            throw new MiniError(line, "TypeError",
                    "bytes من نص تحتاج ترميزًا: bytes(النص, 'utf-8') أو النص.encode()");
        }
        if (isNumber(v) && !(v instanceof Double)) {
            long n = strictLong(v, line, "حجم bytes");
            if (n < 0) throw new MiniError(line, "ValueError", "حجم bytes سالب");
            checkCollectionSize((int) Math.min(n, Integer.MAX_VALUE), line);
            return new PyBytes(new byte[(int) n]);
        }
        List<Object> items = materialize(interp, v, line);
        byte[] data = new byte[items.size()];
        for (int i = 0; i < items.size(); i++) {
            long b = strictLong(items.get(i), line, "قيمة البايت");
            if (b < 0 || b > 255) {
                throw new MiniError(line, "ValueError", "قيمة البايت خارج 0..255: " + b);
            }
            data[i] = (byte) b;
        }
        return new PyBytes(data);
    }

    private static String timedeltaString(PyTimeDelta td) {
        BigInteger micros = td.micros;
        BigInteger dayMicros = BigInteger.valueOf(86400L * 1000000L);
        BigInteger[] div = micros.divideAndRemainder(dayMicros);
        BigInteger days = div[0];
        BigInteger rem = div[1];
        if (rem.signum() < 0) {
            days = days.subtract(BigInteger.ONE);
            rem = rem.add(dayMicros);
        }
        long remMicros = rem.longValue();
        long seconds = remMicros / 1000000L;
        long us = remMicros % 1000000L;
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        StringBuilder sb = new StringBuilder();
        if (days.signum() != 0) {
            sb.append(days).append(days.equals(BigInteger.ONE)
                    || days.equals(BigInteger.valueOf(-1)) ? " day, " : " days, ");
        }
        sb.append(h).append(':');
        if (m < 10) sb.append('0');
        sb.append(m).append(':');
        if (s < 10) sb.append('0');
        sb.append(s);
        if (us != 0) {
            sb.append('.');
            String frac = String.valueOf(us);
            for (int i = frac.length(); i < 6; i++) sb.append('0');
            sb.append(frac);
        }
        return sb.toString();
    }

    private static String timedeltaRepr(PyTimeDelta td) {
        BigInteger micros = td.micros;
        BigInteger dayMicros = BigInteger.valueOf(86400L * 1000000L);
        BigInteger[] div = micros.divideAndRemainder(dayMicros);
        BigInteger days = div[0];
        BigInteger rem = div[1];
        if (rem.signum() < 0) {
            days = days.subtract(BigInteger.ONE);
            rem = rem.add(dayMicros);
        }
        long remMicros = rem.longValue();
        long seconds = remMicros / 1000000L;
        long us = remMicros % 1000000L;
        List<String> parts = new ArrayList<String>();
        if (days.signum() != 0) parts.add("days=" + days);
        if (seconds != 0) parts.add("seconds=" + seconds);
        if (us != 0) parts.add("microseconds=" + us);
        if (parts.isEmpty()) parts.add("0");
        StringBuilder sb = new StringBuilder("datetime.timedelta(");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(parts.get(i));
        }
        return sb.append(')').toString();
    }

    private static String tzSuffix(Integer offsetMinutes) {
        if (offsetMinutes == null) return "";
        int total = offsetMinutes;
        char sign = total < 0 ? '-' : '+';
        int abs = Math.abs(total);
        StringBuilder sb = new StringBuilder();
        sb.append(sign);
        if (abs / 60 < 10) sb.append('0');
        sb.append(abs / 60).append(':');
        if (abs % 60 < 10) sb.append('0');
        sb.append(abs % 60);
        return sb.toString();
    }

    private static String timeIso(LocalTime t, Integer offsetMinutes) {
        StringBuilder sb = new StringBuilder();
        appendPadded(sb, t.getHour(), 2).append(':');
        appendPadded(sb, t.getMinute(), 2).append(':');
        appendPadded(sb, t.getSecond(), 2);
        if (t.getNano() != 0) {
            sb.append('.');
            appendPadded(sb, t.getNano() / 1000, 6);
        }
        sb.append(tzSuffix(offsetMinutes));
        return sb.toString();
    }

    private static StringBuilder appendPadded(StringBuilder sb, long value, int width) {
        String s = String.valueOf(value);
        for (int i = s.length(); i < width; i++) sb.append('0');
        sb.append(s);
        return sb;
    }

    private static String dateIso(LocalDate d) {
        StringBuilder sb = new StringBuilder();
        appendPadded(sb, d.getYear(), 4).append('-');
        appendPadded(sb, d.getMonthValue(), 2).append('-');
        appendPadded(sb, d.getDayOfMonth(), 2);
        return sb.toString();
    }

    private static String datetimeIso(PyDateTime v, char sep) {
        return dateIso(v.dt.toLocalDate()) + sep
                + timeIso(v.dt.toLocalTime(), v.tzOffsetMinutes);
    }

    /** Python str(v) for native values; null if not native. */
    private static String nativeFormat(Interp interp, Object v, int line) {
        if (v instanceof PyFraction) return fractionString((PyFraction) v);
        if (v instanceof PyDecimal) return decimalString(((PyDecimal) v).value);
        if (v instanceof PyDateTime) return datetimeIso((PyDateTime) v, ' ');
        if (v instanceof PyDate) return dateIso(((PyDate) v).date);
        if (v instanceof PyTimeOfDay) {
            PyTimeOfDay t = (PyTimeOfDay) v;
            return timeIso(t.time, t.tzOffsetMinutes);
        }
        if (v instanceof PyTimeDelta) return timedeltaString((PyTimeDelta) v);
        if (v instanceof PyTimezone) {
            PyTimezone tz = (PyTimezone) v;
            if (tz.name != null) return tz.name;
            return "UTC" + tzSuffix(tz.offsetMinutes);
        }
        if (v instanceof PyPurePath) return ((PyPurePath) v).path;
        if (v instanceof PyBytes) return bytesRepr(((PyBytes) v).data, v instanceof PyByteArray);
        if (isNativeValue(v) || v instanceof PyNamedTuple) return nativeRepr(interp, v, line);
        return null;
    }

    private static String nativeRepr(Interp interp, Object v, int line) {
        StringBuilder sb = new StringBuilder();
        nativeReprInto(interp, v, line, 0,
                Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()), sb);
        if (sb.length() > MAX_STRING_CHARS) {
            throw limitError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
        }
        return sb.toString();
    }

    private static void nativeReprInto(Interp interp, Object v, int line, int depth,
                                       Set<Object> seen, StringBuilder sb) {
        if (v instanceof PyCounter || v instanceof PyDefaultDict
                || v instanceof PyOrderedDict) {
            PyDict d = (PyDict) v;
            if (!seen.add(v)) { sb.append("..."); return; }
            try {
                sb.append(nativeTypeName(v)).append('(');
                if (v instanceof PyDefaultDict) {
                    Object factory = ((PyDefaultDict) v).factory;
                    sb.append(factory == null ? "None" : reprSafe(factory, depth + 1, seen));
                    if (d.size() > 0) sb.append(", ");
                }
                if (d.size() > 0 || v instanceof PyCounter || v instanceof PyOrderedDict) {
                    sb.append('{');
                    for (int i = 0; i < d.size(); i++) {
                        if (i > 0) sb.append(", ");
                        reprInto(interp, d.keys.get(i), line, depth + 1, seen, sb);
                        sb.append(": ");
                        reprInto(interp, d.values.get(i), line, depth + 1, seen, sb);
                        if (sb.length() > MAX_STRING_CHARS) return;
                    }
                    sb.append('}');
                }
                sb.append(')');
            } finally { seen.remove(v); }
            return;
        }
        if (v instanceof PyDeque) {
            PyDeque dq = (PyDeque) v;
            if (!seen.add(v)) { sb.append("deque([...])"); return; }
            try {
                sb.append("deque([");
                for (int i = 0; i < dq.items.size(); i++) {
                    if (i > 0) sb.append(", ");
                    reprInto(interp, dq.items.get(i), line, depth + 1, seen, sb);
                    if (sb.length() > MAX_STRING_CHARS) return;
                }
                sb.append(']');
                if (dq.maxlen != null) sb.append(", maxlen=").append(dq.maxlen);
                sb.append(')');
            } finally { seen.remove(v); }
            return;
        }
        if (v instanceof PyNamedTuple) {
            PyNamedTuple nt = (PyNamedTuple) v;
            sb.append(nt.typeName).append('(');
            for (int i = 0; i < nt.items.size(); i++) {
                if (i > 0) sb.append(", ");
                if (i < nt.fields.size()) sb.append(nt.fields.get(i)).append('=');
                reprInto(interp, nt.items.get(i), line, depth + 1, seen, sb);
            }
            sb.append(')');
            return;
        }
        if (v instanceof PyChainMap) {
            sb.append("ChainMap(");
            List<PyDict> maps = ((PyChainMap) v).maps;
            for (int i = 0; i < maps.size(); i++) {
                if (i > 0) sb.append(", ");
                reprInto(interp, maps.get(i), line, depth + 1, seen, sb);
            }
            sb.append(')');
            return;
        }
        if (v instanceof PyFraction) {
            PyFraction f = (PyFraction) v;
            sb.append("Fraction(").append(f.num).append(", ").append(f.den).append(')');
            return;
        }
        if (v instanceof PyDecimal) {
            sb.append("Decimal('").append(decimalString(((PyDecimal) v).value)).append("')");
            return;
        }
        if (v instanceof PyDateTime) {
            PyDateTime dt = (PyDateTime) v;
            sb.append("datetime.datetime(").append(dt.dt.getYear()).append(", ")
                    .append(dt.dt.getMonthValue()).append(", ")
                    .append(dt.dt.getDayOfMonth()).append(", ")
                    .append(dt.dt.getHour()).append(", ").append(dt.dt.getMinute());
            if (dt.dt.getSecond() != 0 || dt.dt.getNano() != 0) {
                sb.append(", ").append(dt.dt.getSecond());
            }
            if (dt.dt.getNano() != 0) sb.append(", ").append(dt.dt.getNano() / 1000);
            sb.append(')');
            return;
        }
        if (v instanceof PyDate) {
            LocalDate d = ((PyDate) v).date;
            sb.append("datetime.date(").append(d.getYear()).append(", ")
                    .append(d.getMonthValue()).append(", ").append(d.getDayOfMonth())
                    .append(')');
            return;
        }
        if (v instanceof PyTimeOfDay) {
            LocalTime t = ((PyTimeOfDay) v).time;
            sb.append("datetime.time(").append(t.getHour()).append(", ")
                    .append(t.getMinute());
            if (t.getSecond() != 0 || t.getNano() != 0) sb.append(", ").append(t.getSecond());
            if (t.getNano() != 0) sb.append(", ").append(t.getNano() / 1000);
            sb.append(')');
            return;
        }
        if (v instanceof PyTimeDelta) { sb.append(timedeltaRepr((PyTimeDelta) v)); return; }
        if (v instanceof PyTimezone) {
            PyTimezone tz = (PyTimezone) v;
            sb.append("datetime.timezone(datetime.timedelta(seconds=")
                    .append(tz.offsetMinutes * 60L).append("))");
            return;
        }
        if (v instanceof PyPattern) {
            sb.append("re.compile(").append(quoteString(((PyPattern) v).pattern)).append(')');
            return;
        }
        if (v instanceof PyMatch) {
            PyMatch m = (PyMatch) v;
            sb.append("<re.Match object; span=(").append(m.matcher.start())
                    .append(", ").append(m.matcher.end()).append("), match=")
                    .append(quoteString(m.matcher.group())).append('>');
            return;
        }
        if (v instanceof PyTemplate) {
            sb.append("string.Template(")
                    .append(quoteString(((PyTemplate) v).template)).append(')');
            return;
        }
        if (v instanceof PyBytes) {
            sb.append(bytesRepr(((PyBytes) v).data, v instanceof PyByteArray));
            return;
        }
        if (v instanceof PyArray) {
            PyArray a = (PyArray) v;
            sb.append("array('").append(a.typecode).append("', [");
            for (int i = 0; i < a.items.size(); i++) {
                if (i > 0) sb.append(", ");
                reprInto(interp, a.items.get(i), line, depth + 1, seen, sb);
            }
            sb.append("])");
            return;
        }
        if (v instanceof PyPurePath) {
            PyPurePath p = (PyPurePath) v;
            sb.append(p.windows ? "PureWindowsPath(" : "PurePosixPath(")
                    .append(quoteString(p.path)).append(')');
            return;
        }
        if (v instanceof PyPartial) {
            sb.append("functools.partial(")
                    .append(reprSafe(((PyPartial) v).func, depth + 1, seen)).append(')');
            return;
        }
        if (v instanceof PyHash) {
            sb.append("<").append(((PyHash) v).algo).append(" hash object>");
            return;
        }
        if (v instanceof PyDecimalContext) {
            PyDecimalContext c = (PyDecimalContext) v;
            sb.append("Context(prec=").append(c.prec)
                    .append(", rounding=").append(c.roundingName).append(')');
            return;
        }
        if (v instanceof PyTextWrapper) { sb.append("<textwrap.TextWrapper>"); return; }
        if (v instanceof PyLruCache) { sb.append("<lru_cache function>"); return; }
        if (v instanceof PyGetter) { sb.append("<operator getter>"); return; }
        if (v instanceof PyCmpKey) {
            sb.append(reprSafe(((PyCmpKey) v).value, depth + 1, seen));
            return;
        }
        if (v instanceof PyContextManager) { sb.append("<context manager>"); return; }
        sb.append(String.valueOf(v));
    }

    private static Object deepCopyValue(Interp interp, Object v, int line, boolean deep,
                                        IdentityHashMap<Object, Object> memo, int depth) {
        if (depth > 64) throw limitError(line, "تجاوز حد عمق النسخ");
        if (v == null || v instanceof Long || v instanceof Double || v instanceof Boolean
                || v instanceof String || v instanceof PyFraction || v instanceof PyDecimal
                || v instanceof PyDate || v instanceof PyDateTime || v instanceof PyTimeOfDay
                || v instanceof PyTimeDelta || v instanceof PyTimezone
                || v instanceof PyPattern || v instanceof PyRange
                || v instanceof PyFunction || v instanceof BuiltinFn
                || v instanceof PyClass || v instanceof PyType || v instanceof PyModule) {
            return v;
        }
        if (deep && memo.containsKey(v)) return memo.get(v);
        interp.step(line);
        if (v instanceof PyBytes && !(v instanceof PyByteArray)) return v;
        if (v instanceof PyByteArray) {
            byte[] src = ((PyBytes) v).data;
            byte[] copy = new byte[src.length];
            System.arraycopy(src, 0, copy, 0, src.length);
            PyByteArray r = new PyByteArray(copy);
            if (deep) memo.put(v, r);
            return r;
        }
        if (v instanceof PyList) {
            PyList src = (PyList) v;
            PyList r = v instanceof PyDeque
                    ? new PyDeque(new ArrayList<Object>(), ((PyDeque) v).maxlen)
                    : new PyList();
            if (deep) memo.put(v, r);
            for (Object item : src.items) {
                r.items.add(deep ? deepCopyValue(interp, item, line, true, memo, depth + 1)
                        : item);
                checkCollectionSize(r.items.size(), line);
            }
            return r;
        }
        if (v instanceof PyTuple) {
            PyTuple src = (PyTuple) v;
            if (!deep) return v;
            List<Object> items = new ArrayList<Object>();
            for (Object item : src.items) {
                items.add(deepCopyValue(interp, item, line, true, memo, depth + 1));
            }
            Object r = v instanceof PyNamedTuple
                    ? makeNamedTuple(((PyNamedTuple) v).typeName,
                            ((PyNamedTuple) v).fields, items)
                    : new PyTuple(items);
            memo.put(v, r);
            return r;
        }
        if (v instanceof PyDict) {
            PyDict src = (PyDict) v;
            PyDict r;
            if (v instanceof PyCounter) r = new PyCounter();
            else if (v instanceof PyOrderedDict) r = new PyOrderedDict();
            else if (v instanceof PyDefaultDict) {
                PyDefaultDict dd = new PyDefaultDict();
                dd.factory = ((PyDefaultDict) v).factory;
                r = dd;
            } else r = new PyDict();
            if (deep) memo.put(v, r);
            for (int i = 0; i < src.size(); i++) {
                Object key = deep
                        ? deepCopyValue(interp, src.keys.get(i), line, true, memo, depth + 1)
                        : src.keys.get(i);
                Object val = deep
                        ? deepCopyValue(interp, src.values.get(i), line, true, memo, depth + 1)
                        : src.values.get(i);
                r.put(key, val, line);
            }
            return r;
        }
        if (v instanceof PySet) {
            PySet r = new PySet();
            if (deep) memo.put(v, r);
            for (Object item : ((PySet) v).elems) {
                r.add(deep ? deepCopyValue(interp, item, line, true, memo, depth + 1)
                        : item, line);
            }
            return r;
        }
        if (v instanceof PyChainMap) {
            PyChainMap r = new PyChainMap();
            if (deep) memo.put(v, r);
            for (PyDict m : ((PyChainMap) v).maps) {
                r.maps.add((PyDict) deepCopyValue(interp, m, line, deep, memo, depth + 1));
            }
            return r;
        }
        if (v instanceof PyArray) {
            PyArray src = (PyArray) v;
            PyArray r = new PyArray(src.typecode);
            r.items.addAll(src.items);
            if (deep) memo.put(v, r);
            return r;
        }
        if (v instanceof PyInstance) {
            PyInstance src = (PyInstance) v;
            PyInstance r = new PyInstance(src.klass);
            if (deep) memo.put(v, r);
            for (Map.Entry<String, Object> e : src.fields.entrySet()) {
                r.fields.put(e.getKey(), deep
                        ? deepCopyValue(interp, e.getValue(), line, true, memo, depth + 1)
                        : e.getValue());
            }
            return r;
        }
        return v;
    }

    private static PyNamedTuple makeNamedTuple(String typeName, List<String> fields,
                                               List<Object> values) {
        PyNamedTuple nt = new PyNamedTuple(typeName,
                new ArrayList<String>(fields), values);
        Map<String, Object> attrs = new LinkedHashMap<String, Object>();
        attrs.put("_fields", new PyTuple(new ArrayList<Object>(fields)));
        PyClass klass = new PyClass(typeName, attrs, TYPES.get("tuple"));
        klass.nativeId = "namedtuple:" + typeName;
        // Remember fields on the class through a hidden attr for construction.
        attrs.put("__namedtuple_fields__", new PyTuple(new ArrayList<Object>(fields)));
        nt.klass = klass;
        return nt;
    }

    private static final Object NOT_HANDLED = new Object();

    private static PyTimeDelta timedeltaFromMicros(BigInteger micros, int line) {
        BigInteger max = BigInteger.valueOf(999999999L)
                .multiply(BigInteger.valueOf(86400L * 1000000L));
        if (micros.abs().compareTo(max) > 0) {
            throw new MiniError(line, "OverflowError", "timedelta خارج النطاق المدعوم");
        }
        return new PyTimeDelta(micros);
    }

    private static Object nativeArithmetic(Interp interp, String op, Object a, Object b,
                                           int line) {
        // Counter algebra
        if (a instanceof PyCounter && b instanceof PyCounter
                && ("+".equals(op) || "-".equals(op) || "&".equals(op) || "|".equals(op))) {
            PyCounter x = (PyCounter) a, y = (PyCounter) b;
            PyCounter r = new PyCounter();
            interp.step(line, x.size() + y.size());
            List<Object> keys = new ArrayList<Object>(x.keys);
            for (Object k : y.keys) if (!x.has(k, line)) keys.add(k);
            for (Object k : keys) {
                long xv = x.has(k, line) ? strictLong(x.get(k, line), line, "عدد Counter") : 0;
                long yv = y.has(k, line) ? strictLong(y.get(k, line), line, "عدد Counter") : 0;
                long rv;
                if ("+".equals(op)) rv = xv + yv;
                else if ("-".equals(op)) rv = xv - yv;
                else if ("&".equals(op)) rv = Math.min(xv, yv);
                else rv = Math.max(xv, yv);
                if (rv > 0) r.put(k, rv, line);
            }
            return r;
        }
        if (a instanceof PyDeque && b instanceof PyDeque && "+".equals(op)) {
            PyDeque x = (PyDeque) a, y = (PyDeque) b;
            checkCollectionSize(x.items.size() + y.items.size(), line);
            List<Object> items = new ArrayList<Object>(x.items);
            items.addAll(y.items);
            PyDeque r = new PyDeque(items, null);
            trimDeque(r);
            return r;
        }
        if (a instanceof PyDeque && "*".equals(op) && isNumber(b) && !(b instanceof Double)) {
            long n = toLong(b, line, "عدد التكرار");
            if (n <= 0) return new PyDeque(new ArrayList<Object>(), ((PyDeque) a).maxlen);
            long size = (long) ((PyDeque) a).items.size() * n;
            checkCollectionSize((int) Math.min(size, Integer.MAX_VALUE), line);
            List<Object> items = new ArrayList<Object>();
            for (long i = 0; i < n; i++) items.addAll(((PyDeque) a).items);
            PyDeque r = new PyDeque(items, ((PyDeque) a).maxlen);
            trimDeque(r);
            return r;
        }
        if (b instanceof PyDeque && "*".equals(op) && isNumber(a) && !(a instanceof Double)) {
            return nativeArithmetic(interp, op, b, a, line);
        }
        if (a instanceof PyBytes && b instanceof PyBytes && "+".equals(op)) {
            byte[] x = ((PyBytes) a).data, y = ((PyBytes) b).data;
            checkCollectionSize(x.length + y.length, line);
            byte[] r = new byte[x.length + y.length];
            System.arraycopy(x, 0, r, 0, x.length);
            System.arraycopy(y, 0, r, x.length, y.length);
            return a instanceof PyByteArray ? new PyByteArray(r) : new PyBytes(r);
        }
        if (a instanceof PyBytes && "*".equals(op) && isNumber(b) && !(b instanceof Double)) {
            long n = toLong(b, line, "عدد التكرار");
            if (n <= 0) return a instanceof PyByteArray
                    ? new PyByteArray(new byte[0]) : new PyBytes(new byte[0]);
            long size = (long) ((PyBytes) a).data.length * n;
            checkCollectionSize((int) Math.min(size, Integer.MAX_VALUE), line);
            byte[] r = new byte[(int) size];
            for (int i = 0; i < n; i++) {
                System.arraycopy(((PyBytes) a).data, 0, r,
                        i * ((PyBytes) a).data.length, ((PyBytes) a).data.length);
            }
            return a instanceof PyByteArray ? new PyByteArray(r) : new PyBytes(r);
        }
        if (b instanceof PyBytes && "*".equals(op) && isNumber(a) && !(a instanceof Double)) {
            return nativeArithmetic(interp, op, b, a, line);
        }
        if (a instanceof PyArray && b instanceof PyArray && "+".equals(op)) {
            PyArray x = (PyArray) a, y = (PyArray) b;
            if (!x.typecode.equals(y.typecode)) {
                throw new MiniError(line, "TypeError", "array بنوعين مختلفين لا تُجمع");
            }
            checkCollectionSize(x.items.size() + y.items.size(), line);
            PyArray r = new PyArray(x.typecode);
            r.items.addAll(x.items);
            r.items.addAll(y.items);
            return r;
        }
        if (a instanceof PyArray && "*".equals(op) && isNumber(b) && !(b instanceof Double)) {
            long n = toLong(b, line, "عدد التكرار");
            PyArray r = new PyArray(((PyArray) a).typecode);
            if (n <= 0) return r;
            checkCollectionSize((int) Math.min((long) ((PyArray) a).items.size() * n,
                    Integer.MAX_VALUE), line);
            for (long i = 0; i < n; i++) r.items.addAll(((PyArray) a).items);
            return r;
        }
        if (a instanceof PyChainMap && "|".equals(op) && b instanceof PyDict) {
            PyChainMap r = new PyChainMap();
            PyDict merged = new PyDict();
            for (int i = 0; i < ((PyChainMap) a).maps.size(); i++) {
                PyDict m = ((PyChainMap) a).maps.get(i);
                for (int j = 0; j < m.size(); j++) {
                    if (!merged.has(m.keys.get(j), line)) {
                        merged.put(m.keys.get(j), m.values.get(j), line);
                    }
                }
            }
            for (int j = 0; j < ((PyDict) b).size(); j++) {
                merged.put(((PyDict) b).keys.get(j), ((PyDict) b).values.get(j), line);
            }
            r.maps.add(merged);
            return r;
        }
        if (a instanceof PyPurePath && "/".equals(op)
                && (b instanceof String || b instanceof PyPurePath)) {
            String left = ((PyPurePath) a).path;
            String right = b instanceof String ? (String) b : ((PyPurePath) b).path;
            if (right.startsWith("/") || right.startsWith("\\")) {
                return new PyPurePath(normalizePath(right, ((PyPurePath) a).windows),
                        ((PyPurePath) a).windows);
            }
            String joined = left.endsWith("/") || left.endsWith("\\")
                    ? left + right : left + (((PyPurePath) a).windows ? "\\" : "/") + right;
            return new PyPurePath(normalizePath(joined, ((PyPurePath) a).windows),
                    ((PyPurePath) a).windows);
        }
        // Fraction arithmetic
        if ((a instanceof PyFraction || b instanceof PyFraction)
                && isNumericValue(a) && isNumericValue(b)
                && !(a instanceof PyDecimal) && !(b instanceof PyDecimal)) {
            if (a instanceof Double || b instanceof Double) {
                double x = numericToDouble(a, line), y = numericToDouble(b, line);
                if ("/".equals(op) && y == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                if ("+".equals(op)) return x + y;
                if ("-".equals(op)) return x - y;
                if ("*".equals(op)) return x * y;
                if ("/".equals(op)) return x / y;
                if ("//".equals(op)) {
                    if (y == 0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                    return Math.floor(x / y);
                }
                if ("%".equals(op)) {
                    if (y == 0) throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                    return x - Math.floor(x / y) * y;
                }
                if ("**".equals(op)) return Math.pow(x, y);
                return NOT_HANDLED;
            }
            PyFraction x = toFraction(a, line), y = toFraction(b, line);
            interp.step(line, 5);
            if ("+".equals(op)) {
                return makeFraction(x.num.multiply(y.den).add(y.num.multiply(x.den)),
                        x.den.multiply(y.den), line);
            }
            if ("-".equals(op)) {
                return makeFraction(x.num.multiply(y.den).subtract(y.num.multiply(x.den)),
                        x.den.multiply(y.den), line);
            }
            if ("*".equals(op)) {
                return makeFraction(x.num.multiply(y.num), x.den.multiply(y.den), line);
            }
            if ("/".equals(op)) {
                if (y.num.signum() == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                return makeFraction(x.num.multiply(y.den), x.den.multiply(y.num), line);
            }
            if ("//".equals(op)) {
                if (y.num.signum() == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                PyFraction q = makeFraction(x.num.multiply(y.den),
                        x.den.multiply(y.num), line);
                return floorFraction(q);
            }
            if ("%".equals(op)) {
                if (y.num.signum() == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                PyFraction q = makeFraction(x.num.multiply(y.den),
                        x.den.multiply(y.num), line);
                long floored = floorFraction(q);
                PyFraction rest = makeFraction(
                        x.num.multiply(y.den).subtract(
                                y.num.multiply(BigInteger.valueOf(floored)).multiply(x.den)),
                        x.den.multiply(y.den), line);
                return rest;
            }
            if ("**".equals(op)) {
                if (!(b instanceof Long) && !(b instanceof Boolean)) {
                    return Math.pow(numericToDouble(a, line), numericToDouble(b, line));
                }
                long e = toLong(b, line, "الأس");
                if (e > 1000 || e < -1000) {
                    throw limitError(line, "تجاوز حد أس Fraction المسموح");
                }
                if (x.num.signum() == 0 && e < 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                if (e >= 0) {
                    return makeFraction(x.num.pow((int) e), x.den.pow((int) e), line);
                }
                return makeFraction(x.den.pow((int) -e), x.num.pow((int) -e), line);
            }
            return NOT_HANDLED;
        }
        // Decimal arithmetic (int/Decimal only, like CPython)
        if (a instanceof PyDecimal || b instanceof PyDecimal) {
            if (!isNumericValue(a) || !isNumericValue(b)
                    || a instanceof Double || b instanceof Double
                    || a instanceof PyFraction || b instanceof PyFraction) {
                throw new MiniError(line, "TypeError",
                        "لا يمكن تنفيذ العملية " + op + " بين " + typeName(a)
                                + " و " + typeName(b)
                                + " (Decimal تعمل مع int و Decimal فقط هنا)");
            }
            BigDecimal x = a instanceof PyDecimal ? ((PyDecimal) a).value
                    : BigDecimal.valueOf(toLong(a, line, "العدد"));
            BigDecimal y = b instanceof PyDecimal ? ((PyDecimal) b).value
                    : BigDecimal.valueOf(toLong(b, line, "العدد"));
            MathContext mc = decimalContext(interp);
            interp.step(line, 5);
            try {
                if ("+".equals(op)) return checkedDecimal(x.add(y, mc), line);
                if ("-".equals(op)) return checkedDecimal(x.subtract(y, mc), line);
                if ("*".equals(op)) return checkedDecimal(x.multiply(y, mc), line);
                if ("/".equals(op)) {
                    if (y.signum() == 0) {
                        throw new MiniError(line, "DivisionByZero", "القسمة على صفر");
                    }
                    return checkedDecimal(x.divide(y, mc), line);
                }
                if ("//".equals(op)) {
                    if (y.signum() == 0) {
                        throw new MiniError(line, "DivisionByZero", "القسمة على صفر");
                    }
                    return checkedDecimal(x.divideToIntegralValue(y), line);
                }
                if ("%".equals(op)) {
                    if (y.signum() == 0) {
                        throw new MiniError(line, "DivisionByZero", "القسمة على صفر");
                    }
                    return checkedDecimal(x.remainder(y), line);
                }
                if ("**".equals(op)) {
                    long e = toLong(b, line, "الأس");
                    if (e > 1000 || e < -1000) {
                        throw limitError(line, "تجاوز حد أس Decimal المسموح");
                    }
                    if (e >= 0) return checkedDecimal(x.pow((int) e, mc), line);
                    return checkedDecimal(BigDecimal.ONE.divide(x.pow((int) -e, mc), mc), line);
                }
            } catch (ArithmeticException e) {
                throw new MiniError(line, "InvalidOperation",
                        "عملية Decimal غير صالحة: " + e.getMessage());
            }
            return NOT_HANDLED;
        }
        // date / datetime / timedelta arithmetic
        if (a instanceof PyDateTime && b instanceof PyTimeDelta
                && ("+".equals(op) || "-".equals(op))) {
            long micros = ((PyTimeDelta) b).micros.longValue();
            try {
                LocalDateTime r = "+".equals(op)
                        ? ((PyDateTime) a).dt.plusNanos(micros * 1000L)
                        : ((PyDateTime) a).dt.minusNanos(micros * 1000L);
                checkDateYear(r.getYear(), line);
                return new PyDateTime(r, ((PyDateTime) a).tzOffsetMinutes,
                        ((PyDateTime) a).tzName);
            } catch (DateTimeException e) {
                throw new MiniError(line, "OverflowError", "التاريخ خارج النطاق");
            }
        }
        if (a instanceof PyTimeDelta && b instanceof PyDateTime && "+".equals(op)) {
            return nativeArithmetic(interp, op, b, a, line);
        }
        if (a instanceof PyDate && !(a instanceof PyDateTime) && b instanceof PyTimeDelta
                && ("+".equals(op) || "-".equals(op))) {
            long days = timedeltaDaysFloor((PyTimeDelta) b);
            // Python date + timedelta uses only whole days of the delta.
            try {
                LocalDate r = "+".equals(op)
                        ? ((PyDate) a).date.plusDays(days)
                        : ((PyDate) a).date.minusDays(days);
                checkDateYear(r.getYear(), line);
                return new PyDate(r);
            } catch (DateTimeException e) {
                throw new MiniError(line, "OverflowError", "التاريخ خارج النطاق");
            }
        }
        if (a instanceof PyTimeDelta && b instanceof PyDate && "+".equals(op)) {
            return nativeArithmetic(interp, op, b, a, line);
        }
        if (a instanceof PyDateTime && b instanceof PyDateTime && "-".equals(op)) {
            long micros = datetimeMicros((PyDateTime) a) - datetimeMicros((PyDateTime) b);
            return timedeltaFromMicros(BigInteger.valueOf(micros), line);
        }
        if (a instanceof PyDate && b instanceof PyDate && "-".equals(op)
                && !(a instanceof PyDateTime) && !(b instanceof PyDateTime)) {
            long days = ((PyDate) a).date.toEpochDay() - ((PyDate) b).date.toEpochDay();
            return timedeltaFromMicros(
                    BigInteger.valueOf(days * 86400L * 1000000L), line);
        }
        if (a instanceof PyTimeDelta && b instanceof PyTimeDelta) {
            BigInteger x = ((PyTimeDelta) a).micros, y = ((PyTimeDelta) b).micros;
            if ("+".equals(op)) return timedeltaFromMicros(x.add(y), line);
            if ("-".equals(op)) return timedeltaFromMicros(x.subtract(y), line);
            if ("/".equals(op)) {
                if (y.signum() == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                return x.doubleValue() / y.doubleValue();
            }
            if ("//".equals(op)) {
                if (y.signum() == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                BigInteger[] div = x.divideAndRemainder(y);
                BigInteger q = div[0];
                if (div[1].signum() != 0 && (div[1].signum() < 0) != (y.signum() < 0)) {
                    q = q.subtract(BigInteger.ONE);
                }
                return q.longValue();
            }
            if ("%".equals(op)) {
                if (y.signum() == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                BigInteger r = x.mod(y.abs());
                if (y.signum() < 0 && r.signum() != 0) r = r.subtract(y.abs());
                return timedeltaFromMicros(r, line);
            }
            return NOT_HANDLED;
        }
        if (a instanceof PyTimeDelta && isNumber(b)
                && ("*".equals(op) || "/".equals(op) || "//".equals(op))) {
            double factor = toDouble(b);
            if ("/".equals(op) || "//".equals(op)) {
                if (factor == 0) {
                    throw new MiniError(line, "ZeroDivisionError", "القسمة على صفر");
                }
                factor = 1.0 / factor;
            }
            double micros = ((PyTimeDelta) a).micros.doubleValue() * factor;
            long rounded = "//".equals(op)
                    ? (long) Math.floor(micros) : Math.round(micros);
            return timedeltaFromMicros(BigInteger.valueOf(rounded), line);
        }
        if (b instanceof PyTimeDelta && isNumber(a) && "*".equals(op)) {
            return nativeArithmetic(interp, op, b, a, line);
        }
        return NOT_HANDLED;
    }

    private static long floorFraction(PyFraction f) {
        BigInteger[] div = f.num.divideAndRemainder(f.den);
        BigInteger q = div[0];
        if (div[1].signum() < 0) q = q.subtract(BigInteger.ONE);
        if (q.bitLength() > 62) return q.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
        return q.longValue();
    }

    private static void trimDeque(PyDeque dq) {
        if (dq.maxlen == null) return;
        while (dq.items.size() > dq.maxlen) dq.items.remove(0);
    }

    private static void checkDateYear(int year, int line) {
        if (year < 1 || year > 9999) {
            throw new MiniError(line, "OverflowError", "السنة خارج 1..9999");
        }
    }

    private static long timedeltaDaysFloor(PyTimeDelta td) {
        BigInteger dayMicros = BigInteger.valueOf(86400L * 1000000L);
        BigInteger[] div = td.micros.divideAndRemainder(dayMicros);
        BigInteger days = div[0];
        if (div[1].signum() < 0) days = days.subtract(BigInteger.ONE);
        return days.longValue();
    }

    private static long datetimeMicros(PyDateTime v) {
        long epochSecond = v.dt.toEpochSecond(ZoneOffset.UTC);
        if (v.tzOffsetMinutes != null) epochSecond -= v.tzOffsetMinutes * 60L;
        return epochSecond * 1000000L + v.dt.getNano() / 1000L;
    }

    private static Object nativeUnary(String op, Object v, int line) {
        if (v instanceof PyFraction) {
            PyFraction f = (PyFraction) v;
            if ("-".equals(op)) return new PyFraction(f.num.negate(), f.den);
            if ("+".equals(op)) return f;
        }
        if (v instanceof PyDecimal) {
            BigDecimal d = ((PyDecimal) v).value;
            if ("-".equals(op)) return new PyDecimal(d.negate());
            if ("+".equals(op)) return v;
        }
        if (v instanceof PyTimeDelta) {
            if ("-".equals(op)) return new PyTimeDelta(((PyTimeDelta) v).micros.negate());
            if ("+".equals(op)) return v;
        }
        if (v instanceof PyCounter) {
            PyCounter r = new PyCounter();
            PyCounter c = (PyCounter) v;
            for (int i = 0; i < c.size(); i++) {
                long count = strictLong(c.values.get(i), line, "عدد Counter");
                long rv = "-".equals(op) ? -count : count;
                if (rv > 0) r.put(c.keys.get(i), rv, line);
            }
            return r;
        }
        return NOT_HANDLED;
    }

    private static Boolean nativeEquals(Interp interp, Object a, Object b, int line) {
        if (isNumericValue(a) && isNumericValue(b)
                && (a instanceof PyFraction || b instanceof PyFraction
                        || a instanceof PyDecimal || b instanceof PyDecimal)) {
            if ((a instanceof PyFraction && b instanceof PyDecimal)
                    || (a instanceof PyDecimal && b instanceof PyFraction)) {
                return numericEqual(interp, a, b, line);
            }
            return numericEqual(interp, a, b, line);
        }
        if (a instanceof PyCounter && b instanceof PyCounter) {
            PyCounter x = (PyCounter) a, y = (PyCounter) b;
            for (int i = 0; i < x.size(); i++) {
                long xv = strictLong(x.values.get(i), line, "عدد Counter");
                long yv = y.has(x.keys.get(i), line)
                        ? strictLong(y.get(x.keys.get(i), line), line, "عدد Counter") : 0;
                if (xv != yv && !(xv == 0 && yv == 0)) return false;
            }
            for (int i = 0; i < y.size(); i++) {
                if (!x.has(y.keys.get(i), line)
                        && strictLong(y.values.get(i), line, "عدد Counter") != 0) return false;
            }
            return true;
        }
        if (a instanceof PyDeque || b instanceof PyDeque) {
            if (!(a instanceof PyDeque) || !(b instanceof PyDeque)) return false;
            return listEqual(interp, ((PyDeque) a).items, ((PyDeque) b).items, line, 0);
        }
        if (a instanceof PyBytes && b instanceof PyBytes) {
            byte[] x = ((PyBytes) a).data, y = ((PyBytes) b).data;
            if (x.length != y.length) return false;
            for (int i = 0; i < x.length; i++) if (x[i] != y[i]) return false;
            return true;
        }
        if (a instanceof PyDateTime && b instanceof PyDateTime) {
            PyDateTime x = (PyDateTime) a, y = (PyDateTime) b;
            if ((x.tzOffsetMinutes == null) != (y.tzOffsetMinutes == null)) return false;
            return datetimeMicros(x) == datetimeMicros(y);
        }
        if (a instanceof PyDate && b instanceof PyDate
                && !(a instanceof PyDateTime) && !(b instanceof PyDateTime)) {
            return ((PyDate) a).date.equals(((PyDate) b).date);
        }
        if ((a instanceof PyDateTime) != (b instanceof PyDateTime)
                && a instanceof PyDate && b instanceof PyDate) return false;
        if (a instanceof PyTimeOfDay && b instanceof PyTimeOfDay) {
            PyTimeOfDay x = (PyTimeOfDay) a, y = (PyTimeOfDay) b;
            return x.time.equals(y.time)
                    && (x.tzOffsetMinutes == null ? y.tzOffsetMinutes == null
                            : x.tzOffsetMinutes.equals(y.tzOffsetMinutes));
        }
        if (a instanceof PyTimeDelta && b instanceof PyTimeDelta) {
            return ((PyTimeDelta) a).micros.equals(((PyTimeDelta) b).micros);
        }
        if (a instanceof PyTimezone && b instanceof PyTimezone) {
            return ((PyTimezone) a).offsetMinutes == ((PyTimezone) b).offsetMinutes;
        }
        if (a instanceof PyArray && b instanceof PyArray) {
            PyArray x = (PyArray) a, y = (PyArray) b;
            return x.typecode.equals(y.typecode)
                    && listEqual(interp, x.items, y.items, line, 0);
        }
        if (a instanceof PyPurePath && b instanceof PyPurePath) {
            return ((PyPurePath) a).path.equals(((PyPurePath) b).path);
        }
        if (a instanceof PyChainMap && b instanceof PyDict) {
            PyDict merged = chainMapMerged((PyChainMap) a, line);
            return valuesEqual(interp, merged, b, line);
        }
        if (b instanceof PyChainMap && a instanceof PyDict) {
            return nativeEquals(interp, b, a, line);
        }
        return null;
    }

    private static PyDict chainMapMerged(PyChainMap cm, int line) {
        PyDict merged = new PyDict();
        for (int i = cm.maps.size() - 1; i >= 0; i--) {
            PyDict m = cm.maps.get(i);
            for (int j = 0; j < m.size(); j++) {
                merged.put(m.keys.get(j), m.values.get(j), line);
            }
        }
        return merged;
    }

    private static Integer nativeCompare(Interp interp, Object a, Object b, int line) {
        if (isNumericValue(a) && isNumericValue(b)
                && (a instanceof PyFraction || b instanceof PyFraction
                        || a instanceof PyDecimal || b instanceof PyDecimal)) {
            return compareNumeric(interp, a, b, line);
        }
        if (a instanceof PyDateTime && b instanceof PyDateTime) {
            PyDateTime x = (PyDateTime) a, y = (PyDateTime) b;
            if ((x.tzOffsetMinutes == null) != (y.tzOffsetMinutes == null)) {
                throw new MiniError(line, "TypeError",
                        "لا يمكن مقارنة datetime بمنطقة زمنية مع آخر دونها");
            }
            return Long.compare(datetimeMicros(x), datetimeMicros(y));
        }
        if (a instanceof PyDate && b instanceof PyDate
                && !(a instanceof PyDateTime) && !(b instanceof PyDateTime)) {
            return ((PyDate) a).date.compareTo(((PyDate) b).date);
        }
        if (a instanceof PyTimeOfDay && b instanceof PyTimeOfDay) {
            return ((PyTimeOfDay) a).time.compareTo(((PyTimeOfDay) b).time);
        }
        if (a instanceof PyTimeDelta && b instanceof PyTimeDelta) {
            return ((PyTimeDelta) a).micros.compareTo(((PyTimeDelta) b).micros);
        }
        if (a instanceof PyBytes && b instanceof PyBytes) {
            byte[] x = ((PyBytes) a).data, y = ((PyBytes) b).data;
            int n = Math.min(x.length, y.length);
            for (int i = 0; i < n; i++) {
                int c = Integer.compare(x[i] & 0xFF, y[i] & 0xFF);
                if (c != 0) return c;
            }
            return Integer.compare(x.length, y.length);
        }
        if (a instanceof PyCmpKey && b instanceof PyCmpKey) {
            PyCmpKey x = (PyCmpKey) a, y = (PyCmpKey) b;
            List<Object> args = new ArrayList<Object>();
            args.add(x.value);
            args.add(y.value);
            Object r = callValue(interp, x.cmp, args, noKwargs(), line);
            long c = strictLong(r, line, "نتيجة cmp");
            return c < 0 ? -1 : c > 0 ? 1 : 0;
        }
        List<Object> seqA = a instanceof PyDeque ? ((PyDeque) a).items
                : a instanceof PyArray ? ((PyArray) a).items : null;
        List<Object> seqB = b instanceof PyDeque ? ((PyDeque) b).items
                : b instanceof PyArray ? ((PyArray) b).items : null;
        if (seqA != null && seqB != null
                && ((a instanceof PyDeque) == (b instanceof PyDeque))) {
            int n = Math.min(seqA.size(), seqB.size());
            for (int i = 0; i < n; i++) {
                if (!valuesEqual(interp, seqA.get(i), seqB.get(i), line)) {
                    return compareValues(interp, seqA.get(i), seqB.get(i), line);
                }
            }
            return Integer.compare(seqA.size(), seqB.size());
        }
        if (isNativeValue(a) || isNativeValue(b)) {
            throw new MiniError(line, "TypeError",
                    "لا يمكن مقارنة " + typeName(a) + " مع " + typeName(b));
        }
        return null;
    }

    private static String normalizePath(String path, boolean windows) {
        String sep = windows ? "\\" : "/";
        String p = windows ? path.replace('/', '\\') : path;
        boolean absolute = p.startsWith(sep);
        String drive = "";
        if (windows && p.length() >= 2 && p.charAt(1) == ':') {
            drive = p.substring(0, 2);
            p = p.substring(2);
            absolute = p.startsWith(sep);
        }
        List<String> parts = new ArrayList<String>();
        for (String part : p.split(windows ? "\\\\" : "/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!parts.isEmpty() && !parts.get(parts.size() - 1).equals("..")) {
                    parts.remove(parts.size() - 1);
                } else if (!absolute) {
                    parts.add(part);
                }
            } else {
                parts.add(part);
            }
        }
        StringBuilder sb = new StringBuilder(drive);
        if (absolute) sb.append(sep);
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(parts.get(i));
        }
        if (sb.length() == 0) return ".";
        if (absolute && parts.isEmpty()) return drive + sep;
        return sb.toString();
    }

    // ------------------------------------------------ native construction
    private static Object kwOr(Map<String, Object> kwargs, String name, Object fallback) {
        return kwargs.containsKey(name) ? kwargs.get(name) : fallback;
    }

    private static long longArgOr(Object v, long fallback, int line, String what) {
        return v == null ? fallback : strictLong(v, line, what);
    }

    private static PyDict dictFromArg(Interp interp, Object v, int line) {
        PyDict d = new PyDict();
        if (v instanceof PyDict) {
            PyDict src = (PyDict) v;
            for (int i = 0; i < src.size(); i++) d.put(src.keys.get(i), src.values.get(i), line);
            return d;
        }
        if (v instanceof PyChainMap) return chainMapMerged((PyChainMap) v, line);
        for (Object pair : materialize(interp, v, line)) {
            List<Object> kv = materialize(interp, pair, line);
            if (kv.size() != 2) {
                throw new MiniError(line, "ValueError",
                        "كل عنصر يجب أن يكون زوجًا (مفتاح، قيمة)");
            }
            d.put(kv.get(0), kv.get(1), line);
        }
        return d;
    }

    private static void fillCounter(Interp interp, PyCounter counter, Object v,
                                    boolean subtract, int line) {
        if (v == null) return;
        if (v instanceof PyDict) {
            PyDict src = (PyDict) v;
            for (int i = 0; i < src.size(); i++) {
                long delta = strictLong(src.values.get(i), line, "عدد Counter");
                addToCounter(counter, src.keys.get(i), subtract ? -delta : delta, line);
            }
            return;
        }
        for (Object item : materialize(interp, v, line)) {
            addToCounter(counter, item, subtract ? -1 : 1, line);
        }
    }

    private static void addToCounter(PyCounter counter, Object key, long delta, int line) {
        long current = counter.has(key, line)
                ? strictLong(counter.get(key, line), line, "عدد Counter") : 0;
        counter.put(key, current + delta, line);
    }

    private static Integer tzOffsetOf(Object tz, int line) {
        if (tz == null) return null;
        if (tz instanceof PyTimezone) return ((PyTimezone) tz).offsetMinutes;
        throw new MiniError(line, "TypeError",
                "tzinfo يجب أن يكون timezone من وحدة datetime في هذه المحاكاة");
    }

    private static String tzNameOf(Object tz) {
        return tz instanceof PyTimezone ? ((PyTimezone) tz).name : null;
    }

    private static Object constructNative(Interp interp, PyClass klass,
                                          List<Object> args,
                                          Map<String, Object> kwargs, int line) {
        String id = klass.nativeId;
        interp.step(line);
        if (id.startsWith("namedtuple:")) {
            Object fieldsObj = klass.attrs.get("__namedtuple_fields__");
            List<String> fields = new ArrayList<String>();
            if (fieldsObj instanceof PyTuple) {
                for (Object f : ((PyTuple) fieldsObj).items) fields.add((String) f);
            }
            List<Object> values = new ArrayList<Object>();
            for (int i = 0; i < fields.size(); i++) {
                if (i < args.size()) values.add(args.get(i));
                else if (kwargs.containsKey(fields.get(i))) values.add(kwargs.get(fields.get(i)));
                else {
                    throw new MiniError(line, "TypeError",
                            klass.name + "() ينقصه الوسيط «" + fields.get(i) + "»");
                }
            }
            if (args.size() > fields.size()) {
                throw new MiniError(line, "TypeError",
                        klass.name + "() وسائط كثيرة جدًا");
            }
            PyNamedTuple nt = new PyNamedTuple(klass.name, fields, values);
            nt.klass = klass;
            return nt;
        }
        if (klass.isExceptionClass()) {
            PyInstance inst = new PyInstance(klass);
            inst.fields.put("args", new PyTuple(args));
            return inst;
        }
        if ("Counter".equals(id)) {
            needArgsRange("Counter", args, 0, 1, line);
            PyCounter counter = new PyCounter();
            if (!args.isEmpty()) fillCounter(interp, counter, args.get(0), false, line);
            for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                addToCounter(counter, e.getKey(),
                        strictLong(e.getValue(), line, "عدد Counter"), line);
            }
            return counter;
        }
        if ("defaultdict".equals(id)) {
            PyDefaultDict dd = new PyDefaultDict();
            int start = 0;
            if (!args.isEmpty() && (args.get(0) == null
                    || args.get(0) instanceof PyFunction
                    || args.get(0) instanceof BuiltinFn
                    || args.get(0) instanceof BoundMethod
                    || args.get(0) instanceof PyClass
                    || args.get(0) instanceof PyType
                    || args.get(0) instanceof PyPartial)) {
                dd.factory = args.get(0);
                start = 1;
            }
            if (args.size() > start + 1) {
                throw new MiniError(line, "TypeError", "defaultdict وسائط كثيرة جدًا");
            }
            if (args.size() > start) {
                PyDict src = dictFromArg(interp, args.get(start), line);
                for (int i = 0; i < src.size(); i++) {
                    dd.put(src.keys.get(i), src.values.get(i), line);
                }
            }
            for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                dd.put(e.getKey(), e.getValue(), line);
            }
            return dd;
        }
        if ("OrderedDict".equals(id)) {
            needArgsRange("OrderedDict", args, 0, 1, line);
            PyOrderedDict od = new PyOrderedDict();
            if (!args.isEmpty()) {
                PyDict src = dictFromArg(interp, args.get(0), line);
                for (int i = 0; i < src.size(); i++) {
                    od.put(src.keys.get(i), src.values.get(i), line);
                }
            }
            for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                od.put(e.getKey(), e.getValue(), line);
            }
            return od;
        }
        if ("deque".equals(id)) {
            noKwargs("deque", kwargs, line, "maxlen");
            needArgsRange("deque", args, 0, 2, line);
            Integer maxlen = null;
            Object maxlenObj = args.size() == 2 ? args.get(1) : kwargs.get("maxlen");
            if (maxlenObj != null) {
                long ml = strictLong(maxlenObj, line, "maxlen");
                if (ml < 0) throw new MiniError(line, "ValueError", "maxlen سالب");
                checkCollectionSize((int) Math.min(ml, Integer.MAX_VALUE), line);
                maxlen = (int) ml;
            }
            List<Object> items = args.isEmpty() ? new ArrayList<Object>()
                    : materialize(interp, args.get(0), line);
            PyDeque dq = new PyDeque(items, maxlen);
            trimDeque(dq);
            return dq;
        }
        if ("ChainMap".equals(id)) {
            noKwargs("ChainMap", kwargs, line);
            PyChainMap cm = new PyChainMap();
            if (args.isEmpty()) {
                cm.maps.add(new PyDict());
            } else {
                for (Object a : args) {
                    if (a instanceof PyDict) cm.maps.add((PyDict) a);
                    else if (a instanceof PyChainMap) cm.maps.add(chainMapMerged((PyChainMap) a, line));
                    else {
                        throw new MiniError(line, "TypeError",
                                "ChainMap تحتاج قواميس");
                    }
                }
            }
            return cm;
        }
        if ("Fraction".equals(id)) {
            if (args.size() == 2) {
                noKwargs("Fraction", kwargs, line);
                BigInteger num = bigIntegerArg(args.get(0), line);
                BigInteger den = bigIntegerArg(args.get(1), line);
                return makeFraction(num, den, line);
            }
            needArgsRange("Fraction", args, 0, 1, line);
            if (args.isEmpty()) {
                Object num = kwOr(kwargs, "numerator", 0L);
                Object den = kwOr(kwargs, "denominator", 1L);
                return makeFraction(bigIntegerArg(num, line), bigIntegerArg(den, line), line);
            }
            Object v = args.get(0);
            if (v instanceof String) return parseFractionString((String) v, line);
            return toFraction(v, line);
        }
        if ("Decimal".equals(id)) {
            noKwargs("Decimal", kwargs, line, "context");
            needArgsRange("Decimal", args, 0, 1, line);
            if (args.isEmpty()) return new PyDecimal(BigDecimal.ZERO);
            Object v = args.get(0);
            if (v instanceof PyDecimal) return v;
            if (v instanceof String) return new PyDecimal(decimalFromString((String) v, line));
            if (v instanceof Long || v instanceof Boolean) {
                return new PyDecimal(BigDecimal.valueOf(toLong(v, line, "العدد")));
            }
            if (v instanceof Double) {
                double d = (Double) v;
                if (!Double.isFinite(d)) {
                    throw new MiniError(line, "InvalidOperation",
                            "Decimal لما لا نهاية وNaN غير مدعوم في هذه المحاكاة الجزئية");
                }
                return checkedDecimal(new BigDecimal(d), line);
            }
            if (v instanceof PyTuple) {
                List<Object> parts = ((PyTuple) v).items;
                if (parts.size() != 3) {
                    throw new MiniError(line, "TypeError",
                            "Decimal من tuple تحتاج (sign, digits, exponent)");
                }
                long sign = strictLong(parts.get(0), line, "sign");
                List<Object> digits = materialize(interp, parts.get(1), line);
                StringBuilder sb = new StringBuilder();
                if (sign != 0) sb.append('-');
                if (digits.isEmpty()) sb.append('0');
                for (Object digit : digits) {
                    long d = strictLong(digit, line, "رقم Decimal");
                    if (d < 0 || d > 9) {
                        throw new MiniError(line, "ValueError", "رقم Decimal خارج 0..9");
                    }
                    sb.append(d);
                }
                long exp = strictLong(parts.get(2), line, "exponent");
                return new PyDecimal(decimalFromString(sb + "E" + exp, line));
            }
            throw new MiniError(line, "TypeError",
                    "لا يمكن تحويل " + typeName(v) + " إلى Decimal");
        }
        if ("date".equals(id)) {
            needArgs("date", args, 3, line);
            noKwargs("date", kwargs, line);
            try {
                LocalDate d = LocalDate.of(
                        (int) strictLong(args.get(0), line, "السنة"),
                        (int) strictLong(args.get(1), line, "الشهر"),
                        (int) strictLong(args.get(2), line, "اليوم"));
                checkDateYear(d.getYear(), line);
                return new PyDate(d);
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "تاريخ غير صالح: " + e.getMessage());
            }
        }
        if ("datetime".equals(id)) {
            needArgsRange("datetime", args, 3, 8, line);
            noKwargs("datetime", kwargs, line, "tzinfo", "fold",
                    "year", "month", "day", "hour", "minute", "second", "microsecond");
            try {
                int year = (int) longArgOr(args.size() > 0 ? args.get(0)
                        : kwargs.get("year"), 0, line, "السنة");
                int month = (int) longArgOr(args.size() > 1 ? args.get(1)
                        : kwargs.get("month"), 0, line, "الشهر");
                int day = (int) longArgOr(args.size() > 2 ? args.get(2)
                        : kwargs.get("day"), 0, line, "اليوم");
                int hour = (int) longArgOr(args.size() > 3 ? args.get(3)
                        : kwargs.get("hour"), 0, line, "الساعة");
                int minute = (int) longArgOr(args.size() > 4 ? args.get(4)
                        : kwargs.get("minute"), 0, line, "الدقيقة");
                int second = (int) longArgOr(args.size() > 5 ? args.get(5)
                        : kwargs.get("second"), 0, line, "الثانية");
                int micro = (int) longArgOr(args.size() > 6 ? args.get(6)
                        : kwargs.get("microsecond"), 0, line, "الميكروثانية");
                Object tz = args.size() > 7 ? args.get(7) : kwargs.get("tzinfo");
                LocalDateTime dt = LocalDateTime.of(year, month, day, hour, minute,
                        second, micro * 1000);
                checkDateYear(year, line);
                return new PyDateTime(dt, tzOffsetOf(tz, line), tzNameOf(tz));
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError",
                        "تاريخ ووقت غير صالح: " + e.getMessage());
            }
        }
        if ("time".equals(id)) {
            needArgsRange("time", args, 0, 5, line);
            noKwargs("time", kwargs, line, "tzinfo", "fold",
                    "hour", "minute", "second", "microsecond");
            try {
                int hour = (int) longArgOr(args.size() > 0 ? args.get(0)
                        : kwargs.get("hour"), 0, line, "الساعة");
                int minute = (int) longArgOr(args.size() > 1 ? args.get(1)
                        : kwargs.get("minute"), 0, line, "الدقيقة");
                int second = (int) longArgOr(args.size() > 2 ? args.get(2)
                        : kwargs.get("second"), 0, line, "الثانية");
                int micro = (int) longArgOr(args.size() > 3 ? args.get(3)
                        : kwargs.get("microsecond"), 0, line, "الميكروثانية");
                Object tz = args.size() > 4 ? args.get(4) : kwargs.get("tzinfo");
                return new PyTimeOfDay(LocalTime.of(hour, minute, second, micro * 1000),
                        tzOffsetOf(tz, line), tzNameOf(tz));
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "وقت غير صالح: " + e.getMessage());
            }
        }
        if ("timedelta".equals(id)) {
            needArgsRange("timedelta", args, 0, 1, line);
            noKwargs("timedelta", kwargs, line, "days", "seconds", "microseconds",
                    "milliseconds", "minutes", "hours", "weeks");
            double days = args.isEmpty() ? 0 : numericArg(args.get(0), line, "days");
            double totalDays = days
                    + numericKw(kwargs, "weeks", line) * 7.0
                    + numericKw(kwargs, "days", line);
            double totalSeconds = numericKw(kwargs, "hours", line) * 3600.0
                    + numericKw(kwargs, "minutes", line) * 60.0
                    + numericKw(kwargs, "seconds", line);
            double totalMicros = totalDays * 86400.0 * 1000000.0
                    + totalSeconds * 1000000.0
                    + numericKw(kwargs, "milliseconds", line) * 1000.0
                    + numericKw(kwargs, "microseconds", line);
            if (!Double.isFinite(totalMicros) || Math.abs(totalMicros) > 8.64e19) {
                throw new MiniError(line, "OverflowError", "timedelta خارج النطاق المدعوم");
            }
            return timedeltaFromMicros(
                    BigInteger.valueOf(Math.round(totalMicros)), line);
        }
        if ("timezone".equals(id)) {
            needArgsRange("timezone", args, 1, 2, line);
            noKwargs("timezone", kwargs, line);
            if (!(args.get(0) instanceof PyTimeDelta)) {
                throw new MiniError(line, "TypeError", "timezone تحتاج timedelta");
            }
            long minutes = ((PyTimeDelta) args.get(0)).micros.longValue() / 60000000L;
            if (minutes < -1439 || minutes > 1439) {
                throw new MiniError(line, "ValueError",
                        "إزاحة المنطقة الزمنية يجب أن تكون أقل من يوم");
            }
            String name = args.size() == 2 ? stringArg(args.get(1), line, "اسم المنطقة")
                    : null;
            return new PyTimezone((int) minutes, name);
        }
        if ("Template".equals(id)) {
            needArgs("Template", args, 1, line);
            noKwargs("Template", kwargs, line);
            return new PyTemplate(stringArg(args.get(0), line, "قالب Template"));
        }
        if ("TextWrapper".equals(id)) {
            needArgsRange("TextWrapper", args, 0, 0, line);
            PyTextWrapper w = new PyTextWrapper();
            applyTextWrapperKwargs(w, kwargs, line);
            return w;
        }
        if ("array".equals(id)) {
            needArgsRange("array", args, 1, 2, line);
            noKwargs("array", kwargs, line);
            String typecode = stringArg(args.get(0), line, "typecode");
            validateArrayTypecode(typecode, line);
            PyArray array = new PyArray(typecode);
            if (args.size() == 2) fillArray(interp, array, args.get(1), line);
            return array;
        }
        if ("PurePath".equals(id) || "PurePosixPath".equals(id)
                || "PureWindowsPath".equals(id)) {
            noKwargs(id, kwargs, line);
            boolean windows = "PureWindowsPath".equals(id);
            StringBuilder sb = new StringBuilder();
            for (Object a : args) {
                String part = a instanceof PyPurePath ? ((PyPurePath) a).path
                        : stringArg(a, line, "جزء المسار");
                if (sb.length() > 0 && !part.startsWith("/") && !part.startsWith("\\")) {
                    sb.append(windows ? "\\" : "/");
                }
                sb.append(part);
            }
            String path = sb.length() == 0 ? "." : normalizePath(sb.toString(), windows);
            checkStringLength(path, line);
            return new PyPurePath(path, windows);
        }
        if ("Context".equals(id)) {
            PyDecimalContext ctx = new PyDecimalContext();
            Object prec = args.size() > 0 ? args.get(0) : kwargs.get("prec");
            if (prec != null) ctx.prec = (int) strictLong(prec, line, "prec");
            Object rounding = args.size() > 1 ? args.get(1) : kwargs.get("rounding");
            if (rounding != null) setDecimalRounding(ctx,
                    stringArg(rounding, line, "rounding"), line);
            if (ctx.prec < 1 || ctx.prec > 100) {
                throw new MiniError(line, "ValueError", "prec يجب أن يكون 1..100 هنا");
            }
            return ctx;
        }
        if ("partial".equals(id)) {
            if (args.isEmpty()) {
                throw new MiniError(line, "TypeError", "partial تحتاج دالة");
            }
            return new PyPartial(args.get(0),
                    new ArrayList<Object>(args.subList(1, args.size())),
                    new LinkedHashMap<String, Object>(kwargs));
        }
        if ("Pattern".equals(id) || "Match".equals(id)) {
            throw new MiniError(line, "TypeError",
                    id + " لا يُنشأ مباشرة؛ استخدم re.compile ونتائج البحث");
        }
        throw new MiniError(line, "TypeError",
                "إنشاء «" + klass.name + "» غير مدعوم في هذه المحاكاة");
    }

    private static double numericKw(Map<String, Object> kwargs, String name, int line) {
        return kwargs.containsKey(name) ? numericArg(kwargs.get(name), line, name) : 0.0;
    }

    private static BigInteger bigIntegerArg(Object v, int line) {
        if (v instanceof Long || v instanceof Boolean) {
            return BigInteger.valueOf(toLong(v, line, "العدد"));
        }
        throw new MiniError(line, "TypeError", "يجب أن يكون عددًا صحيحًا");
    }

    private static PyFraction parseFractionString(String text, int line) {
        String t = text.trim().replace("_", "");
        int slash = t.indexOf('/');
        try {
            if (slash >= 0) {
                BigInteger num = new BigInteger(t.substring(0, slash).trim());
                BigInteger den = new BigInteger(t.substring(slash + 1).trim());
                return makeFraction(num, den, line);
            }
            return fractionFromDecimal(decimalFromString(t, line), line);
        } catch (NumberFormatException e) {
            throw new MiniError(line, "ValueError",
                    "نص Fraction غير صالح: «" + text + "»");
        }
    }

    private static void setDecimalRounding(PyDecimalContext ctx, String name, int line) {
        String n = name.trim().toUpperCase(Locale.US);
        if (!n.startsWith("ROUND_")) n = "ROUND_" + n;
        if ("ROUND_HALF_EVEN".equals(n)) ctx.rounding = RoundingMode.HALF_EVEN;
        else if ("ROUND_HALF_UP".equals(n)) ctx.rounding = RoundingMode.HALF_UP;
        else if ("ROUND_HALF_DOWN".equals(n)) ctx.rounding = RoundingMode.HALF_DOWN;
        else if ("ROUND_UP".equals(n)) ctx.rounding = RoundingMode.UP;
        else if ("ROUND_DOWN".equals(n)) ctx.rounding = RoundingMode.DOWN;
        else if ("ROUND_CEILING".equals(n)) ctx.rounding = RoundingMode.CEILING;
        else if ("ROUND_FLOOR".equals(n)) ctx.rounding = RoundingMode.FLOOR;
        else if ("ROUND_05UP".equals(n)) ctx.rounding = RoundingMode.HALF_UP;
        else {
            throw new MiniError(line, "ValueError",
                    "وضع تقريب Decimal غير مدعوم: " + name);
        }
        ctx.roundingName = n;
    }

    private static void validateArrayTypecode(String typecode, int line) {
        if (typecode.length() != 1 || "bBhHiIlLqQfd".indexOf(typecode.charAt(0)) < 0) {
            throw new MiniError(line, "ValueError",
                    "typecode غير مدعوم: «" + typecode + "» (المدعوم b B h H i I l L q Q f d)");
        }
    }

    private static Object arrayValue(String typecode, Object v, int line) {
        char tc = typecode.charAt(0);
        if (tc == 'f' || tc == 'd') return numericArg(v, line, "عنصر array");
        long n = strictLong(v, line, "عنصر array");
        long min, max;
        switch (tc) {
            case 'b': min = -128; max = 127; break;
            case 'B': min = 0; max = 255; break;
            case 'h': min = -32768; max = 32767; break;
            case 'H': min = 0; max = 65535; break;
            case 'i': case 'l': min = Integer.MIN_VALUE; max = Integer.MAX_VALUE; break;
            case 'I': case 'L': min = 0; max = 4294967295L; break;
            case 'q': min = Long.MIN_VALUE; max = Long.MAX_VALUE; break;
            default: min = 0; max = Long.MAX_VALUE; break;
        }
        if (n < min || n > max) {
            throw new MiniError(line, "OverflowError",
                    "قيمة array خارج نطاق النوع " + typecode);
        }
        return n;
    }

    private static void fillArray(Interp interp, PyArray array, Object v, int line) {
        if (v instanceof PyBytes) {
            for (byte b : ((PyBytes) v).data) {
                array.items.add(arrayValue(array.typecode, (long) (b & 0xFF), line));
                checkCollectionSize(array.items.size(), line);
            }
            return;
        }
        for (Object item : materialize(interp, v, line)) {
            array.items.add(arrayValue(array.typecode, item, line));
            checkCollectionSize(array.items.size(), line);
        }
    }

    private static void applyTextWrapperKwargs(PyTextWrapper w,
                                               Map<String, Object> kwargs, int line) {
        for (Map.Entry<String, Object> e : kwargs.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if ("width".equals(k)) w.width = (int) strictLong(v, line, "width");
            else if ("initial_indent".equals(k)) w.initialIndent = stringArg(v, line, k);
            else if ("subsequent_indent".equals(k)) w.subsequentIndent = stringArg(v, line, k);
            else if ("expand_tabs".equals(k)) w.expandTabs = truthy(null, v, line);
            else if ("replace_whitespace".equals(k)) w.replaceWhitespace = truthy(null, v, line);
            else if ("fix_sentence_endings".equals(k)) w.fixSentenceEndings = truthy(null, v, line);
            else if ("break_long_words".equals(k)) w.breakLongWords = truthy(null, v, line);
            else if ("drop_whitespace".equals(k)) w.dropWhitespace = truthy(null, v, line);
            else if ("break_on_hyphens".equals(k)) w.breakOnHyphens = truthy(null, v, line);
            else if ("tabsize".equals(k)) w.tabsize = (int) strictLong(v, line, "tabsize");
            else if ("max_lines".equals(k)) {
                w.maxLines = v == null ? null : (int) strictLong(v, line, "max_lines");
            } else if ("placeholder".equals(k)) w.placeholder = stringArg(v, line, k);
            else {
                throw new MiniError(line, "TypeError",
                        "TextWrapper لا يعرف الوسيط «" + k + "»");
            }
        }
        if (w.width <= 0 || w.width > MAX_STRING_CHARS) {
            throw new MiniError(line, "ValueError", "width يجب أن يكون موجبًا ومعقولًا");
        }
        if (w.tabsize < 0 || w.tabsize > 100) {
            throw new MiniError(line, "ValueError", "tabsize خارج النطاق");
        }
    }

    // ------------------------------------------------ date/time formatting
    private static final String[] WEEKDAY_NAMES = {
            "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"};
    private static final String[] WEEKDAY_SHORT = {
            "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    private static final String[] MONTH_NAMES = {
            "January", "February", "March", "April", "May", "June", "July",
            "August", "September", "October", "November", "December"};
    private static final String[] MONTH_SHORT = {
            "Jan", "Feb", "Mar", "Apr", "May", "Jun",
            "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};

    private static String strftimeFormat(String fmt, LocalDate date, LocalTime time,
                                         Integer tzOffsetMinutes, int line) {
        checkStringLength(fmt, line);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c != '%' || i + 1 >= fmt.length()) {
                sb.append(c);
                continue;
            }
            char code = fmt.charAt(++i);
            switch (code) {
                case '%': sb.append('%'); break;
                case 'Y': appendPadded(sb, date == null ? 1900 : date.getYear(), 4); break;
                case 'y': appendPadded(sb, (date == null ? 1900 : date.getYear()) % 100, 2); break;
                case 'm': appendPadded(sb, date == null ? 1 : date.getMonthValue(), 2); break;
                case 'd': appendPadded(sb, date == null ? 1 : date.getDayOfMonth(), 2); break;
                case 'e': {
                    int d = date == null ? 1 : date.getDayOfMonth();
                    if (d < 10) sb.append(' ');
                    sb.append(d);
                    break;
                }
                case 'H': appendPadded(sb, time == null ? 0 : time.getHour(), 2); break;
                case 'I': {
                    int h = time == null ? 0 : time.getHour() % 12;
                    appendPadded(sb, h == 0 ? 12 : h, 2);
                    break;
                }
                case 'M': appendPadded(sb, time == null ? 0 : time.getMinute(), 2); break;
                case 'S': appendPadded(sb, time == null ? 0 : time.getSecond(), 2); break;
                case 'f': appendPadded(sb, time == null ? 0 : time.getNano() / 1000, 6); break;
                case 'p': sb.append(time != null && time.getHour() >= 12 ? "PM" : "AM"); break;
                case 'A': sb.append(WEEKDAY_NAMES[date == null ? 0
                        : date.getDayOfWeek().getValue() - 1]); break;
                case 'a': sb.append(WEEKDAY_SHORT[date == null ? 0
                        : date.getDayOfWeek().getValue() - 1]); break;
                case 'B': sb.append(MONTH_NAMES[date == null ? 0
                        : date.getMonthValue() - 1]); break;
                case 'b': case 'h': sb.append(MONTH_SHORT[date == null ? 0
                        : date.getMonthValue() - 1]); break;
                case 'j': appendPadded(sb, date == null ? 1 : date.getDayOfYear(), 3); break;
                case 'w': sb.append(date == null ? 1 : date.getDayOfWeek().getValue() % 7); break;
                case 'u': sb.append(date == null ? 1 : date.getDayOfWeek().getValue()); break;
                case 'U': case 'W': case 'V': {
                    int week = date == null ? 1
                            : (date.getDayOfYear() - 1) / 7 + 1;
                    appendPadded(sb, week, 2);
                    break;
                }
                case 'G': appendPadded(sb, date == null ? 1900 : date.getYear(), 4); break;
                case 'z': sb.append(tzOffsetMinutes == null ? ""
                        : tzSuffix(tzOffsetMinutes).replace(":", "")); break;
                case 'Z': sb.append(tzOffsetMinutes == null ? ""
                        : "UTC" + tzSuffix(tzOffsetMinutes)); break;
                case 'c': sb.append(strftimeFormat("%a %b %e %H:%M:%S %Y",
                        date, time, tzOffsetMinutes, line)); break;
                case 'x': sb.append(strftimeFormat("%m/%d/%y",
                        date, time, tzOffsetMinutes, line)); break;
                case 'X': sb.append(strftimeFormat("%H:%M:%S",
                        date, time, tzOffsetMinutes, line)); break;
                default:
                    throw new MiniError(line, "ValueError",
                            "رمز strftime غير مدعوم: %" + code);
            }
            if (sb.length() > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح");
            }
        }
        return sb.toString();
    }

    private static LocalDateTime strptimeParse(String text, String fmt, int line) {
        int year = 1900, month = 1, day = 1, hour = 0, minute = 0, second = 0, micro = 0;
        boolean pm = false, am = false, hour12 = false;
        int ti = 0;
        for (int fi = 0; fi < fmt.length(); fi++) {
            char fc = fmt.charAt(fi);
            if (fc != '%') {
                if (Character.isWhitespace(fc)) {
                    while (ti < text.length() && Character.isWhitespace(text.charAt(ti))) ti++;
                } else {
                    if (ti >= text.length() || text.charAt(ti) != fc) {
                        throw new MiniError(line, "ValueError",
                                "النص لا يطابق صيغة strptime");
                    }
                    ti++;
                }
                continue;
            }
            if (fi + 1 >= fmt.length()) break;
            char code = fmt.charAt(++fi);
            if (code == '%') {
                if (ti >= text.length() || text.charAt(ti) != '%') {
                    throw new MiniError(line, "ValueError", "النص لا يطابق صيغة strptime");
                }
                ti++;
                continue;
            }
            if (code == 'A' || code == 'a' || code == 'B' || code == 'b' || code == 'h'
                    || code == 'p') {
                int start = ti;
                while (ti < text.length() && Character.isLetter(text.charAt(ti))) ti++;
                String word = text.substring(start, ti);
                if (code == 'B' || code == 'b' || code == 'h') {
                    month = 0;
                    for (int m = 0; m < 12; m++) {
                        if (MONTH_NAMES[m].equalsIgnoreCase(word)
                                || MONTH_SHORT[m].equalsIgnoreCase(word)) month = m + 1;
                    }
                    if (month == 0) {
                        throw new MiniError(line, "ValueError", "اسم شهر غير معروف: " + word);
                    }
                } else if (code == 'p') {
                    if (word.equalsIgnoreCase("PM")) pm = true;
                    else if (word.equalsIgnoreCase("AM")) am = true;
                    else throw new MiniError(line, "ValueError", "AM/PM غير صالحة");
                }
                continue;
            }
            int maxDigits = code == 'Y' ? 4 : code == 'f' ? 6 : code == 'j' ? 3 : 2;
            int start = ti;
            while (ti < text.length() && Character.isDigit(text.charAt(ti))
                    && ti - start < maxDigits) ti++;
            if (start == ti) {
                throw new MiniError(line, "ValueError", "النص لا يطابق صيغة strptime");
            }
            int value = Integer.parseInt(text.substring(start, ti));
            switch (code) {
                case 'Y': year = value; break;
                case 'y': year = value <= 68 ? 2000 + value : 1900 + value; break;
                case 'm': month = value; break;
                case 'd': case 'e': day = value; break;
                case 'H': hour = value; break;
                case 'I': hour = value % 12; hour12 = true; break;
                case 'M': minute = value; break;
                case 'S': second = value; break;
                case 'f': {
                    String digits = text.substring(start, ti);
                    while (digits.length() < 6) digits += "0";
                    micro = Integer.parseInt(digits);
                    break;
                }
                case 'j': {
                    LocalDate d = LocalDate.of(year, 1, 1).plusDays(value - 1L);
                    month = d.getMonthValue();
                    day = d.getDayOfMonth();
                    break;
                }
                default:
                    throw new MiniError(line, "ValueError",
                            "رمز strptime غير مدعوم: %" + code);
            }
        }
        while (ti < text.length() && Character.isWhitespace(text.charAt(ti))) ti++;
        if (ti != text.length()) {
            throw new MiniError(line, "ValueError", "بقيت أحرف غير مقروءة في strptime");
        }
        if (hour12 && pm) hour += 12;
        if (hour12 && am && hour == 12) hour = 0;
        try {
            return LocalDateTime.of(year, month, day, hour, minute, second, micro * 1000);
        } catch (DateTimeException e) {
            throw new MiniError(line, "ValueError", "تاريخ غير صالح: " + e.getMessage());
        }
    }

    private static PyDateTime datetimeFromTimestamp(double ts, Integer tzOffset,
                                                    String tzName, int line) {
        if (!Double.isFinite(ts) || ts < -62135596800.0 || ts > 253402300799.0) {
            throw new MiniError(line, "OverflowError", "الطابع الزمني خارج النطاق");
        }
        long seconds = (long) Math.floor(ts);
        long micros = Math.round((ts - seconds) * 1000000.0);
        if (micros >= 1000000L) { seconds++; micros -= 1000000L; }
        LocalDateTime utc = LocalDateTime.ofEpochSecond(seconds, (int) (micros * 1000),
                ZoneOffset.UTC);
        LocalDateTime local = tzOffset == null ? utc : utc.plusMinutes(tzOffset);
        checkDateYear(local.getYear(), line);
        return new PyDateTime(local, tzOffset, tzName);
    }

    private static Object callNativeClassMethod(Interp interp, String id,
                                                List<Object> args,
                                                Map<String, Object> kwargs, int line) {
        interp.step(line);
        if ("Fraction.from_float".equals(id) || "Fraction.from_decimal".equals(id)) {
            needArgs(id, args, 1, line);
            noKwargs(id, kwargs, line);
            return toFraction(args.get(0), line);
        }
        if ("Decimal.from_float".equals(id) || "Decimal.from_number".equals(id)) {
            needArgs(id, args, 1, line);
            noKwargs(id, kwargs, line);
            Object v = args.get(0);
            if (v instanceof PyDecimal) return v;
            if (v instanceof Long || v instanceof Boolean) {
                return new PyDecimal(BigDecimal.valueOf(toLong(v, line, "العدد")));
            }
            double d = numericArg(v, line, "وسيط Decimal.from_float");
            if (!Double.isFinite(d)) {
                throw new MiniError(line, "InvalidOperation",
                        "Decimal لما لا نهاية وNaN غير مدعوم في هذه المحاكاة الجزئية");
            }
            return checkedDecimal(new BigDecimal(d), line);
        }
        if ("date.today".equals(id) || "datetime.today".equals(id)
                || "datetime.now".equals(id) || "datetime.utcnow".equals(id)) {
            noKwargs(id, kwargs, line, "tz");
            if ("date.today".equals(id)) {
                needArgs(id, args, 0, line);
                return new PyDate(LocalDate.now());
            }
            Object tz = args.isEmpty() ? kwargs.get("tz") : args.get(0);
            if ("datetime.utcnow".equals(id)) {
                needArgs(id, args, 0, line);
                return new PyDateTime(LocalDateTime.now(ZoneOffset.UTC), null, null);
            }
            if (tz != null) {
                Integer offset = tzOffsetOf(tz, line);
                LocalDateTime utc = LocalDateTime.now(ZoneOffset.UTC);
                return new PyDateTime(utc.plusMinutes(offset), offset, tzNameOf(tz));
            }
            return new PyDateTime(LocalDateTime.now(), null, null);
        }
        if ("date.fromisoformat".equals(id)) {
            needArgs(id, args, 1, line);
            noKwargs(id, kwargs, line);
            try {
                LocalDate d = LocalDate.parse(stringArg(args.get(0), line, "نص التاريخ"));
                checkDateYear(d.getYear(), line);
                return new PyDate(d);
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "تاريخ ISO غير صالح");
            }
        }
        if ("datetime.fromisoformat".equals(id)) {
            needArgs(id, args, 1, line);
            noKwargs(id, kwargs, line);
            String text = stringArg(args.get(0), line, "نص التاريخ والوقت").trim();
            Integer offset = null;
            String body = text.replace(' ', 'T');
            try {
                if (body.endsWith("Z") || body.endsWith("z")) {
                    offset = 0;
                    body = body.substring(0, body.length() - 1);
                } else {
                    int plus = body.lastIndexOf('+');
                    int minus = body.lastIndexOf('-');
                    int signAt = Math.max(plus, minus);
                    if (signAt > 10) {
                        String suffix = body.substring(signAt);
                        body = body.substring(0, signAt);
                        String[] parts = suffix.substring(1).split(":");
                        int oh = Integer.parseInt(parts[0]);
                        int om = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
                        offset = (oh * 60 + om) * (suffix.charAt(0) == '-' ? -1 : 1);
                    }
                }
                if (body.length() == 10) body += "T00:00:00";
                LocalDateTime dt = LocalDateTime.parse(body);
                checkDateYear(dt.getYear(), line);
                return new PyDateTime(dt, offset, null);
            } catch (RuntimeException e) {
                if (e instanceof MiniError) throw (MiniError) e;
                throw new MiniError(line, "ValueError", "تاريخ ووقت ISO غير صالح");
            }
        }
        if ("time.fromisoformat".equals(id)) {
            needArgs(id, args, 1, line);
            noKwargs(id, kwargs, line);
            try {
                return new PyTimeOfDay(
                        LocalTime.parse(stringArg(args.get(0), line, "نص الوقت")),
                        null, null);
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "وقت ISO غير صالح");
            }
        }
        if ("date.fromordinal".equals(id) || "datetime.fromordinal".equals(id)) {
            needArgs(id, args, 1, line);
            noKwargs(id, kwargs, line);
            long ordinal = strictLong(args.get(0), line, "ordinal");
            if (ordinal < 1 || ordinal > 3652059L) {
                throw new MiniError(line, "ValueError", "ordinal خارج النطاق");
            }
            LocalDate d = LocalDate.of(1, 1, 1).plusDays(ordinal - 1);
            if ("date.fromordinal".equals(id)) return new PyDate(d);
            return new PyDateTime(d.atStartOfDay(), null, null);
        }
        if ("date.fromtimestamp".equals(id) || "datetime.fromtimestamp".equals(id)
                || "datetime.utcfromtimestamp".equals(id)) {
            needArgsRange(id, args, 1, 2, line);
            noKwargs(id, kwargs, line, "tz");
            double ts = numericArg(args.get(0), line, "الطابع الزمني");
            Object tz = args.size() == 2 ? args.get(1) : kwargs.get("tz");
            Integer offset = tzOffsetOf(tz, line);
            PyDateTime dt = datetimeFromTimestamp(ts, offset, tzNameOf(tz), line);
            if ("date.fromtimestamp".equals(id)) return new PyDate(dt.dt.toLocalDate());
            return dt;
        }
        if ("datetime.strptime".equals(id)) {
            needArgs(id, args, 2, line);
            noKwargs(id, kwargs, line);
            return new PyDateTime(strptimeParse(
                    stringArg(args.get(0), line, "النص"),
                    stringArg(args.get(1), line, "الصيغة"), line), null, null);
        }
        if ("datetime.combine".equals(id)) {
            needArgsRange(id, args, 2, 3, line);
            noKwargs(id, kwargs, line, "tzinfo");
            if (!(args.get(0) instanceof PyDate) || !(args.get(1) instanceof PyTimeOfDay)) {
                throw new MiniError(line, "TypeError", "combine تحتاج date و time");
            }
            LocalDate d = args.get(0) instanceof PyDateTime
                    ? ((PyDateTime) args.get(0)).dt.toLocalDate()
                    : ((PyDate) args.get(0)).date;
            PyTimeOfDay t = (PyTimeOfDay) args.get(1);
            Object tz = args.size() == 3 ? args.get(2) : kwargs.get("tzinfo");
            Integer offset = tz != null ? tzOffsetOf(tz, line) : t.tzOffsetMinutes;
            return new PyDateTime(LocalDateTime.of(d, t.time), offset,
                    tz != null ? tzNameOf(tz) : t.tzName);
        }
        if ("bytes.fromhex".equals(id) || "bytearray.fromhex".equals(id)) {
            needArgs(id, args, 1, line);
            noKwargs(id, kwargs, line);
            String hex = stringArg(args.get(0), line, "نص hex").replace(" ", "");
            if (hex.length() % 2 != 0) {
                throw new MiniError(line, "ValueError", "نص hex فردي الطول");
            }
            checkCollectionSize(hex.length() / 2, line);
            byte[] data = new byte[hex.length() / 2];
            try {
                for (int i = 0; i < data.length; i++) {
                    data[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                }
            } catch (NumberFormatException e) {
                throw new MiniError(line, "ValueError", "نص hex غير صالح");
            }
            return id.startsWith("bytearray") ? new PyByteArray(data) : new PyBytes(data);
        }
        if ("dict.fromkeys".equals(id)) {
            needArgsRange(id, args, 1, 2, line);
            noKwargs(id, kwargs, line);
            PyDict d = new PyDict();
            Object value = args.size() == 2 ? args.get(1) : null;
            for (Object key : materialize(interp, args.get(0), line)) {
                d.put(key, value, line);
            }
            return d;
        }
        if ("str.maketrans".equals(id)) {
            PyDict table = new PyDict();
            if (args.size() == 1 && args.get(0) instanceof PyDict) {
                PyDict src = (PyDict) args.get(0);
                for (int i = 0; i < src.size(); i++) {
                    Object k = src.keys.get(i);
                    long code = k instanceof String
                            ? ((String) k).codePointAt(0)
                            : strictLong(k, line, "مفتاح maketrans");
                    table.put(code, src.values.get(i), line);
                }
                return table;
            }
            needArgsRange(id, args, 2, 3, line);
            String from = stringArg(args.get(0), line, "from");
            String to = stringArg(args.get(1), line, "to");
            int[] fromCps = from.codePoints().toArray();
            int[] toCps = to.codePoints().toArray();
            if (fromCps.length != toCps.length) {
                throw new MiniError(line, "ValueError",
                        "maketrans: النصان مختلفا الطول");
            }
            for (int i = 0; i < fromCps.length; i++) {
                table.put((long) fromCps[i], (long) toCps[i], line);
            }
            if (args.size() == 3) {
                String delete = stringArg(args.get(2), line, "delete");
                for (int cp : delete.codePoints().toArray()) table.put((long) cp, null, line);
            }
            return table;
        }
        if ("int.from_bytes".equals(id)) {
            needArgsRange(id, args, 2, 3, line);
            noKwargs(id, kwargs, line, "signed");
            PyBytes bytes = toBytesValue(interp, args.get(0), line);
            String order = stringArg(args.get(1), line, "byteorder");
            boolean signed = args.size() == 3
                    ? truthy(interp, args.get(2), line)
                    : kwargs.containsKey("signed") && truthy(interp, kwargs.get("signed"), line);
            return bytesToLong(bytes.data, order, signed, line);
        }
        throw new MiniError(line, "AttributeError", "طريقة فئة غير مدعومة: " + id);
    }

    private static long bytesToLong(byte[] data, String order, boolean signed, int line) {
        if (data.length > 8) {
            throw new MiniError(line, "OverflowError",
                    "العدد أكبر من نطاق int المدعوم هنا (8 بايتات)");
        }
        long value = 0;
        if ("big".equals(order)) {
            for (byte b : data) value = (value << 8) | (b & 0xFFL);
        } else if ("little".equals(order)) {
            for (int i = data.length - 1; i >= 0; i--) {
                value = (value << 8) | (data[i] & 0xFFL);
            }
        } else {
            throw new MiniError(line, "ValueError", "byteorder يجب أن يكون big أو little");
        }
        if (signed && data.length > 0 && data.length < 8) {
            int signByte = "big".equals(order) ? data[0] : data[data.length - 1];
            if ((signByte & 0x80) != 0) value -= 1L << (data.length * 8);
        }
        return value;
    }

    private static Object nativeClassAttr(String nativeId, String name, int line) {
        if ("date".equals(nativeId) || "datetime".equals(nativeId)) {
            if ("min".equals(name)) {
                return "date".equals(nativeId) ? new PyDate(LocalDate.of(1, 1, 1))
                        : new PyDateTime(LocalDateTime.of(1, 1, 1, 0, 0), null, null);
            }
            if ("max".equals(name)) {
                return "date".equals(nativeId) ? new PyDate(LocalDate.of(9999, 12, 31))
                        : new PyDateTime(LocalDateTime.of(9999, 12, 31, 23, 59, 59,
                                999999000), null, null);
            }
            if ("resolution".equals(name)) {
                return new PyTimeDelta(BigInteger.valueOf(
                        "date".equals(nativeId) ? 86400000000L : 1L));
            }
        }
        if ("time".equals(nativeId)) {
            if ("min".equals(name)) return new PyTimeOfDay(LocalTime.MIN, null, null);
            if ("max".equals(name)) {
                return new PyTimeOfDay(LocalTime.of(23, 59, 59, 999999000), null, null);
            }
            if ("resolution".equals(name)) return new PyTimeDelta(BigInteger.ONE);
        }
        if ("timedelta".equals(nativeId)) {
            if ("min".equals(name)) {
                return new PyTimeDelta(BigInteger.valueOf(-999999999L)
                        .multiply(BigInteger.valueOf(86400000000L)));
            }
            if ("max".equals(name)) {
                return new PyTimeDelta(BigInteger.valueOf(999999999L)
                        .multiply(BigInteger.valueOf(86400000000L))
                        .add(BigInteger.valueOf(86399999999L)));
            }
            if ("resolution".equals(name)) return new PyTimeDelta(BigInteger.ONE);
        }
        if ("timezone".equals(nativeId) && "utc".equals(name)) {
            return new PyTimezone(0, "UTC");
        }
        return NOT_HANDLED;
    }

    // ------------------------------------------------ native attributes
    private static BuiltinFn methodFn(Object receiver, String name) {
        return new BuiltinFn("method:" + name, name, receiver);
    }

    private static boolean nameIn(String name, String... names) {
        for (String n : names) if (n.equals(name)) return true;
        return false;
    }

    private static Object nativeGetAttr(Interp interp, Object obj, String name, int line) {
        if (obj instanceof PyNamedTuple) {
            PyNamedTuple nt = (PyNamedTuple) obj;
            int idx = nt.fields.indexOf(name);
            if (idx >= 0) return nt.items.get(idx);
            if ("_fields".equals(name)) {
                return new PyTuple(new ArrayList<Object>(nt.fields));
            }
            if (nameIn(name, "_asdict", "_replace", "_make")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyCounter) {
            if (nameIn(name, "most_common", "elements", "subtract", "update",
                    "copy", "total")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyDefaultDict) {
            if ("default_factory".equals(name)) return ((PyDefaultDict) obj).factory;
            if ("copy".equals(name)) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyOrderedDict) {
            if (nameIn(name, "move_to_end", "popitem", "copy")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyDeque) {
            if ("maxlen".equals(name)) {
                Integer ml = ((PyDeque) obj).maxlen;
                return ml == null ? null : (long) ml;
            }
            if (nameIn(name, "append", "appendleft", "extend", "extendleft", "pop",
                    "popleft", "rotate", "insert", "remove", "clear", "copy",
                    "count", "index", "reverse")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyChainMap) {
            PyChainMap cm = (PyChainMap) obj;
            if ("maps".equals(name)) return new PyList(new ArrayList<Object>(cm.maps));
            if ("parents".equals(name)) {
                PyChainMap parents = new PyChainMap();
                parents.maps.addAll(cm.maps.subList(1, cm.maps.size()));
                if (parents.maps.isEmpty()) parents.maps.add(new PyDict());
                return parents;
            }
            if (nameIn(name, "new_child", "keys", "values", "items", "get", "pop",
                    "popitem", "clear", "update", "setdefault", "copy")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyFraction) {
            PyFraction f = (PyFraction) obj;
            if ("numerator".equals(name)) return bigIntegerToLong(f.num, line);
            if ("denominator".equals(name)) return bigIntegerToLong(f.den, line);
            if (nameIn(name, "as_integer_ratio", "is_integer", "limit_denominator",
                    "conjugate")) return methodFn(obj, name);
            if ("real".equals(name)) return obj;
            if ("imag".equals(name)) return 0L;
            return NOT_HANDLED;
        }
        if (obj instanceof PyDecimal) {
            if (nameIn(name, "as_integer_ratio", "as_tuple", "is_finite", "is_infinite",
                    "is_nan", "is_zero", "is_signed", "is_canonical", "quantize",
                    "normalize", "sqrt", "exp", "ln", "log10", "to_integral_value",
                    "to_integral_exact", "copy_abs", "copy_negate", "copy_sign",
                    "compare", "max", "min", "remainder_near", "adjusted",
                    "canonical", "fma", "logb", "next_plus", "next_minus",
                    "number_class", "radix", "same_quantum", "scaleb", "shift",
                    "to_eng_string", "conjugate")) return methodFn(obj, name);
            if ("real".equals(name)) return obj;
            if ("imag".equals(name)) return new PyDecimal(BigDecimal.ZERO);
            return NOT_HANDLED;
        }
        if (obj instanceof PyDateTime) {
            PyDateTime v = (PyDateTime) obj;
            if ("year".equals(name)) return (long) v.dt.getYear();
            if ("month".equals(name)) return (long) v.dt.getMonthValue();
            if ("day".equals(name)) return (long) v.dt.getDayOfMonth();
            if ("hour".equals(name)) return (long) v.dt.getHour();
            if ("minute".equals(name)) return (long) v.dt.getMinute();
            if ("second".equals(name)) return (long) v.dt.getSecond();
            if ("microsecond".equals(name)) return (long) (v.dt.getNano() / 1000);
            if ("fold".equals(name)) return 0L;
            if ("tzinfo".equals(name)) {
                return v.tzOffsetMinutes == null ? null
                        : new PyTimezone(v.tzOffsetMinutes, v.tzName);
            }
            if (nameIn(name, "date", "time", "timetz", "timestamp", "weekday",
                    "isoweekday", "isoformat", "strftime", "replace", "astimezone",
                    "utcoffset", "tzname", "dst", "timetuple", "utctimetuple",
                    "ctime", "toordinal", "isocalendar", "weekday")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyDate) {
            LocalDate d = ((PyDate) obj).date;
            if ("year".equals(name)) return (long) d.getYear();
            if ("month".equals(name)) return (long) d.getMonthValue();
            if ("day".equals(name)) return (long) d.getDayOfMonth();
            if (nameIn(name, "weekday", "isoweekday", "isoformat", "strftime",
                    "replace", "timetuple", "ctime", "toordinal", "isocalendar")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyTimeOfDay) {
            PyTimeOfDay v = (PyTimeOfDay) obj;
            if ("hour".equals(name)) return (long) v.time.getHour();
            if ("minute".equals(name)) return (long) v.time.getMinute();
            if ("second".equals(name)) return (long) v.time.getSecond();
            if ("microsecond".equals(name)) return (long) (v.time.getNano() / 1000);
            if ("fold".equals(name)) return 0L;
            if ("tzinfo".equals(name)) {
                return v.tzOffsetMinutes == null ? null
                        : new PyTimezone(v.tzOffsetMinutes, v.tzName);
            }
            if (nameIn(name, "isoformat", "strftime", "replace", "utcoffset",
                    "tzname", "dst")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyTimeDelta) {
            PyTimeDelta td = (PyTimeDelta) obj;
            BigInteger dayMicros = BigInteger.valueOf(86400000000L);
            BigInteger[] div = td.micros.divideAndRemainder(dayMicros);
            BigInteger days = div[0];
            BigInteger rem = div[1];
            if (rem.signum() < 0) {
                days = days.subtract(BigInteger.ONE);
                rem = rem.add(dayMicros);
            }
            if ("days".equals(name)) return days.longValue();
            if ("seconds".equals(name)) return rem.longValue() / 1000000L;
            if ("microseconds".equals(name)) return rem.longValue() % 1000000L;
            if ("total_seconds".equals(name)) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyTimezone) {
            if (nameIn(name, "utcoffset", "tzname", "dst", "fromutc")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyPattern) {
            PyPattern p = (PyPattern) obj;
            if ("pattern".equals(name)) return p.pattern;
            if ("flags".equals(name)) return p.flags;
            if ("groups".equals(name)) return (long) p.compiled.matcher("").groupCount();
            if ("groupindex".equals(name)) {
                PyDict d = new PyDict();
                for (int i = 0; i < p.groupNames.size(); i++) {
                    if (p.groupNames.get(i) != null) d.put(p.groupNames.get(i), (long) (i + 1), line);
                }
                return d;
            }
            if (nameIn(name, "search", "match", "fullmatch", "findall", "finditer",
                    "sub", "subn", "split")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyMatch) {
            PyMatch m = (PyMatch) obj;
            if ("re".equals(name)) return m.pattern;
            if ("string".equals(name)) return m.input;
            if ("pos".equals(name)) return (long) m.pos;
            if ("endpos".equals(name)) return (long) m.endpos;
            if ("lastindex".equals(name)) {
                int last = 0;
                for (int i = 1; i <= m.matcher.groupCount(); i++) {
                    if (m.matcher.group(i) != null) last = i;
                }
                return last == 0 ? null : (long) last;
            }
            if ("lastgroup".equals(name)) {
                int last = 0;
                for (int i = 1; i <= m.matcher.groupCount(); i++) {
                    if (m.matcher.group(i) != null) last = i;
                }
                if (last == 0 || last > m.pattern.groupNames.size()) return null;
                return m.pattern.groupNames.get(last - 1);
            }
            if ("regs".equals(name)) {
                PyList regs = new PyList();
                for (int i = 0; i <= m.matcher.groupCount(); i++) {
                    List<Object> pair = new ArrayList<Object>();
                    pair.add((long) m.matcher.start(i));
                    pair.add((long) m.matcher.end(i));
                    regs.items.add(new PyTuple(pair));
                }
                return new PyTuple(regs.items);
            }
            if (nameIn(name, "group", "groups", "groupdict", "start", "end",
                    "span", "expand")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyTemplate) {
            if ("template".equals(name)) return ((PyTemplate) obj).template;
            if (nameIn(name, "substitute", "safe_substitute", "is_valid",
                    "get_identifiers")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyTextWrapper) {
            PyTextWrapper w = (PyTextWrapper) obj;
            if ("width".equals(name)) return (long) w.width;
            if ("initial_indent".equals(name)) return w.initialIndent;
            if ("subsequent_indent".equals(name)) return w.subsequentIndent;
            if ("expand_tabs".equals(name)) return w.expandTabs;
            if ("replace_whitespace".equals(name)) return w.replaceWhitespace;
            if ("fix_sentence_endings".equals(name)) return w.fixSentenceEndings;
            if ("break_long_words".equals(name)) return w.breakLongWords;
            if ("drop_whitespace".equals(name)) return w.dropWhitespace;
            if ("break_on_hyphens".equals(name)) return w.breakOnHyphens;
            if ("tabsize".equals(name)) return (long) w.tabsize;
            if ("max_lines".equals(name)) return w.maxLines == null ? null : (long) w.maxLines;
            if ("placeholder".equals(name)) return w.placeholder;
            if (nameIn(name, "wrap", "fill")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyBytes) {
            if (nameIn(name, "decode", "hex", "join", "split", "rsplit", "startswith",
                    "endswith", "find", "rfind", "index", "rindex", "count", "upper",
                    "lower", "title", "capitalize", "swapcase", "strip", "lstrip",
                    "rstrip", "replace", "partition", "rpartition", "center",
                    "ljust", "rjust", "zfill", "isdigit", "isalpha", "isalnum",
                    "isspace", "islower", "isupper", "istitle", "removeprefix",
                    "removesuffix", "splitlines", "expandtabs", "translate",
                    "maketrans", "fromhex")) return methodFn(obj, name);
            if (obj instanceof PyByteArray && nameIn(name, "append", "extend",
                    "insert", "pop", "remove", "clear", "reverse", "copy")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyArray) {
            PyArray a = (PyArray) obj;
            if ("typecode".equals(name)) return a.typecode;
            if ("itemsize".equals(name)) return (long) arrayItemSize(a.typecode);
            if (nameIn(name, "append", "extend", "insert", "remove", "pop", "index",
                    "count", "reverse", "tolist", "fromlist", "tobytes",
                    "frombytes", "byteswap", "buffer_info", "clear")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyHash) {
            PyHash h = (PyHash) obj;
            if ("name".equals(name)) return h.algo;
            if ("digest_size".equals(name)) return (long) hashDigestSize(h.algo);
            if ("block_size".equals(name)) return 64L;
            if (nameIn(name, "update", "copy", "digest", "hexdigest")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyPurePath) {
            PyPurePath p = (PyPurePath) obj;
            List<String> parts = pathParts(p);
            if ("parts".equals(name)) {
                return new PyTuple(new ArrayList<Object>(parts));
            }
            if ("name".equals(name)) return parts.isEmpty() ? "" : parts.get(parts.size() - 1);
            if ("stem".equals(name) || "suffix".equals(name) || "suffixes".equals(name)) {
                String file = parts.isEmpty() ? "" : parts.get(parts.size() - 1);
                int dot = file.lastIndexOf('.');
                if ("suffix".equals(name)) return dot > 0 ? file.substring(dot) : "";
                if ("stem".equals(name)) return dot > 0 ? file.substring(0, dot) : file;
                PyList suffixes = new PyList();
                String rest = file;
                while (true) {
                    int d = rest.lastIndexOf('.');
                    if (d <= 0) break;
                    suffixes.items.add(0, rest.substring(d));
                    rest = rest.substring(0, d);
                }
                return suffixes;
            }
            if ("parent".equals(name)) {
                if (parts.size() <= 1) {
                    return new PyPurePath(p.path.startsWith("/") || p.path.startsWith("\\")
                            ? (p.windows ? "\\" : "/") : ".", p.windows);
                }
                return new PyPurePath(joinPathParts(parts.subList(0, parts.size() - 1),
                        p.windows, p.path.startsWith("/") || p.path.startsWith("\\")),
                        p.windows);
            }
            if ("parents".equals(name)) {
                PyList parents = new PyList();
                Object current = obj;
                for (int i = 0; i < parts.size(); i++) {
                    current = nativeGetAttr(interp, current, "parent", line);
                    parents.items.add(current);
                }
                return parents;
            }
            if ("anchor".equals(name)) {
                return p.path.startsWith("/") || p.path.startsWith("\\")
                        ? (p.windows ? "\\" : "/") : "";
            }
            if ("drive".equals(name)) {
                return p.windows && p.path.length() >= 2 && p.path.charAt(1) == ':'
                        ? p.path.substring(0, 2) : "";
            }
            if ("root".equals(name)) {
                return p.path.startsWith("/") || p.path.startsWith("\\")
                        ? (p.windows ? "\\" : "/") : "";
            }
            if (nameIn(name, "with_name", "with_suffix", "with_stem", "joinpath",
                    "match", "is_absolute", "as_posix", "relative_to",
                    "is_relative_to")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyPartial) {
            PyPartial partial = (PyPartial) obj;
            if ("func".equals(name)) return partial.func;
            if ("args".equals(name)) return new PyTuple(partial.args);
            if ("keywords".equals(name)) {
                PyDict d = new PyDict();
                for (Map.Entry<String, Object> e : partial.kwargs.entrySet()) {
                    d.put(e.getKey(), e.getValue(), line);
                }
                return d;
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PyLruCache) {
            if (nameIn(name, "cache_info", "cache_clear", "cache_parameters")) {
                return methodFn(obj, name);
            }
            if ("__wrapped__".equals(name)) return ((PyLruCache) obj).func;
            return NOT_HANDLED;
        }
        if (obj instanceof PyDecimalContext) {
            PyDecimalContext ctx = (PyDecimalContext) obj;
            if ("prec".equals(name)) return (long) ctx.prec;
            if ("rounding".equals(name)) return ctx.roundingName;
            if (nameIn(name, "copy", "create_decimal", "create_decimal_from_float",
                    "clear_flags", "clear_traps")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyContextManager) {
            if (nameIn(name, "__enter__", "__exit__")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof Long || obj instanceof Boolean) {
            long v = toLong(obj, line, "العدد");
            if ("real".equals(name) || "numerator".equals(name)) return v;
            if ("imag".equals(name)) return 0L;
            if ("denominator".equals(name)) return 1L;
            if (nameIn(name, "bit_length", "bit_count", "to_bytes",
                    "as_integer_ratio", "is_integer", "conjugate")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof Double) {
            if ("real".equals(name)) return obj;
            if ("imag".equals(name)) return 0.0;
            if (nameIn(name, "as_integer_ratio", "is_integer", "hex", "conjugate")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof String) {
            if (nameIn(name, "encode", "format_map", "removeprefix", "removesuffix",
                    "casefold", "expandtabs", "isidentifier", "isprintable",
                    "isdecimal", "isnumeric", "translate", "maketrans", "isascii")) {
                return methodFn(obj, name);
            }
            return NOT_HANDLED;
        }
        if (obj instanceof PySet) {
            if (nameIn(name, "pop", "intersection_update", "difference_update",
                    "symmetric_difference_update")) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        if (obj instanceof PyDict) {
            if ("popitem".equals(name)) return methodFn(obj, name);
            return NOT_HANDLED;
        }
        return NOT_HANDLED;
    }

    private static long bigIntegerToLong(BigInteger v, int line) {
        if (v.bitLength() > 62) {
            throw new MiniError(line, "OverflowError",
                    "العدد أكبر من نطاق int المدعوم هنا");
        }
        return v.longValue();
    }

    private static int arrayItemSize(String typecode) {
        switch (typecode.charAt(0)) {
            case 'b': case 'B': return 1;
            case 'h': case 'H': return 2;
            case 'i': case 'I': case 'f': return 4;
            default: return 8;
        }
    }

    private static int hashDigestSize(String algo) {
        if ("md5".equals(algo)) return 16;
        if ("sha1".equals(algo)) return 20;
        if ("sha224".equals(algo) || "sha3_224".equals(algo)) return 28;
        if ("sha256".equals(algo) || "sha3_256".equals(algo)) return 32;
        if ("sha384".equals(algo) || "sha3_384".equals(algo)) return 48;
        return 64;
    }

    private static List<String> pathParts(PyPurePath p) {
        List<String> parts = new ArrayList<String>();
        String path = p.path;
        if (p.windows && path.length() >= 2 && path.charAt(1) == ':') {
            parts.add(path.substring(0, 2) + "\\");
            path = path.substring(2);
        } else if (path.startsWith("/") || path.startsWith("\\")) {
            parts.add(p.windows ? "\\" : "/");
        }
        for (String part : path.split(p.windows ? "\\\\" : "/")) {
            if (!part.isEmpty() && !part.equals(".")) parts.add(part);
        }
        return parts;
    }

    private static String joinPathParts(List<String> parts, boolean windows,
                                        boolean absolute) {
        String sep = windows ? "\\" : "/";
        StringBuilder sb = new StringBuilder();
        if (absolute) sb.append(sep);
        for (int i = 0; i < parts.size(); i++) {
            String part = parts.get(i);
            if (part.equals("/") || part.equals("\\")) continue;
            if (sb.length() > 0 && !sb.toString().endsWith(sep)) sb.append(sep);
            sb.append(part);
        }
        return sb.length() == 0 ? (absolute ? sep : ".") : sb.toString();
    }

    private static boolean nativeSetAttr(Object obj, String name, Object value, int line) {
        if (obj instanceof PyDefaultDict && "default_factory".equals(name)) {
            ((PyDefaultDict) obj).factory = value;
            return true;
        }
        if (obj instanceof PyTextWrapper) {
            Map<String, Object> kwargs = new LinkedHashMap<String, Object>();
            kwargs.put(name, value);
            // Reuse validation; interp is not needed for plain values here.
            applyTextWrapperKwargs((PyTextWrapper) obj, kwargs, line);
            return true;
        }
        if (obj instanceof PyDecimalContext) {
            PyDecimalContext ctx = (PyDecimalContext) obj;
            if ("prec".equals(name)) {
                long prec = strictLong(value, line, "prec");
                if (prec < 1 || prec > 100) {
                    throw new MiniError(line, "ValueError", "prec يجب أن يكون 1..100 هنا");
                }
                ctx.prec = (int) prec;
                return true;
            }
            if ("rounding".equals(name)) {
                setDecimalRounding(ctx, stringArg(value, line, "rounding"), line);
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------ native methods
    private static Object nativeMethod(Interp interp, Object receiver, String name,
                                       List<Object> args, Map<String, Object> kwargs,
                                       int line) {
        interp.step(line);
        if (receiver instanceof PyNamedTuple) {
            PyNamedTuple nt = (PyNamedTuple) receiver;
            if ("_asdict".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyDict d = new PyDict();
                for (int i = 0; i < nt.fields.size(); i++) {
                    d.put(nt.fields.get(i), nt.items.get(i), line);
                }
                return d;
            }
            if ("_replace".equals(name)) {
                needArgs(name, args, 0, line);
                List<Object> values = new ArrayList<Object>(nt.items);
                for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                    int idx = nt.fields.indexOf(e.getKey());
                    if (idx < 0) {
                        throw new MiniError(line, "ValueError",
                                "حقل غير معروف في _replace: " + e.getKey());
                    }
                    values.set(idx, e.getValue());
                }
                PyNamedTuple r = new PyNamedTuple(nt.typeName, nt.fields, values);
                r.klass = nt.klass;
                return r;
            }
            if ("_make".equals(name)) {
                needArgs(name, args, 1, line);
                List<Object> values = materialize(interp, args.get(0), line);
                if (values.size() != nt.fields.size()) {
                    throw new MiniError(line, "TypeError", "_make عدد قيم غير مطابق");
                }
                PyNamedTuple r = new PyNamedTuple(nt.typeName, nt.fields, values);
                r.klass = nt.klass;
                return r;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyCounter) {
            PyCounter counter = (PyCounter) receiver;
            if ("most_common".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                noKwargs(name, kwargs, line);
                List<Object[]> pairs = new ArrayList<Object[]>();
                for (int i = 0; i < counter.size(); i++) {
                    pairs.add(new Object[]{counter.keys.get(i), counter.values.get(i), i});
                }
                Collections.sort(pairs, new Comparator<Object[]>() {
                    public int compare(Object[] a, Object[] b) {
                        long av = ((Number) a[1]).longValue();
                        long bv = ((Number) b[1]).longValue();
                        int c = Long.compare(bv, av);
                        return c != 0 ? c : Integer.compare((Integer) a[2], (Integer) b[2]);
                    }
                });
                long limit = args.isEmpty() || args.get(0) == null
                        ? pairs.size() : strictLong(args.get(0), line, "n");
                PyList out = new PyList();
                for (int i = 0; i < Math.min(limit, pairs.size()); i++) {
                    List<Object> pair = new ArrayList<Object>();
                    pair.add(pairs.get(i)[0]);
                    pair.add(pairs.get(i)[1]);
                    out.items.add(new PyTuple(pair));
                }
                return out;
            }
            if ("elements".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyList out = new PyList();
                for (int i = 0; i < counter.size(); i++) {
                    long count = strictLong(counter.values.get(i), line, "عدد Counter");
                    for (long j = 0; j < count; j++) {
                        out.items.add(counter.keys.get(i));
                        checkCollectionSize(out.items.size(), line);
                    }
                }
                return new IteratorValue(getIterator(interp, out, line));
            }
            if ("update".equals(name) || "subtract".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                if (!args.isEmpty()) {
                    fillCounter(interp, counter, args.get(0),
                            "subtract".equals(name), line);
                }
                for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                    long delta = strictLong(e.getValue(), line, "عدد Counter");
                    addToCounter(counter, e.getKey(),
                            "subtract".equals(name) ? -delta : delta, line);
                }
                return null;
            }
            if ("copy".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyCounter copy = new PyCounter();
                for (int i = 0; i < counter.size(); i++) {
                    copy.put(counter.keys.get(i), counter.values.get(i), line);
                }
                return copy;
            }
            if ("total".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                long total = 0;
                for (int i = 0; i < counter.size(); i++) {
                    total += strictLong(counter.values.get(i), line, "عدد Counter");
                }
                return total;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyDefaultDict && "copy".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            PyDefaultDict copy = new PyDefaultDict();
            copy.factory = ((PyDefaultDict) receiver).factory;
            PyDict src = (PyDict) receiver;
            for (int i = 0; i < src.size(); i++) {
                copy.put(src.keys.get(i), src.values.get(i), line);
            }
            return copy;
        }
        if (receiver instanceof PyOrderedDict) {
            PyOrderedDict od = (PyOrderedDict) receiver;
            if ("move_to_end".equals(name)) {
                needArgsRange(name, args, 1, 2, line);
                noKwargs(name, kwargs, line, "last");
                Object key = args.get(0);
                if (!od.has(key, line)) {
                    throw new MiniError(line, "KeyError", "المفتاح غير موجود");
                }
                Object value = od.remove(key, line);
                boolean last = args.size() == 2 ? truthy(interp, args.get(1), line)
                        : !kwargs.containsKey("last") || truthy(interp, kwargs.get("last"), line);
                if (last) {
                    od.put(key, value, line);
                } else {
                    PyDict copy = od.copy();
                    od.clear();
                    od.put(key, value, line);
                    for (int i = 0; i < copy.size(); i++) {
                        od.put(copy.keys.get(i), copy.values.get(i), line);
                    }
                }
                return null;
            }
            if ("popitem".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                noKwargs(name, kwargs, line, "last");
                if (od.size() == 0) {
                    throw new MiniError(line, "KeyError", "popitem من OrderedDict فارغ");
                }
                boolean last = args.isEmpty()
                        ? !kwargs.containsKey("last") || truthy(interp, kwargs.get("last"), line)
                        : truthy(interp, args.get(0), line);
                int idx = last ? od.size() - 1 : 0;
                Object key = od.keys.get(idx);
                Object value = od.remove(key, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add(key);
                pair.add(value);
                return new PyTuple(pair);
            }
            if ("copy".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyOrderedDict copy = new PyOrderedDict();
                for (int i = 0; i < od.size(); i++) {
                    copy.put(od.keys.get(i), od.values.get(i), line);
                }
                return copy;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyDeque) {
            PyDeque dq = (PyDeque) receiver;
            noKwargs(name, kwargs, line);
            if ("append".equals(name)) {
                needArgs(name, args, 1, line);
                dq.items.add(args.get(0));
                trimDeque(dq);
                checkCollectionSize(dq.items.size(), line);
                return null;
            }
            if ("appendleft".equals(name)) {
                needArgs(name, args, 1, line);
                dq.items.add(0, args.get(0));
                if (dq.maxlen != null) {
                    while (dq.items.size() > dq.maxlen) {
                        dq.items.remove(dq.items.size() - 1);
                    }
                }
                checkCollectionSize(dq.items.size(), line);
                return null;
            }
            if ("extend".equals(name) || "extendleft".equals(name)) {
                needArgs(name, args, 1, line);
                List<Object> extra = materialize(interp, args.get(0), line);
                if ("extend".equals(name)) {
                    dq.items.addAll(extra);
                    trimDeque(dq);
                } else {
                    for (Object item : extra) {
                        dq.items.add(0, item);
                        if (dq.maxlen != null) {
                            while (dq.items.size() > dq.maxlen) {
                                dq.items.remove(dq.items.size() - 1);
                            }
                        }
                    }
                }
                checkCollectionSize(dq.items.size(), line);
                return null;
            }
            if ("pop".equals(name) || "popleft".equals(name)) {
                needArgs(name, args, 0, line);
                if (dq.items.isEmpty()) {
                    throw new MiniError(line, "IndexError", "pop من deque فارغ");
                }
                return "pop".equals(name)
                        ? dq.items.remove(dq.items.size() - 1)
                        : dq.items.remove(0);
            }
            if ("rotate".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                long n = args.isEmpty() ? 1 : strictLong(args.get(0), line, "n");
                if (!dq.items.isEmpty()) {
                    int shift = (int) (n % dq.items.size());
                    if (shift < 0) shift += dq.items.size();
                    Collections.rotate(dq.items, shift);
                }
                return null;
            }
            if ("insert".equals(name)) {
                needArgs(name, args, 2, line);
                if (dq.maxlen != null && dq.items.size() >= dq.maxlen) {
                    throw new MiniError(line, "IndexError",
                            "deque ممتلئ (maxlen) ولا يقبل insert");
                }
                long idx = strictLong(args.get(0), line, "الفهرس");
                int i = idx < 0 ? (int) Math.max(0, idx + dq.items.size())
                        : (int) Math.min(idx, dq.items.size());
                dq.items.add(i, args.get(1));
                checkCollectionSize(dq.items.size(), line);
                return null;
            }
            if ("remove".equals(name)) {
                needArgs(name, args, 1, line);
                for (int i = 0; i < dq.items.size(); i++) {
                    if (valuesEqual(interp, dq.items.get(i), args.get(0), line)) {
                        dq.items.remove(i);
                        return null;
                    }
                }
                throw new MiniError(line, "ValueError", "العنصر غير موجود في deque");
            }
            if ("clear".equals(name)) {
                needArgs(name, args, 0, line);
                dq.items.clear();
                return null;
            }
            if ("copy".equals(name)) {
                needArgs(name, args, 0, line);
                return new PyDeque(new ArrayList<Object>(dq.items), dq.maxlen);
            }
            if ("count".equals(name)) {
                needArgs(name, args, 1, line);
                long count = 0;
                for (Object item : dq.items) {
                    interp.step(line);
                    if (valuesEqual(interp, item, args.get(0), line)) count++;
                }
                return count;
            }
            if ("index".equals(name)) {
                needArgsRange(name, args, 1, 3, line);
                int start = args.size() > 1
                        ? (int) strictLong(args.get(1), line, "start") : 0;
                int stop = args.size() > 2
                        ? (int) strictLong(args.get(2), line, "stop") : dq.items.size();
                if (start < 0) start = Math.max(0, start + dq.items.size());
                if (stop < 0) stop = Math.max(0, stop + dq.items.size());
                for (int i = start; i < Math.min(stop, dq.items.size()); i++) {
                    if (valuesEqual(interp, dq.items.get(i), args.get(0), line)) {
                        return (long) i;
                    }
                }
                throw new MiniError(line, "ValueError", "العنصر غير موجود في deque");
            }
            if ("reverse".equals(name)) {
                needArgs(name, args, 0, line);
                Collections.reverse(dq.items);
                return null;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyChainMap) {
            PyChainMap cm = (PyChainMap) receiver;
            if ("new_child".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                noKwargs(name, kwargs, line);
                PyChainMap child = new PyChainMap();
                child.maps.add(args.isEmpty() ? new PyDict()
                        : dictFromArg(interp, args.get(0), line));
                child.maps.addAll(cm.maps);
                return child;
            }
            if ("keys".equals(name) || "values".equals(name) || "items".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyDict merged = chainMapMerged(cm, line);
                return dictMethod(interp, merged, name, args, kwargs, line);
            }
            if ("get".equals(name)) {
                needArgsRange(name, args, 1, 2, line);
                noKwargs(name, kwargs, line);
                for (PyDict map : cm.maps) {
                    if (map.has(args.get(0), line)) return map.get(args.get(0), line);
                }
                return args.size() == 2 ? args.get(1) : null;
            }
            if ("pop".equals(name)) {
                needArgsRange(name, args, 1, 2, line);
                noKwargs(name, kwargs, line);
                if (cm.maps.get(0).has(args.get(0), line)) {
                    return cm.maps.get(0).remove(args.get(0), line);
                }
                if (args.size() == 2) return args.get(1);
                throw new MiniError(line, "KeyError", "المفتاح غير موجود في ChainMap");
            }
            if ("popitem".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyDict first = cm.maps.get(0);
                if (first.size() == 0) {
                    throw new MiniError(line, "KeyError", "popitem من ChainMap فارغ");
                }
                Object key = first.keys.get(first.size() - 1);
                Object value = first.remove(key, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add(key);
                pair.add(value);
                return new PyTuple(pair);
            }
            if ("clear".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                cm.maps.get(0).clear();
                return null;
            }
            if ("update".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                if (!args.isEmpty()) {
                    PyDict src = dictFromArg(interp, args.get(0), line);
                    for (int i = 0; i < src.size(); i++) {
                        cm.maps.get(0).put(src.keys.get(i), src.values.get(i), line);
                    }
                }
                for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                    cm.maps.get(0).put(e.getKey(), e.getValue(), line);
                }
                return null;
            }
            if ("setdefault".equals(name)) {
                needArgsRange(name, args, 1, 2, line);
                noKwargs(name, kwargs, line);
                for (PyDict map : cm.maps) {
                    if (map.has(args.get(0), line)) return map.get(args.get(0), line);
                }
                Object value = args.size() == 2 ? args.get(1) : null;
                cm.maps.get(0).put(args.get(0), value, line);
                return value;
            }
            if ("copy".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyChainMap copy = new PyChainMap();
                copy.maps.add(cm.maps.get(0).copy());
                copy.maps.addAll(cm.maps.subList(1, cm.maps.size()));
                return copy;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyFraction) {
            PyFraction f = (PyFraction) receiver;
            noKwargs(name, kwargs, line);
            if ("as_integer_ratio".equals(name)) {
                needArgs(name, args, 0, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add(bigIntegerToLong(f.num, line));
                pair.add(bigIntegerToLong(f.den, line));
                return new PyTuple(pair);
            }
            if ("is_integer".equals(name)) {
                needArgs(name, args, 0, line);
                return f.den.equals(BigInteger.ONE);
            }
            if ("conjugate".equals(name)) {
                needArgs(name, args, 0, line);
                return f;
            }
            if ("limit_denominator".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                long maxDen = args.isEmpty() ? 1000000L
                        : strictLong(args.get(0), line, "max_denominator");
                if (maxDen < 1) {
                    throw new MiniError(line, "ValueError",
                            "max_denominator يجب أن يكون موجبًا");
                }
                if (f.den.compareTo(BigInteger.valueOf(maxDen)) <= 0) return f;
                // Continued-fraction convergents, bounded iterations.
                BigInteger p0 = BigInteger.ZERO, q0 = BigInteger.ONE;
                BigInteger p1 = BigInteger.ONE, q1 = BigInteger.ZERO;
                BigInteger n = f.num, d = f.den;
                while (true) {
                    BigInteger[] div = n.divideAndRemainder(d);
                    BigInteger a = div[0];
                    if (div[1].signum() < 0) a = a.subtract(BigInteger.ONE);
                    BigInteger q2 = q0.add(a.multiply(q1));
                    if (q2.compareTo(BigInteger.valueOf(maxDen)) > 0) break;
                    BigInteger p2 = p0.add(a.multiply(p1));
                    p0 = p1; q0 = q1; p1 = p2; q1 = q2;
                    BigInteger rem = n.subtract(a.multiply(d));
                    if (rem.signum() == 0) break;
                    n = d; d = rem;
                    interp.step(line);
                }
                BigInteger k = BigInteger.valueOf(maxDen).subtract(q0)
                        .divide(q1.signum() == 0 ? BigInteger.ONE : q1);
                PyFraction bound1 = makeFraction(p0.add(k.multiply(p1)),
                        q0.add(k.multiply(q1)), line);
                PyFraction bound2 = makeFraction(p1, q1, line);
                double diff1 = Math.abs(numericToDouble(bound1, line)
                        - numericToDouble(f, line));
                double diff2 = Math.abs(numericToDouble(bound2, line)
                        - numericToDouble(f, line));
                return diff2 <= diff1 ? bound2 : bound1;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyDecimal) {
            return decimalMethod(interp, (PyDecimal) receiver, name, args, kwargs, line);
        }
        if (receiver instanceof PyDateTime || receiver instanceof PyDate
                || receiver instanceof PyTimeOfDay || receiver instanceof PyTimeDelta
                || receiver instanceof PyTimezone) {
            return dateTimeMethod(interp, receiver, name, args, kwargs, line);
        }
        return nativeMethod2(interp, receiver, name, args, kwargs, line);
    }

    private static Object decimalMethod(Interp interp, PyDecimal receiver, String name,
                                        List<Object> args, Map<String, Object> kwargs,
                                        int line) {
        BigDecimal d = receiver.value;
        noKwargs(name, kwargs, line, "context", "rounding");
        MathContext mc = decimalContext(interp);
        if ("as_integer_ratio".equals(name)) {
            needArgs(name, args, 0, line);
            PyFraction f = fractionFromDecimal(d, line);
            List<Object> pair = new ArrayList<Object>();
            pair.add(bigIntegerToLong(f.num, line));
            pair.add(bigIntegerToLong(f.den, line));
            return new PyTuple(pair);
        }
        if ("as_tuple".equals(name)) {
            needArgs(name, args, 0, line);
            String digitsText = d.unscaledValue().abs().toString();
            PyList digits = new PyList();
            for (int i = 0; i < digitsText.length(); i++) {
                digits.items.add((long) (digitsText.charAt(i) - '0'));
            }
            List<Object> parts = new ArrayList<Object>();
            parts.add(d.signum() < 0 ? 1L : 0L);
            parts.add(new PyTuple(digits.items));
            parts.add((long) -d.scale());
            PyNamedTuple nt = new PyNamedTuple("DecimalTuple",
                    Arrays.asList("sign", "digits", "exponent"), parts);
            return nt;
        }
        if ("is_finite".equals(name) || "is_canonical".equals(name)) {
            needArgs(name, args, 0, line);
            return true;
        }
        if ("is_infinite".equals(name) || "is_nan".equals(name)) {
            needArgs(name, args, 0, line);
            return false;
        }
        if ("is_zero".equals(name)) {
            needArgs(name, args, 0, line);
            return d.signum() == 0;
        }
        if ("is_signed".equals(name)) {
            needArgs(name, args, 0, line);
            return d.signum() < 0;
        }
        if ("quantize".equals(name)) {
            needArgs(name, args, 1, line);
            if (!(args.get(0) instanceof PyDecimal)) {
                throw new MiniError(line, "TypeError", "quantize تحتاج Decimal");
            }
            BigDecimal exp = ((PyDecimal) args.get(0)).value;
            RoundingMode rounding = mc.getRoundingMode();
            if (kwargs.containsKey("rounding")) {
                PyDecimalContext tmp = new PyDecimalContext();
                setDecimalRounding(tmp, stringArg(kwargs.get("rounding"), line, "rounding"),
                        line);
                rounding = tmp.rounding;
            }
            try {
                return checkedDecimal(d.setScale(exp.scale(), rounding), line);
            } catch (ArithmeticException e) {
                throw new MiniError(line, "InvalidOperation",
                        "quantize غير صالحة: " + e.getMessage());
            }
        }
        if ("normalize".equals(name)) {
            needArgs(name, args, 0, line);
            return checkedDecimal(d.stripTrailingZeros(), line);
        }
        if ("sqrt".equals(name)) {
            needArgs(name, args, 0, line);
            if (d.signum() < 0) {
                throw new MiniError(line, "InvalidOperation", "sqrt لعدد سالب");
            }
            return checkedDecimal(BigDecimal.valueOf(Math.sqrt(d.doubleValue())), line);
        }
        if ("exp".equals(name)) {
            needArgs(name, args, 0, line);
            return checkedDecimal(BigDecimal.valueOf(Math.exp(d.doubleValue())), line);
        }
        if ("ln".equals(name)) {
            needArgs(name, args, 0, line);
            if (d.signum() <= 0) {
                throw new MiniError(line, "InvalidOperation", "ln لعدد غير موجب");
            }
            return checkedDecimal(BigDecimal.valueOf(Math.log(d.doubleValue())), line);
        }
        if ("log10".equals(name)) {
            needArgs(name, args, 0, line);
            if (d.signum() <= 0) {
                throw new MiniError(line, "InvalidOperation", "log10 لعدد غير موجب");
            }
            return checkedDecimal(BigDecimal.valueOf(Math.log10(d.doubleValue())), line);
        }
        if ("logb".equals(name)) {
            needArgs(name, args, 0, line);
            if (d.signum() == 0) {
                throw new MiniError(line, "DivisionByZero", "logb لصفر");
            }
            return checkedDecimal(BigDecimal.valueOf(
                    d.abs().precision() - d.abs().scale() - 1L), line);
        }
        if ("to_integral_value".equals(name) || "to_integral_exact".equals(name)) {
            needArgs(name, args, 0, line);
            RoundingMode rounding = mc.getRoundingMode();
            if (kwargs.containsKey("rounding")) {
                PyDecimalContext tmp = new PyDecimalContext();
                setDecimalRounding(tmp, stringArg(kwargs.get("rounding"), line, "rounding"),
                        line);
                rounding = tmp.rounding;
            }
            return checkedDecimal(d.setScale(0, rounding), line);
        }
        if ("copy_abs".equals(name)) {
            needArgs(name, args, 0, line);
            return new PyDecimal(d.abs());
        }
        if ("copy_negate".equals(name)) {
            needArgs(name, args, 0, line);
            return new PyDecimal(d.negate());
        }
        if ("copy_sign".equals(name)) {
            needArgs(name, args, 1, line);
            if (!(args.get(0) instanceof PyDecimal)) {
                throw new MiniError(line, "TypeError", "copy_sign تحتاج Decimal");
            }
            BigDecimal other = ((PyDecimal) args.get(0)).value;
            return new PyDecimal(other.signum() < 0 ? d.abs().negate() : d.abs());
        }
        if ("conjugate".equals(name)) {
            needArgs(name, args, 0, line);
            return receiver;
        }
        if ("compare".equals(name) || "max".equals(name) || "min".equals(name)) {
            needArgs(name, args, 1, line);
            if (!(args.get(0) instanceof PyDecimal)) {
                throw new MiniError(line, "TypeError", name + " تحتاج Decimal");
            }
            BigDecimal other = ((PyDecimal) args.get(0)).value;
            int c = d.compareTo(other);
            if ("compare".equals(name)) return new PyDecimal(BigDecimal.valueOf(c));
            if ("max".equals(name)) return c >= 0 ? receiver : args.get(0);
            return c <= 0 ? receiver : args.get(0);
        }
        if ("remainder_near".equals(name)) {
            needArgs(name, args, 1, line);
            if (!(args.get(0) instanceof PyDecimal)) {
                throw new MiniError(line, "TypeError", "remainder_near تحتاج Decimal");
            }
            BigDecimal other = ((PyDecimal) args.get(0)).value;
            if (other.signum() == 0) {
                throw new MiniError(line, "DivisionByZero", "القسمة على صفر");
            }
            return checkedDecimal(d.remainder(other), line);
        }
        if ("adjusted".equals(name)) {
            needArgs(name, args, 0, line);
            if (d.signum() == 0) return 0L;
            return (long) (d.precision() - d.scale() - 1);
        }
        if ("canonical".equals(name)) {
            needArgs(name, args, 0, line);
            return receiver;
        }
        if ("fma".equals(name)) {
            needArgs(name, args, 2, line);
            if (!(args.get(0) instanceof PyDecimal) || !(args.get(1) instanceof PyDecimal)) {
                throw new MiniError(line, "TypeError", "fma تحتاج Decimalين");
            }
            return checkedDecimal(d.multiply(((PyDecimal) args.get(0)).value, mc)
                    .add(((PyDecimal) args.get(1)).value, mc), line);
        }
        if ("next_plus".equals(name) || "next_minus".equals(name)) {
            needArgs(name, args, 0, line);
            BigDecimal ulp = BigDecimal.ONE.scaleByPowerOfTen(-d.scale());
            return checkedDecimal("next_plus".equals(name) ? d.add(ulp) : d.subtract(ulp),
                    line);
        }
        if ("number_class".equals(name)) {
            needArgs(name, args, 0, line);
            if (d.signum() == 0) return d.scale() > 0 ? "+Zero" : "+Normal";
            return d.signum() < 0 ? "-Normal" : "+Normal";
        }
        if ("radix".equals(name)) {
            needArgs(name, args, 0, line);
            return new PyDecimal(BigDecimal.TEN);
        }
        if ("same_quantum".equals(name)) {
            needArgs(name, args, 1, line);
            return args.get(0) instanceof PyDecimal
                    && ((PyDecimal) args.get(0)).value.scale() == d.scale();
        }
        if ("scaleb".equals(name)) {
            needArgs(name, args, 1, line);
            long shift = args.get(0) instanceof PyDecimal
                    ? ((PyDecimal) args.get(0)).value.longValue()
                    : strictLong(args.get(0), line, "shift");
            if (shift > 200 || shift < -200) {
                throw limitError(line, "تجاوز حد scaleb المسموح");
            }
            return checkedDecimal(d.scaleByPowerOfTen((int) shift), line);
        }
        if ("shift".equals(name)) {
            needArgs(name, args, 1, line);
            long shift = strictLong(args.get(0), line, "shift");
            if (shift > 100 || shift < -100) {
                throw limitError(line, "تجاوز حد shift المسموح");
            }
            BigDecimal r = shift >= 0
                    ? d.movePointRight((int) shift).setScale(d.scale(), RoundingMode.DOWN)
                    : d.movePointLeft((int) -shift).setScale(d.scale(), RoundingMode.DOWN);
            return checkedDecimal(r, line);
        }
        if ("to_eng_string".equals(name)) {
            needArgs(name, args, 0, line);
            return d.toEngineeringString();
        }
        return NOT_HANDLED;
    }

    private static PyNamedTuple structTimeTuple(LocalDateTime dt, int yearday) {
        List<Object> parts = new ArrayList<Object>();
        parts.add((long) dt.getYear());
        parts.add((long) dt.getMonthValue());
        parts.add((long) dt.getDayOfMonth());
        parts.add((long) dt.getHour());
        parts.add((long) dt.getMinute());
        parts.add((long) dt.getSecond());
        parts.add((long) (dt.getDayOfWeek().getValue() - 1));
        parts.add((long) yearday);
        parts.add(-1L);
        return new PyNamedTuple("struct_time",
                Arrays.asList("tm_year", "tm_mon", "tm_mday", "tm_hour", "tm_min",
                        "tm_sec", "tm_wday", "tm_yday", "tm_isdst"), parts);
    }

    private static Object dateTimeMethod(Interp interp, Object receiver, String name,
                                         List<Object> args, Map<String, Object> kwargs,
                                         int line) {
        if (receiver instanceof PyTimeDelta) {
            if ("total_seconds".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return ((PyTimeDelta) receiver).micros.doubleValue() / 1000000.0;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyTimezone) {
            PyTimezone tz = (PyTimezone) receiver;
            needArgsRange(name, args, 0, 1, line);
            noKwargs(name, kwargs, line);
            if ("utcoffset".equals(name)) {
                return new PyTimeDelta(BigInteger.valueOf(tz.offsetMinutes * 60000000L));
            }
            if ("tzname".equals(name)) {
                return tz.name != null ? tz.name : "UTC" + tzSuffix(tz.offsetMinutes);
            }
            if ("dst".equals(name)) return new PyTimeDelta(BigInteger.ZERO);
            if ("fromutc".equals(name)) {
                if (args.isEmpty() || !(args.get(0) instanceof PyDateTime)) {
                    throw new MiniError(line, "TypeError", "fromutc تحتاج datetime");
                }
                PyDateTime dt = (PyDateTime) args.get(0);
                return new PyDateTime(dt.dt.plusMinutes(tz.offsetMinutes),
                        tz.offsetMinutes, tz.name);
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyTimeOfDay) {
            PyTimeOfDay v = (PyTimeOfDay) receiver;
            if ("isoformat".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                noKwargs(name, kwargs, line, "timespec");
                String spec = args.isEmpty()
                        ? (kwargs.containsKey("timespec")
                                ? stringArg(kwargs.get("timespec"), line, "timespec")
                                : "auto")
                        : stringArg(args.get(0), line, "timespec");
                return applyTimespec(timeIso(v.time, v.tzOffsetMinutes), spec, line);
            }
            if ("strftime".equals(name)) {
                needArgs(name, args, 1, line);
                noKwargs(name, kwargs, line);
                return strftimeFormat(stringArg(args.get(0), line, "الصيغة"),
                        LocalDate.of(1900, 1, 1), v.time, v.tzOffsetMinutes, line);
            }
            if ("replace".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line, "hour", "minute", "second",
                        "microsecond", "tzinfo", "fold");
                try {
                    LocalTime t = LocalTime.of(
                            (int) longArgOr(kwargs.get("hour"), v.time.getHour(), line, "hour"),
                            (int) longArgOr(kwargs.get("minute"), v.time.getMinute(), line, "minute"),
                            (int) longArgOr(kwargs.get("second"), v.time.getSecond(), line, "second"),
                            (int) longArgOr(kwargs.get("microsecond"),
                                    v.time.getNano() / 1000, line, "microsecond") * 1000);
                    Object tz = kwargs.containsKey("tzinfo") ? kwargs.get("tzinfo") : null;
                    Integer offset = kwargs.containsKey("tzinfo")
                            ? tzOffsetOf(tz, line) : v.tzOffsetMinutes;
                    return new PyTimeOfDay(t, offset,
                            kwargs.containsKey("tzinfo") ? tzNameOf(tz) : v.tzName);
                } catch (DateTimeException e) {
                    throw new MiniError(line, "ValueError", "وقت غير صالح");
                }
            }
            if ("utcoffset".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return v.tzOffsetMinutes == null ? null
                        : new PyTimeDelta(BigInteger.valueOf(v.tzOffsetMinutes * 60000000L));
            }
            if ("tzname".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return v.tzOffsetMinutes == null ? null
                        : (v.tzName != null ? v.tzName : "UTC" + tzSuffix(v.tzOffsetMinutes));
            }
            if ("dst".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return v.tzOffsetMinutes == null ? null : new PyTimeDelta(BigInteger.ZERO);
            }
            return NOT_HANDLED;
        }
        LocalDate date;
        LocalTime time = null;
        Integer offset = null;
        String tzName = null;
        boolean isDatetime = receiver instanceof PyDateTime;
        if (isDatetime) {
            PyDateTime v = (PyDateTime) receiver;
            date = v.dt.toLocalDate();
            time = v.dt.toLocalTime();
            offset = v.tzOffsetMinutes;
            tzName = v.tzName;
        } else {
            date = ((PyDate) receiver).date;
        }
        if ("weekday".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            return (long) (date.getDayOfWeek().getValue() - 1);
        }
        if ("isoweekday".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            return (long) date.getDayOfWeek().getValue();
        }
        if ("isoformat".equals(name)) {
            if (isDatetime) {
                needArgsRange(name, args, 0, 2, line);
                noKwargs(name, kwargs, line, "sep", "timespec");
                String sep = args.size() > 0 ? stringArg(args.get(0), line, "sep")
                        : kwargs.containsKey("sep")
                                ? stringArg(kwargs.get("sep"), line, "sep") : "T";
                if (sep.length() != 1) {
                    throw new MiniError(line, "ValueError", "sep يجب أن يكون حرفًا واحدًا");
                }
                String spec = args.size() > 1 ? stringArg(args.get(1), line, "timespec")
                        : kwargs.containsKey("timespec")
                                ? stringArg(kwargs.get("timespec"), line, "timespec")
                                : "auto";
                return applyTimespec(datetimeIso((PyDateTime) receiver, sep.charAt(0)),
                        spec, line);
            }
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            return dateIso(date);
        }
        if ("strftime".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            return strftimeFormat(stringArg(args.get(0), line, "الصيغة"),
                    date, time, offset, line);
        }
        if ("replace".equals(name)) {
            needArgs(name, args, 0, line);
            try {
                if (isDatetime) {
                    noKwargs(name, kwargs, line, "year", "month", "day", "hour",
                            "minute", "second", "microsecond", "tzinfo", "fold");
                    LocalDateTime dt = LocalDateTime.of(
                            (int) longArgOr(kwargs.get("year"), date.getYear(), line, "year"),
                            (int) longArgOr(kwargs.get("month"), date.getMonthValue(), line, "month"),
                            (int) longArgOr(kwargs.get("day"), date.getDayOfMonth(), line, "day"),
                            (int) longArgOr(kwargs.get("hour"), time.getHour(), line, "hour"),
                            (int) longArgOr(kwargs.get("minute"), time.getMinute(), line, "minute"),
                            (int) longArgOr(kwargs.get("second"), time.getSecond(), line, "second"),
                            (int) longArgOr(kwargs.get("microsecond"),
                                    time.getNano() / 1000, line, "microsecond") * 1000);
                    checkDateYear(dt.getYear(), line);
                    Integer newOffset = kwargs.containsKey("tzinfo")
                            ? tzOffsetOf(kwargs.get("tzinfo"), line) : offset;
                    String newName = kwargs.containsKey("tzinfo")
                            ? tzNameOf(kwargs.get("tzinfo")) : tzName;
                    return new PyDateTime(dt, newOffset, newName);
                }
                noKwargs(name, kwargs, line, "year", "month", "day");
                LocalDate d = LocalDate.of(
                        (int) longArgOr(kwargs.get("year"), date.getYear(), line, "year"),
                        (int) longArgOr(kwargs.get("month"), date.getMonthValue(), line, "month"),
                        (int) longArgOr(kwargs.get("day"), date.getDayOfMonth(), line, "day"));
                checkDateYear(d.getYear(), line);
                return new PyDate(d);
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "تاريخ غير صالح");
            }
        }
        if ("timetuple".equals(name) || "utctimetuple".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            LocalDateTime dt = isDatetime
                    ? ((PyDateTime) receiver).dt : date.atStartOfDay();
            if ("utctimetuple".equals(name) && offset != null) {
                dt = dt.minusMinutes(offset);
            }
            return structTimeTuple(dt, dt.getDayOfYear());
        }
        if ("ctime".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            return strftimeFormat("%a %b %e %H:%M:%S %Y", date,
                    time == null ? LocalTime.MIDNIGHT : time, offset, line);
        }
        if ("toordinal".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            return date.toEpochDay() - LocalDate.of(1, 1, 1).toEpochDay() + 1;
        }
        if ("isocalendar".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            List<Object> parts = new ArrayList<Object>();
            parts.add((long) date.getYear());
            parts.add((long) ((date.getDayOfYear() - 1) / 7 + 1));
            parts.add((long) date.getDayOfWeek().getValue());
            return new PyNamedTuple("IsoCalendarDate",
                    Arrays.asList("year", "week", "weekday"), parts);
        }
        if (isDatetime) {
            PyDateTime v = (PyDateTime) receiver;
            if ("date".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return new PyDate(date);
            }
            if ("time".equals(name) || "timetz".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return new PyTimeOfDay(time,
                        "timetz".equals(name) ? offset : null,
                        "timetz".equals(name) ? tzName : null);
            }
            if ("timestamp".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                // Naive datetimes are treated as UTC in this offline simulation
                // so results are deterministic on every device.
                return datetimeMicros(v) / 1000000.0;
            }
            if ("astimezone".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                noKwargs(name, kwargs, line, "tz");
                Object tz = args.isEmpty() ? kwargs.get("tz") : args.get(0);
                Integer target = tz == null ? 0 : tzOffsetOf(tz, line);
                long utcMicros = datetimeMicros(v);
                PyDateTime utc = datetimeFromTimestamp(utcMicros / 1000000.0,
                        target, tzNameOf(tz), line);
                return utc;
            }
            if ("utcoffset".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return offset == null ? null
                        : new PyTimeDelta(BigInteger.valueOf(offset * 60000000L));
            }
            if ("tzname".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return offset == null ? null
                        : (tzName != null ? tzName : "UTC" + tzSuffix(offset));
            }
            if ("dst".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                return offset == null ? null : new PyTimeDelta(BigInteger.ZERO);
            }
        }
        return NOT_HANDLED;
    }

    private static String applyTimespec(String iso, String spec, int line) {
        if ("auto".equals(spec)) return iso;
        int tAt = iso.indexOf('T');
        if (tAt < 0) tAt = iso.indexOf(' ');
        String datePart = tAt < 0 ? "" : iso.substring(0, tAt + 1);
        String timePart = tAt < 0 ? iso : iso.substring(tAt + 1);
        String suffix = "";
        int plus = timePart.indexOf('+');
        int minus = timePart.lastIndexOf('-');
        int signAt = Math.max(plus, minus);
        if (signAt > 0) {
            suffix = timePart.substring(signAt);
            timePart = timePart.substring(0, signAt);
        }
        String[] parts = timePart.split(":");
        String hour = parts.length > 0 ? parts[0] : "00";
        String minute = parts.length > 1 ? parts[1] : "00";
        String second = parts.length > 2 ? parts[2] : "00";
        String frac = "";
        int dot = second.indexOf('.');
        if (dot >= 0) {
            frac = second.substring(dot + 1);
            second = second.substring(0, dot);
        }
        while (frac.length() < 6) frac += "0";
        String result;
        if ("hours".equals(spec)) result = hour;
        else if ("minutes".equals(spec)) result = hour + ":" + minute;
        else if ("seconds".equals(spec)) result = hour + ":" + minute + ":" + second;
        else if ("milliseconds".equals(spec)) {
            result = hour + ":" + minute + ":" + second + "." + frac.substring(0, 3);
        } else if ("microseconds".equals(spec)) {
            result = hour + ":" + minute + ":" + second + "." + frac;
        } else {
            throw new MiniError(line, "ValueError", "timespec غير مدعوم: " + spec);
        }
        return datePart + result + suffix;
    }

    private static Object nativeMethod2(Interp interp, Object receiver, String name,
                                        List<Object> args, Map<String, Object> kwargs,
                                        int line) {
        if (receiver instanceof PyPattern) {
            return patternMethod(interp, (PyPattern) receiver, name, args, kwargs, line);
        }
        if (receiver instanceof PyMatch) {
            return matchMethod(interp, (PyMatch) receiver, name, args, kwargs, line);
        }
        if (receiver instanceof PyTemplate) {
            PyTemplate template = (PyTemplate) receiver;
            if ("get_identifiers".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                PyList out = new PyList();
                for (String id : templateIdentifiers(template.template)) {
                    out.items.add(id);
                }
                return out;
            }
            if ("is_valid".equals(name)) {
                needArgs(name, args, 0, line);
                noKwargs(name, kwargs, line);
                try {
                    templateSubstitute(interp, template.template, new PyDict(),
                            noKwargs(), true, line);
                    return true;
                } catch (MiniError e) {
                    return false;
                }
            }
            if ("substitute".equals(name) || "safe_substitute".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                PyDict mapping = args.isEmpty() ? new PyDict()
                        : dictFromArg(interp, args.get(0), line);
                return templateSubstitute(interp, template.template, mapping, kwargs,
                        "safe_substitute".equals(name), line);
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyTextWrapper) {
            PyTextWrapper wrapper = (PyTextWrapper) receiver;
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String text = stringArg(args.get(0), line, "النص");
            List<String> lines = textwrapWrap(interp, text, wrapper, line);
            if ("wrap".equals(name)) return new PyList(new ArrayList<Object>(lines));
            if ("fill".equals(name)) return joinStrings(lines, "\n");
            return NOT_HANDLED;
        }
        if (receiver instanceof PyBytes) {
            return bytesMethod(interp, (PyBytes) receiver, name, args, kwargs, line);
        }
        if (receiver instanceof PyArray) {
            PyArray array = (PyArray) receiver;
            noKwargs(name, kwargs, line);
            if ("append".equals(name)) {
                needArgs(name, args, 1, line);
                array.items.add(arrayValue(array.typecode, args.get(0), line));
                checkCollectionSize(array.items.size(), line);
                return null;
            }
            if ("extend".equals(name) || "fromlist".equals(name)) {
                needArgs(name, args, 1, line);
                fillArray(interp, array, args.get(0), line);
                return null;
            }
            if ("frombytes".equals(name)) {
                needArgs(name, args, 1, line);
                fillArray(interp, array, args.get(0), line);
                return null;
            }
            if ("insert".equals(name)) {
                needArgs(name, args, 2, line);
                long idx = strictLong(args.get(0), line, "الفهرس");
                int i = idx < 0 ? (int) Math.max(0, idx + array.items.size())
                        : (int) Math.min(idx, array.items.size());
                array.items.add(i, arrayValue(array.typecode, args.get(1), line));
                checkCollectionSize(array.items.size(), line);
                return null;
            }
            if ("remove".equals(name)) {
                needArgs(name, args, 1, line);
                for (int i = 0; i < array.items.size(); i++) {
                    if (valuesEqual(interp, array.items.get(i), args.get(0), line)) {
                        array.items.remove(i);
                        return null;
                    }
                }
                throw new MiniError(line, "ValueError", "العنصر غير موجود في array");
            }
            if ("pop".equals(name)) {
                needArgsRange(name, args, 0, 1, line);
                if (array.items.isEmpty()) {
                    throw new MiniError(line, "IndexError", "pop من array فارغ");
                }
                int i = args.isEmpty() ? array.items.size() - 1
                        : normalizeIndex(strictLong(args.get(0), line, "الفهرس"),
                                array.items.size(), line, "الفهرس");
                return array.items.remove(i);
            }
            if ("index".equals(name)) {
                needArgsRange(name, args, 1, 3, line);
                for (int i = 0; i < array.items.size(); i++) {
                    if (valuesEqual(interp, array.items.get(i), args.get(0), line)) {
                        return (long) i;
                    }
                }
                throw new MiniError(line, "ValueError", "العنصر غير موجود في array");
            }
            if ("count".equals(name)) {
                needArgs(name, args, 1, line);
                long count = 0;
                for (Object item : array.items) {
                    if (valuesEqual(interp, item, args.get(0), line)) count++;
                }
                return count;
            }
            if ("reverse".equals(name)) {
                needArgs(name, args, 0, line);
                Collections.reverse(array.items);
                return null;
            }
            if ("clear".equals(name)) {
                needArgs(name, args, 0, line);
                array.items.clear();
                return null;
            }
            if ("tolist".equals(name)) {
                needArgs(name, args, 0, line);
                return new PyList(new ArrayList<Object>(array.items));
            }
            if ("tobytes".equals(name)) {
                needArgs(name, args, 0, line);
                return new PyBytes(arrayToBytes(array, line));
            }
            if ("byteswap".equals(name)) {
                needArgs(name, args, 0, line);
                return null;
            }
            if ("buffer_info".equals(name)) {
                needArgs(name, args, 0, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add((long) System.identityHashCode(array));
                pair.add((long) array.items.size());
                return new PyTuple(pair);
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyHash) {
            PyHash hash = (PyHash) receiver;
            noKwargs(name, kwargs, line);
            if ("update".equals(name)) {
                needArgs(name, args, 1, line);
                PyBytes bytes = toBytesValue(interp, args.get(0), line);
                if (hash.data.length() + bytes.data.length > 100000) {
                    throw limitError(line, "تجاوز حد حجم بيانات hashlib المسموح");
                }
                interp.step(line, 1 + bytes.data.length / 100);
                hash.data.append(new String(bytes.data, StandardCharsets.ISO_8859_1));
                return null;
            }
            if ("copy".equals(name)) {
                needArgs(name, args, 0, line);
                PyHash copy = new PyHash(hash.algo);
                copy.data.append(hash.data);
                return copy;
            }
            if ("digest".equals(name) || "hexdigest".equals(name)) {
                needArgs(name, args, 0, line);
                byte[] digest = computeDigest(hash.algo,
                        hash.data.toString().getBytes(StandardCharsets.ISO_8859_1), line);
                if ("digest".equals(name)) return new PyBytes(digest);
                return bytesToHex(digest);
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyPurePath) {
            PyPurePath path = (PyPurePath) receiver;
            noKwargs(name, kwargs, line);
            if ("with_name".equals(name) || "with_stem".equals(name)) {
                needArgs(name, args, 1, line);
                String newName = stringArg(args.get(0), line, "الاسم");
                if (newName.contains("/") || newName.contains("\\") || newName.isEmpty()) {
                    throw new MiniError(line, "ValueError", "اسم ملف غير صالح");
                }
                Object parent = nativeGetAttr(interp, path, "parent", line);
                String suffix = "with_stem".equals(name)
                        ? (String) nativeGetAttr(interp, path, "suffix", line) : "";
                return nativeArithmetic(interp, "/", parent, newName + suffix, line);
            }
            if ("with_suffix".equals(name)) {
                needArgs(name, args, 1, line);
                String suffix = stringArg(args.get(0), line, "اللاحقة");
                if (!suffix.isEmpty() && !suffix.startsWith(".")) {
                    throw new MiniError(line, "ValueError",
                            "اللاحقة يجب أن تبدأ بنقطة أو تكون فارغة");
                }
                String stem = (String) nativeGetAttr(interp, path, "stem", line);
                Object parent = nativeGetAttr(interp, path, "parent", line);
                return nativeArithmetic(interp, "/", parent, stem + suffix, line);
            }
            if ("joinpath".equals(name)) {
                Object result = path;
                for (Object a : args) {
                    result = nativeArithmetic(interp, "/", result, a, line);
                }
                return result;
            }
            if ("match".equals(name)) {
                needArgs(name, args, 1, line);
                String pattern = stringArg(args.get(0), line, "نمط match");
                return fnmatch(path.path.replace('\\', '/'), pattern);
            }
            if ("is_absolute".equals(name)) {
                needArgs(name, args, 0, line);
                return path.path.startsWith("/") || path.path.startsWith("\\")
                        || (path.windows && path.path.length() >= 3
                                && path.path.charAt(1) == ':');
            }
            if ("as_posix".equals(name)) {
                needArgs(name, args, 0, line);
                return path.path.replace('\\', '/');
            }
            if ("relative_to".equals(name) || "is_relative_to".equals(name)) {
                needArgs(name, args, 1, line);
                String other = args.get(0) instanceof PyPurePath
                        ? ((PyPurePath) args.get(0)).path
                        : stringArg(args.get(0), line, "المسار");
                String base = normalizePath(other, path.windows);
                String full = path.path;
                boolean relative = full.equals(base)
                        || full.startsWith(base + (path.windows ? "\\" : "/"));
                if ("is_relative_to".equals(name)) return relative;
                if (!relative) {
                    throw new MiniError(line, "ValueError",
                            "المسار ليس داخل المسار الأساسي");
                }
                String rest = full.equals(base) ? "."
                        : full.substring(base.length() + 1);
                return new PyPurePath(rest, path.windows);
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyLruCache) {
            PyLruCache cache = (PyLruCache) receiver;
            noKwargs(name, kwargs, line);
            if ("cache_info".equals(name)) {
                needArgs(name, args, 0, line);
                List<Object> parts = new ArrayList<Object>();
                parts.add(cache.hits);
                parts.add(cache.misses);
                parts.add(cache.maxsize == null ? null : (long) cache.maxsize);
                parts.add((long) cache.cache.size());
                return new PyNamedTuple("CacheInfo",
                        Arrays.asList("hits", "misses", "maxsize", "currsize"), parts);
            }
            if ("cache_clear".equals(name)) {
                needArgs(name, args, 0, line);
                cache.cache.clear();
                cache.hits = 0;
                cache.misses = 0;
                return null;
            }
            if ("cache_parameters".equals(name)) {
                needArgs(name, args, 0, line);
                PyDict d = new PyDict();
                d.put("maxsize", cache.maxsize == null ? null : (long) cache.maxsize, line);
                d.put("typed", false, line);
                return d;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyDecimalContext) {
            PyDecimalContext ctx = (PyDecimalContext) receiver;
            noKwargs(name, kwargs, line);
            if ("copy".equals(name)) {
                needArgs(name, args, 0, line);
                PyDecimalContext copy = new PyDecimalContext();
                copy.prec = ctx.prec;
                copy.rounding = ctx.rounding;
                copy.roundingName = ctx.roundingName;
                return copy;
            }
            if ("create_decimal".equals(name)
                    || "create_decimal_from_float".equals(name)) {
                needArgs(name, args, 1, line);
                Object v = args.get(0);
                BigDecimal d;
                if (v instanceof String) d = decimalFromString((String) v, line);
                else if (v instanceof PyDecimal) d = ((PyDecimal) v).value;
                else if (v instanceof Long || v instanceof Boolean) {
                    d = BigDecimal.valueOf(toLong(v, line, "العدد"));
                } else {
                    double dv = numericArg(v, line, "وسيط create_decimal");
                    if (!Double.isFinite(dv)) {
                        throw new MiniError(line, "InvalidOperation",
                                "Decimal لما لا نهاية وNaN غير مدعوم هنا");
                    }
                    d = new BigDecimal(dv);
                }
                return checkedDecimal(d.round(new MathContext(ctx.prec, ctx.rounding)),
                        line);
            }
            if ("clear_flags".equals(name) || "clear_traps".equals(name)) {
                needArgs(name, args, 0, line);
                return null;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyContextManager) {
            PyContextManager cm = (PyContextManager) receiver;
            noKwargs(name, kwargs, line);
            if ("__enter__".equals(name)) {
                needArgs(name, args, 0, line);
                if ("decimal-local".equals(cm.kind)) {
                    PyDecimalContext copy = new PyDecimalContext();
                    copy.prec = interp.decimalContext.prec;
                    copy.rounding = interp.decimalContext.rounding;
                    copy.roundingName = interp.decimalContext.roundingName;
                    // Mutate the manager's saved slot through a fresh manager is
                    // not possible (final), so store copy in interp stack via
                    // the manager value holder: value is the new context.
                    interp.decimalContextStack.push(interp.decimalContext);
                    interp.decimalContext = (PyDecimalContext) cm.value;
                    return cm.value;
                }
                return cm.value;
            }
            if ("__exit__".equals(name)) {
                needArgs(name, args, 3, line);
                if ("decimal-local".equals(cm.kind)) {
                    if (!interp.decimalContextStack.isEmpty()) {
                        interp.decimalContext = interp.decimalContextStack.pop();
                    }
                    return false;
                }
                if ("closing".equals(cm.kind)) {
                    Object closeFn = getAttr(interp, cm.value, "close", line);
                    callValue(interp, closeFn, noArgs(), noKwargs(), line);
                    return false;
                }
                if ("suppress".equals(cm.kind)) {
                    Object excType = args.get(0);
                    if (excType == null) return false;
                    for (Object wanted : cm.types) {
                        if (wanted == excType) return true;
                        if (wanted instanceof PyType && excType instanceof PyType
                                && exceptionTypeMatches(((PyType) excType).name,
                                        ((PyType) wanted).name)) return true;
                        if (wanted instanceof PyClass && excType instanceof PyType
                                && ((PyClass) wanted).name.equals(
                                        ((PyType) excType).name)) return true;
                    }
                    return false;
                }
                return false;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof Long || receiver instanceof Boolean) {
            long v = toLong(receiver, line, "العدد");
            noKwargs(name, kwargs, line, "signed");
            if ("bit_length".equals(name)) {
                needArgs(name, args, 0, line);
                return (long) (64 - Long.numberOfLeadingZeros(Math.abs(v)));
            }
            if ("bit_count".equals(name)) {
                needArgs(name, args, 0, line);
                return (long) Long.bitCount(v);
            }
            if ("as_integer_ratio".equals(name)) {
                needArgs(name, args, 0, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add(v);
                pair.add(1L);
                return new PyTuple(pair);
            }
            if ("is_integer".equals(name)) {
                needArgs(name, args, 0, line);
                return true;
            }
            if ("conjugate".equals(name)) {
                needArgs(name, args, 0, line);
                return v;
            }
            if ("to_bytes".equals(name)) {
                needArgsRange(name, args, 2, 3, line);
                long length = strictLong(args.get(0), line, "length");
                String order = stringArg(args.get(1), line, "byteorder");
                boolean signed = args.size() == 3
                        ? truthy(interp, args.get(2), line)
                        : kwargs.containsKey("signed")
                                && truthy(interp, kwargs.get("signed"), line);
                if (length < 0 || length > MAX_COLLECTION_SIZE) {
                    throw limitError(line, "تجاوز حد حجم bytes المسموح");
                }
                if (!signed && v < 0) {
                    throw new MiniError(line, "OverflowError",
                            "عدد سالب لا يُحوّل إلى bytes دون signed");
                }
                byte[] data = new byte[(int) length];
                long remaining = v;
                if ("big".equals(order)) {
                    for (int i = data.length - 1; i >= 0; i--) {
                        data[i] = (byte) (remaining & 0xFF);
                        remaining >>= 8;
                    }
                } else if ("little".equals(order)) {
                    for (int i = 0; i < data.length; i++) {
                        data[i] = (byte) (remaining & 0xFF);
                        remaining >>= 8;
                    }
                } else {
                    throw new MiniError(line, "ValueError",
                            "byteorder يجب أن يكون big أو little");
                }
                if ((signed && remaining != 0 && remaining != -1)
                        || (!signed && remaining != 0)) {
                    throw new MiniError(line, "OverflowError",
                            "العدد لا يتسع في عدد البايتات المطلوب");
                }
                return new PyBytes(data);
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof Double) {
            double v = (Double) receiver;
            noKwargs(name, kwargs, line);
            if ("as_integer_ratio".equals(name)) {
                needArgs(name, args, 0, line);
                PyFraction f = toFraction(v, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add(bigIntegerToLong(f.num, line));
                pair.add(bigIntegerToLong(f.den, line));
                return new PyTuple(pair);
            }
            if ("is_integer".equals(name)) {
                needArgs(name, args, 0, line);
                return Double.isFinite(v) && v == Math.floor(v);
            }
            if ("hex".equals(name)) {
                needArgs(name, args, 0, line);
                return Double.toHexString(v);
            }
            if ("conjugate".equals(name)) {
                needArgs(name, args, 0, line);
                return v;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof String) {
            return extraStrMethod(interp, (String) receiver, name, args, kwargs, line);
        }
        if (receiver instanceof PySet) {
            PySet set = (PySet) receiver;
            noKwargs(name, kwargs, line);
            if ("pop".equals(name)) {
                needArgs(name, args, 0, line);
                if (set.elems.isEmpty()) {
                    throw new MiniError(line, "KeyError", "pop من مجموعة فارغة");
                }
                Object value = set.elems.get(0);
                set.remove(value, line);
                return value;
            }
            if ("intersection_update".equals(name)
                    || "difference_update".equals(name)
                    || "symmetric_difference_update".equals(name)) {
                for (Object a : args) {
                    PySet other = toPySet(interp, a, line);
                    String op = "intersection_update".equals(name) ? "&"
                            : "difference_update".equals(name) ? "-" : "^";
                    PySet result = (PySet) setOperation(interp, op, set, other, line);
                    set.clear();
                    for (Object e : result.elems) set.add(e, line);
                }
                return null;
            }
            return NOT_HANDLED;
        }
        if (receiver instanceof PyDict && "popitem".equals(name)) {
            PyDict dict = (PyDict) receiver;
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            if (dict.size() == 0) {
                throw new MiniError(line, "KeyError", "popitem من قاموس فارغ");
            }
            Object key = dict.keys.get(dict.size() - 1);
            Object value = dict.remove(key, line);
            List<Object> pair = new ArrayList<Object>();
            pair.add(key);
            pair.add(value);
            return new PyTuple(pair);
        }
        return NOT_HANDLED;
    }

    private static String joinStrings(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static List<String> templateIdentifiers(String template) {
        List<String> ids = new ArrayList<String>();
        for (int i = 0; i < template.length(); i++) {
            if (template.charAt(i) != '$' || i + 1 >= template.length()) continue;
            char next = template.charAt(i + 1);
            if (next == '$') { i++; continue; }
            if (next == '{') {
                int close = template.indexOf('}', i + 2);
                if (close > i + 2) {
                    String id = template.substring(i + 2, close);
                    if (!ids.contains(id)) ids.add(id);
                    i = close;
                }
                continue;
            }
            if (Character.isLetter(next) || next == '_') {
                int j = i + 1;
                while (j < template.length()
                        && (Character.isLetterOrDigit(template.charAt(j))
                                || template.charAt(j) == '_')) j++;
                String id = template.substring(i + 1, j);
                if (!ids.contains(id)) ids.add(id);
                i = j - 1;
            }
        }
        return ids;
    }

    private static String templateSubstitute(Interp interp, String template,
                                             PyDict mapping,
                                             Map<String, Object> kwargs,
                                             boolean safe, int line) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < template.length(); i++) {
            char c = template.charAt(i);
            if (c != '$') { sb.append(c); continue; }
            if (i + 1 >= template.length()) {
                if (safe) { sb.append('$'); break; }
                throw new MiniError(line, "ValueError", "قالب Template ناقص عند $");
            }
            char next = template.charAt(i + 1);
            if (next == '$') { sb.append('$'); i++; continue; }
            String id;
            int end;
            if (next == '{') {
                int close = template.indexOf('}', i + 2);
                if (close < 0) {
                    if (safe) { sb.append(template.substring(i)); break; }
                    throw new MiniError(line, "ValueError", "قالب Template ناقص: ينقص }");
                }
                id = template.substring(i + 2, close);
                end = close;
            } else if (Character.isLetter(next) || next == '_') {
                int j = i + 1;
                while (j < template.length()
                        && (Character.isLetterOrDigit(template.charAt(j))
                                || template.charAt(j) == '_')) j++;
                id = template.substring(i + 1, j);
                end = j - 1;
            } else {
                if (safe) { sb.append('$'); continue; }
                throw new MiniError(line, "ValueError",
                        "قالب Template غير صالح عند $" + next);
            }
            Object value;
            if (kwargs.containsKey(id)) value = kwargs.get(id);
            else if (mapping.has(id, line)) value = mapping.get(id, line);
            else if (safe) {
                sb.append(template, i, end + 1);
                i = end;
                continue;
            } else {
                throw new MiniError(line, "KeyError",
                        "مفتاح Template غير موجود: " + id);
            }
            sb.append(format(interp, value, line));
            if (sb.length() > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح");
            }
            i = end;
        }
        checkStringLength(sb.toString(), line);
        return sb.toString();
    }

    private static byte[] arrayToBytes(PyArray array, int line) {
        int itemSize = arrayItemSize(array.typecode);
        checkCollectionSize(array.items.size() * itemSize, line);
        byte[] data = new byte[array.items.size() * itemSize];
        for (int i = 0; i < array.items.size(); i++) {
            Object item = array.items.get(i);
            long bits;
            if (array.typecode.equals("f")) {
                bits = Float.floatToIntBits(((Number) item).floatValue()) & 0xFFFFFFFFL;
            } else if (array.typecode.equals("d")) {
                bits = Double.doubleToLongBits(((Number) item).doubleValue());
            } else {
                bits = ((Number) item).longValue();
            }
            for (int j = 0; j < itemSize; j++) {
                data[i * itemSize + j] = (byte) (bits & 0xFF);
                bits >>= 8;
            }
        }
        return data;
    }

    private static byte[] computeDigest(String algo, byte[] data, int line) {
        String javaName;
        if ("md5".equals(algo)) javaName = "MD5";
        else if ("sha1".equals(algo)) javaName = "SHA-1";
        else if ("sha224".equals(algo)) javaName = "SHA-224";
        else if ("sha256".equals(algo)) javaName = "SHA-256";
        else if ("sha384".equals(algo)) javaName = "SHA-384";
        else if ("sha512".equals(algo)) javaName = "SHA-512";
        else if (algo.startsWith("sha3_")) javaName = "SHA3-" + algo.substring(5);
        else if ("blake2b".equals(algo) || "blake2s".equals(algo)) {
            throw new MiniError(line, "ValueError",
                    "خوارزمية " + algo + " غير متاحة في هذه المحاكاة على هذا الجهاز");
        } else {
            throw new MiniError(line, "ValueError", "خوارزمية تجزئة غير مدعومة: " + algo);
        }
        try {
            return MessageDigest.getInstance(javaName).digest(data);
        } catch (Exception e) {
            throw new MiniError(line, "ValueError",
                    "خوارزمية " + algo + " غير متاحة على هذا الجهاز");
        }
    }

    private static String bytesToHex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) {
            String hex = Integer.toHexString(b & 0xFF);
            if (hex.length() < 2) sb.append('0');
            sb.append(hex);
        }
        return sb.toString();
    }

    private static boolean fnmatch(String text, String pattern) {
        // Bounded glob matching: * ? [seq] [!seq]
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*') regex.append(".*");
            else if (c == '?') regex.append('.');
            else if (c == '[') {
                int close = pattern.indexOf(']', i + 1);
                if (close < 0) regex.append("\\[");
                else {
                    String inside = pattern.substring(i + 1, close);
                    if (inside.startsWith("!")) inside = "^" + inside.substring(1);
                    regex.append('[').append(inside.replace("\\", "\\\\")).append(']');
                    i = close;
                }
            } else if ("\\.+()|^{} $".indexOf(c) >= 0) {
                regex.append('\\').append(c);
            } else regex.append(c);
        }
        try {
            return Pattern.compile(regex.toString(), Pattern.DOTALL)
                    .matcher(text).matches();
        } catch (PatternSyntaxException e) {
            return false;
        }
    }

    private static Object extraStrMethod(Interp interp, String s, String name,
                                         List<Object> args, Map<String, Object> kwargs,
                                         int line) {
        interp.step(line, 1 + s.length() / 100);
        if ("encode".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            noKwargs(name, kwargs, line, "encoding", "errors");
            String encoding = args.isEmpty()
                    ? (kwargs.containsKey("encoding")
                            ? stringArg(kwargs.get("encoding"), line, "encoding") : "utf-8")
                    : stringArg(args.get(0), line, "encoding");
            byte[] data = stringToBytes(s, encoding, line);
            checkCollectionSize(data.length, line);
            return new PyBytes(data);
        }
        if ("format_map".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            PyDict mapping = dictFromArg(interp, args.get(0), line);
            return stringFormatMap(interp, s, mapping, line);
        }
        if ("removeprefix".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String prefix = stringArg(args.get(0), line, "prefix");
            return s.startsWith(prefix) ? s.substring(prefix.length()) : s;
        }
        if ("removesuffix".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String suffix = stringArg(args.get(0), line, "suffix");
            return !suffix.isEmpty() && s.endsWith(suffix)
                    ? s.substring(0, s.length() - suffix.length()) : s;
        }
        if ("casefold".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            return s.toLowerCase(Locale.ROOT).replace("ß", "ss");
        }
        if ("expandtabs".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            noKwargs(name, kwargs, line, "tabsize");
            long tabsize = args.isEmpty()
                    ? (kwargs.containsKey("tabsize")
                            ? strictLong(kwargs.get("tabsize"), line, "tabsize") : 8)
                    : strictLong(args.get(0), line, "tabsize");
            if (tabsize < 0 || tabsize > 100) {
                throw new MiniError(line, "ValueError", "tabsize خارج النطاق");
            }
            StringBuilder sb = new StringBuilder();
            int col = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\t') {
                    int spaces = tabsize == 0 ? 0 : (int) (tabsize - col % tabsize);
                    for (int j = 0; j < spaces; j++) sb.append(' ');
                    col += spaces;
                } else {
                    sb.append(c);
                    col = c == '\n' || c == '\r' ? 0 : col + 1;
                }
                if (sb.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول النص المسموح");
                }
            }
            return sb.toString();
        }
        if ("isidentifier".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            if (s.isEmpty()) return false;
            int[] cps = s.codePoints().toArray();
            if (!Character.isLetter(cps[0]) && cps[0] != '_') return false;
            for (int cp : cps) {
                if (!Character.isLetterOrDigit(cp) && cp != '_') return false;
            }
            return true;
        }
        if ("isprintable".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            for (int cp : s.codePoints().toArray()) {
                int type = Character.getType(cp);
                if (type == Character.CONTROL || type == Character.FORMAT
                        || type == Character.UNASSIGNED
                        || type == Character.PRIVATE_USE
                        || type == Character.SURROGATE) return false;
                if (cp != ' ' && (type == Character.SPACE_SEPARATOR
                        || type == Character.LINE_SEPARATOR
                        || type == Character.PARAGRAPH_SEPARATOR)) return false;
            }
            return true;
        }
        if ("isascii".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 127) return false;
            return true;
        }
        if ("isdecimal".equals(name) || "isnumeric".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            if (s.isEmpty()) return false;
            for (int cp : s.codePoints().toArray()) {
                if ("isdecimal".equals(name)
                        ? Character.getType(cp) != Character.DECIMAL_DIGIT_NUMBER
                        : !Character.isDigit(cp)
                                && Character.getType(cp) != Character.LETTER_NUMBER
                                && Character.getType(cp) != Character.OTHER_NUMBER) {
                    return false;
                }
            }
            return true;
        }
        if ("translate".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            if (!(args.get(0) instanceof PyDict)) {
                throw new MiniError(line, "TypeError", "translate تحتاج جدول maketrans");
            }
            PyDict table = (PyDict) args.get(0);
            StringBuilder sb = new StringBuilder();
            for (int cp : s.codePoints().toArray()) {
                if (!table.has((long) cp, line)) {
                    sb.appendCodePoint(cp);
                    continue;
                }
                Object mapped = table.get((long) cp, line);
                if (mapped == null) continue;
                if (mapped instanceof String) sb.append((String) mapped);
                else sb.appendCodePoint((int) strictLong(mapped, line, "قيمة translate"));
                if (sb.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول النص المسموح");
                }
            }
            return sb.toString();
        }
        if ("maketrans".equals(name)) {
            return callNativeClassMethod(interp, "str.maketrans", args, kwargs, line);
        }
        return NOT_HANDLED;
    }

    private static String stringFormatMap(Interp interp, String fmt, PyDict mapping,
                                          int line) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < fmt.length(); i++) {
            char c = fmt.charAt(i);
            if (c == '{' && i + 1 < fmt.length() && fmt.charAt(i + 1) == '{') {
                sb.append('{');
                i++;
                continue;
            }
            if (c == '}' && i + 1 < fmt.length() && fmt.charAt(i + 1) == '}') {
                sb.append('}');
                i++;
                continue;
            }
            if (c != '{') { sb.append(c); continue; }
            int close = fmt.indexOf('}', i + 1);
            if (close < 0) {
                throw new MiniError(line, "ValueError", "قوس تنسيق غير مغلق");
            }
            String inside = fmt.substring(i + 1, close);
            String key = inside;
            String spec = "";
            int colon = inside.indexOf(':');
            if (colon >= 0) {
                key = inside.substring(0, colon);
                spec = inside.substring(colon + 1);
            }
            String conversion = "";
            int bang = key.indexOf('!');
            if (bang >= 0) {
                conversion = key.substring(bang + 1);
                key = key.substring(0, bang);
            }
            if (!mapping.has(key, line)) {
                throw new MiniError(line, "KeyError", "مفتاح format_map غير موجود: " + key);
            }
            Object value = mapping.get(key, line);
            String piece = "r".equals(conversion) ? repr(interp, value, line)
                    : "a".equals(conversion) ? asciiRepr(interp, value, line)
                    : format(interp, value, line);
            if (!spec.isEmpty()) piece = formatWithSpec(interp, value, spec, line);
            sb.append(piece);
            if (sb.length() > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح");
            }
            i = close;
        }
        return sb.toString();
    }

    private static String asciiRepr(Interp interp, Object v, int line) {
        String r = repr(interp, v, line);
        StringBuilder sb = new StringBuilder();
        for (int cp : r.codePoints().toArray()) {
            if (cp < 128) sb.appendCodePoint(cp);
            else if (cp <= 0xFF) {
                sb.append("\\x");
                String hex = Integer.toHexString(cp);
                if (hex.length() < 2) sb.append('0');
                sb.append(hex);
            } else if (cp <= 0xFFFF) {
                sb.append("\\u");
                String hex = Integer.toHexString(cp);
                for (int i = hex.length(); i < 4; i++) sb.append('0');
                sb.append(hex);
            } else {
                sb.append("\\U");
                String hex = Integer.toHexString(cp);
                for (int i = hex.length(); i < 8; i++) sb.append('0');
                sb.append(hex);
            }
        }
        return sb.toString();
    }

    private static Object bytesMethod(Interp interp, PyBytes receiver, String name,
                                      List<Object> args, Map<String, Object> kwargs,
                                      int line) {
        byte[] data = receiver.data;
        String latin = new String(data, StandardCharsets.ISO_8859_1);
        interp.step(line, 1 + data.length / 100);
        if ("decode".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            noKwargs(name, kwargs, line, "encoding", "errors");
            String encoding = args.isEmpty()
                    ? (kwargs.containsKey("encoding")
                            ? stringArg(kwargs.get("encoding"), line, "encoding") : "utf-8")
                    : stringArg(args.get(0), line, "encoding");
            String result = bytesToString(data, encoding, line);
            checkStringLength(result, line);
            return result;
        }
        if ("hex".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            noKwargs(name, kwargs, line, "sep", "bytes_per_sep");
            String sep = args.isEmpty() ? ""
                    : args.get(0) instanceof PyBytes
                            ? bytesToString(((PyBytes) args.get(0)).data, "ascii", line)
                            : stringArg(args.get(0), line, "sep");
            long per = args.size() == 2
                    ? strictLong(args.get(1), line, "bytes_per_sep") : 1;
            String hex = bytesToHex(data);
            if (sep.isEmpty() || per == 0) return hex;
            StringBuilder sb = new StringBuilder();
            int group = (int) Math.abs(per) * 2;
            for (int i = 0; i < hex.length(); i += group) {
                if (sb.length() > 0) sb.append(sep);
                sb.append(hex, i, Math.min(hex.length(), i + group));
            }
            checkStringLength(sb.toString(), line);
            return sb.toString();
        }
        if ("fromhex".equals(name)) {
            return callNativeClassMethod(interp,
                    receiver instanceof PyByteArray ? "bytearray.fromhex" : "bytes.fromhex",
                    args, kwargs, line);
        }
        if ("join".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            List<Object> parts = materialize(interp, args.get(0), line);
            int total = 0;
            List<byte[]> chunks = new ArrayList<byte[]>();
            for (Object part : parts) {
                PyBytes chunk = toBytesValue(interp, part, line);
                chunks.add(chunk.data);
                total += chunk.data.length;
            }
            if (!chunks.isEmpty()) total += data.length * (chunks.size() - 1);
            checkCollectionSize(total, line);
            byte[] result = new byte[total];
            int pos = 0;
            for (int i = 0; i < chunks.size(); i++) {
                if (i > 0) {
                    System.arraycopy(data, 0, result, pos, data.length);
                    pos += data.length;
                }
                System.arraycopy(chunks.get(i), 0, result, pos, chunks.get(i).length);
                pos += chunks.get(i).length;
            }
            return receiver instanceof PyByteArray
                    ? new PyByteArray(result) : new PyBytes(result);
        }
        if ("split".equals(name) || "rsplit".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            noKwargs(name, kwargs, line, "sep", "maxsplit");
            Object sepObj = args.isEmpty() ? kwargs.get("sep") : args.get(0);
            long maxsplit = args.size() == 2
                    ? strictLong(args.get(1), line, "maxsplit")
                    : kwargs.containsKey("maxsplit")
                            ? strictLong(kwargs.get("maxsplit"), line, "maxsplit") : -1;
            PyList out = new PyList();
            if (sepObj == null) {
                String trimmed = latin.trim();
                if (!trimmed.isEmpty()) {
                    for (String part : trimmed.split("\\s+")) {
                        out.items.add(new PyBytes(
                                part.getBytes(StandardCharsets.ISO_8859_1)));
                    }
                }
                return out;
            }
            String sep = new String(toBytesValue(interp, sepObj, line).data,
                    StandardCharsets.ISO_8859_1);
            if (sep.isEmpty()) {
                throw new MiniError(line, "ValueError", "فاصل فارغ");
            }
            List<String> parts = new ArrayList<String>();
            String rest = latin;
            long splits = 0;
            if ("split".equals(name)) {
                while (maxsplit < 0 || splits < maxsplit) {
                    int at = rest.indexOf(sep);
                    if (at < 0) break;
                    parts.add(rest.substring(0, at));
                    rest = rest.substring(at + sep.length());
                    splits++;
                    checkCollectionSize(parts.size() + 1, line);
                }
                parts.add(rest);
            } else {
                while (maxsplit < 0 || splits < maxsplit) {
                    int at = rest.lastIndexOf(sep);
                    if (at < 0) break;
                    parts.add(0, rest.substring(at + sep.length()));
                    rest = rest.substring(0, at);
                    splits++;
                    checkCollectionSize(parts.size() + 1, line);
                }
                parts.add(0, rest);
            }
            for (String part : parts) {
                out.items.add(new PyBytes(part.getBytes(StandardCharsets.ISO_8859_1)));
            }
            return out;
        }
        if ("startswith".equals(name) || "endswith".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            noKwargs(name, kwargs, line);
            List<Object> prefixes = args.get(0) instanceof PyTuple
                    ? ((PyTuple) args.get(0)).items : singleArg(args.get(0));
            int start = args.size() > 1
                    ? clampSliceBound(strictLong(args.get(1), line, "start"), data.length)
                    : 0;
            int end = args.size() > 2
                    ? clampSliceBound(strictLong(args.get(2), line, "end"), data.length)
                    : data.length;
            String slice = latin.substring(Math.min(start, end), Math.max(start, end));
            for (Object prefix : prefixes) {
                String p = new String(toBytesValue(interp, prefix, line).data,
                        StandardCharsets.ISO_8859_1);
                if ("startswith".equals(name) ? slice.startsWith(p) : slice.endsWith(p)) {
                    return true;
                }
            }
            return false;
        }
        if (nameIn(name, "find", "rfind", "index", "rindex", "count")) {
            needArgsRange(name, args, 1, 3, line);
            noKwargs(name, kwargs, line);
            Object subObj = args.get(0);
            String sub = subObj instanceof PyBytes || subObj instanceof PyList
                    ? new String(toBytesValue(interp, subObj, line).data,
                            StandardCharsets.ISO_8859_1)
                    : new String(new byte[]{(byte) strictLong(subObj, line, "البايت")},
                            StandardCharsets.ISO_8859_1);
            int start = args.size() > 1
                    ? clampSliceBound(strictLong(args.get(1), line, "start"), data.length)
                    : 0;
            int end = args.size() > 2
                    ? clampSliceBound(strictLong(args.get(2), line, "end"), data.length)
                    : data.length;
            String slice = latin.substring(Math.min(start, end), Math.max(start, end));
            if ("count".equals(name)) {
                if (sub.isEmpty()) return (long) (slice.length() + 1);
                long count = 0;
                int at = 0;
                while ((at = slice.indexOf(sub, at)) >= 0) {
                    count++;
                    at += sub.length();
                }
                return count;
            }
            int at = name.startsWith("r") ? slice.lastIndexOf(sub) : slice.indexOf(sub);
            if (at < 0 && name.contains("index")) {
                throw new MiniError(line, "ValueError", "الجزء غير موجود في bytes");
            }
            return at < 0 ? -1L : (long) (at + start);
        }
        if (nameIn(name, "upper", "lower", "title", "capitalize", "swapcase")) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            String result;
            if ("upper".equals(name)) result = asciiUpper(latin);
            else if ("lower".equals(name)) result = asciiLower(latin);
            else if ("swapcase".equals(name)) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < latin.length(); i++) {
                    char c = latin.charAt(i);
                    sb.append(c >= 'a' && c <= 'z' ? (char) (c - 32)
                            : c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
                }
                result = sb.toString();
            } else if ("capitalize".equals(name)) {
                result = latin.isEmpty() ? ""
                        : asciiUpper(latin.substring(0, 1))
                                + asciiLower(latin.substring(1));
            } else {
                StringBuilder sb = new StringBuilder();
                boolean wordStart = true;
                for (int i = 0; i < latin.length(); i++) {
                    char c = latin.charAt(i);
                    boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
                    if (letter && wordStart) sb.append(Character.toUpperCase(c));
                    else if (letter) sb.append(Character.toLowerCase(c));
                    else sb.append(c);
                    wordStart = !letter;
                }
                result = sb.toString();
            }
            byte[] resultData = result.getBytes(StandardCharsets.ISO_8859_1);
            return receiver instanceof PyByteArray
                    ? new PyByteArray(resultData) : new PyBytes(resultData);
        }
        if (nameIn(name, "strip", "lstrip", "rstrip")) {
            needArgsRange(name, args, 0, 1, line);
            noKwargs(name, kwargs, line);
            String chars = args.isEmpty() || args.get(0) == null
                    ? " \t\n\r\f\u000b"
                    : new String(toBytesValue(interp, args.get(0), line).data,
                            StandardCharsets.ISO_8859_1);
            int start = 0, end = latin.length();
            if (!"rstrip".equals(name)) {
                while (start < end && chars.indexOf(latin.charAt(start)) >= 0) start++;
            }
            if (!"lstrip".equals(name)) {
                while (end > start && chars.indexOf(latin.charAt(end - 1)) >= 0) end--;
            }
            byte[] resultData = latin.substring(start, end)
                    .getBytes(StandardCharsets.ISO_8859_1);
            return receiver instanceof PyByteArray
                    ? new PyByteArray(resultData) : new PyBytes(resultData);
        }
        if ("replace".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            noKwargs(name, kwargs, line);
            String old = new String(toBytesValue(interp, args.get(0), line).data,
                    StandardCharsets.ISO_8859_1);
            String replacement = new String(toBytesValue(interp, args.get(1), line).data,
                    StandardCharsets.ISO_8859_1);
            long count = args.size() == 3 ? strictLong(args.get(2), line, "count") : -1;
            String result = latin;
            if (count < 0) {
                result = result.replace(old, replacement);
            } else {
                for (long i = 0; i < count; i++) {
                    int at = result.indexOf(old);
                    if (at < 0) break;
                    result = result.substring(0, at) + replacement
                            + result.substring(at + old.length());
                }
            }
            checkCollectionSize(result.length(), line);
            byte[] resultData = result.getBytes(StandardCharsets.ISO_8859_1);
            return receiver instanceof PyByteArray
                    ? new PyByteArray(resultData) : new PyBytes(resultData);
        }
        if ("partition".equals(name) || "rpartition".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String sep = new String(toBytesValue(interp, args.get(0), line).data,
                    StandardCharsets.ISO_8859_1);
            if (sep.isEmpty()) throw new MiniError(line, "ValueError", "فاصل فارغ");
            int at = "partition".equals(name) ? latin.indexOf(sep) : latin.lastIndexOf(sep);
            List<Object> parts = new ArrayList<Object>();
            if (at < 0) {
                if ("partition".equals(name)) {
                    parts.add(receiver);
                    parts.add(new PyBytes(new byte[0]));
                    parts.add(new PyBytes(new byte[0]));
                } else {
                    parts.add(new PyBytes(new byte[0]));
                    parts.add(new PyBytes(new byte[0]));
                    parts.add(receiver);
                }
            } else {
                parts.add(new PyBytes(latin.substring(0, at)
                        .getBytes(StandardCharsets.ISO_8859_1)));
                parts.add(new PyBytes(sep.getBytes(StandardCharsets.ISO_8859_1)));
                parts.add(new PyBytes(latin.substring(at + sep.length())
                        .getBytes(StandardCharsets.ISO_8859_1)));
            }
            return new PyTuple(parts);
        }
        if (nameIn(name, "center", "ljust", "rjust", "zfill")) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line);
            long width = strictLong(args.get(0), line, "width");
            if (width > MAX_COLLECTION_SIZE) {
                throw limitError(line, "تجاوز حد حجم bytes المسموح");
            }
            String fill = "zfill".equals(name) ? "0"
                    : args.size() == 2
                            ? new String(toBytesValue(interp, args.get(1), line).data,
                                    StandardCharsets.ISO_8859_1)
                            : " ";
            if (fill.length() != 1) {
                throw new MiniError(line, "TypeError", "حرف الحشو يجب أن يكون بايتًا واحدًا");
            }
            String result = latin;
            if (result.length() < width) {
                int pad = (int) width - result.length();
                if ("ljust".equals(name)) result = result + repeatChar(fill.charAt(0), pad);
                else if ("center".equals(name)) {
                    int left = pad / 2 + (pad % 2);
                    result = repeatChar(fill.charAt(0), left) + result
                            + repeatChar(fill.charAt(0), pad - left);
                } else if ("zfill".equals(name)
                        && (result.startsWith("+") || result.startsWith("-"))) {
                    result = result.substring(0, 1) + repeatChar('0', pad)
                            + result.substring(1);
                } else {
                    result = repeatChar(fill.charAt(0), pad) + result;
                }
            }
            byte[] resultData = result.getBytes(StandardCharsets.ISO_8859_1);
            return receiver instanceof PyByteArray
                    ? new PyByteArray(resultData) : new PyBytes(resultData);
        }
        if (nameIn(name, "isdigit", "isalpha", "isalnum", "isspace", "islower",
                "isupper", "istitle")) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            if (data.length == 0) return false;
            boolean hasLetter = false, hasLower = false, hasUpper = false;
            for (byte raw : data) {
                int b = raw & 0xFF;
                boolean digit = b >= '0' && b <= '9';
                boolean lower = b >= 'a' && b <= 'z';
                boolean upper = b >= 'A' && b <= 'Z';
                boolean alpha = lower || upper;
                boolean space = b == ' ' || b == '\t' || b == '\n' || b == '\r'
                        || b == '\f' || b == 11;
                if ("isdigit".equals(name) && !digit) return false;
                if ("isalpha".equals(name) && !alpha) return false;
                if ("isalnum".equals(name) && !alpha && !digit) return false;
                if ("isspace".equals(name) && !space) return false;
                hasLetter |= alpha;
                hasLower |= lower;
                hasUpper |= upper;
            }
            if ("islower".equals(name)) return hasLetter && !hasUpper;
            if ("isupper".equals(name)) return hasLetter && !hasLower;
            if ("istitle".equals(name)) {
                return latin.equals(bytesMethod(interp, receiver, "title",
                        noArgs(), noKwargs(), line) instanceof PyBytes
                        ? new String(((PyBytes) bytesMethod(interp, receiver, "title",
                                noArgs(), noKwargs(), line)).data,
                                StandardCharsets.ISO_8859_1) : "");
            }
            return true;
        }
        if ("removeprefix".equals(name) || "removesuffix".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String affix = new String(toBytesValue(interp, args.get(0), line).data,
                    StandardCharsets.ISO_8859_1);
            String result = latin;
            if ("removeprefix".equals(name) && result.startsWith(affix)) {
                result = result.substring(affix.length());
            }
            if ("removesuffix".equals(name) && !affix.isEmpty()
                    && result.endsWith(affix)) {
                result = result.substring(0, result.length() - affix.length());
            }
            byte[] resultData = result.getBytes(StandardCharsets.ISO_8859_1);
            return receiver instanceof PyByteArray
                    ? new PyByteArray(resultData) : new PyBytes(resultData);
        }
        if ("splitlines".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            noKwargs(name, kwargs, line, "keepends");
            boolean keep = args.isEmpty()
                    ? kwargs.containsKey("keepends") && truthy(interp, kwargs.get("keepends"), line)
                    : truthy(interp, args.get(0), line);
            PyList out = new PyList();
            int start = 0;
            for (int i = 0; i < latin.length(); i++) {
                char c = latin.charAt(i);
                if (c == '\n' || c == '\r') {
                    int end = i;
                    int next = i + 1;
                    if (c == '\r' && next < latin.length() && latin.charAt(next) == '\n') {
                        next++;
                    }
                    out.items.add(new PyBytes(latin.substring(start, keep ? next : end)
                            .getBytes(StandardCharsets.ISO_8859_1)));
                    start = next;
                    i = next - 1;
                }
            }
            if (start < latin.length()) {
                out.items.add(new PyBytes(latin.substring(start)
                        .getBytes(StandardCharsets.ISO_8859_1)));
            }
            return out;
        }
        if ("expandtabs".equals(name)) {
            Object result = extraStrMethod(interp, latin, name, args, kwargs, line);
            byte[] resultData = ((String) result).getBytes(StandardCharsets.ISO_8859_1);
            return receiver instanceof PyByteArray
                    ? new PyByteArray(resultData) : new PyBytes(resultData);
        }
        if ("translate".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "delete");
            byte[] table = args.get(0) == null ? null
                    : toBytesValue(interp, args.get(0), line).data;
            if (table != null && table.length != 256) {
                throw new MiniError(line, "ValueError",
                        "جدول translate للبايتات يجب أن يكون 256 بايتًا");
            }
            String delete = args.size() == 2
                    ? new String(toBytesValue(interp, args.get(1), line).data,
                            StandardCharsets.ISO_8859_1)
                    : kwargs.containsKey("delete")
                            ? new String(toBytesValue(interp, kwargs.get("delete"), line).data,
                                    StandardCharsets.ISO_8859_1)
                            : "";
            StringBuilder sb = new StringBuilder();
            for (byte raw : data) {
                int b = raw & 0xFF;
                if (delete.indexOf((char) b) >= 0) continue;
                sb.append((char) (table == null ? b : table[b] & 0xFF));
            }
            byte[] resultData = sb.toString().getBytes(StandardCharsets.ISO_8859_1);
            return receiver instanceof PyByteArray
                    ? new PyByteArray(resultData) : new PyBytes(resultData);
        }
        if ("maketrans".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            byte[] from = toBytesValue(interp, args.get(0), line).data;
            byte[] to = toBytesValue(interp, args.get(1), line).data;
            if (from.length != to.length) {
                throw new MiniError(line, "ValueError", "maketrans: الطولان مختلفان");
            }
            byte[] table = new byte[256];
            for (int i = 0; i < 256; i++) table[i] = (byte) i;
            for (int i = 0; i < from.length; i++) table[from[i] & 0xFF] = to[i];
            return new PyBytes(table);
        }
        if (receiver instanceof PyByteArray) {
            // bytearray is backed by a fixed array in this simulation; mutating
            // methods return a new bytearray and rebind through augmented
            // assignment only. Direct mutation is therefore reported honestly
            // by returning the new value from append-like calls is wrong, so
            // instead we mutate via a holder trick: replace data contents when
            // size is unchanged, and for size changes we cannot swap the final
            // array. To keep semantics correct, PyByteArray data is swapped by
            // reflection-free field replacement below.
            return byteArrayMutate(interp, (PyByteArray) receiver, name, args, kwargs, line);
        }
        return NOT_HANDLED;
    }

    private static String asciiUpper(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= 'a' && c <= 'z' ? (char) (c - 32) : c);
        }
        return sb.toString();
    }

    private static String asciiLower(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        }
        return sb.toString();
    }

    private static Object byteArrayMutate(Interp interp, PyByteArray receiver,
                                          String name, List<Object> args,
                                          Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        List<Object> items = new ArrayList<Object>();
        for (byte b : receiver.data) items.add((long) (b & 0xFF));
        Object result = null;
        if ("append".equals(name)) {
            needArgs(name, args, 1, line);
            long b = strictLong(args.get(0), line, "قيمة البايت");
            if (b < 0 || b > 255) {
                throw new MiniError(line, "ValueError", "قيمة البايت خارج 0..255");
            }
            items.add(b);
        } else if ("extend".equals(name)) {
            needArgs(name, args, 1, line);
            PyBytes extra = toBytesValue(interp, args.get(0), line);
            for (byte b : extra.data) items.add((long) (b & 0xFF));
        } else if ("insert".equals(name)) {
            needArgs(name, args, 2, line);
            long idx = strictLong(args.get(0), line, "الفهرس");
            long b = strictLong(args.get(1), line, "قيمة البايت");
            if (b < 0 || b > 255) {
                throw new MiniError(line, "ValueError", "قيمة البايت خارج 0..255");
            }
            int i = idx < 0 ? (int) Math.max(0, idx + items.size())
                    : (int) Math.min(idx, items.size());
            items.add(i, b);
        } else if ("pop".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            if (items.isEmpty()) {
                throw new MiniError(line, "IndexError", "pop من bytearray فارغ");
            }
            int i = args.isEmpty() ? items.size() - 1
                    : normalizeIndex(strictLong(args.get(0), line, "الفهرس"),
                            items.size(), line, "الفهرس");
            result = items.remove(i);
        } else if ("remove".equals(name)) {
            needArgs(name, args, 1, line);
            long b = strictLong(args.get(0), line, "قيمة البايت");
            boolean removed = false;
            for (int i = 0; i < items.size(); i++) {
                if ((Long) items.get(i) == b) { items.remove(i); removed = true; break; }
            }
            if (!removed) {
                throw new MiniError(line, "ValueError", "البايت غير موجود في bytearray");
            }
        } else if ("clear".equals(name)) {
            needArgs(name, args, 0, line);
            items.clear();
        } else if ("reverse".equals(name)) {
            needArgs(name, args, 0, line);
            Collections.reverse(items);
        } else if ("copy".equals(name)) {
            needArgs(name, args, 0, line);
            byte[] copy = new byte[receiver.data.length];
            System.arraycopy(receiver.data, 0, copy, 0, copy.length);
            return new PyByteArray(copy);
        } else {
            return NOT_HANDLED;
        }
        checkCollectionSize(items.size(), line);
        byte[] data = new byte[items.size()];
        for (int i = 0; i < items.size(); i++) data[i] = (byte) (long) (Long) items.get(i);
        receiver.data = data;
        return result;
    }

    // ------------------------------------------------ regex (safe subset)
    private static final long RE_IGNORECASE = 2;
    private static final long RE_LOCALE = 4;
    private static final long RE_MULTILINE = 8;
    private static final long RE_DOTALL = 16;
    private static final long RE_UNICODE = 32;
    private static final long RE_VERBOSE = 64;
    private static final long RE_ASCII = 256;

    private static PyPattern compileRegex(Interp interp, String pattern, long flags,
                                          int line) {
        if (pattern.length() > 500) {
            throw limitError(line, "تجاوز حد طول نمط re المسموح (500 حرف)");
        }
        String cacheKey = flags + "\u0000" + pattern;
        PyPattern cached = interp.regexCache.get(cacheKey);
        if (cached != null) return cached;
        checkRegexSafety(pattern, line);
        List<String> groupNames = new ArrayList<String>();
        String javaPattern = translateRegex(pattern, groupNames, line);
        int javaFlags = Pattern.UNICODE_CHARACTER_CLASS;
        if ((flags & RE_ASCII) != 0) javaFlags = 0;
        if ((flags & RE_IGNORECASE) != 0) {
            javaFlags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        if ((flags & RE_MULTILINE) != 0) javaFlags |= Pattern.MULTILINE;
        if ((flags & RE_DOTALL) != 0) javaFlags |= Pattern.DOTALL;
        if ((flags & RE_VERBOSE) != 0) javaFlags |= Pattern.COMMENTS;
        Pattern compiled;
        try {
            compiled = Pattern.compile(javaPattern, javaFlags);
        } catch (PatternSyntaxException e) {
            throw new MiniError(line, "PatternError",
                    "نمط re غير صالح: " + e.getDescription());
        }
        PyPattern result = new PyPattern(pattern, compiled, flags, groupNames);
        if (interp.regexCache.size() < 100) interp.regexCache.put(cacheKey, result);
        return result;
    }

    private static void checkRegexSafety(String pattern, int line) {
        // Reject classic catastrophic-backtracking shapes: a quantified group
        // whose body itself contains an unbounded quantifier or an
        // alternation. This is a conservative safety limit, reported honestly.
        int depth = 0;
        List<Integer> groupStarts = new ArrayList<Integer>();
        boolean inClass = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == '[') inClass = true;
            else if (c == ']') inClass = false;
            else if (!inClass && c == '(') {
                groupStarts.add(i);
                depth++;
            } else if (!inClass && c == ')') {
                if (groupStarts.isEmpty()) continue;
                int start = groupStarts.remove(groupStarts.size() - 1);
                depth--;
                boolean quantified = i + 1 < pattern.length()
                        && (pattern.charAt(i + 1) == '*' || pattern.charAt(i + 1) == '+'
                                || (pattern.charAt(i + 1) == '{'
                                        && pattern.indexOf('}', i + 1) > i + 1));
                if (quantified) {
                    String body = pattern.substring(start + 1, i);
                    String stripped = body.replaceAll("\\\\.", "")
                            .replaceAll("\\[[^\\]]*\\]", "");
                    if (stripped.contains("*") || stripped.contains("+")
                            || stripped.contains("|")) {
                        throw limitError(line,
                                "نمط re مرفوض لحد الأمان: مجموعة مكررة بداخلها تكرار أو بدائل"
                                        + " قد تسبب تراجعًا كارثيًا؛ بسّط النمط");
                    }
                }
            }
        }
    }

    private static String translateRegex(String pattern, List<String> groupNames,
                                         int line) {
        StringBuilder sb = new StringBuilder();
        boolean inClass = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '\\' && i + 1 < pattern.length()) {
                char next = pattern.charAt(i + 1);
                if (next == 'Z') {
                    sb.append("\\z");
                } else if (next == 'A') {
                    sb.append("\\A");
                } else {
                    sb.append(c).append(next);
                }
                i++;
                continue;
            }
            if (c == '[') inClass = true;
            if (c == ']') inClass = false;
            if (!inClass && pattern.startsWith("(?P<", i)) {
                int close = pattern.indexOf('>', i + 4);
                if (close < 0) {
                    throw new MiniError(line, "PatternError", "مجموعة مسماة غير مغلقة");
                }
                String groupName = pattern.substring(i + 4, close);
                if (!isName(groupName)) {
                    throw new MiniError(line, "PatternError",
                            "اسم مجموعة re غير صالح: " + groupName);
                }
                while (groupNames.size() < countGroupsSoFar(sb.toString())) {
                    groupNames.add(null);
                }
                groupNames.add(groupName);
                sb.append("(?<").append(groupName).append('>');
                i = close;
                continue;
            }
            if (!inClass && pattern.startsWith("(?P=", i)) {
                int close = pattern.indexOf(')', i + 4);
                if (close < 0) {
                    throw new MiniError(line, "PatternError", "مرجع مجموعة غير مغلق");
                }
                sb.append("\\k<").append(pattern, i + 4, close).append('>');
                i = close;
                continue;
            }
            if (!inClass && pattern.startsWith("(?#", i)) {
                int close = pattern.indexOf(')', i + 3);
                if (close < 0) {
                    throw new MiniError(line, "PatternError", "تعليق re غير مغلق");
                }
                i = close;
                continue;
            }
            if (!inClass && c == '(') {
                // Record unnamed capturing groups to align groupNames.
                boolean capturing = !(i + 1 < pattern.length()
                        && pattern.charAt(i + 1) == '?');
                if (capturing) {
                    while (groupNames.size() < countGroupsSoFar(sb.toString())) {
                        groupNames.add(null);
                    }
                    groupNames.add(null);
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static int countGroupsSoFar(String javaPattern) {
        int count = 0;
        boolean inClass = false;
        for (int i = 0; i < javaPattern.length(); i++) {
            char c = javaPattern.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == '[') inClass = true;
            else if (c == ']') inClass = false;
            else if (!inClass && c == '(') {
                if (i + 1 < javaPattern.length() && javaPattern.charAt(i + 1) == '?') {
                    if (javaPattern.startsWith("(?<", i)
                            && !javaPattern.startsWith("(?<=", i)
                            && !javaPattern.startsWith("(?<!", i)) count++;
                } else count++;
            }
        }
        return count;
    }

    private static void checkRegexInput(String input, int line) {
        if (input.length() > MAX_STRING_CHARS) {
            throw limitError(line, "تجاوز حد طول نص re المسموح");
        }
    }

    private static PyMatch regexSearch(Interp interp, PyPattern pattern, String input,
                                       int pos, int endpos, String mode, int line) {
        checkRegexInput(input, line);
        interp.step(line, 1 + input.length() / 50);
        int from = Math.max(0, Math.min(pos, input.length()));
        int to = endpos < 0 ? input.length()
                : Math.max(from, Math.min(endpos, input.length()));
        Matcher matcher = pattern.compiled.matcher(input);
        matcher.region(from, to);
        boolean found;
        if ("match".equals(mode)) {
            matcher.useAnchoringBounds(true);
            found = matcher.lookingAt();
        } else if ("fullmatch".equals(mode)) {
            found = matcher.matches();
        } else {
            found = matcher.find();
        }
        return found ? new PyMatch(pattern, input, matcher, from, to) : null;
    }

    private static Object patternMethod(Interp interp, PyPattern pattern, String name,
                                        List<Object> args, Map<String, Object> kwargs,
                                        int line) {
        if (nameIn(name, "search", "match", "fullmatch")) {
            needArgsRange(name, args, 1, 3, line);
            noKwargs(name, kwargs, line, "pos", "endpos");
            String input = stringArg(args.get(0), line, "النص");
            int pos = args.size() > 1 ? (int) strictLong(args.get(1), line, "pos")
                    : kwargs.containsKey("pos")
                            ? (int) strictLong(kwargs.get("pos"), line, "pos") : 0;
            int endpos = args.size() > 2 ? (int) strictLong(args.get(2), line, "endpos")
                    : kwargs.containsKey("endpos")
                            ? (int) strictLong(kwargs.get("endpos"), line, "endpos") : -1;
            return regexSearch(interp, pattern, input, pos, endpos, name, line);
        }
        if ("findall".equals(name) || "finditer".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            noKwargs(name, kwargs, line, "pos", "endpos");
            String input = stringArg(args.get(0), line, "النص");
            int pos = args.size() > 1 ? (int) strictLong(args.get(1), line, "pos") : 0;
            int endpos = args.size() > 2 ? (int) strictLong(args.get(2), line, "endpos") : -1;
            List<PyMatch> matches = regexFindAll(interp, pattern, input, pos, endpos, line);
            if ("finditer".equals(name)) {
                PyList out = new PyList();
                out.items.addAll(matches);
                return new IteratorValue(getIterator(interp, out, line));
            }
            PyList out = new PyList();
            for (PyMatch match : matches) {
                out.items.add(matchGroupValue(match, line));
                checkCollectionSize(out.items.size(), line);
            }
            return out;
        }
        if ("sub".equals(name) || "subn".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            noKwargs(name, kwargs, line, "count");
            long count = args.size() == 3 ? strictLong(args.get(2), line, "count")
                    : kwargs.containsKey("count")
                            ? strictLong(kwargs.get("count"), line, "count") : 0;
            Object[] result = regexSub(interp, pattern, args.get(0),
                    stringArg(args.get(1), line, "النص"), count, line);
            if ("sub".equals(name)) return result[0];
            List<Object> pair = new ArrayList<Object>();
            pair.add(result[0]);
            pair.add(result[1]);
            return new PyTuple(pair);
        }
        if ("split".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "maxsplit");
            long maxsplit = args.size() == 2 ? strictLong(args.get(1), line, "maxsplit")
                    : kwargs.containsKey("maxsplit")
                            ? strictLong(kwargs.get("maxsplit"), line, "maxsplit") : 0;
            return regexSplit(interp, pattern, stringArg(args.get(0), line, "النص"),
                    maxsplit, line);
        }
        return NOT_HANDLED;
    }

    private static List<PyMatch> regexFindAll(Interp interp, PyPattern pattern,
                                              String input, int pos, int endpos,
                                              int line) {
        checkRegexInput(input, line);
        interp.step(line, 1 + input.length() / 50);
        int from = Math.max(0, Math.min(pos, input.length()));
        int to = endpos < 0 ? input.length()
                : Math.max(from, Math.min(endpos, input.length()));
        Matcher matcher = pattern.compiled.matcher(input);
        matcher.region(from, to);
        List<PyMatch> matches = new ArrayList<PyMatch>();
        while (matcher.find()) {
            // Snapshot each match with its own Matcher positioned identically.
            Matcher snapshot = pattern.compiled.matcher(input);
            snapshot.region(from, to);
            boolean ok = snapshot.find(matcher.start());
            if (!ok || snapshot.start() != matcher.start()
                    || snapshot.end() != matcher.end()) {
                // Fall back to re-running from the start and advancing.
                snapshot = pattern.compiled.matcher(input);
                snapshot.region(from, to);
                for (int i = 0; i <= matches.size(); i++) snapshot.find();
            }
            matches.add(new PyMatch(pattern, input, snapshot, from, to));
            checkCollectionSize(matches.size(), line);
            interp.step(line);
            if (matcher.end() == matcher.start() && matcher.end() >= to) break;
        }
        return matches;
    }

    private static Object matchGroupValue(PyMatch match, int line) {
        int groups = match.matcher.groupCount();
        if (groups == 0) return match.matcher.group();
        if (groups == 1) {
            String group = match.matcher.group(1);
            return group == null ? "" : group;
        }
        List<Object> parts = new ArrayList<Object>();
        for (int i = 1; i <= groups; i++) {
            String group = match.matcher.group(i);
            parts.add(group == null ? "" : group);
        }
        return new PyTuple(parts);
    }

    private static Object[] regexSub(Interp interp, PyPattern pattern, Object repl,
                                     String input, long count, int line) {
        checkRegexInput(input, line);
        interp.step(line, 1 + input.length() / 50);
        Matcher matcher = pattern.compiled.matcher(input);
        StringBuilder sb = new StringBuilder();
        long replaced = 0;
        int lastEnd = 0;
        while (matcher.find()) {
            if (count > 0 && replaced >= count) break;
            sb.append(input, lastEnd, matcher.start());
            String replacement;
            if (repl instanceof String) {
                PyMatch match = new PyMatch(pattern, input, matcher, 0, input.length());
                replacement = expandReplacement((String) repl, match, line);
            } else {
                Matcher snapshot = pattern.compiled.matcher(input);
                snapshot.find(matcher.start());
                PyMatch match = new PyMatch(pattern, input, snapshot, 0, input.length());
                Object value = callValue(interp, repl, singleArg(match), noKwargs(), line);
                replacement = stringArg(value, line, "نتيجة دالة الاستبدال");
            }
            sb.append(replacement);
            if (sb.length() > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول النص المسموح");
            }
            lastEnd = matcher.end();
            replaced++;
            interp.step(line);
            if (matcher.end() == matcher.start() && matcher.end() >= input.length()) break;
        }
        sb.append(input.substring(lastEnd));
        checkStringLength(sb.toString(), line);
        return new Object[]{sb.toString(), replaced};
    }

    private static String expandReplacement(String template, PyMatch match, int line) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < template.length(); i++) {
            char c = template.charAt(i);
            if (c != '\\' || i + 1 >= template.length()) {
                sb.append(c);
                continue;
            }
            char next = template.charAt(i + 1);
            if (next == '\\') { sb.append('\\'); i++; continue; }
            if (next == 'g' && i + 2 < template.length() && template.charAt(i + 2) == '<') {
                int close = template.indexOf('>', i + 3);
                if (close < 0) {
                    throw new MiniError(line, "PatternError", "استبدال \\g غير مغلق");
                }
                String ref = template.substring(i + 3, close);
                sb.append(matchGroupByRef(match, ref, line));
                i = close;
                continue;
            }
            if (Character.isDigit(next)) {
                int j = i + 1;
                int group = 0;
                while (j < template.length() && Character.isDigit(template.charAt(j))
                        && j - i <= 2) {
                    group = group * 10 + (template.charAt(j) - '0');
                    j++;
                }
                if (group > match.matcher.groupCount()) {
                    throw new MiniError(line, "PatternError",
                            "مجموعة استبدال غير موجودة: " + group);
                }
                String value = match.matcher.group(group);
                sb.append(value == null ? "" : value);
                i = j - 1;
                continue;
            }
            if (next == 'n') { sb.append('\n'); i++; continue; }
            if (next == 't') { sb.append('\t'); i++; continue; }
            if (next == 'r') { sb.append('\r'); i++; continue; }
            throw new MiniError(line, "PatternError",
                    "تسلسل استبدال غير صالح: \\" + next);
        }
        return sb.toString();
    }

    private static String matchGroupByRef(PyMatch match, String ref, int line) {
        try {
            int group = Integer.parseInt(ref);
            if (group < 0 || group > match.matcher.groupCount()) {
                throw new MiniError(line, "PatternError", "مجموعة غير موجودة: " + ref);
            }
            String value = match.matcher.group(group);
            return value == null ? "" : value;
        } catch (NumberFormatException e) {
            int idx = match.pattern.groupNames.indexOf(ref);
            if (idx < 0) {
                throw new MiniError(line, "IndexError", "مجموعة مسماة غير موجودة: " + ref);
            }
            String value = match.matcher.group(idx + 1);
            return value == null ? "" : value;
        }
    }

    private static PyList regexSplit(Interp interp, PyPattern pattern, String input,
                                     long maxsplit, int line) {
        checkRegexInput(input, line);
        interp.step(line, 1 + input.length() / 50);
        Matcher matcher = pattern.compiled.matcher(input);
        PyList out = new PyList();
        int lastEnd = 0;
        long splits = 0;
        while (matcher.find()) {
            if (maxsplit > 0 && splits >= maxsplit) break;
            out.items.add(input.substring(lastEnd, matcher.start()));
            for (int i = 1; i <= matcher.groupCount(); i++) {
                out.items.add(matcher.group(i));
            }
            checkCollectionSize(out.items.size(), line);
            lastEnd = matcher.end();
            splits++;
            interp.step(line);
        }
        out.items.add(input.substring(lastEnd));
        return out;
    }

    private static Object matchMethod(Interp interp, PyMatch match, String name,
                                      List<Object> args, Map<String, Object> kwargs,
                                      int line) {
        noKwargs(name, kwargs, line);
        if ("group".equals(name)) {
            if (args.isEmpty()) return match.matcher.group();
            if (args.size() == 1) return matchGroupArg(match, args.get(0), line);
            PyList out = new PyList();
            for (Object arg : args) out.items.add(matchGroupArg(match, arg, line));
            return new PyTuple(out.items);
        }
        if ("groups".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            Object fallback = args.isEmpty() ? null : args.get(0);
            PyList out = new PyList();
            for (int i = 1; i <= match.matcher.groupCount(); i++) {
                String group = match.matcher.group(i);
                out.items.add(group == null ? fallback : group);
            }
            return new PyTuple(out.items);
        }
        if ("groupdict".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            Object fallback = args.isEmpty() ? null : args.get(0);
            PyDict d = new PyDict();
            for (int i = 0; i < match.pattern.groupNames.size(); i++) {
                String groupName = match.pattern.groupNames.get(i);
                if (groupName == null) continue;
                String group = match.matcher.group(i + 1);
                d.put(groupName, group == null ? fallback : group, line);
            }
            return d;
        }
        if (nameIn(name, "start", "end", "span")) {
            needArgsRange(name, args, 0, 1, line);
            int group = args.isEmpty() ? 0 : matchGroupIndex(match, args.get(0), line);
            if ("start".equals(name)) return (long) match.matcher.start(group);
            if ("end".equals(name)) return (long) match.matcher.end(group);
            List<Object> pair = new ArrayList<Object>();
            pair.add((long) match.matcher.start(group));
            pair.add((long) match.matcher.end(group));
            return new PyTuple(pair);
        }
        if ("expand".equals(name)) {
            needArgs(name, args, 1, line);
            return expandReplacement(stringArg(args.get(0), line, "قالب expand"),
                    match, line);
        }
        return NOT_HANDLED;
    }

    private static int matchGroupIndex(PyMatch match, Object arg, int line) {
        if (arg instanceof String) {
            int idx = match.pattern.groupNames.indexOf(arg);
            if (idx < 0) {
                throw new MiniError(line, "IndexError",
                        "مجموعة مسماة غير موجودة: " + arg);
            }
            return idx + 1;
        }
        long group = strictLong(arg, line, "رقم المجموعة");
        if (group < 0 || group > match.matcher.groupCount()) {
            throw new MiniError(line, "IndexError", "مجموعة غير موجودة: " + group);
        }
        return (int) group;
    }

    private static Object matchGroupArg(PyMatch match, Object arg, int line) {
        return match.matcher.group(matchGroupIndex(match, arg, line));
    }

    // ------------------------------------------------ textwrap helpers
    private static List<String> textwrapWrap(Interp interp, String text,
                                             PyTextWrapper wrapper, int line) {
        checkStringLength(text, line);
        interp.step(line, 1 + text.length() / 100);
        String processed = text;
        if (wrapper.expandTabs) {
            processed = (String) extraStrMethod(interp, processed, "expandtabs",
                    singleArg((long) wrapper.tabsize), noKwargs(), line);
        }
        if (wrapper.replaceWhitespace) {
            processed = processed.replace('\t', ' ').replace('\n', ' ')
                    .replace('\r', ' ').replace('\f', ' ').replace('\u000b', ' ');
        }
        if (wrapper.fixSentenceEndings) {
            processed = processed.replaceAll("([.!?]) ([A-Z])", "$1  $2");
        }
        List<String> words = new ArrayList<String>();
        for (String word : processed.split(" +")) {
            if (!word.isEmpty()) words.add(word);
        }
        if (wrapper.breakOnHyphens) {
            List<String> splitWords = new ArrayList<String>();
            for (String word : words) {
                int start = 0;
                for (int i = 0; i < word.length() - 1; i++) {
                    if (word.charAt(i) == '-') {
                        splitWords.add(word.substring(start, i + 1));
                        start = i + 1;
                    }
                }
                if (start < word.length()) splitWords.add(word.substring(start));
                else if (start == 0) splitWords.add(word);
            }
            words = splitWords;
        }
        List<String> lines = new ArrayList<String>();
        String indent = wrapper.initialIndent;
        StringBuilder current = new StringBuilder(indent);
        boolean hasWord = false;
        for (String word : words) {
            interp.step(line);
            String piece = word;
            while (true) {
                int available = wrapper.width - current.length()
                        - (hasWord && !current.toString().endsWith("-") ? 1 : 0);
                if (piece.length() <= available) {
                    if (hasWord && !current.toString().endsWith("-")) current.append(' ');
                    current.append(piece);
                    hasWord = true;
                    break;
                }
                if (wrapper.breakLongWords && available > 0
                        && piece.length() > wrapper.width - indent.length()) {
                    if (hasWord && !current.toString().endsWith("-")) {
                        current.append(' ');
                        available--;
                    }
                    if (available <= 0) {
                        lines.add(current.toString());
                        indent = wrapper.subsequentIndent;
                        current = new StringBuilder(indent);
                        hasWord = false;
                        continue;
                    }
                    current.append(piece, 0, available);
                    piece = piece.substring(available);
                    lines.add(current.toString());
                    checkCollectionSize(lines.size(), line);
                    indent = wrapper.subsequentIndent;
                    current = new StringBuilder(indent);
                    hasWord = false;
                    continue;
                }
                if (!hasWord) {
                    current.append(piece);
                    hasWord = true;
                    break;
                }
                lines.add(current.toString());
                checkCollectionSize(lines.size(), line);
                indent = wrapper.subsequentIndent;
                current = new StringBuilder(indent);
                hasWord = false;
            }
        }
        if (hasWord || lines.isEmpty()) {
            if (hasWord) lines.add(current.toString());
        }
        if (wrapper.maxLines != null && lines.size() > wrapper.maxLines) {
            List<String> limited = new ArrayList<String>(
                    lines.subList(0, Math.max(0, wrapper.maxLines)));
            if (!limited.isEmpty()) {
                String last = limited.get(limited.size() - 1);
                int room = wrapper.width - wrapper.placeholder.length();
                if (last.length() > room && room > 0) last = last.substring(0, room);
                limited.set(limited.size() - 1, last + wrapper.placeholder);
            }
            lines = limited;
        }
        return lines;
    }

    // ------------------------------------------------ module registry
    private static boolean isAllowedModuleName(String name) {
        return nameIn(name, "math", "random", "statistics", "time", "json", "re",
                "datetime", "collections", "itertools", "string", "textwrap",
                "fractions", "decimal", "heapq", "bisect", "operator",
                "unicodedata", "calendar", "copy", "pprint", "html", "base64",
                "hashlib", "functools", "array", "pathlib", "urllib",
                "urllib.parse", "contextlib", "fnmatch");
    }

    private static PyModule buildModule(Interp interp, String name, int line) {
        PyModule module = new PyModule(name);
        if ("math".equals(name)) {
            module.members.put("pi", Math.PI);
            module.members.put("e", Math.E);
            module.members.put("tau", Math.PI * 2);
            module.members.put("inf", Double.POSITIVE_INFINITY);
            module.members.put("nan", Double.NaN);
            addModuleFns(module, "sqrt", "floor", "ceil", "trunc", "fabs", "pow", "exp",
                    "log", "log2", "log10", "sin", "cos", "tan", "asin", "acos", "atan",
                    "atan2", "sinh", "cosh", "tanh", "degrees", "radians", "factorial",
                    "gcd", "lcm", "isqrt", "hypot", "fmod", "remainder", "copysign",
                    "isfinite", "isinf", "isnan", "isclose", "dist", "prod", "fsum",
                    "comb", "perm", "cbrt", "exp2", "expm1", "log1p", "asinh", "acosh",
                    "atanh", "erf", "erfc", "gamma", "lgamma", "nextafter", "ulp",
                    "sumprod");
        } else if ("random".equals(name)) {
            addModuleFns(module, "seed", "random", "randint", "randrange", "uniform",
                    "choice", "choices", "shuffle", "sample", "gauss", "getrandbits",
                    "triangular", "expovariate", "normalvariate", "lognormvariate",
                    "vonmisesvariate", "gammavariate", "betavariate", "paretovariate",
                    "weibullvariate", "randbytes");
        } else if ("statistics".equals(name)) {
            addModuleFns(module, "mean", "fmean", "median", "median_low", "median_high",
                    "mode", "multimode", "stdev", "pstdev", "variance", "pvariance",
                    "harmonic_mean", "geometric_mean", "quantiles", "covariance",
                    "correlation", "linear_regression");
        } else if ("time".equals(name)) {
            addModuleFns(module, "time", "monotonic", "perf_counter", "process_time",
                    "sleep", "gmtime", "localtime", "strftime", "strptime", "mktime",
                    "asctime", "ctime", "time_ns", "monotonic_ns", "perf_counter_ns",
                    "process_time_ns");
            module.members.put("timezone", 0L);
            module.members.put("altzone", 0L);
            module.members.put("daylight", 0L);
            module.members.put("tzname", new PyTuple(Arrays.asList(
                    (Object) "UTC", (Object) "UTC")));
        } else if ("json".equals(name)) {
            addModuleFns(module, "dumps", "loads", "dump", "load");
            module.members.put("JSONDecodeError", NATIVE_TYPES.get("JSONDecodeError"));
        } else if ("re".equals(name)) {
            addModuleFns(module, "compile", "search", "match", "fullmatch", "findall",
                    "finditer", "sub", "subn", "split", "escape", "purge");
            module.members.put("I", RE_IGNORECASE);
            module.members.put("IGNORECASE", RE_IGNORECASE);
            module.members.put("L", RE_LOCALE);
            module.members.put("LOCALE", RE_LOCALE);
            module.members.put("M", RE_MULTILINE);
            module.members.put("MULTILINE", RE_MULTILINE);
            module.members.put("S", RE_DOTALL);
            module.members.put("DOTALL", RE_DOTALL);
            module.members.put("U", RE_UNICODE);
            module.members.put("UNICODE", RE_UNICODE);
            module.members.put("X", RE_VERBOSE);
            module.members.put("VERBOSE", RE_VERBOSE);
            module.members.put("A", RE_ASCII);
            module.members.put("ASCII", RE_ASCII);
            module.members.put("Pattern", NATIVE_TYPES.get("Pattern"));
            module.members.put("Match", NATIVE_TYPES.get("Match"));
            module.members.put("error", NATIVE_TYPES.get("PatternError"));
            module.members.put("PatternError", NATIVE_TYPES.get("PatternError"));
        } else if ("datetime".equals(name)) {
            module.members.put("date", NATIVE_TYPES.get("date"));
            module.members.put("datetime", NATIVE_TYPES.get("datetime"));
            module.members.put("time", NATIVE_TYPES.get("time"));
            module.members.put("timedelta", NATIVE_TYPES.get("timedelta"));
            module.members.put("timezone", NATIVE_TYPES.get("timezone"));
            module.members.put("MINYEAR", 1L);
            module.members.put("MAXYEAR", 9999L);
        } else if ("collections".equals(name)) {
            module.members.put("Counter", NATIVE_TYPES.get("Counter"));
            module.members.put("defaultdict", NATIVE_TYPES.get("defaultdict"));
            module.members.put("OrderedDict", NATIVE_TYPES.get("OrderedDict"));
            module.members.put("deque", NATIVE_TYPES.get("deque"));
            module.members.put("ChainMap", NATIVE_TYPES.get("ChainMap"));
            addModuleFns(module, "namedtuple");
        } else if ("itertools".equals(name)) {
            addModuleFns(module, "count", "cycle", "repeat", "chain", "islice",
                    "product", "permutations", "combinations",
                    "combinations_with_replacement", "accumulate", "groupby",
                    "starmap", "takewhile", "dropwhile", "filterfalse", "compress",
                    "zip_longest", "pairwise", "batched", "tee");
        } else if ("string".equals(name)) {
            module.members.put("ascii_lowercase", "abcdefghijklmnopqrstuvwxyz");
            module.members.put("ascii_uppercase", "ABCDEFGHIJKLMNOPQRSTUVWXYZ");
            module.members.put("ascii_letters",
                    "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ");
            module.members.put("digits", "0123456789");
            module.members.put("hexdigits", "0123456789abcdefABCDEF");
            module.members.put("octdigits", "01234567");
            module.members.put("punctuation", "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~");
            module.members.put("whitespace", " \t\n\r\u000b\f");
            module.members.put("printable",
                    "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
                            + "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~ \t\n\r\u000b\f");
            module.members.put("Template", NATIVE_TYPES.get("Template"));
            addModuleFns(module, "capwords");
        } else if ("textwrap".equals(name)) {
            module.members.put("TextWrapper", NATIVE_TYPES.get("TextWrapper"));
            addModuleFns(module, "wrap", "fill", "dedent", "indent", "shorten");
        } else if ("fractions".equals(name)) {
            module.members.put("Fraction", NATIVE_TYPES.get("Fraction"));
        } else if ("decimal".equals(name)) {
            module.members.put("Decimal", NATIVE_TYPES.get("Decimal"));
            module.members.put("Context", NATIVE_TYPES.get("Context"));
            module.members.put("DecimalException", NATIVE_TYPES.get("DecimalException"));
            module.members.put("InvalidOperation", NATIVE_TYPES.get("InvalidOperation"));
            module.members.put("DivisionByZero", NATIVE_TYPES.get("DivisionByZero"));
            module.members.put("InvalidContext", NATIVE_TYPES.get("InvalidContext"));
            String[] roundings = {"ROUND_HALF_EVEN", "ROUND_HALF_UP", "ROUND_HALF_DOWN",
                    "ROUND_UP", "ROUND_DOWN", "ROUND_CEILING", "ROUND_FLOOR",
                    "ROUND_05UP"};
            for (String rounding : roundings) module.members.put(rounding, rounding);
            addModuleFns(module, "getcontext", "setcontext", "localcontext");
        } else if ("heapq".equals(name)) {
            addModuleFns(module, "heappush", "heappop", "heapify", "heappushpop",
                    "heapreplace", "nlargest", "nsmallest", "merge");
        } else if ("bisect".equals(name)) {
            addModuleFns(module, "bisect_left", "bisect_right", "bisect",
                    "insort_left", "insort_right", "insort");
        } else if ("operator".equals(name)) {
            addModuleFns(module, "add", "sub", "mul", "truediv", "floordiv", "mod",
                    "pow", "neg", "pos", "abs", "not_", "truth", "is_", "is_not",
                    "lt", "le", "eq", "ne", "gt", "ge", "contains", "indexOf",
                    "countOf", "itemgetter", "attrgetter", "methodcaller", "and_",
                    "or_", "xor", "invert", "lshift", "rshift", "concat", "index",
                    "length_hint", "matmul");
        } else if ("unicodedata".equals(name)) {
            addModuleFns(module, "name", "lookup", "category", "bidirectional",
                    "combining", "east_asian_width", "mirrored", "decomposition",
                    "normalize", "is_normalized", "digit", "decimal", "numeric");
            module.members.put("unidata_version", "partial");
        } else if ("calendar".equals(name)) {
            addModuleFns(module, "monthrange", "isleap", "leapdays", "weekday",
                    "monthcalendar", "calendar", "month", "prcal", "prmonth",
                    "firstweekday", "setfirstweekday", "timegm", "month_abbr_name");
            module.members.put("MONDAY", 0L);
            module.members.put("TUESDAY", 1L);
            module.members.put("WEDNESDAY", 2L);
            module.members.put("THURSDAY", 3L);
            module.members.put("FRIDAY", 4L);
            module.members.put("SATURDAY", 5L);
            module.members.put("SUNDAY", 6L);
            module.members.put("day_name", stringList(WEEKDAY_NAMES));
            module.members.put("day_abbr", stringList(WEEKDAY_SHORT));
            PyList monthNames = new PyList();
            monthNames.items.add("");
            for (String month : MONTH_NAMES) monthNames.items.add(month);
            module.members.put("month_name", monthNames);
            PyList monthAbbr = new PyList();
            monthAbbr.items.add("");
            for (String month : MONTH_SHORT) monthAbbr.items.add(month);
            module.members.put("month_abbr", monthAbbr);
        } else if ("copy".equals(name)) {
            addModuleFns(module, "copy", "deepcopy");
        } else if ("pprint".equals(name)) {
            addModuleFns(module, "pprint", "pformat", "isreadable", "isrecursive",
                    "saferepr");
        } else if ("html".equals(name)) {
            addModuleFns(module, "escape", "unescape");
        } else if ("base64".equals(name)) {
            addModuleFns(module, "b64encode", "b64decode", "urlsafe_b64encode",
                    "urlsafe_b64decode", "b32encode", "b32decode", "b16encode",
                    "b16decode", "encodebytes", "decodebytes", "standard_b64encode",
                    "standard_b64decode");
        } else if ("hashlib".equals(name)) {
            addModuleFns(module, "md5", "sha1", "sha224", "sha256", "sha384",
                    "sha512", "sha3_224", "sha3_256", "sha3_384", "sha3_512",
                    "new", "pbkdf2_hmac");
            PySet guaranteed = new PySet();
            for (String algo : new String[]{"md5", "sha1", "sha224", "sha256",
                    "sha384", "sha512", "sha3_224", "sha3_256", "sha3_384",
                    "sha3_512"}) guaranteed.add(algo, line);
            module.members.put("algorithms_guaranteed", guaranteed);
            module.members.put("algorithms_available", guaranteed);
        } else if ("functools".equals(name)) {
            module.members.put("partial", NATIVE_TYPES.get("partial"));
            addModuleFns(module, "reduce", "lru_cache", "cache", "wraps",
                    "update_wrapper", "total_ordering", "cmp_to_key");
        } else if ("array".equals(name)) {
            module.members.put("array", NATIVE_TYPES.get("array"));
            module.members.put("typecodes", "bBhHiIlLqQfd");
        } else if ("pathlib".equals(name)) {
            module.members.put("PurePath", NATIVE_TYPES.get("PurePath"));
            module.members.put("PurePosixPath", NATIVE_TYPES.get("PurePosixPath"));
            module.members.put("PureWindowsPath", NATIVE_TYPES.get("PureWindowsPath"));
            module.members.put("Path", NATIVE_TYPES.get("PurePath"));
            module.members.put("PosixPath", NATIVE_TYPES.get("PurePosixPath"));
            module.members.put("WindowsPath", NATIVE_TYPES.get("PureWindowsPath"));
        } else if ("urllib".equals(name)) {
            module.members.put("parse", getModule(interp, "urllib.parse", line));
        } else if ("urllib.parse".equals(name)) {
            addModuleFns(module, "quote", "unquote", "quote_plus", "unquote_plus",
                    "urlencode", "parse_qs", "parse_qsl", "urlparse", "urlsplit",
                    "urljoin", "urlunsplit", "urlunparse");
        } else if ("contextlib".equals(name)) {
            addModuleFns(module, "suppress", "closing", "nullcontext");
        } else if ("fnmatch".equals(name)) {
            addModuleFns(module, "fnmatch", "fnmatchcase", "filter", "translate");
        }
        return module;
    }

    private static PyList stringList(String[] values) {
        PyList list = new PyList();
        for (String value : values) list.items.add(value);
        return list;
    }

    private static Object dispatchModuleFunction(Interp interp, String module,
                                                 String name, List<Object> args,
                                                 Map<String, Object> kwargs, int line) {
        if ("urllib".equals(module) && name.startsWith("parse.")) {
            return urllibParseFunction(interp, name.substring(6), args, kwargs, line);
        }
        if ("math".equals(module)) {
            Object r = mathExtraFunction(interp, name, args, kwargs, line);
            return r != NOT_HANDLED ? r : mathFunction(interp, name, args, kwargs, line);
        }
        if ("random".equals(module)) {
            Object r = randomExtraFunction(interp, name, args, kwargs, line);
            return r != NOT_HANDLED ? r : randomFunction(interp, name, args, kwargs, line);
        }
        if ("statistics".equals(module)) {
            Object r = statisticsExtraFunction(interp, name, args, kwargs, line);
            return r != NOT_HANDLED ? r
                    : statisticsFunction(interp, name, args, kwargs, line);
        }
        if ("time".equals(module)) {
            Object r = timeExtraFunction(interp, name, args, kwargs, line);
            return r != NOT_HANDLED ? r : timeFunction(interp, name, args, kwargs, line);
        }
        if ("json".equals(module)) return jsonFunction(interp, name, args, kwargs, line);
        if ("re".equals(module)) return reFunction(interp, name, args, kwargs, line);
        if ("collections".equals(module)) {
            return collectionsFunction(interp, name, args, kwargs, line);
        }
        if ("itertools".equals(module)) {
            return itertoolsFunction(interp, name, args, kwargs, line);
        }
        if ("string".equals(module)) return stringModuleFunction(interp, name, args, kwargs, line);
        if ("textwrap".equals(module)) {
            return textwrapFunction(interp, name, args, kwargs, line);
        }
        if ("decimal".equals(module)) {
            return decimalModuleFunction(interp, name, args, kwargs, line);
        }
        if ("heapq".equals(module)) return heapqFunction(interp, name, args, kwargs, line);
        if ("bisect".equals(module)) return bisectFunction(interp, name, args, kwargs, line);
        if ("operator".equals(module)) {
            return operatorFunction(interp, name, args, kwargs, line);
        }
        if ("unicodedata".equals(module)) {
            return unicodedataFunction(interp, name, args, kwargs, line);
        }
        if ("calendar".equals(module)) {
            return calendarFunction(interp, name, args, kwargs, line);
        }
        if ("copy".equals(module)) {
            noKwargs(name, kwargs, line, "memo");
            needArgsRange(name, args, 1, 2, line);
            return deepCopyValue(interp, args.get(0), line,
                    "deepcopy".equals(name),
                    new IdentityHashMap<Object, Object>(), 0);
        }
        if ("pprint".equals(module)) return pprintFunction(interp, name, args, kwargs, line);
        if ("html".equals(module)) return htmlFunction(interp, name, args, kwargs, line);
        if ("base64".equals(module)) return base64Function(interp, name, args, kwargs, line);
        if ("hashlib".equals(module)) {
            return hashlibFunction(interp, name, args, kwargs, line);
        }
        if ("functools".equals(module)) {
            return functoolsFunction(interp, name, args, kwargs, line);
        }
        if ("urllib.parse".equals(module)) {
            return urllibParseFunction(interp, name, args, kwargs, line);
        }
        if ("contextlib".equals(module)) {
            return contextlibFunction(interp, name, args, kwargs, line);
        }
        if ("fnmatch".equals(module)) {
            return fnmatchFunction(interp, name, args, kwargs, line);
        }
        throw new MiniError(line, "ModuleNotFoundError", "وحدة غير مدعومة: " + module);
    }

    // ------------------------------------------------ json
    private static Object jsonFunction(Interp interp, String name, List<Object> args,
                                       Map<String, Object> kwargs, int line) {
        if ("dumps".equals(name)) {
            needArgs(name, args, 1, line);
            return jsonDumps(interp, args.get(0), kwargs, line);
        }
        if ("loads".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line, "object_hook", "parse_int", "parse_float",
                    "parse_constant", "object_pairs_hook");
            Object v = args.get(0);
            String text = v instanceof PyBytes
                    ? bytesToString(((PyBytes) v).data, "utf-8", line)
                    : stringArg(v, line, "نص JSON");
            return jsonLoads(interp, text, kwargs, line);
        }
        if ("dump".equals(name)) {
            needArgs(name, args, 2, line);
            String text = jsonDumps(interp, args.get(0), kwargs, line);
            Object writeFn = getAttr(interp, args.get(1), "write", line);
            callValue(interp, writeFn, singleArg(text), noKwargs(), line);
            return null;
        }
        if ("load".equals(name)) {
            needArgs(name, args, 1, line);
            Object readFn = getAttr(interp, args.get(0), "read", line);
            Object text = callValue(interp, readFn, noArgs(), noKwargs(), line);
            return jsonLoads(interp, stringArg(text, line, "نص JSON"), kwargs, line);
        }
        throw new MiniError(line, "AttributeError", "json ليس فيها «" + name + "»");
    }

    private static String jsonDumps(Interp interp, Object value,
                                    Map<String, Object> kwargs, int line) {
        noKwargs("dumps", kwargs, line, "indent", "sort_keys", "ensure_ascii",
                "separators", "default", "allow_nan", "skipkeys", "check_circular");
        Object indentObj = kwargs.get("indent");
        String indent = null;
        if (indentObj instanceof Long || indentObj instanceof Boolean) {
            long n = toLong(indentObj, line, "indent");
            if (n < 0 || n > 16) {
                throw new MiniError(line, "ValueError", "indent خارج النطاق المعقول");
            }
            indent = repeatChar(' ', (int) n);
        } else if (indentObj instanceof String) {
            indent = (String) indentObj;
            if (indent.length() > 16) {
                throw limitError(line, "تجاوز حد indent في json");
            }
        } else if (indentObj != null) {
            throw new MiniError(line, "TypeError", "indent يجب أن يكون عددًا أو نصًا أو None");
        }
        boolean sortKeys = kwargs.containsKey("sort_keys")
                && truthy(interp, kwargs.get("sort_keys"), line);
        boolean ensureAscii = !kwargs.containsKey("ensure_ascii")
                || truthy(interp, kwargs.get("ensure_ascii"), line);
        boolean allowNan = !kwargs.containsKey("allow_nan")
                || truthy(interp, kwargs.get("allow_nan"), line);
        String itemSep = indent == null ? ", " : ",";
        String keySep = ": ";
        if (kwargs.containsKey("separators")) {
            List<Object> seps = materialize(interp, kwargs.get("separators"), line);
            if (seps.size() != 2) {
                throw new MiniError(line, "ValueError", "separators تحتاج قيمتين");
            }
            itemSep = stringArg(seps.get(0), line, "فاصل العناصر");
            keySep = stringArg(seps.get(1), line, "فاصل المفتاح");
        }
        StringBuilder sb = new StringBuilder();
        jsonWrite(interp, value, sb, indent, 0, sortKeys, ensureAscii, allowNan,
                itemSep, keySep, kwargs.get("default"),
                Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()),
                line, new int[]{0});
        checkStringLength(sb.toString(), line);
        return sb.toString();
    }

    private static void jsonWrite(Interp interp, Object value, StringBuilder sb,
                                  String indent, int depth, boolean sortKeys,
                                  boolean ensureAscii, boolean allowNan,
                                  String itemSep, String keySep, Object defaultFn,
                                  Set<Object> seen, int line, int[] nodes) {
        if (depth > 64) {
            throw limitError(line, "تجاوز حد عمق JSON المسموح (64)");
        }
        if (++nodes[0] > MAX_COLLECTION_SIZE) {
            throw limitError(line, "تجاوز حد حجم JSON المسموح");
        }
        interp.step(line);
        if (value == null) { sb.append("null"); return; }
        if (value instanceof Boolean) { sb.append((Boolean) value ? "true" : "false"); return; }
        if (value instanceof Long) { sb.append(value); return; }
        if (value instanceof Double) {
            double d = (Double) value;
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                if (!allowNan) {
                    throw new MiniError(line, "ValueError",
                            "قيم NaN وInfinity غير مسموحة في JSON الصارم");
                }
                sb.append(Double.isNaN(d) ? "NaN" : d > 0 ? "Infinity" : "-Infinity");
                return;
            }
            sb.append(formatDouble(d));
            return;
        }
        if (value instanceof String) {
            sb.append(jsonQuote((String) value, ensureAscii));
            return;
        }
        if (value instanceof PyDict || value instanceof PyChainMap) {
            PyDict dict = value instanceof PyChainMap
                    ? chainMapMerged((PyChainMap) value, line) : (PyDict) value;
            if (!seen.add(value)) {
                throw new MiniError(line, "ValueError", "مرجع دائري في JSON");
            }
            try {
                List<Integer> order = new ArrayList<Integer>();
                for (int i = 0; i < dict.size(); i++) order.add(i);
                if (sortKeys) {
                    Collections.sort(order, new Comparator<Integer>() {
                        public int compare(Integer a, Integer b) {
                            return jsonKeyString(dict.keys.get(a), line)
                                    .compareTo(jsonKeyString(dict.keys.get(b), line));
                        }
                    });
                }
                sb.append('{');
                for (int oi = 0; oi < order.size(); oi++) {
                    int i = order.get(oi);
                    if (oi > 0) sb.append(itemSep);
                    if (indent != null) {
                        sb.append('\n');
                        for (int j = 0; j <= depth; j++) sb.append(indent);
                    }
                    sb.append(jsonQuote(jsonKeyString(dict.keys.get(i), line), ensureAscii));
                    sb.append(keySep);
                    jsonWrite(interp, dict.values.get(i), sb, indent, depth + 1,
                            sortKeys, ensureAscii, allowNan, itemSep, keySep,
                            defaultFn, seen, line, nodes);
                    if (sb.length() > MAX_STRING_CHARS) {
                        throw limitError(line, "تجاوز حد طول نص JSON المسموح");
                    }
                }
                if (indent != null && dict.size() > 0) {
                    sb.append('\n');
                    for (int j = 0; j < depth; j++) sb.append(indent);
                }
                sb.append('}');
            } finally { seen.remove(value); }
            return;
        }
        if (value instanceof PyList || value instanceof PyTuple
                || value instanceof PySet || value instanceof PyDeque
                || value instanceof PyArray) {
            List<Object> items;
            if (value instanceof PyList) items = ((PyList) value).items;
            else if (value instanceof PyTuple) items = ((PyTuple) value).items;
            else if (value instanceof PySet) items = ((PySet) value).elems;
            else items = ((PyArray) value).items;
            if (!seen.add(value)) {
                throw new MiniError(line, "ValueError", "مرجع دائري في JSON");
            }
            try {
                sb.append('[');
                for (int i = 0; i < items.size(); i++) {
                    if (i > 0) sb.append(itemSep);
                    if (indent != null) {
                        sb.append('\n');
                        for (int j = 0; j <= depth; j++) sb.append(indent);
                    }
                    jsonWrite(interp, items.get(i), sb, indent, depth + 1,
                            sortKeys, ensureAscii, allowNan, itemSep, keySep,
                            defaultFn, seen, line, nodes);
                    if (sb.length() > MAX_STRING_CHARS) {
                        throw limitError(line, "تجاوز حد طول نص JSON المسموح");
                    }
                }
                if (indent != null && !items.isEmpty()) {
                    sb.append('\n');
                    for (int j = 0; j < depth; j++) sb.append(indent);
                }
                sb.append(']');
            } finally { seen.remove(value); }
            return;
        }
        if (value instanceof PyFraction || value instanceof PyDecimal) {
            // Not JSON-native in CPython; require default= like CPython does.
            if (defaultFn == null) {
                throw new MiniError(line, "TypeError",
                        "النوع " + typeName(value) + " غير قابل للتسلسل إلى JSON");
            }
        }
        if (defaultFn != null) {
            Object converted = callValue(interp, defaultFn, singleArg(value),
                    noKwargs(), line);
            if (converted == value) {
                throw new MiniError(line, "TypeError",
                        "النوع " + typeName(value) + " غير قابل للتسلسل إلى JSON");
            }
            jsonWrite(interp, converted, sb, indent, depth, sortKeys, ensureAscii,
                    allowNan, itemSep, keySep, defaultFn, seen, line, nodes);
            return;
        }
        throw new MiniError(line, "TypeError",
                "النوع " + typeName(value) + " غير قابل للتسلسل إلى JSON");
    }

    private static String jsonKeyString(Object key, int line) {
        if (key instanceof String) return (String) key;
        if (key instanceof Boolean) return (Boolean) key ? "true" : "false";
        if (key == null) return "null";
        if (key instanceof Long) return key.toString();
        if (key instanceof Double) return formatDouble((Double) key);
        throw new MiniError(line, "TypeError",
                "مفاتيح JSON يجب أن تكون نصًا أو عددًا أو bool أو None");
    }

    private static String jsonQuote(String s, boolean ensureAscii) {
        StringBuilder sb = new StringBuilder();
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20 || (ensureAscii && c > 0x7E)) {
                        sb.append("\\u");
                        String hex = Integer.toHexString(c);
                        for (int j = hex.length(); j < 4; j++) sb.append('0');
                        sb.append(hex);
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static Object jsonLoads(Interp interp, String text,
                                    Map<String, Object> kwargs, int line) {
        checkStringLength(text, line);
        JsonParser parser = new JsonParser(interp, text, kwargs, line);
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (!parser.atEnd()) {
            throw parser.error("بيانات زائدة بعد قيمة JSON");
        }
        return value;
    }

    private static final class JsonParser {
        final Interp interp;
        final String text;
        final Map<String, Object> kwargs;
        final int line;
        int pos = 0;
        int nodes = 0;
        JsonParser(Interp interp, String text, Map<String, Object> kwargs, int line) {
            this.interp = interp;
            this.text = text;
            this.kwargs = kwargs;
            this.line = line;
        }
        boolean atEnd() { return pos >= text.length(); }
        void skipWhitespace() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
        }
        MiniError error(String message) {
            return new MiniError(line, "JSONDecodeError",
                    message + " عند الموضع " + pos + " في JSON");
        }
        Object parseValue(int depth) {
            if (depth > 64) {
                throw limitError(line, "تجاوز حد عمق JSON المسموح (64)");
            }
            if (++nodes > MAX_COLLECTION_SIZE) {
                throw limitError(line, "تجاوز حد حجم JSON المسموح");
            }
            interp.step(line);
            skipWhitespace();
            if (atEnd()) throw error("نهاية غير متوقعة");
            char c = text.charAt(pos);
            if (c == '{') return parseObject(depth);
            if (c == '[') return parseArray(depth);
            if (c == '"') return parseString();
            if (text.startsWith("true", pos)) { pos += 4; return true; }
            if (text.startsWith("false", pos)) { pos += 5; return false; }
            if (text.startsWith("null", pos)) { pos += 4; return null; }
            if (text.startsWith("NaN", pos)) { pos += 3; return parseConstant("NaN"); }
            if (text.startsWith("Infinity", pos)) {
                pos += 8;
                return parseConstant("Infinity");
            }
            if (text.startsWith("-Infinity", pos)) {
                pos += 9;
                return parseConstant("-Infinity");
            }
            return parseNumber();
        }
        Object parseConstant(String constant) {
            Object fn = kwargs.get("parse_constant");
            if (fn != null) {
                return callValue(interp, fn, singleArg(constant), noKwargs(), line);
            }
            if ("NaN".equals(constant)) return Double.NaN;
            return constant.startsWith("-")
                    ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        }
        Object parseObject(int depth) {
            pos++;
            PyDict dict = new PyDict();
            PyList pairs = new PyList();
            skipWhitespace();
            if (!atEnd() && text.charAt(pos) == '}') {
                pos++;
                return finishObject(dict, pairs);
            }
            while (true) {
                skipWhitespace();
                if (atEnd() || text.charAt(pos) != '"') {
                    throw error("مفتاح كائن JSON يجب أن يكون نصًا");
                }
                String key = parseString();
                skipWhitespace();
                if (atEnd() || text.charAt(pos) != ':') throw error("ينقص : في كائن JSON");
                pos++;
                Object value = parseValue(depth + 1);
                dict.put(key, value, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add(key);
                pair.add(value);
                pairs.items.add(new PyTuple(pair));
                checkCollectionSize(dict.size(), line);
                skipWhitespace();
                if (atEnd()) throw error("كائن JSON غير مغلق");
                char c = text.charAt(pos++);
                if (c == '}') break;
                if (c != ',') throw error("ينقص , أو } في كائن JSON");
            }
            return finishObject(dict, pairs);
        }
        Object finishObject(PyDict dict, PyList pairs) {
            Object pairsHook = kwargs.get("object_pairs_hook");
            if (pairsHook != null) {
                return callValue(interp, pairsHook, singleArg(pairs), noKwargs(), line);
            }
            Object hook = kwargs.get("object_hook");
            if (hook != null) {
                return callValue(interp, hook, singleArg(dict), noKwargs(), line);
            }
            return dict;
        }
        Object parseArray(int depth) {
            pos++;
            PyList list = new PyList();
            skipWhitespace();
            if (!atEnd() && text.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.items.add(parseValue(depth + 1));
                checkCollectionSize(list.items.size(), line);
                skipWhitespace();
                if (atEnd()) throw error("مصفوفة JSON غير مغلقة");
                char c = text.charAt(pos++);
                if (c == ']') break;
                if (c != ',') throw error("ينقص , أو ] في مصفوفة JSON");
            }
            return list;
        }
        String parseString() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    checkStringLength(sb.toString(), line);
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= text.length()) break;
                    char esc = text.charAt(pos++);
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': {
                            if (pos + 4 > text.length()) throw error("تسلسل \\u ناقص");
                            try {
                                int cp = Integer.parseInt(text.substring(pos, pos + 4), 16);
                                pos += 4;
                                if (Character.isHighSurrogate((char) cp)
                                        && pos + 6 <= text.length()
                                        && text.charAt(pos) == '\\'
                                        && text.charAt(pos + 1) == 'u') {
                                    int low = Integer.parseInt(
                                            text.substring(pos + 2, pos + 6), 16);
                                    if (Character.isLowSurrogate((char) low)) {
                                        sb.appendCodePoint(Character.toCodePoint(
                                                (char) cp, (char) low));
                                        pos += 6;
                                        break;
                                    }
                                }
                                sb.append((char) cp);
                            } catch (NumberFormatException e) {
                                throw error("تسلسل \\u غير صالح");
                            }
                            break;
                        }
                        default: throw error("تسلسل هروب JSON غير صالح: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw error("حرف تحكم غير مهرب في نص JSON");
                } else {
                    sb.append(c);
                }
                if (sb.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول نص JSON المسموح");
                }
            }
            throw error("نص JSON غير مغلق");
        }
        Object parseNumber() {
            int start = pos;
            if (pos < text.length() && text.charAt(pos) == '-') pos++;
            boolean isFloat = false;
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (Character.isDigit(c)) pos++;
                else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    if (c == '.' || c == 'e' || c == 'E') isFloat = true;
                    pos++;
                } else break;
            }
            String number = text.substring(start, pos);
            if (number.isEmpty() || number.equals("-")) {
                throw error("قيمة JSON غير صالحة");
            }
            try {
                if (isFloat) {
                    Object fn = kwargs.get("parse_float");
                    if (fn != null) {
                        return callValue(interp, fn, singleArg(number), noKwargs(), line);
                    }
                    return Double.parseDouble(number);
                }
                Object fn = kwargs.get("parse_int");
                if (fn != null) {
                    return callValue(interp, fn, singleArg(number), noKwargs(), line);
                }
                return Long.parseLong(number);
            } catch (NumberFormatException e) {
                if (!isFloat) {
                    throw new MiniError(line, "OverflowError",
                            "عدد JSON الصحيح أكبر من نطاق int المدعوم هنا");
                }
                throw error("عدد JSON غير صالح: " + number);
            }
        }
    }

    // ------------------------------------------------ re / collections / string
    private static Object reFunction(Interp interp, String name, List<Object> args,
                                     Map<String, Object> kwargs, int line) {
        if ("purge".equals(name)) {
            needArgs(name, args, 0, line);
            noKwargs(name, kwargs, line);
            interp.regexCache.clear();
            return null;
        }
        if ("escape".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String text = stringArg(args.get(0), line, "النص");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if ("()[]{}?*+-|^$\\.&~# \t\n\r\f\u000b".indexOf(c) >= 0) sb.append('\\');
                sb.append(c);
            }
            return sb.toString();
        }
        if ("compile".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "flags");
            if (args.get(0) instanceof PyPattern) {
                if (args.size() == 2) {
                    throw new MiniError(line, "ValueError",
                            "لا يمكن تمرير flags مع نمط مجمّع");
                }
                return args.get(0);
            }
            long flags = args.size() == 2 ? strictLong(args.get(1), line, "flags")
                    : kwargs.containsKey("flags")
                            ? strictLong(kwargs.get("flags"), line, "flags") : 0;
            return compileRegex(interp, stringArg(args.get(0), line, "النمط"),
                    flags, line);
        }
        // search/match/fullmatch/findall/finditer/sub/subn/split(pattern, ...)
        if (args.isEmpty()) {
            throw new MiniError(line, "TypeError", "re." + name + " تحتاج نمطًا");
        }
        long flags = 0;
        List<Object> rest = new ArrayList<Object>(args.subList(1, args.size()));
        // flags is the last positional for most, count/maxsplit handled by
        // patternMethod; extract flags kwarg only to stay unambiguous.
        if (kwargs.containsKey("flags")) {
            flags = strictLong(kwargs.get("flags"), line, "flags");
            kwargs = new LinkedHashMap<String, Object>(kwargs);
            kwargs.remove("flags");
        }
        PyPattern pattern = args.get(0) instanceof PyPattern
                ? (PyPattern) args.get(0)
                : compileRegex(interp, stringArg(args.get(0), line, "النمط"),
                        flags, line);
        // Positional flags: search(pattern, string, flags)
        if (nameIn(name, "search", "match", "fullmatch", "findall", "finditer")
                && rest.size() == 2 && isNumber(rest.get(1))
                && !(args.get(0) instanceof PyPattern)) {
            pattern = compileRegex(interp, stringArg(args.get(0), line, "النمط"),
                    strictLong(rest.get(1), line, "flags"), line);
            rest = new ArrayList<Object>(rest.subList(0, 1));
        }
        if (nameIn(name, "sub", "subn") && rest.size() == 3
                && !(args.get(0) instanceof PyPattern)) {
            // sub(pattern, repl, string, count, flags) has 4 rest args in
            // CPython; with 3 rest args the third is count. Keep as count.
        }
        return patternMethod(interp, pattern, name, rest, kwargs, line);
    }

    private static Object collectionsFunction(Interp interp, String name,
                                              List<Object> args,
                                              Map<String, Object> kwargs, int line) {
        if ("namedtuple".equals(name)) {
            needArgsRange(name, args, 2, 2, line);
            noKwargs(name, kwargs, line, "rename", "defaults", "module");
            String typeName = stringArg(args.get(0), line, "اسم النوع");
            if (!isName(typeName) || isKeyword(typeName)) {
                throw new MiniError(line, "ValueError",
                        "اسم namedtuple غير صالح: " + typeName);
            }
            List<String> fields = new ArrayList<String>();
            Object fieldArg = args.get(1);
            if (fieldArg instanceof String) {
                for (String field : ((String) fieldArg).replace(',', ' ').split("\\s+")) {
                    if (!field.isEmpty()) fields.add(field);
                }
            } else {
                for (Object field : materialize(interp, fieldArg, line)) {
                    fields.add(stringArg(field, line, "اسم الحقل"));
                }
            }
            checkCollectionSize(fields.size(), line);
            boolean rename = kwargs.containsKey("rename")
                    && truthy(interp, kwargs.get("rename"), line);
            List<String> clean = new ArrayList<String>();
            for (int i = 0; i < fields.size(); i++) {
                String field = fields.get(i);
                if (!isName(field) || isKeyword(field) || clean.contains(field)) {
                    if (!rename) {
                        throw new MiniError(line, "ValueError",
                                "اسم حقل namedtuple غير صالح أو مكرر: " + field);
                    }
                    field = "_" + i;
                }
                clean.add(field);
            }
            Map<String, Object> attrs = new LinkedHashMap<String, Object>();
            attrs.put("_fields", new PyTuple(new ArrayList<Object>(clean)));
            attrs.put("__namedtuple_fields__",
                    new PyTuple(new ArrayList<Object>(clean)));
            if (kwargs.containsKey("defaults") && kwargs.get("defaults") != null) {
                List<Object> defaults = materialize(interp, kwargs.get("defaults"), line);
                if (defaults.size() > clean.size()) {
                    throw new MiniError(line, "TypeError",
                            "defaults أكثر من الحقول");
                }
                attrs.put("__namedtuple_defaults__", new PyTuple(defaults));
            }
            PyClass klass = new PyClass(typeName, attrs, TYPES.get("tuple"));
            klass.nativeId = "namedtuple:" + typeName;
            return klass;
        }
        throw new MiniError(line, "AttributeError",
                "collections ليس فيها «" + name + "»");
    }

    private static Object stringModuleFunction(Interp interp, String name,
                                               List<Object> args,
                                               Map<String, Object> kwargs, int line) {
        if ("capwords".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "sep");
            String text = stringArg(args.get(0), line, "النص");
            Object sepObj = args.size() == 2 ? args.get(1) : kwargs.get("sep");
            if (sepObj == null) {
                String[] words = text.trim().split("\\s+");
                List<String> capped = new ArrayList<String>();
                for (String word : words) {
                    if (word.isEmpty()) continue;
                    capped.add(word.substring(0, 1).toUpperCase(Locale.ROOT)
                            + word.substring(1).toLowerCase(Locale.ROOT));
                }
                return joinStrings(capped, " ");
            }
            String sep = stringArg(sepObj, line, "sep");
            String[] words = text.split(java.util.regex.Pattern.quote(sep), -1);
            List<String> capped = new ArrayList<String>();
            for (String word : words) {
                capped.add(word.isEmpty() ? word
                        : word.substring(0, 1).toUpperCase(Locale.ROOT)
                                + word.substring(1).toLowerCase(Locale.ROOT));
            }
            return joinStrings(capped, sep);
        }
        throw new MiniError(line, "AttributeError", "string ليس فيها «" + name + "»");
    }

    private static Object textwrapFunction(Interp interp, String name,
                                           List<Object> args,
                                           Map<String, Object> kwargs, int line) {
        if ("dedent".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String text = stringArg(args.get(0), line, "النص");
            String[] lines = text.split("\n", -1);
            String common = null;
            for (String textLine : lines) {
                if (textLine.trim().isEmpty()) continue;
                int indent = 0;
                while (indent < textLine.length()
                        && (textLine.charAt(indent) == ' '
                                || textLine.charAt(indent) == '\t')) indent++;
                String prefix = textLine.substring(0, indent);
                if (common == null) common = prefix;
                else {
                    int i = 0;
                    while (i < common.length() && i < prefix.length()
                            && common.charAt(i) == prefix.charAt(i)) i++;
                    common = common.substring(0, i);
                }
            }
            if (common == null || common.isEmpty()) return text;
            List<String> out = new ArrayList<String>();
            for (String textLine : lines) {
                out.add(textLine.startsWith(common)
                        ? textLine.substring(common.length()) : textLine);
            }
            return joinStrings(out, "\n");
        }
        if ("indent".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            noKwargs(name, kwargs, line, "predicate");
            String text = stringArg(args.get(0), line, "النص");
            String prefix = stringArg(args.get(1), line, "prefix");
            Object predicate = args.size() == 3 ? args.get(2) : kwargs.get("predicate");
            String[] lines = text.split("\n", -1);
            List<String> out = new ArrayList<String>();
            for (String textLine : lines) {
                boolean apply = predicate == null
                        ? !textLine.trim().isEmpty()
                        : truthy(interp, callValue(interp, predicate,
                                singleArg(textLine), noKwargs(), line), line);
                out.add(apply ? prefix + textLine : textLine);
            }
            String result = joinStrings(out, "\n");
            checkStringLength(result, line);
            return result;
        }
        if ("wrap".equals(name) || "fill".equals(name) || "shorten".equals(name)) {
            needArgs(name, args, 1, line);
            String text = stringArg(args.get(0), line, "النص");
            PyTextWrapper wrapper = new PyTextWrapper();
            Map<String, Object> wrapperKwargs = new LinkedHashMap<String, Object>(kwargs);
            if ("shorten".equals(name)) {
                Object placeholder = wrapperKwargs.remove("placeholder");
                if (placeholder != null) {
                    wrapper.placeholder = stringArg(placeholder, line, "placeholder");
                }
                applyTextWrapperKwargs(wrapper, wrapperKwargs, line);
                String collapsed = text.replaceAll("\\s+", " ").trim();
                if (collapsed.length() <= wrapper.width) return collapsed;
                List<String> lines = textwrapWrap(interp, collapsed, wrapper, line);
                if (lines.isEmpty()) return "";
                String first = lines.get(0);
                int room = wrapper.width - wrapper.placeholder.length();
                if (first.length() > room && room > 0) {
                    first = first.substring(0, room).trim();
                }
                return first + wrapper.placeholder;
            }
            applyTextWrapperKwargs(wrapper, wrapperKwargs, line);
            List<String> lines = textwrapWrap(interp, text, wrapper, line);
            if ("wrap".equals(name)) return new PyList(new ArrayList<Object>(lines));
            return joinStrings(lines, "\n");
        }
        throw new MiniError(line, "AttributeError",
                "textwrap ليس فيها «" + name + "»");
    }

    private static Object decimalModuleFunction(Interp interp, String name,
                                                List<Object> args,
                                                Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("getcontext".equals(name)) {
            needArgs(name, args, 0, line);
            return interp.decimalContext;
        }
        if ("setcontext".equals(name)) {
            needArgs(name, args, 1, line);
            if (!(args.get(0) instanceof PyDecimalContext)) {
                throw new MiniError(line, "TypeError", "setcontext تحتاج Context");
            }
            interp.decimalContext = (PyDecimalContext) args.get(0);
            return null;
        }
        if ("localcontext".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            PyDecimalContext ctx;
            if (!args.isEmpty() && args.get(0) instanceof PyDecimalContext) {
                PyDecimalContext src = (PyDecimalContext) args.get(0);
                ctx = new PyDecimalContext();
                ctx.prec = src.prec;
                ctx.rounding = src.rounding;
                ctx.roundingName = src.roundingName;
            } else {
                ctx = new PyDecimalContext();
                ctx.prec = interp.decimalContext.prec;
                ctx.rounding = interp.decimalContext.rounding;
                ctx.roundingName = interp.decimalContext.roundingName;
            }
            return new PyContextManager("decimal-local", null, ctx, null);
        }
        throw new MiniError(line, "AttributeError",
                "decimal ليس فيها «" + name + "»");
    }

    // ------------------------------------------------ itertools
    private static IteratorValue iteratorOf(PyIterator iterator) {
        return new IteratorValue(iterator);
    }

    private static Object itertoolsFunction(Interp interp, String name,
                                            List<Object> args,
                                            Map<String, Object> kwargs, int line) {
        interp.step(line);
        if ("count".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            noKwargs(name, kwargs, line, "start", "step");
            final double[] current = {args.size() > 0
                    ? numericArg(args.get(0), line, "start")
                    : kwargs.containsKey("start")
                            ? numericArg(kwargs.get("start"), line, "start") : 0};
            final double step = args.size() > 1
                    ? numericArg(args.get(1), line, "step")
                    : kwargs.containsKey("step")
                            ? numericArg(kwargs.get("step"), line, "step") : 1;
            final boolean integral = (args.isEmpty() || args.get(0) instanceof Long
                    || args.get(0) instanceof Boolean)
                    && (args.size() < 2 || args.get(1) instanceof Long
                            || args.get(1) instanceof Boolean);
            return iteratorOf(new PyIterator() {
                public boolean hasNext(Interp i, int l) { return true; }
                public Object next(Interp i, int l) {
                    double value = current[0];
                    current[0] += step;
                    return integral ? (Object) (long) value : (Object) value;
                }
            });
        }
        if ("cycle".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            final List<Object> pool = materialize(interp, args.get(0), line);
            return iteratorOf(new PyIterator() {
                int idx = 0;
                public boolean hasNext(Interp i, int l) { return !pool.isEmpty(); }
                public Object next(Interp i, int l) {
                    Object value = pool.get(idx);
                    idx = (idx + 1) % pool.size();
                    return value;
                }
            });
        }
        if ("repeat".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "times");
            final Object value = args.get(0);
            final long[] remaining = {args.size() == 2
                    ? strictLong(args.get(1), line, "times")
                    : kwargs.containsKey("times")
                            ? strictLong(kwargs.get("times"), line, "times") : -1};
            return iteratorOf(new PyIterator() {
                public boolean hasNext(Interp i, int l) { return remaining[0] != 0; }
                public Object next(Interp i, int l) {
                    if (remaining[0] > 0) remaining[0]--;
                    return value;
                }
            });
        }
        if ("chain".equals(name) || "chain_from_iterable".equals(name)) {
            noKwargs(name, kwargs, line);
            final List<PyIterator> iterators = new ArrayList<PyIterator>();
            if ("chain_from_iterable".equals(name)) {
                needArgs(name, args, 1, line);
                for (Object iterable : materialize(interp, args.get(0), line)) {
                    iterators.add(getIterator(interp, iterable, line));
                }
            } else {
                for (Object arg : args) iterators.add(getIterator(interp, arg, line));
            }
            return iteratorOf(new PyIterator() {
                int idx = 0;
                public boolean hasNext(Interp i, int l) {
                    while (idx < iterators.size() && !iterators.get(idx).hasNext(i, l)) {
                        idx++;
                    }
                    return idx < iterators.size();
                }
                public Object next(Interp i, int l) {
                    return iterators.get(idx).next(i, l);
                }
            });
        }
        if ("islice".equals(name)) {
            needArgsRange(name, args, 2, 4, line);
            noKwargs(name, kwargs, line);
            final PyIterator inner = getIterator(interp, args.get(0), line);
            long start = 0;
            long stop;
            long step = 1;
            if (args.size() == 2) {
                stop = args.get(1) == null ? -1 : strictLong(args.get(1), line, "stop");
            } else {
                start = args.get(1) == null ? 0 : strictLong(args.get(1), line, "start");
                stop = args.get(2) == null ? -1 : strictLong(args.get(2), line, "stop");
                if (args.size() == 4) {
                    step = args.get(3) == null ? 1 : strictLong(args.get(3), line, "step");
                }
            }
            if (start < 0 || step <= 0 || stop < -1) {
                throw new MiniError(line, "ValueError",
                        "وسائط islice يجب أن تكون غير سالبة والخطوة موجبة");
            }
            final long startF = start, stopF = stop, stepF = step;
            return iteratorOf(new PyIterator() {
                long index = 0;
                Object pending = null;
                boolean hasPending = false;
                boolean done = false;
                public boolean hasNext(Interp i, int l) {
                    if (hasPending) return true;
                    if (done) return false;
                    while (inner.hasNext(i, l)) {
                        i.step(l);
                        Object value = inner.next(i, l);
                        long current = index++;
                        if (stopF >= 0 && current >= stopF) { done = true; return false; }
                        if (current >= startF && (current - startF) % stepF == 0) {
                            pending = value;
                            hasPending = true;
                            return true;
                        }
                    }
                    done = true;
                    return false;
                }
                public Object next(Interp i, int l) {
                    hasNext(i, l);
                    Object value = pending;
                    pending = null;
                    hasPending = false;
                    return value;
                }
            });
        }
        if ("product".equals(name)) {
            noKwargs(name, kwargs, line, "repeat");
            long repeat = kwargs.containsKey("repeat")
                    ? strictLong(kwargs.get("repeat"), line, "repeat") : 1;
            if (repeat < 0 || repeat > 100) {
                throw new MiniError(line, "ValueError", "repeat خارج النطاق");
            }
            final List<List<Object>> pools = new ArrayList<List<Object>>();
            for (long r = 0; r < repeat; r++) {
                for (Object arg : args) pools.add(materialize(interp, arg, line));
            }
            return iteratorOf(new PyIterator() {
                final int[] indices = new int[pools.size()];
                boolean started = false;
                boolean done = pools.isEmpty() ? false
                        : pools.stream().anyMatch(p -> p.isEmpty());
                public boolean hasNext(Interp i, int l) { return !done; }
                public Object next(Interp i, int l) {
                    List<Object> tuple = new ArrayList<Object>();
                    for (int p = 0; p < pools.size(); p++) {
                        tuple.add(pools.get(p).get(indices[p]));
                    }
                    int pos = pools.size() - 1;
                    while (pos >= 0) {
                        indices[pos]++;
                        if (indices[pos] < pools.get(pos).size()) break;
                        indices[pos] = 0;
                        pos--;
                    }
                    if (pos < 0) done = true;
                    started = true;
                    return new PyTuple(tuple);
                }
            });
        }
        if ("permutations".equals(name) || "combinations".equals(name)
                || "combinations_with_replacement".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "r");
            final List<Object> pool = materialize(interp, args.get(0), line);
            final int n = pool.size();
            final int r = args.size() == 2 && args.get(1) != null
                    ? (int) strictLong(args.get(1), line, "r")
                    : kwargs.containsKey("r") && kwargs.get("r") != null
                            ? (int) strictLong(kwargs.get("r"), line, "r") : n;
            if (r < 0) throw new MiniError(line, "ValueError", "r سالب");
            if ("permutations".equals(name)) {
                return iteratorOf(new PyIterator() {
                    final int[] indices = new int[n];
                    final int[] cycles = new int[r];
                    boolean started = false;
                    boolean done = r > n;
                    {
                        for (int i = 0; i < n; i++) indices[i] = i;
                        for (int i = 0; i < r; i++) cycles[i] = n - i;
                    }
                    public boolean hasNext(Interp i, int l) { return !done; }
                    public Object next(Interp i, int l) {
                        List<Object> tuple = new ArrayList<Object>();
                        for (int j = 0; j < r; j++) tuple.add(pool.get(indices[j]));
                        if (r == 0) { done = true; return new PyTuple(tuple); }
                        boolean advanced = false;
                        for (int j = r - 1; j >= 0; j--) {
                            cycles[j]--;
                            if (cycles[j] == 0) {
                                int saved = indices[j];
                                System.arraycopy(indices, j + 1, indices, j, n - j - 1);
                                indices[n - 1] = saved;
                                cycles[j] = n - j;
                            } else {
                                int swapWith = n - cycles[j];
                                int tmp = indices[j];
                                indices[j] = indices[swapWith];
                                indices[swapWith] = tmp;
                                advanced = true;
                                break;
                            }
                        }
                        if (!advanced) done = true;
                        started = true;
                        return new PyTuple(tuple);
                    }
                });
            }
            final boolean withReplacement = "combinations_with_replacement".equals(name);
            return iteratorOf(new PyIterator() {
                final int[] indices = new int[r];
                boolean started = false;
                boolean done = r > 0 && n == 0 || (!withReplacement && r > n);
                {
                    if (!withReplacement) {
                        for (int i = 0; i < r; i++) indices[i] = i;
                    }
                }
                public boolean hasNext(Interp i, int l) { return !done; }
                public Object next(Interp i, int l) {
                    List<Object> tuple = new ArrayList<Object>();
                    for (int j = 0; j < r; j++) tuple.add(pool.get(indices[j]));
                    if (r == 0) { done = true; return new PyTuple(tuple); }
                    boolean advanced = false;
                    for (int j = r - 1; j >= 0; j--) {
                        int max = withReplacement ? n - 1 : n - r + j;
                        if (indices[j] < max) {
                            indices[j]++;
                            for (int k = j + 1; k < r; k++) {
                                indices[k] = withReplacement ? indices[j] : indices[k - 1] + 1;
                            }
                            advanced = true;
                            break;
                        }
                    }
                    if (!advanced) done = true;
                    started = true;
                    return new PyTuple(tuple);
                }
            });
        }
        if ("accumulate".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            noKwargs(name, kwargs, line, "func", "initial");
            final PyIterator inner = getIterator(interp, args.get(0), line);
            final Object func = args.size() > 1 ? args.get(1) : kwargs.get("func");
            final boolean hasInitial = args.size() > 2 || kwargs.containsKey("initial");
            final Object initial = args.size() > 2 ? args.get(2) : kwargs.get("initial");
            return iteratorOf(new PyIterator() {
                Object total = initial;
                boolean first = true;
                Object pending = null;
                boolean hasPending = false;
                boolean done = false;
                public boolean hasNext(Interp i, int l) {
                    if (hasPending) return true;
                    if (done) return false;
                    if (first && hasInitial) {
                        first = false;
                        pending = total;
                        hasPending = true;
                        return true;
                    }
                    if (!inner.hasNext(i, l)) { done = true; return false; }
                    Object value = inner.next(i, l);
                    if (first && !hasInitial) {
                        total = value;
                        first = false;
                    } else if (func == null) {
                        total = arithmetic(i, "+", total, value, l);
                    } else {
                        List<Object> pair = new ArrayList<Object>();
                        pair.add(total);
                        pair.add(value);
                        total = callValue(i, func, pair, noKwargs(), l);
                    }
                    pending = total;
                    hasPending = true;
                    return true;
                }
                public Object next(Interp i, int l) {
                    hasNext(i, l);
                    Object value = pending;
                    pending = null;
                    hasPending = false;
                    return value;
                }
            });
        }
        if ("groupby".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "key");
            List<Object> items = materialize(interp, args.get(0), line);
            Object keyFn = args.size() == 2 ? args.get(1) : kwargs.get("key");
            PyList groups = new PyList();
            int i = 0;
            while (i < items.size()) {
                interp.step(line);
                Object key = keyFn == null ? items.get(i)
                        : callValue(interp, keyFn, singleArg(items.get(i)),
                                noKwargs(), line);
                PyList group = new PyList();
                while (i < items.size()) {
                    Object itemKey = keyFn == null ? items.get(i)
                            : callValue(interp, keyFn, singleArg(items.get(i)),
                                    noKwargs(), line);
                    if (!valuesEqual(interp, itemKey, key, line)) break;
                    group.items.add(items.get(i));
                    i++;
                }
                List<Object> pair = new ArrayList<Object>();
                pair.add(key);
                pair.add(new IteratorValue(getIterator(interp, group, line)));
                groups.items.add(new PyTuple(pair));
                checkCollectionSize(groups.items.size(), line);
            }
            return new IteratorValue(getIterator(interp, groups, line));
        }
        if ("starmap".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            final Object func = args.get(0);
            final PyIterator inner = getIterator(interp, args.get(1), line);
            return iteratorOf(new PyIterator() {
                public boolean hasNext(Interp i, int l) { return inner.hasNext(i, l); }
                public Object next(Interp i, int l) {
                    List<Object> callArgs = materialize(i, inner.next(i, l), l);
                    return callValue(i, func, callArgs, noKwargs(), l);
                }
            });
        }
        if ("takewhile".equals(name) || "dropwhile".equals(name)
                || "filterfalse".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            final Object predicate = args.get(0);
            final PyIterator inner = getIterator(interp, args.get(1), line);
            final String mode = name;
            return iteratorOf(new PyIterator() {
                Object pending = null;
                boolean hasPending = false;
                boolean done = false;
                boolean dropping = true;
                public boolean hasNext(Interp i, int l) {
                    if (hasPending) return true;
                    if (done) return false;
                    while (inner.hasNext(i, l)) {
                        i.step(l);
                        Object value = inner.next(i, l);
                        boolean test = predicate == null
                                ? truthy(i, value, l)
                                : truthy(i, callValue(i, predicate, singleArg(value),
                                        noKwargs(), l), l);
                        if ("takewhile".equals(mode)) {
                            if (!test) { done = true; return false; }
                            pending = value;
                            hasPending = true;
                            return true;
                        }
                        if ("dropwhile".equals(mode)) {
                            if (dropping && test) continue;
                            dropping = false;
                            pending = value;
                            hasPending = true;
                            return true;
                        }
                        if (!test) {
                            pending = value;
                            hasPending = true;
                            return true;
                        }
                    }
                    done = true;
                    return false;
                }
                public Object next(Interp i, int l) {
                    hasNext(i, l);
                    Object value = pending;
                    pending = null;
                    hasPending = false;
                    return value;
                }
            });
        }
        if ("compress".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            final PyIterator data = getIterator(interp, args.get(0), line);
            final PyIterator selectors = getIterator(interp, args.get(1), line);
            return iteratorOf(new PyIterator() {
                Object pending = null;
                boolean hasPending = false;
                boolean done = false;
                public boolean hasNext(Interp i, int l) {
                    if (hasPending) return true;
                    if (done) return false;
                    while (data.hasNext(i, l) && selectors.hasNext(i, l)) {
                        i.step(l);
                        Object value = data.next(i, l);
                        if (truthy(i, selectors.next(i, l), l)) {
                            pending = value;
                            hasPending = true;
                            return true;
                        }
                    }
                    done = true;
                    return false;
                }
                public Object next(Interp i, int l) {
                    hasNext(i, l);
                    Object value = pending;
                    pending = null;
                    hasPending = false;
                    return value;
                }
            });
        }
        if ("zip_longest".equals(name)) {
            noKwargs(name, kwargs, line, "fillvalue");
            final Object fill = kwargs.get("fillvalue");
            final List<PyIterator> iterators = new ArrayList<PyIterator>();
            for (Object arg : args) iterators.add(getIterator(interp, arg, line));
            return iteratorOf(new PyIterator() {
                public boolean hasNext(Interp i, int l) {
                    for (PyIterator it : iterators) if (it.hasNext(i, l)) return true;
                    return false;
                }
                public Object next(Interp i, int l) {
                    List<Object> tuple = new ArrayList<Object>();
                    for (PyIterator it : iterators) {
                        tuple.add(it.hasNext(i, l) ? it.next(i, l) : fill);
                    }
                    return new PyTuple(tuple);
                }
            });
        }
        if ("pairwise".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            final PyIterator inner = getIterator(interp, args.get(0), line);
            return iteratorOf(new PyIterator() {
                Object previous = null;
                boolean started = false;
                Object pending = null;
                boolean hasPending = false;
                boolean done = false;
                public boolean hasNext(Interp i, int l) {
                    if (hasPending) return true;
                    if (done) return false;
                    if (!started) {
                        if (!inner.hasNext(i, l)) { done = true; return false; }
                        previous = inner.next(i, l);
                        started = true;
                    }
                    if (!inner.hasNext(i, l)) { done = true; return false; }
                    Object current = inner.next(i, l);
                    List<Object> pair = new ArrayList<Object>();
                    pair.add(previous);
                    pair.add(current);
                    previous = current;
                    pending = new PyTuple(pair);
                    hasPending = true;
                    return true;
                }
                public Object next(Interp i, int l) {
                    hasNext(i, l);
                    Object value = pending;
                    pending = null;
                    hasPending = false;
                    return value;
                }
            });
        }
        if ("batched".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            final PyIterator inner = getIterator(interp, args.get(0), line);
            final long size = strictLong(args.get(1), line, "n");
            if (size < 1) throw new MiniError(line, "ValueError", "n يجب أن يكون موجبًا");
            checkCollectionSize((int) Math.min(size, Integer.MAX_VALUE), line);
            return iteratorOf(new PyIterator() {
                public boolean hasNext(Interp i, int l) { return inner.hasNext(i, l); }
                public Object next(Interp i, int l) {
                    List<Object> batch = new ArrayList<Object>();
                    while (batch.size() < size && inner.hasNext(i, l)) {
                        batch.add(inner.next(i, l));
                    }
                    return new PyTuple(batch);
                }
            });
        }
        if ("tee".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line);
            long n = args.size() == 2 ? strictLong(args.get(1), line, "n") : 2;
            if (n < 0 || n > 100) {
                throw new MiniError(line, "ValueError", "n خارج النطاق");
            }
            List<Object> items = materialize(interp, args.get(0), line);
            PyList out = new PyList();
            for (long i = 0; i < n; i++) {
                out.items.add(new IteratorValue(
                        getIterator(interp, new PyList(items), line)));
            }
            return new PyTuple(out.items);
        }
        throw new MiniError(line, "AttributeError",
                "itertools ليس فيها «" + name + "»");
    }

    // ------------------------------------------------ heapq / bisect / operator
    private static List<Object> heapList(Object v, int line, String name) {
        if (v instanceof PyDeque) {
            throw new MiniError(line, "TypeError", name + " تعمل على قائمة");
        }
        if (!(v instanceof PyList)) {
            throw new MiniError(line, "TypeError", name + " تعمل على قائمة");
        }
        return ((PyList) v).items;
    }

    private static void heapSiftUp(Interp interp, List<Object> heap, int pos, int line) {
        Object item = heap.get(pos);
        while (pos > 0) {
            int parent = (pos - 1) / 2;
            interp.step(line);
            if (compareValues(interp, item, heap.get(parent), line) >= 0) break;
            heap.set(pos, heap.get(parent));
            pos = parent;
        }
        heap.set(pos, item);
    }

    private static void heapSiftDown(Interp interp, List<Object> heap, int pos, int line) {
        int size = heap.size();
        Object item = heap.get(pos);
        int child = pos * 2 + 1;
        while (child < size) {
            int right = child + 1;
            if (right < size
                    && compareValues(interp, heap.get(right), heap.get(child), line) < 0) {
                child = right;
            }
            heap.set(pos, heap.get(child));
            pos = child;
            child = pos * 2 + 1;
            interp.step(line);
        }
        heap.set(pos, item);
        heapSiftUp(interp, heap, pos, line);
    }

    private static Object heapqFunction(Interp interp, String name, List<Object> args,
                                        Map<String, Object> kwargs, int line) {
        if ("heappush".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            List<Object> heap = heapList(args.get(0), line, name);
            checkCollectionSize(heap.size() + 1, line);
            heap.add(args.get(1));
            heapSiftUp(interp, heap, heap.size() - 1, line);
            return null;
        }
        if ("heappop".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            List<Object> heap = heapList(args.get(0), line, name);
            if (heap.isEmpty()) {
                throw new MiniError(line, "IndexError", "heappop من كومة فارغة");
            }
            Object last = heap.remove(heap.size() - 1);
            if (heap.isEmpty()) return last;
            Object top = heap.get(0);
            heap.set(0, last);
            heapSiftDown(interp, heap, 0, line);
            return top;
        }
        if ("heapify".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            List<Object> heap = heapList(args.get(0), line, name);
            for (int i = heap.size() / 2 - 1; i >= 0; i--) {
                heapSiftDown(interp, heap, i, line);
            }
            return null;
        }
        if ("heappushpop".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            List<Object> heap = heapList(args.get(0), line, name);
            if (!heap.isEmpty()
                    && compareValues(interp, heap.get(0), args.get(1), line) < 0) {
                Object top = heap.get(0);
                heap.set(0, args.get(1));
                heapSiftDown(interp, heap, 0, line);
                return top;
            }
            return args.get(1);
        }
        if ("heapreplace".equals(name)) {
            needArgs(name, args, 2, line);
            noKwargs(name, kwargs, line);
            List<Object> heap = heapList(args.get(0), line, name);
            if (heap.isEmpty()) {
                throw new MiniError(line, "IndexError", "heapreplace على كومة فارغة");
            }
            Object top = heap.get(0);
            heap.set(0, args.get(1));
            heapSiftDown(interp, heap, 0, line);
            return top;
        }
        if ("nlargest".equals(name) || "nsmallest".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            noKwargs(name, kwargs, line, "key");
            long n = strictLong(args.get(0), line, "n");
            if (n <= 0) return new PyList();
            List<Object> items = materialize(interp, args.get(1), line);
            Object keyFn = args.size() == 3 ? args.get(2) : kwargs.get("key");
            sortItems(interp, items, keyFn, "nlargest".equals(name), line);
            PyList out = new PyList();
            for (int i = 0; i < Math.min(n, items.size()); i++) {
                out.items.add(items.get(i));
            }
            return out;
        }
        if ("merge".equals(name)) {
            noKwargs(name, kwargs, line, "key", "reverse");
            List<Object> merged = new ArrayList<Object>();
            for (Object arg : args) {
                merged.addAll(materialize(interp, arg, line));
                checkCollectionSize(merged.size(), line);
            }
            Object keyFn = kwargs.get("key");
            boolean reverse = kwargs.containsKey("reverse")
                    && truthy(interp, kwargs.get("reverse"), line);
            sortItems(interp, merged, keyFn, reverse, line);
            return new IteratorValue(getIterator(interp, new PyList(merged), line));
        }
        throw new MiniError(line, "AttributeError", "heapq ليس فيها «" + name + "»");
    }

    private static int bisectIndex(Interp interp, List<Object> items, Object value,
                                   int lo, int hi, boolean right, Object keyFn,
                                   int line) {
        while (lo < hi) {
            interp.step(line);
            int mid = (lo + hi) / 2;
            Object item = items.get(mid);
            Object key = keyFn == null ? item
                    : callValue(interp, keyFn, singleArg(item), noKwargs(), line);
            int c = compareValues(interp, key, value, line);
            if (right ? c <= 0 : c < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    private static Object bisectFunction(Interp interp, String name, List<Object> args,
                                         Map<String, Object> kwargs, int line) {
        boolean insort = name.startsWith("insort");
        boolean right = name.endsWith("right") || "bisect".equals(name)
                || "insort".equals(name);
        needArgsRange(name, args, 2, 4, line);
        noKwargs(name, kwargs, line, "lo", "hi", "key");
        List<Object> items;
        if (args.get(0) instanceof PyList && !(args.get(0) instanceof PyDeque)) {
            items = ((PyList) args.get(0)).items;
        } else if (insort) {
            throw new MiniError(line, "TypeError", name + " تعمل على قائمة");
        } else {
            items = materialize(interp, args.get(0), line);
        }
        int lo = args.size() > 2 ? (int) strictLong(args.get(2), line, "lo")
                : kwargs.containsKey("lo")
                        ? (int) strictLong(kwargs.get("lo"), line, "lo") : 0;
        int hi = args.size() > 3 ? (int) strictLong(args.get(3), line, "hi")
                : kwargs.containsKey("hi") && kwargs.get("hi") != null
                        ? (int) strictLong(kwargs.get("hi"), line, "hi") : items.size();
        if (lo < 0) throw new MiniError(line, "ValueError", "lo سالب");
        lo = Math.min(lo, items.size());
        hi = Math.max(lo, Math.min(hi, items.size()));
        int idx = bisectIndex(interp, items, args.get(1), lo, hi, right,
                kwargs.get("key"), line);
        if (insort) {
            checkCollectionSize(items.size() + 1, line);
            items.add(idx, args.get(1));
            return null;
        }
        return (long) idx;
    }

    private static Object operatorFunction(Interp interp, String name,
                                           List<Object> args,
                                           Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("itemgetter".equals(name)) {
            if (args.isEmpty()) {
                throw new MiniError(line, "TypeError", "itemgetter تحتاج مفتاحًا");
            }
            return new PyGetter("item", new ArrayList<Object>(args), null, null);
        }
        if ("attrgetter".equals(name)) {
            if (args.isEmpty()) {
                throw new MiniError(line, "TypeError", "attrgetter تحتاج اسمًا");
            }
            for (Object arg : args) stringArg(arg, line, "اسم الخاصية");
            return new PyGetter("attr", new ArrayList<Object>(args), null, null);
        }
        if ("methodcaller".equals(name)) {
            if (args.isEmpty()) {
                throw new MiniError(line, "TypeError", "methodcaller تحتاج اسم طريقة");
            }
            stringArg(args.get(0), line, "اسم الطريقة");
            return new PyGetter("method",
                    new ArrayList<Object>(args.subList(0, 1)),
                    new ArrayList<Object>(args.subList(1, args.size())),
                    new LinkedHashMap<String, Object>(kwargs));
        }
        if (nameIn(name, "neg", "pos", "abs", "not_", "truth", "invert", "index")) {
            needArgs(name, args, 1, line);
            Object v = args.get(0);
            if ("not_".equals(name)) return !truthy(interp, v, line);
            if ("truth".equals(name)) return truthy(interp, v, line);
            if ("index".equals(name)) return strictLong(v, line, "index");
            if ("abs".equals(name)) {
                return callBuiltin(interp, new BuiltinFn("abs", "abs", null),
                        args, noKwargs(), line);
            }
            if ("invert".equals(name)) {
                if (!isNumber(v) || v instanceof Double) {
                    throw new MiniError(line, "TypeError", "invert تعمل على عدد صحيح");
                }
                return ~toLong(v, line, "العدد");
            }
            Object unary = nativeUnary("neg".equals(name) ? "-" : "+", v, line);
            if (unary != NOT_HANDLED) return unary;
            if (!isNumber(v)) {
                throw new MiniError(line, "TypeError", name + " تعمل على عدد");
            }
            if ("neg".equals(name)) {
                return v instanceof Double ? -(Double) v : -toLong(v, line, "العدد");
            }
            return v instanceof Boolean ? toLong(v, line, "العدد") : v;
        }
        if ("length_hint".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            try {
                return (long) lengthOf(interp, args.get(0), line);
            } catch (MiniError e) {
                if (args.size() == 2) return args.get(1);
                return 0L;
            }
        }
        needArgs(name, args, 2, line);
        Object a = args.get(0), b = args.get(1);
        if ("add".equals(name)) return arithmetic(interp, "+", a, b, line);
        if ("sub".equals(name)) return arithmetic(interp, "-", a, b, line);
        if ("mul".equals(name)) return arithmetic(interp, "*", a, b, line);
        if ("truediv".equals(name)) return arithmetic(interp, "/", a, b, line);
        if ("floordiv".equals(name)) return arithmetic(interp, "//", a, b, line);
        if ("mod".equals(name)) return arithmetic(interp, "%", a, b, line);
        if ("pow".equals(name)) return arithmetic(interp, "**", a, b, line);
        if ("and_".equals(name)) return arithmetic(interp, "&", a, b, line);
        if ("or_".equals(name)) return arithmetic(interp, "|", a, b, line);
        if ("xor".equals(name)) return arithmetic(interp, "^", a, b, line);
        if ("lshift".equals(name)) return arithmetic(interp, "<<", a, b, line);
        if ("rshift".equals(name)) return arithmetic(interp, ">>", a, b, line);
        if ("concat".equals(name)) return arithmetic(interp, "+", a, b, line);
        if ("matmul".equals(name)) {
            throw new MiniError(line, "TypeError",
                    "ضرب المصفوفات @ غير مدعوم في هذا المفسر الجزئي");
        }
        if ("lt".equals(name)) return applyBinary(interp, "<", a, b, line);
        if ("le".equals(name)) return applyBinary(interp, "<=", a, b, line);
        if ("eq".equals(name)) return valuesEqual(interp, a, b, line);
        if ("ne".equals(name)) return !valuesEqual(interp, a, b, line);
        if ("gt".equals(name)) return applyBinary(interp, ">", a, b, line);
        if ("ge".equals(name)) return applyBinary(interp, ">=", a, b, line);
        if ("is_".equals(name)) return applyBinary(interp, "is", a, b, line);
        if ("is_not".equals(name)) return applyBinary(interp, "is not", a, b, line);
        if ("contains".equals(name)) return containsValue(interp, a, b, line);
        if ("countOf".equals(name)) {
            long count = 0;
            for (Object item : materialize(interp, a, line)) {
                if (valuesEqual(interp, item, b, line)) count++;
            }
            return count;
        }
        if ("indexOf".equals(name)) {
            List<Object> items = materialize(interp, a, line);
            for (int i = 0; i < items.size(); i++) {
                if (valuesEqual(interp, items.get(i), b, line)) return (long) i;
            }
            throw new MiniError(line, "ValueError", "العنصر غير موجود");
        }
        throw new MiniError(line, "AttributeError",
                "operator ليس فيها «" + name + "»");
    }

    private static Object callGetter(Interp interp, PyGetter getter, Object target,
                                     int line) {
        if ("item".equals(getter.kind)) {
            if (getter.keys.size() == 1) {
                return getItem(interp, target, getter.keys.get(0), line);
            }
            PyList out = new PyList();
            for (Object key : getter.keys) out.items.add(getItem(interp, target, key, line));
            return new PyTuple(out.items);
        }
        if ("attr".equals(getter.kind)) {
            if (getter.keys.size() == 1) {
                return getAttrPath(interp, target, (String) getter.keys.get(0), line);
            }
            PyList out = new PyList();
            for (Object key : getter.keys) {
                out.items.add(getAttrPath(interp, target, (String) key, line));
            }
            return new PyTuple(out.items);
        }
        Object method = getAttr(interp, target, (String) getter.keys.get(0), line);
        return callValue(interp, method, getter.callArgs, getter.callKwargs, line);
    }

    private static Object getAttrPath(Interp interp, Object target, String path,
                                      int line) {
        Object current = target;
        for (String part : path.split("\\.")) {
            current = getAttr(interp, current, part, line);
        }
        return current;
    }

    // ------------------------------------------------ unicodedata
    private static int unicodeCodePoint(Object v, int line, String what) {
        String s = stringArg(v, line, what);
        if (s.codePointCount(0, s.length()) != 1) {
            throw new MiniError(line, "TypeError", what + " يجب أن يكون حرفًا واحدًا");
        }
        return s.codePointAt(0);
    }

    private static Object unicodedataFunction(Interp interp, String name,
                                              List<Object> args,
                                              Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("normalize".equals(name) || "is_normalized".equals(name)) {
            needArgs(name, args, 2, line);
            String form = stringArg(args.get(0), line, "form");
            String text = stringArg(args.get(1), line, "النص");
            Normalizer.Form normalizerForm;
            if ("NFC".equals(form)) normalizerForm = Normalizer.Form.NFC;
            else if ("NFD".equals(form)) normalizerForm = Normalizer.Form.NFD;
            else if ("NFKC".equals(form)) normalizerForm = Normalizer.Form.NFKC;
            else if ("NFKD".equals(form)) normalizerForm = Normalizer.Form.NFKD;
            else {
                throw new MiniError(line, "ValueError",
                        "صيغة normalize يجب أن تكون NFC أو NFD أو NFKC أو NFKD");
            }
            interp.step(line, 1 + text.length() / 100);
            if ("is_normalized".equals(name)) {
                return Normalizer.isNormalized(text, normalizerForm);
            }
            String result = Normalizer.normalize(text, normalizerForm);
            checkStringLength(result, line);
            return result;
        }
        if ("lookup".equals(name)) {
            needArgs(name, args, 1, line);
            String wanted = stringArg(args.get(0), line, "اسم الحرف")
                    .trim().toUpperCase(Locale.US);
            Integer cp = unicodeLookup(wanted);
            if (cp == null) {
                throw new MiniError(line, "KeyError",
                        "اسم يونيكود غير معروف في هذه المحاكاة الجزئية: " + wanted);
            }
            return new String(Character.toChars(cp));
        }
        needArgsRange(name, args, 1, 2, line);
        int cp = unicodeCodePoint(args.get(0), line, "وسيط unicodedata");
        if ("name".equals(name)) {
            String result = null;
            try {
                result = Character.getName(cp);
            } catch (LinkageError e) {
                result = null;
            }
            if (result == null) {
                if (args.size() == 2) return args.get(1);
                throw new MiniError(line, "ValueError",
                        "لا اسم يونيكود معروف لهذا الحرف");
            }
            return result;
        }
        if ("category".equals(name)) return unicodeCategory(cp);
        if ("bidirectional".equals(name)) return unicodeBidirectional(cp);
        if ("combining".equals(name)) {
            int type = Character.getType(cp);
            if (type == Character.NON_SPACING_MARK) return 230L;
            if (type == Character.ENCLOSING_MARK) return 0L;
            return 0L;
        }
        if ("east_asian_width".equals(name)) return eastAsianWidth(cp);
        if ("mirrored".equals(name)) return Character.isMirrored(cp) ? 1L : 0L;
        if ("decomposition".equals(name)) {
            String decomposed = Normalizer.normalize(
                    new String(Character.toChars(cp)), Normalizer.Form.NFD);
            if (decomposed.codePointCount(0, decomposed.length()) <= 1) return "";
            StringBuilder sb = new StringBuilder();
            for (int part : decomposed.codePoints().toArray()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(Integer.toHexString(part).toUpperCase(Locale.US));
            }
            return sb.toString();
        }
        if ("digit".equals(name) || "decimal".equals(name) || "numeric".equals(name)) {
            Object fallback = args.size() == 2 ? args.get(1) : null;
            boolean hasFallback = args.size() == 2;
            if ("decimal".equals(name)) {
                if (Character.getType(cp) != Character.DECIMAL_DIGIT_NUMBER) {
                    if (hasFallback) return fallback;
                    throw new MiniError(line, "ValueError", "الحرف ليس رقمًا عشريًا");
                }
                return (long) Character.digit(cp, 10);
            }
            if ("digit".equals(name)) {
                int digit = Character.digit(cp, 10);
                if (digit < 0) {
                    if (hasFallback) return fallback;
                    throw new MiniError(line, "ValueError", "الحرف ليس رقمًا");
                }
                return (long) digit;
            }
            int numeric = Character.getNumericValue(cp);
            if (numeric < 0) {
                if (hasFallback) return fallback;
                throw new MiniError(line, "ValueError", "الحرف ليس عددًا");
            }
            return (double) numeric;
        }
        throw new MiniError(line, "AttributeError",
                "unicodedata ليس فيها «" + name + "»");
    }

    private static String unicodeCategory(int cp) {
        switch (Character.getType(cp)) {
            case Character.UPPERCASE_LETTER: return "Lu";
            case Character.LOWERCASE_LETTER: return "Ll";
            case Character.TITLECASE_LETTER: return "Lt";
            case Character.MODIFIER_LETTER: return "Lm";
            case Character.OTHER_LETTER: return "Lo";
            case Character.NON_SPACING_MARK: return "Mn";
            case Character.ENCLOSING_MARK: return "Me";
            case Character.COMBINING_SPACING_MARK: return "Mc";
            case Character.DECIMAL_DIGIT_NUMBER: return "Nd";
            case Character.LETTER_NUMBER: return "Nl";
            case Character.OTHER_NUMBER: return "No";
            case Character.SPACE_SEPARATOR: return "Zs";
            case Character.LINE_SEPARATOR: return "Zl";
            case Character.PARAGRAPH_SEPARATOR: return "Zp";
            case Character.CONTROL: return "Cc";
            case Character.FORMAT: return "Cf";
            case Character.SURROGATE: return "Cs";
            case Character.PRIVATE_USE: return "Co";
            case Character.UNASSIGNED: return "Cn";
            case Character.CONNECTOR_PUNCTUATION: return "Pc";
            case Character.DASH_PUNCTUATION: return "Pd";
            case Character.START_PUNCTUATION: return "Ps";
            case Character.END_PUNCTUATION: return "Pe";
            case Character.INITIAL_QUOTE_PUNCTUATION: return "Pi";
            case Character.FINAL_QUOTE_PUNCTUATION: return "Pf";
            case Character.OTHER_PUNCTUATION: return "Po";
            case Character.MATH_SYMBOL: return "Sm";
            case Character.CURRENCY_SYMBOL: return "Sc";
            case Character.MODIFIER_SYMBOL: return "Sk";
            case Character.OTHER_SYMBOL: return "So";
            default: return "Cn";
        }
    }

    private static String unicodeBidirectional(int cp) {
        switch (Character.getDirectionality(cp)) {
            case Character.DIRECTIONALITY_LEFT_TO_RIGHT: return "L";
            case Character.DIRECTIONALITY_RIGHT_TO_LEFT: return "R";
            case Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC: return "AL";
            case Character.DIRECTIONALITY_EUROPEAN_NUMBER: return "EN";
            case Character.DIRECTIONALITY_EUROPEAN_NUMBER_SEPARATOR: return "ES";
            case Character.DIRECTIONALITY_EUROPEAN_NUMBER_TERMINATOR: return "ET";
            case Character.DIRECTIONALITY_ARABIC_NUMBER: return "AN";
            case Character.DIRECTIONALITY_COMMON_NUMBER_SEPARATOR: return "CS";
            case Character.DIRECTIONALITY_NONSPACING_MARK: return "NSM";
            case Character.DIRECTIONALITY_BOUNDARY_NEUTRAL: return "BN";
            case Character.DIRECTIONALITY_PARAGRAPH_SEPARATOR: return "B";
            case Character.DIRECTIONALITY_SEGMENT_SEPARATOR: return "S";
            case Character.DIRECTIONALITY_WHITESPACE: return "WS";
            case Character.DIRECTIONALITY_OTHER_NEUTRALS: return "ON";
            case Character.DIRECTIONALITY_LEFT_TO_RIGHT_EMBEDDING: return "LRE";
            case Character.DIRECTIONALITY_LEFT_TO_RIGHT_OVERRIDE: return "LRO";
            case Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING: return "RLE";
            case Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE: return "RLO";
            case Character.DIRECTIONALITY_POP_DIRECTIONAL_FORMAT: return "PDF";
            default: return "";
        }
    }

    private static String eastAsianWidth(int cp) {
        if (cp >= 0x1100 && (cp <= 0x115F || cp == 0x2329 || cp == 0x232A
                || (cp >= 0x2E80 && cp <= 0x303E) || (cp >= 0x3040 && cp <= 0xA4CF)
                || (cp >= 0xAC00 && cp <= 0xD7A3) || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0xFE30 && cp <= 0xFE6F) || (cp >= 0xFF00 && cp <= 0xFF60)
                || (cp >= 0xFFE0 && cp <= 0xFFE6)
                || (cp >= 0x20000 && cp <= 0x2FFFD)
                || (cp >= 0x30000 && cp <= 0x3FFFD))) return "W";
        if (cp >= 0xFF61 && cp <= 0xFFDC) return "H";
        if (cp < 128) return "Na";
        return "N";
    }

    private static Integer unicodeLookup(String name) {
        Map<String, Integer> known = new HashMap<String, Integer>();
        known.put("SPACE", 0x20);
        known.put("EXCLAMATION MARK", 0x21);
        known.put("QUOTATION MARK", 0x22);
        known.put("NUMBER SIGN", 0x23);
        known.put("DOLLAR SIGN", 0x24);
        known.put("PERCENT SIGN", 0x25);
        known.put("AMPERSAND", 0x26);
        known.put("APOSTROPHE", 0x27);
        known.put("LEFT PARENTHESIS", 0x28);
        known.put("RIGHT PARENTHESIS", 0x29);
        known.put("ASTERISK", 0x2A);
        known.put("PLUS SIGN", 0x2B);
        known.put("COMMA", 0x2C);
        known.put("HYPHEN-MINUS", 0x2D);
        known.put("FULL STOP", 0x2E);
        known.put("SOLIDUS", 0x2F);
        known.put("COLON", 0x3A);
        known.put("SEMICOLON", 0x3B);
        known.put("LESS-THAN SIGN", 0x3C);
        known.put("EQUALS SIGN", 0x3D);
        known.put("GREATER-THAN SIGN", 0x3E);
        known.put("QUESTION MARK", 0x3F);
        known.put("COMMERCIAL AT", 0x40);
        known.put("LEFT SQUARE BRACKET", 0x5B);
        known.put("REVERSE SOLIDUS", 0x5C);
        known.put("RIGHT SQUARE BRACKET", 0x5D);
        known.put("LOW LINE", 0x5F);
        known.put("LEFT CURLY BRACKET", 0x7B);
        known.put("VERTICAL LINE", 0x7C);
        known.put("RIGHT CURLY BRACKET", 0x7D);
        known.put("TILDE", 0x7E);
        known.put("ARABIC LETTER ALEF", 0x627);
        known.put("ARABIC LETTER BEH", 0x628);
        known.put("ARABIC LETTER TEH", 0x62A);
        known.put("ARABIC LETTER THEH", 0x62B);
        known.put("ARABIC LETTER JEEM", 0x62C);
        known.put("ARABIC LETTER HAH", 0x62D);
        known.put("ARABIC LETTER KHAH", 0x62E);
        known.put("ARABIC LETTER DAL", 0x62F);
        known.put("ARABIC LETTER THAL", 0x630);
        known.put("ARABIC LETTER REH", 0x631);
        known.put("ARABIC LETTER ZAIN", 0x632);
        known.put("ARABIC LETTER SEEN", 0x633);
        known.put("ARABIC LETTER SHEEN", 0x634);
        known.put("ARABIC LETTER SAD", 0x635);
        known.put("ARABIC LETTER DAD", 0x636);
        known.put("ARABIC LETTER TAH", 0x637);
        known.put("ARABIC LETTER ZAH", 0x638);
        known.put("ARABIC LETTER AIN", 0x639);
        known.put("ARABIC LETTER GHAIN", 0x63A);
        known.put("ARABIC LETTER FEH", 0x641);
        known.put("ARABIC LETTER QAF", 0x642);
        known.put("ARABIC LETTER KAF", 0x643);
        known.put("ARABIC LETTER LAM", 0x644);
        known.put("ARABIC LETTER MEEM", 0x645);
        known.put("ARABIC LETTER NOON", 0x646);
        known.put("ARABIC LETTER HEH", 0x647);
        known.put("ARABIC LETTER WAW", 0x648);
        known.put("ARABIC LETTER YEH", 0x64A);
        known.put("HEART SUIT", 0x2665);
        known.put("BLACK STAR", 0x2605);
        known.put("WHITE STAR", 0x2606);
        known.put("CHECK MARK", 0x2713);
        known.put("COPYRIGHT SIGN", 0xA9);
        known.put("REGISTERED SIGN", 0xAE);
        known.put("DEGREE SIGN", 0xB0);
        known.put("EURO SIGN", 0x20AC);
        if (known.containsKey(name)) return known.get(name);
        String[] latin = {"A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K",
                "L", "M", "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X",
                "Y", "Z"};
        for (int i = 0; i < latin.length; i++) {
            if (name.equals("LATIN CAPITAL LETTER " + latin[i])) return 'A' + i;
            if (name.equals("LATIN SMALL LETTER " + latin[i])) return 'a' + i;
        }
        String[] digits = {"ZERO", "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX",
                "SEVEN", "EIGHT", "NINE"};
        for (int i = 0; i < digits.length; i++) {
            if (name.equals("DIGIT " + digits[i])) return '0' + i;
        }
        return null;
    }

    // ------------------------------------------------ calendar / pprint / html
    private static Object calendarFunction(Interp interp, String name,
                                           List<Object> args,
                                           Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("isleap".equals(name)) {
            needArgs(name, args, 1, line);
            long year = strictLong(args.get(0), line, "السنة");
            return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
        }
        if ("leapdays".equals(name)) {
            needArgs(name, args, 2, line);
            long y1 = strictLong(args.get(0), line, "السنة");
            long y2 = strictLong(args.get(1), line, "السنة");
            long count = 0;
            for (long y = Math.min(y1, y2); y < Math.max(y1, y2); y++) {
                interp.step(line);
                if (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)) count++;
                if (count > MAX_COLLECTION_SIZE) {
                    throw limitError(line, "تجاوز حد نطاق calendar المسموح");
                }
            }
            return y2 >= y1 ? count : -count;
        }
        if ("weekday".equals(name)) {
            needArgs(name, args, 3, line);
            try {
                LocalDate d = LocalDate.of(
                        (int) strictLong(args.get(0), line, "السنة"),
                        (int) strictLong(args.get(1), line, "الشهر"),
                        (int) strictLong(args.get(2), line, "اليوم"));
                return (long) (d.getDayOfWeek().getValue() - 1);
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "تاريخ غير صالح");
            }
        }
        if ("monthrange".equals(name)) {
            needArgs(name, args, 2, line);
            try {
                LocalDate first = LocalDate.of(
                        (int) strictLong(args.get(0), line, "السنة"),
                        (int) strictLong(args.get(1), line, "الشهر"), 1);
                List<Object> pair = new ArrayList<Object>();
                pair.add((long) (first.getDayOfWeek().getValue() - 1));
                pair.add((long) first.lengthOfMonth());
                return new PyTuple(pair);
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "تاريخ غير صالح");
            }
        }
        if ("monthcalendar".equals(name)) {
            needArgs(name, args, 2, line);
            int year = (int) strictLong(args.get(0), line, "السنة");
            int month = (int) strictLong(args.get(1), line, "الشهر");
            LocalDate first;
            try {
                first = LocalDate.of(year, month, 1);
            } catch (DateTimeException e) {
                throw new MiniError(line, "ValueError", "تاريخ غير صالح");
            }
            int firstWeekday = interp.calendarFirstWeekday;
            int offset = (first.getDayOfWeek().getValue() - 1 - firstWeekday + 7) % 7;
            PyList weeks = new PyList();
            int day = 1 - offset;
            while (day <= first.lengthOfMonth()) {
                PyList week = new PyList();
                for (int i = 0; i < 7; i++) {
                    week.items.add(day >= 1 && day <= first.lengthOfMonth()
                            ? (long) day : 0L);
                    day++;
                }
                weeks.items.add(week);
            }
            return weeks;
        }
        if ("month".equals(name) || "prmonth".equals(name)) {
            needArgsRange(name, args, 2, 4, line);
            int year = (int) strictLong(args.get(0), line, "السنة");
            int month = (int) strictLong(args.get(1), line, "الشهر");
            if (month < 1 || month > 12) {
                throw new MiniError(line, "ValueError", "الشهر خارج 1..12");
            }
            String text = calendarMonthText(interp, year, month, line);
            if ("prmonth".equals(name)) {
                interp.write(text, line);
                return null;
            }
            return text;
        }
        if ("calendar".equals(name) || "prcal".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            int year = (int) strictLong(args.get(0), line, "السنة");
            StringBuilder sb = new StringBuilder();
            sb.append(year).append("\n\n");
            for (int month = 1; month <= 12; month++) {
                sb.append(calendarMonthText(interp, year, month, line)).append('\n');
                if (sb.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول نص calendar المسموح");
                }
            }
            if ("prcal".equals(name)) {
                interp.write(sb.toString(), line);
                return null;
            }
            return sb.toString();
        }
        if ("firstweekday".equals(name)) {
            needArgs(name, args, 0, line);
            return (long) interp.calendarFirstWeekday;
        }
        if ("setfirstweekday".equals(name)) {
            needArgs(name, args, 1, line);
            long day = strictLong(args.get(0), line, "يوم الأسبوع");
            if (day < 0 || day > 6) {
                throw new MiniError(line, "ValueError", "يوم الأسبوع خارج 0..6");
            }
            interp.calendarFirstWeekday = (int) day;
            return null;
        }
        if ("timegm".equals(name)) {
            needArgs(name, args, 1, line);
            List<Object> parts = materialize(interp, args.get(0), line);
            if (parts.size() < 6) {
                throw new MiniError(line, "TypeError", "timegm تحتاج tuple وقت");
            }
            LocalDateTime dt = LocalDateTime.of(
                    (int) strictLong(parts.get(0), line, "السنة"),
                    (int) strictLong(parts.get(1), line, "الشهر"),
                    (int) strictLong(parts.get(2), line, "اليوم"),
                    (int) strictLong(parts.get(3), line, "الساعة"),
                    (int) strictLong(parts.get(4), line, "الدقيقة"),
                    (int) strictLong(parts.get(5), line, "الثانية"));
            return dt.toEpochSecond(ZoneOffset.UTC);
        }
        throw new MiniError(line, "AttributeError",
                "calendar ليس فيها «" + name + "»");
    }

    private static String calendarMonthText(Interp interp, int year, int month,
                                            int line) {
        StringBuilder sb = new StringBuilder();
        sb.append(MONTH_NAMES[month - 1]).append(' ').append(year).append('\n');
        int firstWeekday = interp.calendarFirstWeekday;
        for (int i = 0; i < 7; i++) {
            if (i > 0) sb.append(' ');
            sb.append(WEEKDAY_SHORT[(firstWeekday + i) % 7]);
        }
        sb.append('\n');
        Object weeksObj = calendarFunction(interp, "monthcalendar",
                Arrays.asList((Object) (long) year, (Object) (long) month),
                noKwargs(), line);
        for (Object weekObj : ((PyList) weeksObj).items) {
            PyList week = (PyList) weekObj;
            for (int i = 0; i < week.items.size(); i++) {
                if (i > 0) sb.append(' ');
                long day = (Long) week.items.get(i);
                if (day == 0) sb.append("   ");
                else {
                    if (day < 10) sb.append(' ');
                    sb.append(day).append(' ');
                }
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static Object pprintFunction(Interp interp, String name,
                                         List<Object> args,
                                         Map<String, Object> kwargs, int line) {
        if ("isreadable".equals(name) || "isrecursive".equals(name)
                || "saferepr".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            if ("saferepr".equals(name)) return repr(interp, args.get(0), line);
            if ("isreadable".equals(name)) {
                Object v = args.get(0);
                return v == null || v instanceof Boolean || v instanceof Long
                        || v instanceof Double || v instanceof String
                        || v instanceof PyList || v instanceof PyTuple
                        || v instanceof PyDict || v instanceof PySet;
            }
            return containsCycle(args.get(0),
                    Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()),
                    0);
        }
        needArgs(name, args, 1, line);
        noKwargs(name, kwargs, line, "width", "indent", "depth", "compact",
                "sort_dicts", "stream");
        long width = kwargs.containsKey("width")
                ? strictLong(kwargs.get("width"), line, "width") : 80;
        long indent = kwargs.containsKey("indent")
                ? strictLong(kwargs.get("indent"), line, "indent") : 1;
        boolean sortDicts = !kwargs.containsKey("sort_dicts")
                || truthy(interp, kwargs.get("sort_dicts"), line);
        if (width < 10 || width > MAX_STRING_CHARS || indent < 0 || indent > 16) {
            throw new MiniError(line, "ValueError", "width أو indent خارج النطاق");
        }
        String text = pformatValue(interp, args.get(0), (int) width, (int) indent,
                sortDicts, 0, line);
        checkStringLength(text, line);
        if ("pformat".equals(name)) return text;
        if (kwargs.containsKey("stream") && kwargs.get("stream") != null) {
            Object writeFn = getAttr(interp, kwargs.get("stream"), "write", line);
            callValue(interp, writeFn, singleArg(text + "\n"), noKwargs(), line);
        } else {
            interp.write(text + "\n", line);
        }
        return null;
    }

    private static boolean containsCycle(Object v, Set<Object> seen, int depth) {
        if (depth > 64) return true;
        if (v instanceof PyList || v instanceof PyTuple || v instanceof PyDict
                || v instanceof PySet) {
            if (!seen.add(v)) return true;
            try {
                List<Object> items;
                if (v instanceof PyList) items = ((PyList) v).items;
                else if (v instanceof PyTuple) items = ((PyTuple) v).items;
                else if (v instanceof PySet) items = ((PySet) v).elems;
                else {
                    items = new ArrayList<Object>();
                    PyDict d = (PyDict) v;
                    items.addAll(d.keys);
                    items.addAll(d.values);
                }
                for (Object item : items) {
                    if (containsCycle(item, seen, depth + 1)) return true;
                }
                return false;
            } finally { seen.remove(v); }
        }
        return false;
    }

    private static String pformatValue(Interp interp, Object v, int width, int indent,
                                       boolean sortDicts, int depth, int line) {
        String flat = repr(interp, v, line);
        if (flat.length() <= width || depth > 16) return flat;
        String pad = repeatChar(' ', indent * (depth + 1));
        String closePad = repeatChar(' ', indent * depth);
        if (v instanceof PyDict) {
            PyDict dict = (PyDict) v;
            List<Integer> order = new ArrayList<Integer>();
            for (int i = 0; i < dict.size(); i++) order.add(i);
            if (sortDicts) {
                Collections.sort(order, new Comparator<Integer>() {
                    public int compare(Integer a, Integer b) {
                        return reprSafe(dict.keys.get(a), 0,
                                Collections.newSetFromMap(
                                        new IdentityHashMap<Object, Boolean>()))
                                .compareTo(reprSafe(dict.keys.get(b), 0,
                                        Collections.newSetFromMap(
                                                new IdentityHashMap<Object, Boolean>())));
                    }
                });
            }
            StringBuilder sb = new StringBuilder("{\n");
            for (int oi = 0; oi < order.size(); oi++) {
                int i = order.get(oi);
                sb.append(pad).append(repr(interp, dict.keys.get(i), line)).append(": ")
                        .append(pformatValue(interp, dict.values.get(i), width, indent,
                                sortDicts, depth + 1, line));
                if (oi < order.size() - 1) sb.append(',');
                sb.append('\n');
                if (sb.length() > MAX_STRING_CHARS) {
                    throw limitError(line, "تجاوز حد طول نص pprint المسموح");
                }
            }
            sb.append(closePad).append('}');
            return sb.toString();
        }
        List<Object> items = null;
        String open = null, close = null;
        if (v instanceof PyList) { items = ((PyList) v).items; open = "["; close = "]"; }
        else if (v instanceof PyTuple) { items = ((PyTuple) v).items; open = "("; close = ")"; }
        else if (v instanceof PySet) { items = ((PySet) v).elems; open = "{"; close = "}"; }
        if (items == null) return flat;
        StringBuilder sb = new StringBuilder(open).append('\n');
        for (int i = 0; i < items.size(); i++) {
            sb.append(pad).append(pformatValue(interp, items.get(i), width, indent,
                    sortDicts, depth + 1, line));
            if (i < items.size() - 1) sb.append(',');
            sb.append('\n');
            if (sb.length() > MAX_STRING_CHARS) {
                throw limitError(line, "تجاوز حد طول نص pprint المسموح");
            }
        }
        sb.append(closePad).append(close);
        return sb.toString();
    }

    private static Object htmlFunction(Interp interp, String name, List<Object> args,
                                       Map<String, Object> kwargs, int line) {
        if ("escape".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "quote");
            String text = format(interp, args.get(0), line);
            boolean quote = args.size() == 2 ? truthy(interp, args.get(1), line)
                    : !kwargs.containsKey("quote")
                            || truthy(interp, kwargs.get("quote"), line);
            String result = text.replace("&", "&amp;").replace("<", "&lt;")
                    .replace(">", "&gt;");
            if (quote) {
                result = result.replace("\"", "&quot;").replace("'", "&#x27;");
            }
            checkStringLength(result, line);
            return result;
        }
        if ("unescape".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            String text = stringArg(args.get(0), line, "النص");
            StringBuilder sb = new StringBuilder();
            int i = 0;
            while (i < text.length()) {
                if (text.charAt(i) == '&') {
                    int semi = text.indexOf(';', i + 1);
                    if (semi > i + 1 && semi - i <= 12) {
                        String entity = text.substring(i + 1, semi);
                        String decoded = htmlEntity(entity);
                        if (decoded != null) {
                            sb.append(decoded);
                            i = semi + 1;
                            continue;
                        }
                    }
                }
                sb.append(text.charAt(i));
                i++;
            }
            checkStringLength(sb.toString(), line);
            return sb.toString();
        }
        throw new MiniError(line, "AttributeError", "html ليس فيها «" + name + "»");
    }

    private static String htmlEntity(String entity) {
        if (entity.startsWith("#x") || entity.startsWith("#X")) {
            try {
                int cp = Integer.parseInt(entity.substring(2), 16);
                return new String(Character.toChars(cp));
            } catch (RuntimeException e) { return null; }
        }
        if (entity.startsWith("#")) {
            try {
                int cp = Integer.parseInt(entity.substring(1));
                return new String(Character.toChars(cp));
            } catch (RuntimeException e) { return null; }
        }
        Map<String, String> entities = new HashMap<String, String>();
        entities.put("amp", "&");
        entities.put("lt", "<");
        entities.put("gt", ">");
        entities.put("quot", "\"");
        entities.put("apos", "'");
        entities.put("nbsp", "\u00a0");
        entities.put("copy", "©");
        entities.put("reg", "®");
        entities.put("trade", "™");
        entities.put("hellip", "…");
        entities.put("mdash", "—");
        entities.put("ndash", "–");
        entities.put("laquo", "«");
        entities.put("raquo", "»");
        entities.put("times", "×");
        entities.put("divide", "÷");
        entities.put("plusmn", "±");
        entities.put("deg", "°");
        entities.put("micro", "µ");
        entities.put("para", "¶");
        entities.put("middot", "·");
        entities.put("euro", "€");
        entities.put("pound", "£");
        entities.put("yen", "¥");
        entities.put("cent", "¢");
        entities.put("sect", "§");
        entities.put("uml", "¨");
        entities.put("ordf", "ª");
        entities.put("ordm", "º");
        entities.put("iexcl", "¡");
        entities.put("iquest", "¿");
        entities.put("szlig", "ß");
        entities.put("agrave", "à");
        entities.put("eacute", "é");
        entities.put("ccedil", "ç");
        entities.put("ntilde", "ñ");
        entities.put("ouml", "ö");
        entities.put("uuml", "ü");
        entities.put("alpha", "α");
        entities.put("beta", "β");
        entities.put("gamma", "γ");
        entities.put("pi", "π");
        entities.put("omega", "ω");
        entities.put("infin", "∞");
        entities.put("ne", "≠");
        entities.put("le", "≤");
        entities.put("ge", "≥");
        entities.put("larr", "←");
        entities.put("rarr", "→");
        entities.put("uarr", "↑");
        entities.put("darr", "↓");
        entities.put("harr", "↔");
        entities.put("spades", "♠");
        entities.put("clubs", "♣");
        entities.put("hearts", "♥");
        entities.put("diams", "♦");
        return entities.get(entity);
    }

    // ------------------------------------------------ base64 / hashlib / functools
    private static Object base64Function(Interp interp, String name,
                                         List<Object> args,
                                         Map<String, Object> kwargs, int line) {
        needArgsRange(name, args, 1, 2, line);
        noKwargs(name, kwargs, line, "altchars", "validate", "casefold", "map01");
        Object input = args.get(0);
        byte[] data;
        if (input instanceof String) {
            data = stringToBytes((String) input, "ascii", line);
        } else {
            data = toBytesValue(interp, input, line).data;
        }
        interp.step(line, 1 + data.length / 100);
        try {
            if ("b64encode".equals(name) || "standard_b64encode".equals(name)) {
                return new PyBytes(Base64.getEncoder().encode(data));
            }
            if ("urlsafe_b64encode".equals(name)) {
                return new PyBytes(Base64.getUrlEncoder().encode(data));
            }
            if ("encodebytes".equals(name)) {
                String encoded = Base64.getMimeEncoder(76, new byte[]{'\n'})
                        .encodeToString(data);
                if (!encoded.endsWith("\n")) encoded += "\n";
                return new PyBytes(encoded.getBytes(StandardCharsets.US_ASCII));
            }
            if ("b64decode".equals(name) || "standard_b64decode".equals(name)
                    || "decodebytes".equals(name)) {
                String text = new String(data, StandardCharsets.US_ASCII)
                        .replaceAll("\\s", "");
                byte[] decoded = Base64.getDecoder().decode(text);
                checkCollectionSize(decoded.length, line);
                return new PyBytes(decoded);
            }
            if ("urlsafe_b64decode".equals(name)) {
                String text = new String(data, StandardCharsets.US_ASCII)
                        .replaceAll("\\s", "");
                while (text.length() % 4 != 0) text += "=";
                byte[] decoded = Base64.getUrlDecoder().decode(text);
                checkCollectionSize(decoded.length, line);
                return new PyBytes(decoded);
            }
            if ("b16encode".equals(name)) {
                return new PyBytes(bytesToHex(data).toUpperCase(Locale.US)
                        .getBytes(StandardCharsets.US_ASCII));
            }
            if ("b16decode".equals(name)) {
                String hex = new String(data, StandardCharsets.US_ASCII);
                return callNativeClassMethod(interp, "bytes.fromhex",
                        singleArg(hex), noKwargs(), line);
            }
            if ("b32encode".equals(name)) {
                return new PyBytes(base32Encode(data)
                        .getBytes(StandardCharsets.US_ASCII));
            }
            if ("b32decode".equals(name)) {
                String text = new String(data, StandardCharsets.US_ASCII)
                        .toUpperCase(Locale.US);
                byte[] decoded = base32Decode(text, line);
                checkCollectionSize(decoded.length, line);
                return new PyBytes(decoded);
            }
        } catch (IllegalArgumentException e) {
            throw new MiniError(line, "ValueError",
                    "بيانات base64 غير صالحة: " + e.getMessage());
        }
        throw new MiniError(line, "AttributeError",
                "base64 ليس فيها «" + name + "»");
    }

    private static String base32Encode(byte[] data) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte raw : data) {
            buffer = (buffer << 8) | (raw & 0xFF);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                sb.append(alphabet.charAt((buffer >> bits) & 31));
            }
        }
        if (bits > 0) sb.append(alphabet.charAt((buffer << (5 - bits)) & 31));
        while (sb.length() % 8 != 0) sb.append('=');
        return sb.toString();
    }

    private static byte[] base32Decode(String text, int line) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        String clean = text.replace("=", "").replaceAll("\\s", "");
        List<Byte> out = new ArrayList<Byte>();
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < clean.length(); i++) {
            int value = alphabet.indexOf(clean.charAt(i));
            if (value < 0) {
                throw new MiniError(line, "ValueError", "بيانات base32 غير صالحة");
            }
            buffer = (buffer << 5) | value;
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                out.add((byte) ((buffer >> bits) & 0xFF));
            }
        }
        byte[] result = new byte[out.size()];
        for (int i = 0; i < out.size(); i++) result[i] = out.get(i);
        return result;
    }

    private static Object hashlibFunction(Interp interp, String name,
                                          List<Object> args,
                                          Map<String, Object> kwargs, int line) {
        if ("pbkdf2_hmac".equals(name)) {
            needArgsRange(name, args, 4, 5, line);
            noKwargs(name, kwargs, line, "dklen");
            String hashName = stringArg(args.get(0), line, "hash_name")
                    .toLowerCase(Locale.US);
            byte[] password = toBytesValue(interp, args.get(1), line).data;
            byte[] salt = toBytesValue(interp, args.get(2), line).data;
            long iterations = strictLong(args.get(3), line, "iterations");
            if (iterations < 1 || iterations > 200000) {
                throw limitError(line,
                        "تجاوز حد تكرار pbkdf2_hmac المسموح (200000)");
            }
            interp.step(line, (int) Math.min(10000, iterations / 10 + 1));
            String factoryName;
            int defaultLength;
            if ("sha1".equals(hashName)) {
                factoryName = "PBKDF2WithHmacSHA1";
                defaultLength = 20;
            } else if ("sha256".equals(hashName)) {
                factoryName = "PBKDF2WithHmacSHA256";
                defaultLength = 32;
            } else if ("sha512".equals(hashName)) {
                factoryName = "PBKDF2WithHmacSHA512";
                defaultLength = 64;
            } else {
                throw new MiniError(line, "ValueError",
                        "pbkdf2_hmac يدعم sha1 و sha256 و sha512 هنا");
            }
            long dklen = args.size() == 5 && args.get(4) != null
                    ? strictLong(args.get(4), line, "dklen")
                    : kwargs.containsKey("dklen") && kwargs.get("dklen") != null
                            ? strictLong(kwargs.get("dklen"), line, "dklen")
                            : defaultLength;
            if (dklen < 1 || dklen > 1024) {
                throw limitError(line, "تجاوز حد dklen المسموح");
            }
            try {
                char[] passwordChars = new char[password.length];
                for (int i = 0; i < password.length; i++) {
                    passwordChars[i] = (char) (password[i] & 0xFF);
                }
                javax.crypto.spec.PBEKeySpec spec = new javax.crypto.spec.PBEKeySpec(
                        passwordChars, salt, (int) iterations, (int) dklen * 8);
                byte[] key = javax.crypto.SecretKeyFactory.getInstance(factoryName)
                        .generateSecret(spec).getEncoded();
                return new PyBytes(key);
            } catch (Exception e) {
                throw new MiniError(line, "ValueError",
                        "تعذر تنفيذ pbkdf2_hmac على هذا الجهاز: " + e.getMessage());
            }
        }
        String algo = name;
        int dataIndex = 0;
        if ("new".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "data", "usedforsecurity");
            algo = stringArg(args.get(0), line, "اسم الخوارزمية")
                    .toLowerCase(Locale.US).replace("-", "_");
            dataIndex = 1;
        } else {
            needArgsRange(name, args, 0, 1, line);
            noKwargs(name, kwargs, line, "data", "usedforsecurity");
        }
        if (!nameIn(algo, "md5", "sha1", "sha224", "sha256", "sha384", "sha512",
                "sha3_224", "sha3_256", "sha3_384", "sha3_512")) {
            throw new MiniError(line, "ValueError",
                    "خوارزمية تجزئة غير مدعومة: " + algo);
        }
        PyHash hash = new PyHash(algo);
        Object data = args.size() > dataIndex ? args.get(dataIndex) : kwargs.get("data");
        if (data != null) {
            PyBytes bytes = toBytesValue(interp, data, line);
            hash.data.append(new String(bytes.data, StandardCharsets.ISO_8859_1));
        }
        return hash;
    }

    private static Object functoolsFunction(Interp interp, String name,
                                            List<Object> args,
                                            Map<String, Object> kwargs, int line) {
        if ("reduce".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            noKwargs(name, kwargs, line);
            Object func = args.get(0);
            PyIterator inner = getIterator(interp, args.get(1), line);
            Object total;
            if (args.size() == 3) {
                total = args.get(2);
            } else {
                if (!inner.hasNext(interp, line)) {
                    throw new MiniError(line, "TypeError",
                            "reduce على مجموعة فارغة دون قيمة ابتدائية");
                }
                total = inner.next(interp, line);
            }
            int count = 0;
            while (inner.hasNext(interp, line)) {
                interp.step(line);
                checkCollectionSize(++count, line);
                List<Object> pair = new ArrayList<Object>();
                pair.add(total);
                pair.add(inner.next(interp, line));
                total = callValue(interp, func, pair, noKwargs(), line);
            }
            return total;
        }
        if ("lru_cache".equals(name) || "cache".equals(name)) {
            noKwargs(name, kwargs, line, "maxsize", "typed");
            if ("cache".equals(name)) {
                needArgs(name, args, 1, line);
                return new PyLruCache(args.get(0), null);
            }
            if (args.size() == 1 && (args.get(0) instanceof PyFunction
                    || args.get(0) instanceof BuiltinFn
                    || args.get(0) instanceof BoundMethod)) {
                // Tolerate @lru_cache without parentheses in this simulation.
                return new PyLruCache(args.get(0), 128);
            }
            needArgsRange(name, args, 0, 1, line);
            Object maxsizeObj = args.isEmpty() ? kwargs.get("maxsize") : args.get(0);
            final Integer maxsize = maxsizeObj == null ? null
                    : (int) strictLong(maxsizeObj, line, "maxsize");
            if (maxsize != null && (maxsize < 0 || maxsize > MAX_COLLECTION_SIZE)) {
                throw limitError(line, "تجاوز حد maxsize في lru_cache");
            }
            // Return a decorator as a partial-like builtin via a getter holder:
            // represented as PyPartial over a marker function is confusing, so
            // use a dedicated anonymous callable through PyGetter kind lru.
            return new PyGetter("lru-decorator",
                    Arrays.asList((Object) maxsize), null, null);
        }
        if ("wraps".equals(name) || "update_wrapper".equals(name)) {
            if ("wraps".equals(name)) {
                needArgs(name, args, 1, line);
                noKwargs(name, kwargs, line);
                return new PyGetter("wraps-decorator",
                        new ArrayList<Object>(args), null, null);
            }
            needArgsRange(name, args, 2, 2, line);
            noKwargs(name, kwargs, line, "assigned", "updated");
            return args.get(0);
        }
        if ("total_ordering".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            return args.get(0);
        }
        if ("cmp_to_key".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            return new PyGetter("cmp-to-key", new ArrayList<Object>(args), null, null);
        }
        throw new MiniError(line, "AttributeError",
                "functools ليس فيها «" + name + "»");
    }

    // ------------------------------------------------ urllib.parse / contextlib
    private static String percentEncode(String text, String safe, boolean plusSpace) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        for (byte raw : data) {
            int b = raw & 0xFF;
            char c = (char) b;
            boolean unreserved = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-'
                    || c == '~';
            if (unreserved || safe.indexOf(c) >= 0) {
                sb.append(c);
            } else if (plusSpace && c == ' ') {
                sb.append('+');
            } else {
                sb.append('%');
                String hex = Integer.toHexString(b).toUpperCase(Locale.US);
                if (hex.length() < 2) sb.append('0');
                sb.append(hex);
            }
        }
        return sb.toString();
    }

    private static String percentDecode(String text, boolean plusSpace, int line) {
        List<Byte> bytes = new ArrayList<Byte>();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '%' && i + 2 < text.length()) {
                try {
                    bytes.add((byte) Integer.parseInt(text.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (NumberFormatException e) {
                    // Leave invalid escapes as-is, like unquote.
                }
            }
            if (plusSpace && c == '+') {
                bytes.add((byte) ' ');
            } else {
                for (byte b : String.valueOf(c).getBytes(StandardCharsets.UTF_8)) {
                    bytes.add(b);
                }
            }
            checkCollectionSize(bytes.size(), line);
        }
        byte[] data = new byte[bytes.size()];
        for (int i = 0; i < bytes.size(); i++) data[i] = bytes.get(i);
        return new String(data, StandardCharsets.UTF_8);
    }

    private static Object urllibParseFunction(Interp interp, String name,
                                              List<Object> args,
                                              Map<String, Object> kwargs, int line) {
        if ("quote".equals(name) || "quote_plus".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "safe", "encoding", "errors");
            Object value = args.get(0);
            String text = value instanceof PyBytes
                    ? bytesToString(((PyBytes) value).data, "latin-1", line)
                    : stringArg(value, line, "النص");
            String safe = args.size() == 2 ? stringArg(args.get(1), line, "safe")
                    : kwargs.containsKey("safe")
                            ? stringArg(kwargs.get("safe"), line, "safe")
                            : "quote".equals(name) ? "/" : "";
            String result = percentEncode(text, safe, "quote_plus".equals(name));
            checkStringLength(result, line);
            return result;
        }
        if ("unquote".equals(name) || "unquote_plus".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            noKwargs(name, kwargs, line, "encoding", "errors");
            String text = stringArg(args.get(0), line, "النص");
            String result = percentDecode(text, "unquote_plus".equals(name), line);
            checkStringLength(result, line);
            return result;
        }
        if ("urlencode".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "doseq", "safe", "encoding", "errors",
                    "quote_via");
            boolean doseq = args.size() == 2 ? truthy(interp, args.get(1), line)
                    : kwargs.containsKey("doseq")
                            && truthy(interp, kwargs.get("doseq"), line);
            List<Object[]> pairs = new ArrayList<Object[]>();
            if (args.get(0) instanceof PyDict) {
                PyDict dict = (PyDict) args.get(0);
                for (int i = 0; i < dict.size(); i++) {
                    pairs.add(new Object[]{dict.keys.get(i), dict.values.get(i)});
                }
            } else {
                for (Object pairObj : materialize(interp, args.get(0), line)) {
                    List<Object> pair = materialize(interp, pairObj, line);
                    if (pair.size() != 2) {
                        throw new MiniError(line, "ValueError",
                                "urlencode تحتاج أزواجًا");
                    }
                    pairs.add(new Object[]{pair.get(0), pair.get(1)});
                }
            }
            List<String> parts = new ArrayList<String>();
            for (Object[] pair : pairs) {
                String key = percentEncode(format(interp, pair[0], line), "", true);
                if (doseq && (pair[1] instanceof PyList || pair[1] instanceof PyTuple)) {
                    for (Object item : materialize(interp, pair[1], line)) {
                        parts.add(key + "=" + percentEncode(
                                format(interp, item, line), "", true));
                    }
                } else {
                    parts.add(key + "=" + percentEncode(
                            format(interp, pair[1], line), "", true));
                }
                checkCollectionSize(parts.size(), line);
            }
            String result = joinStrings(parts, "&");
            checkStringLength(result, line);
            return result;
        }
        if ("parse_qsl".equals(name) || "parse_qs".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "keep_blank_values", "strict_parsing",
                    "encoding", "errors", "max_num_fields", "separator");
            String query = stringArg(args.get(0), line, "نص الاستعلام");
            boolean keepBlank = args.size() == 2
                    ? truthy(interp, args.get(1), line)
                    : kwargs.containsKey("keep_blank_values")
                            && truthy(interp, kwargs.get("keep_blank_values"), line);
            PyList pairs = new PyList();
            if (!query.isEmpty()) {
                for (String part : query.split("&")) {
                    if (part.isEmpty()) continue;
                    int eq = part.indexOf('=');
                    String key = percentDecode(eq < 0 ? part : part.substring(0, eq),
                            true, line);
                    String value = percentDecode(eq < 0 ? "" : part.substring(eq + 1),
                            true, line);
                    if (!keepBlank && value.isEmpty()) continue;
                    List<Object> pair = new ArrayList<Object>();
                    pair.add(key);
                    pair.add(value);
                    pairs.items.add(new PyTuple(pair));
                    checkCollectionSize(pairs.items.size(), line);
                }
            }
            if ("parse_qsl".equals(name)) return pairs;
            PyDict dict = new PyDict();
            for (Object pairObj : pairs.items) {
                PyTuple pair = (PyTuple) pairObj;
                Object key = pair.items.get(0);
                PyList values = dict.has(key, line)
                        ? (PyList) dict.get(key, line) : new PyList();
                values.items.add(pair.items.get(1));
                dict.put(key, values, line);
            }
            return dict;
        }
        if ("urlparse".equals(name) || "urlsplit".equals(name)) {
            needArgsRange(name, args, 1, 3, line);
            noKwargs(name, kwargs, line, "scheme", "allow_fragments");
            String url = stringArg(args.get(0), line, "الرابط");
            String defaultScheme = args.size() > 1
                    ? stringArg(args.get(1), line, "scheme")
                    : kwargs.containsKey("scheme")
                            ? stringArg(kwargs.get("scheme"), line, "scheme") : "";
            return parseUrl(url, defaultScheme, "urlparse".equals(name));
        }
        if ("urlunsplit".equals(name) || "urlunparse".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            List<Object> parts = materialize(interp, args.get(0), line);
            if (parts.size() != ("urlunparse".equals(name) ? 6 : 5)) {
                throw new MiniError(line, "ValueError",
                        name + " تحتاج " + ("urlunparse".equals(name) ? 6 : 5)
                                + " أجزاء");
            }
            String scheme = format(interp, parts.get(0), line);
            String netloc = format(interp, parts.get(1), line);
            String path = format(interp, parts.get(2), line);
            String query;
            String fragment;
            if ("urlunparse".equals(name)) {
                String params = format(interp, parts.get(3), line);
                if (!params.isEmpty()) path += ";" + params;
                query = format(interp, parts.get(4), line);
                fragment = format(interp, parts.get(5), line);
            } else {
                query = format(interp, parts.get(3), line);
                fragment = format(interp, parts.get(4), line);
            }
            StringBuilder sb = new StringBuilder();
            if (!scheme.isEmpty()) sb.append(scheme).append(':');
            if (!netloc.isEmpty() || (!scheme.isEmpty() && path.startsWith("//"))) {
                sb.append("//").append(netloc);
            }
            sb.append(path);
            if (!query.isEmpty()) sb.append('?').append(query);
            if (!fragment.isEmpty()) sb.append('#').append(fragment);
            checkStringLength(sb.toString(), line);
            return sb.toString();
        }
        if ("urljoin".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            noKwargs(name, kwargs, line, "allow_fragments");
            String base = stringArg(args.get(0), line, "الرابط الأساسي");
            String url = stringArg(args.get(1), line, "الرابط");
            if (url.isEmpty()) return base;
            PyNamedTuple parsedUrl = parseUrl(url, "", false);
            String urlScheme = (String) parsedUrl.items.get(0);
            if (!urlScheme.isEmpty()) return url;
            PyNamedTuple parsedBase = parseUrl(base, "", false);
            String scheme = (String) parsedBase.items.get(0);
            String netloc = (String) parsedBase.items.get(1);
            String basePath = (String) parsedBase.items.get(2);
            String urlPath = (String) parsedUrl.items.get(2);
            String query = (String) parsedUrl.items.get(3);
            String fragment = (String) parsedUrl.items.get(4);
            if (url.startsWith("//")) {
                return (scheme.isEmpty() ? "" : scheme + ":") + url;
            }
            String merged;
            if (urlPath.startsWith("/")) {
                merged = normalizePath(urlPath, false);
            } else if (urlPath.isEmpty()) {
                merged = basePath;
                if (query.isEmpty()) query = (String) parsedBase.items.get(3);
            } else {
                int slash = basePath.lastIndexOf('/');
                String dir = slash >= 0 ? basePath.substring(0, slash + 1) : "";
                merged = normalizePath(dir + urlPath, false);
                if (!merged.startsWith("/") && basePath.startsWith("/")) {
                    merged = "/" + merged;
                }
            }
            StringBuilder sb = new StringBuilder();
            if (!scheme.isEmpty()) sb.append(scheme).append(':');
            if (!netloc.isEmpty()) sb.append("//").append(netloc);
            sb.append(merged);
            if (!query.isEmpty()) sb.append('?').append(query);
            if (!fragment.isEmpty()) sb.append('#').append(fragment);
            return sb.toString();
        }
        throw new MiniError(line, "AttributeError",
                "urllib.parse ليس فيها «" + name + "»");
    }

    private static PyNamedTuple parseUrl(String url, String defaultScheme,
                                         boolean withParams) {
        String rest = url;
        String fragment = "";
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            fragment = rest.substring(hash + 1);
            rest = rest.substring(0, hash);
        }
        String scheme = defaultScheme;
        int colon = rest.indexOf(':');
        if (colon > 0) {
            String candidate = rest.substring(0, colon);
            boolean valid = Character.isLetter(candidate.charAt(0));
            for (int i = 0; i < candidate.length() && valid; i++) {
                char c = candidate.charAt(i);
                valid = Character.isLetterOrDigit(c) || c == '+' || c == '-'
                        || c == '.';
            }
            if (valid) {
                scheme = candidate.toLowerCase(Locale.US);
                rest = rest.substring(colon + 1);
            }
        }
        String netloc = "";
        if (rest.startsWith("//")) {
            int end = rest.length();
            for (int i = 2; i < rest.length(); i++) {
                char c = rest.charAt(i);
                if (c == '/' || c == '?' || c == '#') { end = i; break; }
            }
            netloc = rest.substring(2, end);
            rest = rest.substring(end);
        }
        String query = "";
        int question = rest.indexOf('?');
        if (question >= 0) {
            query = rest.substring(question + 1);
            rest = rest.substring(0, question);
        }
        String path = rest;
        String params = "";
        if (withParams) {
            int semi = path.lastIndexOf(';');
            int slash = path.lastIndexOf('/');
            if (semi > slash) {
                params = path.substring(semi + 1);
                path = path.substring(0, semi);
            }
        }
        List<Object> parts = new ArrayList<Object>();
        parts.add(scheme);
        parts.add(netloc);
        parts.add(path);
        if (withParams) parts.add(params);
        parts.add(query);
        parts.add(fragment);
        return new PyNamedTuple(withParams ? "ParseResult" : "SplitResult",
                withParams
                        ? Arrays.asList("scheme", "netloc", "path", "params",
                                "query", "fragment")
                        : Arrays.asList("scheme", "netloc", "path", "query",
                                "fragment"),
                parts);
    }

    private static Object contextlibFunction(Interp interp, String name,
                                             List<Object> args,
                                             Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("suppress".equals(name)) {
            return new PyContextManager("suppress",
                    new ArrayList<Object>(args), null, null);
        }
        if ("closing".equals(name)) {
            needArgs(name, args, 1, line);
            return new PyContextManager("closing", null, args.get(0), null);
        }
        if ("nullcontext".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            return new PyContextManager("nullcontext", null,
                    args.isEmpty() ? null : args.get(0), null);
        }
        throw new MiniError(line, "AttributeError",
                "contextlib ليس فيها «" + name + "»");
    }

    private static Object fnmatchFunction(Interp interp, String name,
                                          List<Object> args,
                                          Map<String, Object> kwargs, int line) {
        noKwargs(name, kwargs, line);
        if ("fnmatch".equals(name) || "fnmatchcase".equals(name)) {
            needArgs(name, args, 2, line);
            String text = stringArg(args.get(0), line, "النص");
            String pattern = stringArg(args.get(1), line, "النمط");
            if ("fnmatch".equals(name)) {
                text = text.toLowerCase(Locale.ROOT);
                pattern = pattern.toLowerCase(Locale.ROOT);
            }
            return fnmatch(text, pattern);
        }
        if ("filter".equals(name)) {
            needArgs(name, args, 2, line);
            String pattern = stringArg(args.get(1), line, "النمط")
                    .toLowerCase(Locale.ROOT);
            PyList out = new PyList();
            for (Object item : materialize(interp, args.get(0), line)) {
                String text = format(interp, item, line);
                if (fnmatch(text.toLowerCase(Locale.ROOT), pattern)) {
                    out.items.add(item);
                }
            }
            return out;
        }
        if ("translate".equals(name)) {
            needArgs(name, args, 1, line);
            String pattern = stringArg(args.get(0), line, "النمط");
            StringBuilder sb = new StringBuilder("(?s:");
            for (int i = 0; i < pattern.length(); i++) {
                char c = pattern.charAt(i);
                if (c == '*') sb.append(".*");
                else if (c == '?') sb.append('.');
                else if ("\\.+()|^{} $[]".indexOf(c) >= 0) sb.append('\\').append(c);
                else sb.append(c);
            }
            sb.append(")\\Z");
            return sb.toString();
        }
        throw new MiniError(line, "AttributeError",
                "fnmatch ليس فيها «" + name + "»");
    }

    // ------------------------------------------------ math/random/statistics/time extras
    private static Object mathExtraFunction(Interp interp, String name,
                                            List<Object> args,
                                            Map<String, Object> kwargs, int line) {
        if (!nameIn(name, "comb", "perm", "cbrt", "exp2", "expm1", "log1p",
                "asinh", "acosh", "atanh", "erf", "erfc", "gamma", "lgamma",
                "nextafter", "ulp", "sumprod")) return NOT_HANDLED;
        noKwargs(name, kwargs, line);
        if ("comb".equals(name) || "perm".equals(name)) {
            needArgsRange(name, args, "perm".equals(name) ? 1 : 2, 2, line);
            long n = strictLong(args.get(0), line, "n");
            long k = args.size() == 2 && args.get(1) != null
                    ? strictLong(args.get(1), line, "k") : n;
            if (n < 0 || k < 0) {
                throw new MiniError(line, "ValueError", "n و k يجب أن يكونا غير سالبين");
            }
            if (k > n) return 0L;
            if (n > 60) {
                throw new MiniError(line, "OverflowError",
                        "العدد كبير جدًا على هذا المفسر الجزئي");
            }
            BigInteger result = BigInteger.ONE;
            if ("perm".equals(name)) {
                for (long i = 0; i < k; i++) {
                    result = result.multiply(BigInteger.valueOf(n - i));
                }
            } else {
                long kk = Math.min(k, n - k);
                for (long i = 1; i <= kk; i++) {
                    result = result.multiply(BigInteger.valueOf(n - kk + i))
                            .divide(BigInteger.valueOf(i));
                }
            }
            return bigIntegerToLong(result, line);
        }
        if ("sumprod".equals(name)) {
            needArgs(name, args, 2, line);
            List<Object> p = materialize(interp, args.get(0), line);
            List<Object> q = materialize(interp, args.get(1), line);
            if (p.size() != q.size()) {
                throw new MiniError(line, "ValueError", "المجموعتان مختلفتا الطول");
            }
            Object total = 0L;
            for (int i = 0; i < p.size(); i++) {
                total = arithmetic(interp, "+", total,
                        arithmetic(interp, "*", p.get(i), q.get(i), line), line);
            }
            return total;
        }
        if ("nextafter".equals(name)) {
            needArgsRange(name, args, 2, 3, line);
            double x = numericArg(args.get(0), line, "x");
            double y = numericArg(args.get(1), line, "y");
            return Math.nextAfter(x, y);
        }
        needArgs(name, args, 1, line);
        double x = numericArg(args.get(0), line, "وسيط " + name);
        if ("cbrt".equals(name)) return Math.cbrt(x);
        if ("exp2".equals(name)) return Math.pow(2, x);
        if ("expm1".equals(name)) return Math.expm1(x);
        if ("log1p".equals(name)) {
            if (x <= -1) throw new MiniError(line, "ValueError", "math domain error");
            return Math.log1p(x);
        }
        if ("asinh".equals(name)) return Math.log(x + Math.sqrt(x * x + 1));
        if ("acosh".equals(name)) {
            if (x < 1) throw new MiniError(line, "ValueError", "math domain error");
            return Math.log(x + Math.sqrt(x * x - 1));
        }
        if ("atanh".equals(name)) {
            if (x <= -1 || x >= 1) {
                throw new MiniError(line, "ValueError", "math domain error");
            }
            return 0.5 * Math.log((1 + x) / (1 - x));
        }
        if ("erf".equals(name)) return erfApprox(x);
        if ("erfc".equals(name)) return 1 - erfApprox(x);
        if ("gamma".equals(name)) {
            if (x == Math.floor(x) && x <= 0) {
                throw new MiniError(line, "ValueError", "math domain error");
            }
            return Math.exp(lgammaApprox(x));
        }
        if ("lgamma".equals(name)) return lgammaApprox(x);
        if ("ulp".equals(name)) return Math.ulp(x);
        return NOT_HANDLED;
    }

    private static double erfApprox(double x) {
        double sign = x < 0 ? -1 : 1;
        double ax = Math.abs(x);
        double t = 1 / (1 + 0.3275911 * ax);
        double y = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t
                - 0.284496736) * t + 0.254829592) * t * Math.exp(-ax * ax);
        return sign * y;
    }

    private static double lgammaApprox(double x) {
        double[] coef = {76.18009172947146, -86.50532032941677, 24.01409824083091,
                -1.231739572450155, 0.001208650973866179, -0.000005395239384953};
        double y = x;
        double tmp = x + 5.5;
        tmp -= (x + 0.5) * Math.log(tmp);
        double ser = 1.000000000190015;
        for (double c : coef) ser += c / ++y;
        return -tmp + Math.log(2.5066282746310005 * ser / x);
    }

    private static Object randomExtraFunction(Interp interp, String name,
                                              List<Object> args,
                                              Map<String, Object> kwargs, int line) {
        if (!nameIn(name, "triangular", "expovariate", "normalvariate",
                "lognormvariate", "vonmisesvariate", "gammavariate",
                "betavariate", "paretovariate", "weibullvariate", "randbytes")) {
            return NOT_HANDLED;
        }
        noKwargs(name, kwargs, line, "low", "high", "mode", "mu", "sigma", "alpha",
                "beta", "kappa", "lambd");
        Random random = interp.random;
        if ("randbytes".equals(name)) {
            needArgs(name, args, 1, line);
            long n = strictLong(args.get(0), line, "n");
            if (n < 0) throw new MiniError(line, "ValueError", "n سالب");
            checkCollectionSize((int) Math.min(n, Integer.MAX_VALUE), line);
            byte[] data = new byte[(int) n];
            random.nextBytes(data);
            return new PyBytes(data);
        }
        if ("triangular".equals(name)) {
            needArgsRange(name, args, 0, 3, line);
            double low = args.size() > 0 ? numericArg(args.get(0), line, "low")
                    : kwargs.containsKey("low") ? numericArg(kwargs.get("low"), line, "low") : 0;
            double high = args.size() > 1 ? numericArg(args.get(1), line, "high")
                    : kwargs.containsKey("high")
                            ? numericArg(kwargs.get("high"), line, "high") : 1;
            double mode = args.size() > 2 && args.get(2) != null
                    ? numericArg(args.get(2), line, "mode")
                    : kwargs.containsKey("mode") && kwargs.get("mode") != null
                            ? numericArg(kwargs.get("mode"), line, "mode")
                            : (low + high) / 2;
            double u = random.nextDouble();
            double c = (mode - low) / (high - low);
            if (u <= c) return low + Math.sqrt(u * (high - low) * (mode - low));
            return high - Math.sqrt((1 - u) * (high - low) * (high - mode));
        }
        if ("expovariate".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            double lambda = args.isEmpty()
                    ? kwargs.containsKey("lambd")
                            ? numericArg(kwargs.get("lambd"), line, "lambd") : 1
                    : numericArg(args.get(0), line, "lambd");
            if (lambda == 0) throw new MiniError(line, "ValueError", "lambda صفر");
            return -Math.log(1 - random.nextDouble()) / lambda;
        }
        if ("normalvariate".equals(name) || "lognormvariate".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            double mu = args.size() > 0 ? numericArg(args.get(0), line, "mu")
                    : kwargs.containsKey("mu") ? numericArg(kwargs.get("mu"), line, "mu") : 0;
            double sigma = args.size() > 1 ? numericArg(args.get(1), line, "sigma")
                    : kwargs.containsKey("sigma")
                            ? numericArg(kwargs.get("sigma"), line, "sigma") : 1;
            double value = mu + sigma * random.nextGaussian();
            return "lognormvariate".equals(name) ? Math.exp(value) : value;
        }
        if ("vonmisesvariate".equals(name)) {
            needArgsRange(name, args, 0, 2, line);
            double mu = args.size() > 0 ? numericArg(args.get(0), line, "mu") : 0;
            double kappa = args.size() > 1 ? numericArg(args.get(1), line, "kappa") : 0;
            if (kappa <= 1e-6) return 2 * Math.PI * random.nextDouble();
            // Approximation via wrapped normal for this offline simulation.
            double value = mu + random.nextGaussian() / Math.sqrt(kappa);
            value %= 2 * Math.PI;
            return value < 0 ? value + 2 * Math.PI : value;
        }
        if ("gammavariate".equals(name) || "betavariate".equals(name)) {
            needArgs(name, args, 2, line);
            double alpha = numericArg(args.get(0), line, "alpha");
            double beta = numericArg(args.get(1), line, "beta");
            if (alpha <= 0 || beta <= 0) {
                throw new MiniError(line, "ValueError", "alpha و beta يجب أن يكونا موجبين");
            }
            double x = gammaSample(random, alpha, line);
            if ("gammavariate".equals(name)) return x * beta;
            double y = gammaSample(random, beta, line);
            return x + y == 0 ? 0.0 : x / (x + y);
        }
        if ("paretovariate".equals(name)) {
            needArgs(name, args, 1, line);
            double alpha = numericArg(args.get(0), line, "alpha");
            if (alpha <= 0) throw new MiniError(line, "ValueError", "alpha موجب");
            return Math.pow(1 - random.nextDouble(), -1 / alpha);
        }
        if ("weibullvariate".equals(name)) {
            needArgs(name, args, 2, line);
            double alpha = numericArg(args.get(0), line, "alpha");
            double beta = numericArg(args.get(1), line, "beta");
            if (alpha <= 0 || beta <= 0) {
                throw new MiniError(line, "ValueError", "alpha و beta موجبان");
            }
            return alpha * Math.pow(-Math.log(1 - random.nextDouble()), 1 / beta);
        }
        return NOT_HANDLED;
    }

    private static double gammaSample(Random random, double shape, int line) {
        if (shape < 1) {
            double u = Math.max(1e-12, random.nextDouble());
            return gammaSample(random, shape + 1, line) * Math.pow(u, 1 / shape);
        }
        double d = shape - 1.0 / 3;
        double c = 1 / Math.sqrt(9 * d);
        for (int attempt = 0; attempt < 10000; attempt++) {
            double x = random.nextGaussian();
            double v = 1 + c * x;
            if (v <= 0) continue;
            v = v * v * v;
            double u = random.nextDouble();
            if (u < 1 - 0.0331 * x * x * x * x) return d * v;
            if (Math.log(u) < 0.5 * x * x + d * (1 - v + Math.log(v))) return d * v;
        }
        throw limitError(line, "تجاوز حد محاولات توليد gamma");
    }

    private static Object statisticsExtraFunction(Interp interp, String name,
                                                  List<Object> args,
                                                  Map<String, Object> kwargs,
                                                  int line) {
        if (!nameIn(name, "quantiles", "covariance", "correlation",
                "linear_regression")) return NOT_HANDLED;
        if ("quantiles".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "n", "method");
            List<Double> data = numericData(interp, args.get(0), line, name);
            Collections.sort(data);
            long n = args.size() == 2 ? strictLong(args.get(1), line, "n")
                    : kwargs.containsKey("n") ? strictLong(kwargs.get("n"), line, "n") : 4;
            if (n < 1 || n > 1000) {
                throw new MiniError(line, "ValueError", "n خارج النطاق");
            }
            String method = kwargs.containsKey("method")
                    ? stringArg(kwargs.get("method"), line, "method") : "exclusive";
            PyList out = new PyList();
            int size = data.size();
            for (long i = 1; i < n; i++) {
                double pos;
                if ("inclusive".equals(method)) {
                    pos = (size - 1) * (double) i / n;
                } else if ("exclusive".equals(method)) {
                    pos = (size + 1) * (double) i / n - 1;
                } else {
                    throw new MiniError(line, "ValueError",
                            "method يجب أن تكون exclusive أو inclusive");
                }
                pos = Math.max(0, Math.min(size - 1, pos));
                int lower = (int) Math.floor(pos);
                int upper = Math.min(size - 1, lower + 1);
                double fraction = pos - lower;
                out.items.add(data.get(lower)
                        + fraction * (data.get(upper) - data.get(lower)));
            }
            return out;
        }
        needArgs(name, args, 2, line);
        noKwargs(name, kwargs, line, "proportional");
        List<Double> x = numericData(interp, args.get(0), line, name);
        List<Double> y = numericData(interp, args.get(1), line, name);
        if (x.size() != y.size()) {
            throw new MiniError(line, "ValueError", "المجموعتان مختلفتا الطول");
        }
        if (x.size() < 2) {
            throw new MiniError(line, "ValueError", name + " يحتاج قيمتين على الأقل");
        }
        double meanX = 0, meanY = 0;
        for (int i = 0; i < x.size(); i++) { meanX += x.get(i); meanY += y.get(i); }
        meanX /= x.size();
        meanY /= y.size();
        double sxy = 0, sxx = 0, syy = 0;
        for (int i = 0; i < x.size(); i++) {
            double dx = x.get(i) - meanX;
            double dy = y.get(i) - meanY;
            sxy += dx * dy;
            sxx += dx * dx;
            syy += dy * dy;
        }
        if ("covariance".equals(name)) return sxy / (x.size() - 1);
        if ("correlation".equals(name)) {
            if (sxx == 0 || syy == 0) {
                throw new MiniError(line, "ValueError",
                        "correlation غير معرّف لبيانات ثابتة");
            }
            return sxy / Math.sqrt(sxx * syy);
        }
        if (sxx == 0) {
            throw new MiniError(line, "ValueError",
                    "linear_regression غير معرّف لبيانات x ثابتة");
        }
        double slope = sxy / sxx;
        double intercept = meanY - slope * meanX;
        List<Object> parts = new ArrayList<Object>();
        parts.add(slope);
        parts.add(intercept);
        return new PyNamedTuple("LinearRegression",
                Arrays.asList("slope", "intercept"), parts);
    }

    private static Object timeExtraFunction(Interp interp, String name,
                                            List<Object> args,
                                            Map<String, Object> kwargs, int line) {
        if (!nameIn(name, "gmtime", "localtime", "strftime", "strptime", "mktime",
                "asctime", "ctime", "time_ns", "monotonic_ns", "perf_counter_ns",
                "process_time_ns")) return NOT_HANDLED;
        noKwargs(name, kwargs, line);
        if (name.endsWith("_ns")) {
            needArgs(name, args, 0, line);
            return (long) (interp.virtualTime * 1000000000.0);
        }
        if ("gmtime".equals(name) || "localtime".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            double ts = args.isEmpty() || args.get(0) == null
                    ? interp.virtualTime
                    : numericArg(args.get(0), line, "الطابع الزمني");
            PyDateTime dt = datetimeFromTimestamp(ts, 0, "UTC", line);
            return structTimeTuple(dt.dt, dt.dt.getDayOfYear());
        }
        if ("strftime".equals(name)) {
            needArgsRange(name, args, 1, 2, line);
            String fmt = stringArg(args.get(0), line, "الصيغة");
            LocalDateTime dt;
            if (args.size() == 2) {
                List<Object> parts = materialize(interp, args.get(1), line);
                if (parts.size() < 6) {
                    throw new MiniError(line, "TypeError", "strftime تحتاج tuple وقت");
                }
                dt = LocalDateTime.of(
                        (int) strictLong(parts.get(0), line, "السنة"),
                        (int) strictLong(parts.get(1), line, "الشهر"),
                        (int) strictLong(parts.get(2), line, "اليوم"),
                        (int) strictLong(parts.get(3), line, "الساعة"),
                        (int) strictLong(parts.get(4), line, "الدقيقة"),
                        (int) strictLong(parts.get(5), line, "الثانية"));
            } else {
                dt = datetimeFromTimestamp(interp.virtualTime, 0, "UTC", line).dt;
            }
            return strftimeFormat(fmt, dt.toLocalDate(), dt.toLocalTime(), 0, line);
        }
        if ("strptime".equals(name)) {
            needArgs(name, args, 2, line);
            LocalDateTime dt = strptimeParse(
                    stringArg(args.get(0), line, "النص"),
                    stringArg(args.get(1), line, "الصيغة"), line);
            return structTimeTuple(dt, dt.getDayOfYear());
        }
        if ("mktime".equals(name)) {
            needArgs(name, args, 1, line);
            List<Object> parts = materialize(interp, args.get(0), line);
            if (parts.size() < 6) {
                throw new MiniError(line, "TypeError", "mktime تحتاج tuple وقت");
            }
            LocalDateTime dt = LocalDateTime.of(
                    (int) strictLong(parts.get(0), line, "السنة"),
                    (int) strictLong(parts.get(1), line, "الشهر"),
                    (int) strictLong(parts.get(2), line, "اليوم"),
                    (int) strictLong(parts.get(3), line, "الساعة"),
                    (int) strictLong(parts.get(4), line, "الدقيقة"),
                    (int) strictLong(parts.get(5), line, "الثانية"));
            return (double) dt.toEpochSecond(ZoneOffset.UTC);
        }
        if ("asctime".equals(name) || "ctime".equals(name)) {
            needArgsRange(name, args, 0, 1, line);
            LocalDateTime dt;
            if ("ctime".equals(name)) {
                double ts = args.isEmpty() || args.get(0) == null
                        ? interp.virtualTime
                        : numericArg(args.get(0), line, "الطابع الزمني");
                dt = datetimeFromTimestamp(ts, 0, "UTC", line).dt;
            } else if (args.isEmpty() || args.get(0) == null) {
                dt = datetimeFromTimestamp(interp.virtualTime, 0, "UTC", line).dt;
            } else {
                List<Object> parts = materialize(interp, args.get(0), line);
                dt = LocalDateTime.of(
                        (int) strictLong(parts.get(0), line, "السنة"),
                        (int) strictLong(parts.get(1), line, "الشهر"),
                        (int) strictLong(parts.get(2), line, "اليوم"),
                        (int) strictLong(parts.get(3), line, "الساعة"),
                        (int) strictLong(parts.get(4), line, "الدقيقة"),
                        (int) strictLong(parts.get(5), line, "الثانية"));
            }
            return strftimeFormat("%a %b %e %H:%M:%S %Y",
                    dt.toLocalDate(), dt.toLocalTime(), 0, line);
        }
        return NOT_HANDLED;
    }

    // ------------------------------------------------ integration hooks (thin)
    private static final class ValueKey {
        final String key;
        ValueKey(String key) { this.key = key; }
        public boolean equals(Object o) {
            return o instanceof ValueKey && key.equals(((ValueKey) o).key);
        }
        public int hashCode() { return key.hashCode(); }
    }

    private static Object nativeNormalizeKey(Object v, int line) {
        if (v instanceof PyFraction) {
            PyFraction f = (PyFraction) v;
            if (f.den.equals(BigInteger.ONE)) {
                try { return f.num.longValueExact(); }
                catch (ArithmeticException e) {
                    return new ValueKey("Fraction:" + f.num + "/" + f.den);
                }
            }
            return new ValueKey("Fraction:" + f.num + "/" + f.den);
        }
        if (v instanceof PyDecimal) {
            BigDecimal value = ((PyDecimal) v).value;
            try { return value.longValueExact(); }
            catch (ArithmeticException e) {
                return new ValueKey("Decimal:"
                        + value.stripTrailingZeros().toPlainString());
            }
        }
        if (v instanceof PyDateTime) {
            PyDateTime dt = (PyDateTime) v;
            return new ValueKey("datetime:" + dt.dt + ":" + dt.tzOffsetMinutes);
        }
        if (v instanceof PyDate) return new ValueKey("date:" + ((PyDate) v).date);
        if (v instanceof PyTimeOfDay) {
            PyTimeOfDay t = (PyTimeOfDay) v;
            return new ValueKey("time:" + t.time + ":" + t.tzOffsetMinutes);
        }
        if (v instanceof PyTimeDelta) {
            return new ValueKey("timedelta:" + ((PyTimeDelta) v).micros);
        }
        if (v instanceof PyTimezone) {
            return new ValueKey("timezone:" + ((PyTimezone) v).offsetMinutes);
        }
        if (v instanceof PyBytes && !(v instanceof PyByteArray)) {
            return new ValueKey("bytes:" + bytesToHex(((PyBytes) v).data));
        }
        if (v instanceof PyPurePath) {
            return new ValueKey("path:" + ((PyPurePath) v).path);
        }
        if (v instanceof PyChainMap || v instanceof PyByteArray
                || v instanceof PyArray) {
            throw new MiniError(line, "TypeError",
                    "النوع " + typeName(v) + " غير قابل للاستخدام مفتاحًا أو عنصر مجموعة");
        }
        return NOT_HANDLED;
    }

    private static Boolean nativeContains(Interp interp, Object container,
                                          Object item, int line) {
        if (container instanceof PyChainMap) {
            for (PyDict map : ((PyChainMap) container).maps) {
                if (map.has(item, line)) return true;
            }
            return false;
        }
        if (container instanceof PyBytes) {
            byte[] data = ((PyBytes) container).data;
            if (item instanceof PyBytes) {
                byte[] needle = ((PyBytes) item).data;
                if (needle.length == 0) return true;
                outer:
                for (int i = 0; i + needle.length <= data.length; i++) {
                    for (int j = 0; j < needle.length; j++) {
                        if (data[i + j] != needle[j]) continue outer;
                    }
                    return true;
                }
                return false;
            }
            long value = strictLong(item, line, "قيمة البايت");
            if (value < 0 || value > 255) {
                throw new MiniError(line, "ValueError", "البايت يجب أن يكون 0..255");
            }
            for (byte b : data) if ((b & 0xFF) == value) return true;
            return false;
        }
        if (container instanceof PyArray) {
            for (Object e : ((PyArray) container).items) {
                interp.step(line);
                if (valuesEqual(interp, e, item, line)) return true;
            }
            return false;
        }
        return null;
    }

    private static List<Object> nativeIterableItems(Object v, int line) {
        if (v instanceof PyChainMap) {
            return new ArrayList<Object>(chainMapMerged((PyChainMap) v, line).keys);
        }
        if (v instanceof PyBytes) {
            List<Object> out = new ArrayList<Object>();
            for (byte b : ((PyBytes) v).data) out.add((long) (b & 0xFF));
            return out;
        }
        if (v instanceof PyArray) return ((PyArray) v).items;
        return null;
    }

    private static Integer nativeLength(Object v, int line) {
        if (v instanceof PyChainMap) return chainMapMerged((PyChainMap) v, line).size();
        if (v instanceof PyBytes) return ((PyBytes) v).data.length;
        if (v instanceof PyArray) return ((PyArray) v).items.size();
        return null;
    }

    private static Object nativeGetItem(Interp interp, Object obj, Object key,
                                        int line) {
        if (obj instanceof PyCounter) {
            PyCounter counter = (PyCounter) obj;
            return counter.has(key, line) ? counter.get(key, line) : 0L;
        }
        if (obj instanceof PyDefaultDict) {
            PyDefaultDict dict = (PyDefaultDict) obj;
            if (dict.has(key, line)) return dict.get(key, line);
            if (dict.factory == null) {
                throw new MiniError(line, "KeyError", "المفتاح غير موجود");
            }
            Object value = callValue(interp, dict.factory, noArgs(), noKwargs(),
                    line);
            dict.put(key, value, line);
            return value;
        }
        if (obj instanceof PyChainMap) {
            for (PyDict map : ((PyChainMap) obj).maps) {
                if (map.has(key, line)) return map.get(key, line);
            }
            throw new MiniError(line, "KeyError", "المفتاح غير موجود");
        }
        if (obj instanceof PyBytes) {
            byte[] data = ((PyBytes) obj).data;
            int i = normalizeIndex(strictLong(key, line, "الفهرس"), data.length,
                    line, "الفهرس");
            return (long) (data[i] & 0xFF);
        }
        if (obj instanceof PyArray) {
            List<Object> items = ((PyArray) obj).items;
            return items.get(normalizeIndex(strictLong(key, line, "الفهرس"),
                    items.size(), line, "الفهرس"));
        }
        if (obj instanceof PyMatch) {
            return matchMethod(interp, (PyMatch) obj, "group",
                    singleArg(key), noKwargs(), line);
        }
        return NOT_HANDLED;
    }

    private static boolean nativeSetItem(Interp interp, Object obj, Object key,
                                         Object value, int line) {
        if (obj instanceof PyChainMap) {
            PyChainMap chain = (PyChainMap) obj;
            if (chain.maps.isEmpty()) chain.maps.add(new PyDict());
            chain.maps.get(0).put(key, value, line);
            return true;
        }
        if (obj instanceof PyByteArray) {
            PyByteArray bytes = (PyByteArray) obj;
            int i = normalizeIndex(strictLong(key, line, "الفهرس"),
                    bytes.data.length, line, "الفهرس");
            long v = strictLong(value, line, "قيمة البايت");
            if (v < 0 || v > 255) {
                throw new MiniError(line, "ValueError", "البايت يجب أن يكون 0..255");
            }
            bytes.data[i] = (byte) v;
            return true;
        }
        if (obj instanceof PyArray) {
            PyArray array = (PyArray) obj;
            array.items.set(normalizeIndex(strictLong(key, line, "الفهرس"),
                    array.items.size(), line, "الفهرس"),
                    arrayValue(array.typecode, value, line));
            return true;
        }
        return false;
    }

    private static boolean nativeDelItem(Interp interp, Object obj, Object key,
                                         int line) {
        if (obj instanceof PyChainMap) {
            PyChainMap chain = (PyChainMap) obj;
            if (!chain.maps.isEmpty() && chain.maps.get(0).has(key, line)) {
                chain.maps.get(0).remove(key, line);
                return true;
            }
            throw new MiniError(line, "KeyError", "المفتاح غير موجود في أول خريطة");
        }
        if (obj instanceof PyByteArray) {
            PyByteArray bytes = (PyByteArray) obj;
            int i = normalizeIndex(strictLong(key, line, "الفهرس"),
                    bytes.data.length, line, "الفهرس");
            byte[] next = new byte[bytes.data.length - 1];
            System.arraycopy(bytes.data, 0, next, 0, i);
            System.arraycopy(bytes.data, i + 1, next, i, next.length - i);
            bytes.data = next;
            return true;
        }
        if (obj instanceof PyArray) {
            List<Object> items = ((PyArray) obj).items;
            items.remove(normalizeIndex(strictLong(key, line, "الفهرس"),
                    items.size(), line, "الفهرس"));
            return true;
        }
        return false;
    }

    private static Object nativeGetSlice(Interp interp, Object obj, Long start,
                                         Long stop, Long step, int line) {
        if (obj instanceof PyBytes) {
            byte[] data = ((PyBytes) obj).data;
            List<Integer> indices = sliceIndices(data.length, start, stop, step,
                    line);
            byte[] out = new byte[indices.size()];
            for (int i = 0; i < indices.size(); i++) out[i] = data[indices.get(i)];
            return obj instanceof PyByteArray ? new PyByteArray(out)
                    : new PyBytes(out);
        }
        if (obj instanceof PyArray) {
            PyArray array = (PyArray) obj;
            PyArray out = new PyArray(array.typecode);
            for (int i : sliceIndices(array.items.size(), start, stop, step,
                    line)) {
                out.items.add(array.items.get(i));
            }
            return out;
        }
        return NOT_HANDLED;
    }

    private static Object callLruCache(Interp interp, PyLruCache cache,
                                       List<Object> args,
                                       Map<String, Object> kwargs, int line) {
        List<Object> keyParts = new ArrayList<Object>();
        for (Object arg : args) keyParts.add(normalizeKey(arg, line));
        List<String> kwNames = new ArrayList<String>(kwargs.keySet());
        Collections.sort(kwNames);
        for (String kw : kwNames) {
            keyParts.add(kw);
            keyParts.add(normalizeKey(kwargs.get(kw), line));
        }
        TupleKey key = new TupleKey(keyParts);
        if (cache.cache.containsKey(key)) {
            cache.hits++;
            Object value = cache.cache.remove(key);
            cache.cache.put(key, value);
            return value;
        }
        cache.misses++;
        Object value = callValue(interp, cache.func, args, kwargs, line);
        if (cache.maxsize == null || cache.maxsize > 0) {
            cache.cache.put(key, value);
            if (cache.maxsize != null) {
                while (cache.cache.size() > cache.maxsize) {
                    Object eldest = cache.cache.keySet().iterator().next();
                    cache.cache.remove(eldest);
                }
            }
            checkCollectionSize(cache.cache.size(), line);
        }
        return value;
    }

    private static Object nativeCallValue(Interp interp, Object callee,
                                          List<Object> args,
                                          Map<String, Object> kwargs, int line) {
        if (callee instanceof PyPartial) {
            PyPartial partial = (PyPartial) callee;
            List<Object> all = new ArrayList<Object>(partial.args);
            all.addAll(args);
            Map<String, Object> merged =
                    new LinkedHashMap<String, Object>(partial.kwargs);
            merged.putAll(kwargs);
            return callValue(interp, partial.func, all, merged, line);
        }
        if (callee instanceof PyLruCache) {
            return callLruCache(interp, (PyLruCache) callee, args, kwargs, line);
        }
        if (callee instanceof PyGetter) {
            PyGetter getter = (PyGetter) callee;
            if ("lru-decorator".equals(getter.kind)) {
                needArgs("lru_cache", args, 1, line);
                noKwargs("lru_cache", kwargs, line);
                return new PyLruCache(args.get(0),
                        (Integer) getter.keys.get(0));
            }
            if ("wraps-decorator".equals(getter.kind)) {
                needArgs("wraps", args, 1, line);
                noKwargs("wraps", kwargs, line);
                return args.get(0);
            }
            if ("cmp-to-key".equals(getter.kind)) {
                needArgs("cmp_to_key", args, 1, line);
                noKwargs("cmp_to_key", kwargs, line);
                return new PyCmpKey(args.get(0), getter.keys.get(0));
            }
            needArgs("getter", args, 1, line);
            noKwargs("getter", kwargs, line);
            return callGetter(interp, getter, args.get(0), line);
        }
        if (callee instanceof PyClass && ((PyClass) callee).nativeId != null) {
            return constructNative(interp, (PyClass) callee, args, kwargs, line);
        }
        return NOT_HANDLED;
    }

    private static Boolean nativeIsInstance(Object v, Object typeArg) {
        if (typeArg instanceof PyClass && ((PyClass) typeArg).nativeId != null) {
            String id = ((PyClass) typeArg).nativeId;
            if ("Counter".equals(id)) return v instanceof PyCounter;
            if ("defaultdict".equals(id)) return v instanceof PyDefaultDict;
            if ("OrderedDict".equals(id)) return v instanceof PyOrderedDict;
            if ("deque".equals(id)) return v instanceof PyDeque;
            if ("ChainMap".equals(id)) return v instanceof PyChainMap;
            if ("Fraction".equals(id)) return v instanceof PyFraction;
            if ("Decimal".equals(id)) return v instanceof PyDecimal;
            if ("Context".equals(id)) return v instanceof PyDecimalContext;
            if ("date".equals(id)) return v instanceof PyDate
                    || v instanceof PyDateTime;
            if ("datetime".equals(id)) return v instanceof PyDateTime;
            if ("time".equals(id)) return v instanceof PyTimeOfDay;
            if ("timedelta".equals(id)) return v instanceof PyTimeDelta;
            if ("timezone".equals(id)) return v instanceof PyTimezone;
            if ("Pattern".equals(id)) return v instanceof PyPattern;
            if ("Match".equals(id)) return v instanceof PyMatch;
            if ("Template".equals(id)) return v instanceof PyTemplate;
            if ("TextWrapper".equals(id)) return v instanceof PyTextWrapper;
            if ("array".equals(id)) return v instanceof PyArray;
            if ("PurePath".equals(id)) return v instanceof PyPurePath;
            if ("PurePosixPath".equals(id)) return v instanceof PyPurePath
                    && !((PyPurePath) v).windows;
            if ("PureWindowsPath".equals(id)) return v instanceof PyPurePath
                    && ((PyPurePath) v).windows;
            if ("partial".equals(id)) return v instanceof PyPartial;
            if (v instanceof PyException) {
                return exceptionTypeMatches(((PyException) v).type, id);
            }
            return false;
        }
        if (typeArg instanceof PyType) {
            String tn = ((PyType) typeArg).name;
            if ("bytes".equals(tn)) return v instanceof PyBytes
                    && !(v instanceof PyByteArray);
            if ("bytearray".equals(tn)) return v instanceof PyByteArray;
        }
        return null;
    }

    private static Object constructBytes(Interp interp, String name,
                                         List<Object> args,
                                         Map<String, Object> kwargs, int line) {
        boolean mutable = "bytearray".equals(name);
        if (args.isEmpty()) {
            noKwargs(name, kwargs, line);
            return mutable ? new PyByteArray(new byte[0])
                    : new PyBytes(new byte[0]);
        }
        if (args.get(0) instanceof String) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line, "encoding", "errors");
            String encoding = args.size() == 2
                    ? stringArg(args.get(1), line, "الترميز")
                    : kwargs.containsKey("encoding")
                            ? stringArg(kwargs.get("encoding"), line, "الترميز")
                            : null;
            if (encoding == null) {
                throw new MiniError(line, "TypeError",
                        name + " من نص تحتاج ترميزًا مثل 'utf-8'");
            }
            byte[] data = stringToBytes((String) args.get(0), encoding, line);
            checkCollectionSize(data.length, line);
            return mutable ? new PyByteArray(data) : new PyBytes(data);
        }
        needArgs(name, args, 1, line);
        noKwargs(name, kwargs, line);
        Object source = args.get(0);
        if (source instanceof PyBytes) {
            byte[] copy = Arrays.copyOf(((PyBytes) source).data,
                    ((PyBytes) source).data.length);
            return mutable ? new PyByteArray(copy) : new PyBytes(copy);
        }
        if (isNumber(source) && !(source instanceof Double)) {
            long n = strictLong(source, line, "العدد");
            if (n < 0) throw new MiniError(line, "ValueError", "العدد سالب");
            checkCollectionSize((int) Math.min(n, Integer.MAX_VALUE), line);
            byte[] data = new byte[(int) n];
            return mutable ? new PyByteArray(data) : new PyBytes(data);
        }
        List<Object> items = materialize(interp, source, line);
        byte[] data = new byte[items.size()];
        for (int i = 0; i < items.size(); i++) {
            long v = strictLong(items.get(i), line, "قيمة البايت");
            if (v < 0 || v > 255) {
                throw new MiniError(line, "ValueError", "البايت يجب أن يكون 0..255");
            }
            data[i] = (byte) v;
        }
        return mutable ? new PyByteArray(data) : new PyBytes(data);
    }

    private static Object nativeBuiltinCall(Interp interp, String name,
                                            List<Object> args,
                                            Map<String, Object> kwargs,
                                            int line) {
        if ("bytes".equals(name) || "bytearray".equals(name)) {
            return constructBytes(interp, name, args, kwargs, line);
        }
        if ("hash".equals(name)) {
            needArgs(name, args, 1, line);
            noKwargs(name, kwargs, line);
            Object value = args.get(0);
            if (value instanceof PyList || value instanceof PyDict
                    || value instanceof PySet || value instanceof PyChainMap
                    || value instanceof PyByteArray || value instanceof PyArray) {
                throw new MiniError(line, "TypeError",
                        "النوع " + typeName(value) + " غير قابل للتجزئة");
            }
            Object key = normalizeKey(value, line);
            long hash = key == null ? 0 : key.hashCode();
            return hash == -1 ? -2L : hash;
        }
        if (args.size() == 1 && (isNativeValue(args.get(0))
                || args.get(0) instanceof PyNamedTuple)) {
            Object value = args.get(0);
            if ("int".equals(name) && kwargs.isEmpty()) {
                if (value instanceof PyFraction) {
                    return bigIntegerToLong(((PyFraction) value).num
                            .divide(((PyFraction) value).den), line);
                }
                if (value instanceof PyDecimal) {
                    return bigIntegerToLong(
                            ((PyDecimal) value).value.toBigInteger(), line);
                }
                if (value instanceof PyBytes) {
                    String text = bytesToString(((PyBytes) value).data,
                            "utf-8", line).trim();
                    try {
                        return Long.parseLong(text.replace("_", ""));
                    } catch (NumberFormatException e) {
                        throw new MiniError(line, "ValueError",
                                "نص عدد غير صالح: «" + text + "»");
                    }
                }
            }
            if ("float".equals(name) && kwargs.isEmpty()) {
                if (value instanceof PyFraction || value instanceof PyDecimal) {
                    return numericToDouble(value, line);
                }
            }
            if ("str".equals(name) && kwargs.isEmpty()) {
                return format(interp, value, line);
            }
            if ("repr".equals(name) && kwargs.isEmpty()) {
                return repr(interp, value, line);
            }
            if (nameIn(name, "list", "tuple", "set") && kwargs.isEmpty()) {
                List<Object> items = materialize(interp, value, line);
                if ("list".equals(name)) return new PyList(items);
                if ("tuple".equals(name)) return new PyTuple(items);
                PySet set = new PySet();
                for (Object item : items) set.add(item, line);
                return set;
            }
            if ("dict".equals(name) && value instanceof PyChainMap) {
                PyDict out = chainMapMerged((PyChainMap) value, line);
                for (Map.Entry<String, Object> e : kwargs.entrySet()) {
                    out.put(e.getKey(), e.getValue(), line);
                }
                return out;
            }
            if ("abs".equals(name) && kwargs.isEmpty()) {
                if (value instanceof PyFraction) {
                    PyFraction f = (PyFraction) value;
                    return new PyFraction(f.num.abs(), f.den);
                }
                if (value instanceof PyDecimal) {
                    return new PyDecimal(((PyDecimal) value).value.abs());
                }
                if (value instanceof PyTimeDelta) {
                    return new PyTimeDelta(((PyTimeDelta) value).micros.abs());
                }
            }
            if ("bool".equals(name) && kwargs.isEmpty()) {
                return truthy(interp, value, line);
            }
            if ("len".equals(name) && kwargs.isEmpty()) {
                return (long) lengthOf(interp, value, line);
            }
            if ("type".equals(name) && kwargs.isEmpty()) {
                return typeOf(value);
            }
        }
        if ("round".equals(name) && !args.isEmpty()
                && (args.get(0) instanceof PyFraction
                        || args.get(0) instanceof PyDecimal)) {
            needArgsRange(name, args, 1, 2, line);
            noKwargs(name, kwargs, line);
            if (args.get(0) instanceof PyDecimal) {
                return decimalMethod(interp, (PyDecimal) args.get(0),
                        "__round__",
                        args.size() == 2 ? singleArg(args.get(1)) : noArgs(),
                        noKwargs(), line);
            }
            PyFraction f = (PyFraction) args.get(0);
            double approx = f.num.doubleValue() / f.den.doubleValue();
            if (args.size() == 1 || args.get(1) == null) {
                return Math.round(approx);
            }
            long ndigits = strictLong(args.get(1), line, "ndigits");
            double factor = Math.pow(10, ndigits);
            return Math.round(approx * factor) / factor;
        }
        return NOT_HANDLED;
    }

    private static Object nativeMethodCall(Interp interp, Object receiver,
                                           String name, List<Object> args,
                                           Map<String, Object> kwargs,
                                           int line) {
        Object result;
        if (receiver instanceof String) {
            result = extraStrMethod(interp, (String) receiver, name, args,
                    kwargs, line);
        } else if (isNativeValue(receiver)
                || receiver instanceof PyNamedTuple
                || receiver instanceof Long || receiver instanceof Double
                || receiver instanceof Boolean || receiver instanceof PySet
                || receiver instanceof PyDict) {
            result = nativeMethod(interp, receiver, name, args, kwargs, line);
        } else {
            return NOT_HANDLED;
        }
        if (result == NOT_HANDLED) {
            if (receiver instanceof PyDict) {
                return dictMethod(interp, (PyDict) receiver, name, args, kwargs,
                        line);
            }
            if (receiver instanceof PyList) {
                Object r = listMethod(interp, (PyList) receiver, name, args,
                        kwargs, line);
                if (receiver instanceof PyDeque) trimDeque((PyDeque) receiver);
                return r;
            }
            if (receiver instanceof PyTuple) {
                return tupleMethod(interp, (PyTuple) receiver, name, args, kwargs,
                        line);
            }
            throw new MiniError(line, "AttributeError",
                    "النوع " + typeName(receiver) + " ليس فيه «" + name + "»");
        }
        return result;
    }

}
