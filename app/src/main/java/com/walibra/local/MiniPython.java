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
 * in-memory virtual file only), and safe simulated imports of math, random
 * (deterministically seeded), statistics and time (virtual clock; sleep()
 * never really sleeps). Builtins include len, range, enumerate, zip, sorted,
 * reversed, min, max, sum, any, all, map, filter, iter, next, isinstance,
 * type, str/int/float/bool/list/dict/set/tuple, abs, round, repr, chr, ord,
 * divmod, pow, format, callable, getattr/hasattr/setattr and the common
 * exception types.
 *
 * Not supported (reported as an Arabic error, never silently mis-run):
 * imports other than the four simulated modules, real files/network,
 * triple-quoted strings, decorators, async/yield, multiple inheritance.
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

    private static final class PyList {
        final List<Object> items = new ArrayList<Object>();
        PyList() { }
        PyList(List<Object> src) { items.addAll(src); }
    }

    private static final class PyTuple {
        final List<Object> items;
        PyTuple(List<Object> src) { items = new ArrayList<Object>(src); }
    }

    private static final class PyDict {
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
                "OverflowError", "FileNotFoundError", "OSError", "NotImplementedError"};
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
        if (v instanceof PyInstance) return ((PyInstance) v).klass;
        PyType t = TYPES.get(typeName(v));
        return t == null ? TYPES.get("object") : t;
    }

    private static boolean truthy(Interp interp, Object v, int line) {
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
        if (v instanceof PyList) snapshot = ((PyList) v).items; // live, like Python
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
        if (id.startsWith("method:")) {
            return callBuiltinMethod(interp, fn.receiver, id.substring(7), args, kwargs, line);
        }
        int dot = id.indexOf('.');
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
            if ("list".equals(tn)) return v instanceof PyList;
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
        return "math".equals(name) || "random".equals(name)
                || "statistics".equals(name) || "time".equals(name);
    }

    private static PyModule getModule(Interp interp, String name, int line) {
        if (!isAllowedModule(name)) {
            throw new MiniError(line, "ModuleNotFoundError",
                    "استيراد «" + name + "» غير مدعومة في هذا المفسر الجزئي؛ "
                            + "المدعوم فقط: math و random و statistics و time (محاكاة آمنة)");
        }
        PyModule module = interp.modules.get(name);
        if (module != null) return module;
        module = new PyModule(name);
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
                    "isfinite", "isinf", "isnan", "isclose", "dist", "prod", "fsum");
        } else if ("random".equals(name)) {
            addModuleFns(module, "seed", "random", "randint", "randrange", "uniform",
                    "choice", "choices", "shuffle", "sample", "gauss", "getrandbits");
        } else if ("statistics".equals(name)) {
            addModuleFns(module, "mean", "fmean", "median", "median_low", "median_high",
                    "mode", "multimode", "stdev", "pstdev", "variance", "pvariance",
                    "harmonic_mean", "geometric_mean");
        } else if ("time".equals(name)) {
            addModuleFns(module, "time", "monotonic", "perf_counter", "process_time",
                    "sleep");
        }
        interp.modules.put(name, module);
        return module;
    }

    private static void addModuleFns(PyModule module, String... names) {
        for (String n : names) {
            module.members.put(n, new BuiltinFn(module.name + "." + n, n, null));
        }
    }

    private static double numericArg(Object v, int line, String what) {
        if (!isNumber(v)) {
            throw new MiniError(line, "TypeError", what + " يجب أن يكون عددًا");
        }
        return toDouble(v);
    }

    private static Object callModuleFunction(Interp interp, String module, String name,
                                             List<Object> args, Map<String, Object> kwargs,
                                             int line) {
        if ("math".equals(module)) return mathFunction(interp, name, args, kwargs, line);
        if ("random".equals(module)) return randomFunction(interp, name, args, kwargs, line);
        if ("statistics".equals(module)) return statisticsFunction(interp, name, args, kwargs, line);
        if ("time".equals(module)) return timeFunction(interp, name, args, kwargs, line);
        throw new MiniError(line, "ModuleNotFoundError", "وحدة غير مدعومة: " + module);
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
                env.assign(imp[1], getModule(interp, imp[0], line), line);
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
                throw new MiniError(no, "SyntaxError",
                        "المزخرفات (decorators) غير مدعومة في هذا المفسر الجزئي");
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
                String alias = asAt > 0 ? item.substring(asAt + 2).trim() : module;
                if (module.contains(".")) {
                    throw new MiniError(no, "SyntaxError",
                            "استيراد «" + module + "» غير مدعومة في هذا المفسر الجزئي؛ "
                                    + "المدعوم فقط: math و random و statistics و time");
                }
                if (!isName(module) || !isName(alias) || isKeyword(alias)) {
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
            if (module.contains(".")) {
                throw new MiniError(no, "SyntaxError",
                        "استيراد «" + module + "» غير مدعومة في هذا المفسر الجزئي؛ "
                                + "المدعوم فقط: math و random و statistics و time");
            }
            if (!isName(module)) {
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
            if ((c == 'f' || c == 'F' || c == 'r' || c == 'R')
                    && i + 1 < s.length()
                    && (s.charAt(i + 1) == '\'' || s.charAt(i + 1) == '"'
                            || ((s.charAt(i + 1) == 'f' || s.charAt(i + 1) == 'F'
                                    || s.charAt(i + 1) == 'r' || s.charAt(i + 1) == 'R')
                                    && i + 2 < s.length()
                                    && (s.charAt(i + 2) == '\'' || s.charAt(i + 2) == '"')))) {
                prefixLen = (s.charAt(i + 1) == '\'' || s.charAt(i + 1) == '"') ? 1 : 2;
                String prefix = s.substring(i, i + prefixLen).toLowerCase();
                isFString = prefix.contains("f");
                isRaw = prefix.contains("r");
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
                    return new Literal(sb.toString(), line);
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
}
