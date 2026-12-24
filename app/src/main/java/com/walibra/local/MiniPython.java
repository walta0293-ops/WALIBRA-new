package com.walibra.local;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MiniPython: a small, safe, partial interpreter for a subset of Python 3,
 * written in pure Java (no Android APIs, no file/network/reflection access).
 *
 * Supported:
 *   print(...), variable assignment and augmented assignment (+=, -=, ...),
 *   arithmetic + - * / // % ** with parentheses and Python precedence,
 *   comparisons == != &lt; &lt;= &gt; &gt;=, and / or / not,
 *   simple strings ('...' or "...") with concatenation and repetition,
 *   simple f-strings f"...{expr}...", comments with #,
 *   if / elif / else by indentation, for x in range(...) (also over a string),
 *   while, break, continue, pass,
 *   def with parameters, defaults and return (including recursion),
 *   builtins: print, len, str, int, float, bool, abs, min, max, round, type.
 *
 * Not supported (reported as an Arabic error, never silently mis-run):
 *   import, classes, lists/dicts/sets/tuples, indexing/slicing, try/except,
 *   lambda, input(), file or network access, chained comparisons,
 *   triple-quoted strings, keyword arguments.
 *
 * Safety limits: code size, executed steps, wall-clock time, output size,
 * loop iterations, recursion depth and string length are all bounded.
 *
 * {@link #run(String)} returns everything the program printed. On error it
 * returns the output produced so far followed by an Arabic error line of the
 * form "خطأ في السطر N: ...". It never throws.
 */
public final class MiniPython {

    public static final int MAX_CODE_CHARS = 20000;
    public static final int MAX_STEPS = 100000;
    public static final long MAX_TIME_MS = 2000;
    public static final int MAX_OUTPUT_CHARS = 10000;
    public static final int MAX_LOOP_ITERATIONS = 10000;
    public static final int MAX_CALL_DEPTH = 64;
    public static final int MAX_STRING_CHARS = 10000;

    private MiniPython() { }

    /** Runs {@code code} and returns its printed output (plus an Arabic error line on failure). */
    public static String run(String code) {
        Interp interp = new Interp();
        if (code == null || code.trim().isEmpty()) {
            return code == null ? "خطأ: لا يوجد كود لتشغيله\n" : "";
        }
        if (code.length() > MAX_CODE_CHARS) {
            return "خطأ: الكود أطول من الحد المسموح (" + MAX_CODE_CHARS + " حرف)\n";
        }
        try {
            List<Line> lines = preprocess(code);
            Parser parser = new Parser(lines);
            List<Stmt> program = parser.parseProgram();
            Env global = new Env(null);
            interp.global = global;
            for (Stmt s : program) {
                s.exec(interp, global);
            }
        } catch (MiniError e) {
            appendError(interp.out, e);
        } catch (ReturnSignal r) {
            appendError(interp.out, new MiniError(r.line, "لا يمكن استخدام return خارج دالة"));
        } catch (BreakSignal b) {
            appendError(interp.out, new MiniError(b.line, "لا يمكن استخدام break خارج حلقة"));
        } catch (ContinueSignal c) {
            appendError(interp.out, new MiniError(c.line, "لا يمكن استخدام continue خارج حلقة"));
        } catch (StackOverflowError e) {
            appendError(interp.out, new MiniError(0, "تجاوز حد عمق الاستدعاء (تكرار ذاتي عميق جدًا)"));
        } catch (RuntimeException e) {
            appendError(interp.out, new MiniError(0, "خطأ داخلي غير متوقع في المفسر"));
        }
        return interp.out.toString();
    }

    private static void appendError(StringBuilder out, MiniError e) {
        if (out.length() > MAX_OUTPUT_CHARS - 200) out.setLength(Math.max(0, MAX_OUTPUT_CHARS - 200));
        if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append('\n');
        if (e.line > 0) {
            out.append("خطأ في السطر ").append(e.line).append(": ").append(e.getMessage()).append('\n');
        } else {
            out.append("خطأ: ").append(e.getMessage()).append('\n');
        }
    }

    // ---------------------------------------------------------------- errors

    private static final class MiniError extends RuntimeException {
        final int line;
        MiniError(int line, String message) { super(message); this.line = line; }
    }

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

    private static final class Interp {
        final StringBuilder out = new StringBuilder();
        final Map<String, Function> functions = new HashMap<String, Function>();
        Env global;
        int steps = 0;
        int callDepth = 0;
        final long deadlineNanos = System.nanoTime() + MAX_TIME_MS * 1000000L;

        void step(int line) { step(line, 1); }
        void step(int line, int cost) {
            steps += Math.max(1, cost);
            if (steps > MAX_STEPS) {
                throw new MiniError(line, "تجاوز حد الخطوات المسموح (" + MAX_STEPS + ")، ربما حلقة لا نهائية");
            }
            if ((steps & 255) < Math.max(1, cost) && System.nanoTime() > deadlineNanos) {
                throw new MiniError(line, "تجاوز حد الوقت المسموح (" + MAX_TIME_MS + " مللي ثانية)");
            }
        }

        void write(String s, int line) {
            if (out.length() + s.length() > MAX_OUTPUT_CHARS) {
                int room = MAX_OUTPUT_CHARS - out.length();
                if (room > 0) out.append(s.substring(0, room));
                throw new MiniError(line, "تجاوز حد المخرجات المسموح (" + MAX_OUTPUT_CHARS + " حرف)");
            }
            out.append(s);
        }
    }

    private static final class Env {
        final Map<String, Object> vars = new HashMap<String, Object>();
        final Env parent;
        Env(Env parent) { this.parent = parent; }

        Object get(String name, int line) {
            for (Env e = this; e != null; e = e.parent) {
                if (e.vars.containsKey(name)) return e.vars.get(name);
            }
            throw new MiniError(line, "المتغير «" + name + "» غير معرّف");
        }

        boolean has(String name) {
            for (Env e = this; e != null; e = e.parent) {
                if (e.vars.containsKey(name)) return true;
            }
            return false;
        }
    }

    private static final class Function {
        final String name;
        final List<String> params;
        final List<Expr> defaults; // parallel to params, null entry = required
        final List<Stmt> body;
        final int line;
        Function(String name, List<String> params, List<Expr> defaults, List<Stmt> body, int line) {
            this.name = name; this.params = params; this.defaults = defaults;
            this.body = body; this.line = line;
        }
    }

    // ------------------------------------------------------------- values

    private static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Long) return (Long) v != 0L;
        if (v instanceof Double) return (Double) v != 0.0;
        if (v instanceof String) return !((String) v).isEmpty();
        return true;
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
            if (d == Math.floor(d) && Double.isFinite(d) && d >= -9.223372036854776E18 && d < 9.223372036854776E18) return (long) d;
        }
        throw new MiniError(line, what + " يجب أن يكون عددًا صحيحًا");
    }

    private static String format(Object v) {
        if (v == null) return "None";
        if (v instanceof Boolean) return (Boolean) v ? "True" : "False";
        if (v instanceof Long) return v.toString();
        if (v instanceof Double) {
            double d = (Double) v;
            if (Double.isNaN(d)) return "nan";
            if (Double.isInfinite(d)) return d > 0 ? "inf" : "-inf";
            if (d == Math.floor(d) && Math.abs(d) < 1e16) return ((long) d) + ".0";
            return Double.toString(d);
        }
        return v.toString();
    }

    private static String typeName(Object v) {
        if (v == null) return "NoneType";
        if (v instanceof Boolean) return "bool";
        if (v instanceof Long) return "int";
        if (v instanceof Double) return "float";
        if (v instanceof String) return "str";
        return "object";
    }

    private static void checkStringLength(String s, int line) {
        if (s.length() > MAX_STRING_CHARS) {
            throw new MiniError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
        }
    }

    private static Object arithmetic(String op, Object a, Object b, int line) {
        if ("+".equals(op) && a instanceof String && b instanceof String) {
            String r = (String) a + (String) b;
            checkStringLength(r, line);
            return r;
        }
        if ("*".equals(op) && ((a instanceof String && isNumber(b)) || (b instanceof String && isNumber(a)))) {
            String s = a instanceof String ? (String) a : (String) b;
            Object nv = a instanceof String ? b : a;
            if (nv instanceof Double) throw new MiniError(line, "عدد تكرار النص يجب أن يكون عددًا صحيحًا");
            long n = toLong(nv, line, "عدد تكرار النص");
            if (n <= 0 || s.isEmpty()) return "";
            if (n > MAX_STRING_CHARS || s.length() * n > MAX_STRING_CHARS) {
                throw new MiniError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
            }
            StringBuilder sb = new StringBuilder();
            for (long i = 0; i < n; i++) sb.append(s);
            return sb.toString();
        }
        if (!isNumber(a) || !isNumber(b)) {
            throw new MiniError(line, "لا يمكن تنفيذ العملية " + op + " بين "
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
                    if (y == 0) throw new MiniError(line, "القسمة على صفر");
                    return Math.floorDiv(x, y);
                }
                if ("%".equals(op)) {
                    if (y == 0) throw new MiniError(line, "القسمة على صفر (باقي القسمة)");
                    return Math.floorMod(x, y);
                }
                if ("**".equals(op)) {
                    if (x == 0 && y < 0) throw new MiniError(line, "القسمة على صفر");
                    if (y < 0) return Math.pow(x, y);
                    if (x == 0) return 0L;
                    if (x == 1) return 1L;
                    if (x == -1) return (y % 2 == 0) ? 1L : -1L;
                    if (y > 63) throw new MiniError(line, "العدد كبير جدًا على هذا المفسر الجزئي");
                    long r = 1;
                    for (long i = 0; i < y; i++) r = Math.multiplyExact(r, x);
                    return r;
                }
            } catch (ArithmeticException e) {
                throw new MiniError(line, "العدد كبير جدًا على هذا المفسر الجزئي");
            }
        }
        double x = toDouble(a);
        double y = toDouble(b);
        if ("+".equals(op)) return x + y;
        if ("-".equals(op)) return x - y;
        if ("*".equals(op)) return x * y;
        if ("/".equals(op)) {
            if (y == 0.0) throw new MiniError(line, "القسمة على صفر");
            return x / y;
        }
        if ("//".equals(op)) {
            if (y == 0.0) throw new MiniError(line, "القسمة على صفر");
            return Math.floor(x / y);
        }
        if ("%".equals(op)) {
            if (y == 0.0) throw new MiniError(line, "القسمة على صفر (باقي القسمة)");
            return x - Math.floor(x / y) * y;
        }
        if ("**".equals(op)) { double r = Math.pow(x, y); if (Double.isNaN(r) && !Double.isNaN(x) && !Double.isNaN(y)) throw new MiniError(line, "نتيجة مركبة غير مدعومة"); return r; }
        throw new MiniError(line, "عملية غير مدعومة: " + op);
    }

    private static boolean valuesEqual(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (isNumber(a) && isNumber(b)) {
            if (!(a instanceof Double) && !(b instanceof Double)) {
                return toLong(a, 0, "العدد") == toLong(b, 0, "العدد");
            }
            return toDouble(a) == toDouble(b);
        }
        return a.equals(b);
    }

    private static int compareValues(Object a, Object b, int line) {
        if (isNumber(a) && isNumber(b)) {
            boolean aLong = !(a instanceof Double), bLong = !(b instanceof Double);
            if (aLong && bLong) return Long.compare(toLong(a, line, "العدد"), toLong(b, line, "العدد"));
            return Double.compare(toDouble(a), toDouble(b));
        }
        if (a instanceof String && b instanceof String) return ((String) a).compareTo((String) b);
        throw new MiniError(line, "لا يمكن مقارنة " + typeName(a) + " مع " + typeName(b));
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
        Object eval(Interp interp, Env env) { return env.get(name, line); }
    }

    private static final class Unary extends Expr {
        final String op; final Expr inner;
        Unary(String op, Expr inner, int line) { super(line); this.op = op; this.inner = inner; }
        Object eval(Interp interp, Env env) {
            interp.step(line);
            Object v = inner.eval(interp, env);
            if ("not".equals(op)) return !truthy(v);
            if (!isNumber(v)) throw new MiniError(line, "لا يمكن تطبيق " + op + " على " + typeName(v));
            if ("-".equals(op)) {
                if (v instanceof Double) return -(Double) v;
                try { return Math.negateExact(toLong(v, line, "العدد")); }
                catch (ArithmeticException e) { throw new MiniError(line, "العدد كبير جدًا"); }
            }
            return v instanceof Boolean ? toLong(v, line, "العدد") : v; // unary +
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
                return truthy(l) ? right.eval(interp, env) : l;
            }
            if ("or".equals(op)) {
                Object l = left.eval(interp, env);
                return truthy(l) ? l : right.eval(interp, env);
            }
            Object l = left.eval(interp, env);
            Object r = right.eval(interp, env);
            if ("==".equals(op)) return valuesEqual(l, r);
            if ("!=".equals(op)) return !valuesEqual(l, r);
            if ("<".equals(op)) return compareValues(l, r, line) < 0;
            if ("<=".equals(op)) return compareValues(l, r, line) <= 0;
            if (">".equals(op)) return compareValues(l, r, line) > 0;
            if (">=".equals(op)) return compareValues(l, r, line) >= 0;
            return arithmetic(op, l, r, line);
        }
    }

    private static final class FString extends Expr {
        final List<Object> parts; // String literals and Exprs
        FString(List<Object> parts, int line) { super(line); this.parts = parts; }
        Object eval(Interp interp, Env env) {
            StringBuilder sb = new StringBuilder();
            for (Object p : parts) {
                interp.step(line);
                String part = p instanceof Expr ? format(((Expr) p).eval(interp, env)) : (String) p;
                if (sb.length() + part.length() > MAX_STRING_CHARS) {
                    throw new MiniError(line, "تجاوز حد طول النص المسموح (" + MAX_STRING_CHARS + " حرف)");
                }
                sb.append(part);
            }
            return sb.toString();
        }
    }

    private static final class Call extends Expr {
        final String name;
        final List<Expr> args;
        Call(String name, List<Expr> args, int line) { super(line); this.name = name; this.args = args; }

        Object eval(Interp interp, Env env) {
            interp.step(line);
            Function fn = interp.functions.get(name);
            if (fn != null) return callUser(interp, env, fn);
            if (isBuiltin(name)) return callBuiltin(interp, env);
            if (env.has(name)) throw new MiniError(line, "«" + name + "» ليس دالة قابلة للاستدعاء");
            throw new MiniError(line, "الدالة «" + name + "» غير معرّفة");
        }

        private Object callUser(Interp interp, Env env, Function fn) {
            if (args.size() > fn.params.size()) {
                throw new MiniError(line, "الدالة «" + name + "» تأخذ " + fn.params.size()
                        + " وسيطًا كحد أقصى، ووصلها " + args.size());
            }
            if (interp.callDepth >= MAX_CALL_DEPTH) {
                throw new MiniError(line, "تجاوز حد عمق الاستدعاء (" + MAX_CALL_DEPTH + ")، ربما تكرار ذاتي لا نهائي");
            }
            Env local = new Env(interp.global);
            interp.callDepth++;
            try {
                for (int i = 0; i < fn.params.size(); i++) {
                    if (i < args.size()) {
                        local.vars.put(fn.params.get(i), args.get(i).eval(interp, env));
                    } else if (fn.defaults.get(i) != null) {
                        local.vars.put(fn.params.get(i), fn.defaults.get(i).eval(interp, interp.global));
                    } else {
                        throw new MiniError(line, "ينقص وسيط «" + fn.params.get(i) + "» عند استدعاء «" + name + "»");
                    }
                }
                for (Stmt s : fn.body) s.exec(interp, local);
            } catch (ReturnSignal r) {
                return r.value;
            } catch (BreakSignal b) {
                throw new MiniError(b.line, "لا يمكن استخدام break خارج حلقة داخل الدالة");
            } catch (ContinueSignal c) {
                throw new MiniError(c.line, "لا يمكن استخدام continue خارج حلقة داخل الدالة");
            } finally {
                interp.callDepth--;
            }
            return null;
        }

        private Object callBuiltin(Interp interp, Env env) {
            List<Object> vals = new ArrayList<Object>();
            for (Expr a : args) vals.add(a.eval(interp, env));

            if ("print".equals(name)) {
                for (int i = 0; i < vals.size(); i++) {
                    interp.step(line);
                    if (i > 0) interp.write(" ", line);
                    interp.write(format(vals.get(i)), line);
                }
                interp.write("\n", line);
                return null;
            }
            if ("input".equals(name)) {
                throw new MiniError(line, "input() غير مدعومة في هذا المفسر الجزئي");
            }
            if ("range".equals(name)) {
                throw new MiniError(line, "range() مدعومة فقط داخل حلقة for في هذا المفسر الجزئي");
            }
            if ("len".equals(name)) {
                need(vals, 1);
                if (vals.get(0) instanceof String) { String str = (String) vals.get(0); return (long) str.codePointCount(0, str.length()); }
                throw new MiniError(line, "len() تعمل على النصوص فقط في هذا المفسر الجزئي");
            }
            if ("str".equals(name)) {
                need(vals, 1);
                return format(vals.get(0));
            }
            if ("bool".equals(name)) {
                need(vals, 1);
                return truthy(vals.get(0));
            }
            if ("type".equals(name)) {
                need(vals, 1);
                return "<class '" + typeName(vals.get(0)) + "'>";
            }
            if ("int".equals(name)) {
                need(vals, 1);
                Object v = vals.get(0);
                if (v instanceof String) {
                    try { return Long.parseLong(((String) v).trim()); }
                    catch (NumberFormatException e) {
                        String shown = ((String) v).length() > 40 ? ((String) v).substring(0, 40) + "…" : (String) v; throw new MiniError(line, "لا يمكن تحويل النص «" + shown + "» إلى عدد صحيح");
                    }
                }
                if (isNumber(v)) {
                    double d = toDouble(v);
                    if (!Double.isFinite(d) || d >= 9.223372036854776E18 || d < -9.223372036854776E18) {
                        throw new MiniError(line, "العدد خارج نطاق الأعداد الصحيحة المدعومة");
                    }
                    return (long) d;
                }
                throw new MiniError(line, "لا يمكن تحويل " + typeName(v) + " إلى عدد صحيح");
            }
            if ("float".equals(name)) {
                need(vals, 1);
                Object v = vals.get(0);
                if (v instanceof String) {
                    try { return Double.parseDouble(((String) v).trim()); }
                    catch (NumberFormatException e) {
                        throw new MiniError(line, "لا يمكن تحويل النص «" + v + "» إلى عدد عشري");
                    }
                }
                if (isNumber(v)) return toDouble(v);
                throw new MiniError(line, "لا يمكن تحويل " + typeName(v) + " إلى عدد عشري");
            }
            if ("abs".equals(name)) {
                need(vals, 1);
                Object v = vals.get(0);
                if (!isNumber(v)) throw new MiniError(line, "abs() تعمل على الأعداد فقط");
                if (v instanceof Double) return Math.abs((Double) v);
                long lv = toLong(v, line, "العدد"); if (lv == Long.MIN_VALUE) throw new MiniError(line, "العدد كبير جدًا"); return Math.abs(lv);
            }
            if ("round".equals(name)) {
                if (vals.size() < 1 || vals.size() > 2 || !isNumber(vals.get(0))) {
                    throw new MiniError(line, "round() تأخذ عددًا وعدد خانات اختياريًا");
                }
                double d = toDouble(vals.get(0));
                if (vals.size() == 1) return (long) Math.rint(d);
                long digits = Math.max(-15, Math.min(15, toLong(vals.get(1), line, "عدد الخانات")));
                double factor = Math.pow(10, digits);
                return Math.rint(d * factor) / factor;
            }
            if ("min".equals(name) || "max".equals(name)) {
                if (vals.isEmpty()) throw new MiniError(line, name + "() تحتاج وسيطًا واحدًا على الأقل");
                List<Object> items = vals;
                if (vals.size() == 1) {
                    if (!(vals.get(0) instanceof String)) throw new MiniError(line, name + "() بوسيط واحد تعمل على النصوص فقط هنا");
                    String str = (String) vals.get(0);
                    if (str.isEmpty()) throw new MiniError(line, name + "() على نص فارغ");
                    List<Object> cpItems = new ArrayList<Object>();
                    str.codePoints().forEach(cp -> cpItems.add(new String(Character.toChars(cp))));
                    items = cpItems;
                }
                Object best = items.get(0);
                for (int i = 1; i < items.size(); i++) {
                    interp.step(line, 1 + (items.get(i) instanceof String ? ((String) items.get(i)).length() / 100 : 0));
                    int c = compareValues(items.get(i), best, line);
                    if (("min".equals(name) && c < 0) || ("max".equals(name) && c > 0)) best = items.get(i);
                }
                return best;
            }
            throw new MiniError(line, "الدالة «" + name + "» غير مدعومة في هذا المفسر الجزئي");
        }

        private void need(List<Object> vals, int n) {
            if (vals.size() != n) {
                throw new MiniError(line, name + "() تأخذ " + n + " وسيطًا، ووصلها " + vals.size());
            }
        }
    }

    private static boolean isBuiltin(String name) {
        return "print".equals(name) || "len".equals(name) || "str".equals(name)
                || "int".equals(name) || "float".equals(name) || "bool".equals(name)
                || "abs".equals(name) || "min".equals(name) || "max".equals(name)
                || "round".equals(name) || "type".equals(name)
                || "range".equals(name) || "input".equals(name);
    }

    // ----------------------------------------------------------- statements

    private static abstract class Stmt {
        final int line;
        Stmt(int line) { this.line = line; }
        abstract void exec(Interp interp, Env env);
    }

    private static final class BlockStmt extends Stmt {
        final List<Stmt> stmts;
        BlockStmt(List<Stmt> stmts, int line) { super(line); this.stmts = stmts; }
        void exec(Interp interp, Env env) {
            for (Stmt s : stmts) s.exec(interp, env);
        }
    }

    private static final class ExprStmt extends Stmt {
        final Expr expr;
        ExprStmt(Expr expr, int line) { super(line); this.expr = expr; }
        void exec(Interp interp, Env env) { interp.step(line); expr.eval(interp, env); }
    }

    private static final class AssignStmt extends Stmt {
        final String name; final String augOp; final Expr expr; // augOp null = plain =
        AssignStmt(String name, String augOp, Expr expr, int line) {
            super(line); this.name = name; this.augOp = augOp; this.expr = expr;
        }
        void exec(Interp interp, Env env) {
            interp.step(line);
            Object value = expr.eval(interp, env);
            if (augOp != null) {
                value = arithmetic(augOp, env.get(name, line), value, line);
            }
            env.vars.put(name, value);
            interp.functions.remove(name);
        }
    }

    private static final class IfStmt extends Stmt {
        final List<Expr> conditions; // null entry = else branch
        final List<List<Stmt>> bodies;
        IfStmt(List<Expr> conditions, List<List<Stmt>> bodies, int line) {
            super(line); this.conditions = conditions; this.bodies = bodies;
        }
        void exec(Interp interp, Env env) {
            for (int i = 0; i < conditions.size(); i++) {
                interp.step(line);
                Expr cond = conditions.get(i);
                if (cond == null || truthy(cond.eval(interp, env))) {
                    for (Stmt s : bodies.get(i)) s.exec(interp, env);
                    return;
                }
            }
        }
    }

    private static final class WhileStmt extends Stmt {
        final Expr condition; final List<Stmt> body;
        WhileStmt(Expr condition, List<Stmt> body, int line) {
            super(line); this.condition = condition; this.body = body;
        }
        void exec(Interp interp, Env env) {
            int iterations = 0;
            while (truthy(condition.eval(interp, env))) {
                interp.step(line);
                if (++iterations > MAX_LOOP_ITERATIONS) {
                    throw new MiniError(line, "تجاوز حد تكرار الحلقة المسموح (" + MAX_LOOP_ITERATIONS + " مرة)");
                }
                try {
                    for (Stmt s : body) s.exec(interp, env);
                } catch (BreakSignal b) {
                    return;
                } catch (ContinueSignal c) {
                    // next iteration
                }
            }
        }
    }

    private static final class ForStmt extends Stmt {
        final String varName; final Expr iterable; final List<Stmt> body;
        ForStmt(String varName, Expr iterable, List<Stmt> body, int line) {
            super(line); this.varName = varName; this.iterable = iterable; this.body = body;
        }
        void exec(Interp interp, Env env) {
            int iterations = 0;
            if (iterable instanceof Call && "range".equals(((Call) iterable).name)
                    && !interp.functions.containsKey("range")) {
                List<Expr> a = ((Call) iterable).args;
                if (a.size() < 1 || a.size() > 3) {
                    throw new MiniError(line, "range() تأخذ من وسيط إلى ثلاثة وسائط");
                }
                long start = a.size() == 1 ? 0 : strictLong(a.get(0).eval(interp, env));
                long stop = strictLong(a.get(a.size() == 1 ? 0 : 1).eval(interp, env));
                long step = a.size() == 3 ? strictLong(a.get(2).eval(interp, env)) : 1;
                if (step == 0) throw new MiniError(line, "خطوة range لا يمكن أن تكون صفرًا");
                long i = start;
                while (step > 0 ? i < stop : i > stop) {
                    if (++iterations > MAX_LOOP_ITERATIONS) {
                        throw new MiniError(line, "تجاوز حد تكرار الحلقة المسموح (" + MAX_LOOP_ITERATIONS + " مرة)");
                    }
                    interp.step(line);
                    env.vars.put(varName, i);
                    try {
                        for (Stmt s : body) s.exec(interp, env);
                    } catch (BreakSignal b) { return; }
                      catch (ContinueSignal c) { /* next */ }
                    if (step > 0 && i > Long.MAX_VALUE - step) break;
                    if (step < 0 && i < Long.MIN_VALUE - step) break;
                    i += step;
                }
                return;
            }
            Object v = iterable.eval(interp, env);
            if (!(v instanceof String)) {
                throw new MiniError(line, "حلقة for تدعم range(...) والنصوص فقط في هذا المفسر الجزئي");
            }
            String str = (String) v;
            for (int off = 0; off < str.length(); ) {
                int cp = str.codePointAt(off);
                off += Character.charCount(cp);
                if (++iterations > MAX_LOOP_ITERATIONS) {
                    throw new MiniError(line, "تجاوز حد تكرار الحلقة المسموح (" + MAX_LOOP_ITERATIONS + " مرة)");
                }
                interp.step(line);
                env.vars.put(varName, new String(Character.toChars(cp)));
                try {
                    for (Stmt s : body) s.exec(interp, env);
                } catch (BreakSignal b) { return; }
                  catch (ContinueSignal c) { /* next */ }
            }
        }
        private long strictLong(Object v) {
            if (v instanceof Double) throw new MiniError(line, "وسائط range يجب أن تكون أعدادًا صحيحة");
            return toLong(v, line, "وسيط range");
        }
    }

    private static final class DefStmt extends Stmt {
        final Function fn;
        DefStmt(Function fn, int line) { super(line); this.fn = fn; }
        void exec(Interp interp, Env env) {
            interp.step(line);
            interp.functions.put(fn.name, fn);
            interp.global.vars.remove(fn.name);
        }
    }

    private static final class ReturnStmt extends Stmt {
        final Expr expr; // may be null
        ReturnStmt(Expr expr, int line) { super(line); this.expr = expr; }
        void exec(Interp interp, Env env) {
            interp.step(line);
            throw new ReturnSignal(expr == null ? null : expr.eval(interp, env), line);
        }
    }

    private static final class FlowStmt extends Stmt {
        final String kind; // break / continue / pass
        FlowStmt(String kind, int line) { super(line); this.kind = kind; }
        void exec(Interp interp, Env env) {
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
        if (code.contains("\"\"\"") || code.contains("'''")) {
            throw new MiniError(0, "النصوص الثلاثية غير مدعومة في هذا المفسر الجزئي");
        }
        String[] rawLines = code.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<Line> lines = new ArrayList<Line>();
        int i = 0;
        while (i < rawLines.length) {
            int startNo = i + 1;
            String text = rawLines[i].replace("\t", "    ");
            // Join continuation lines: open parentheses or trailing backslash.
            while ((parenDepth(text) > 0 || stripComment(text).trim().endsWith("\\"))
                    && i + 1 < rawLines.length) {
                String trimmed = stripComment(text).trim();
                if (trimmed.endsWith("\\")) {
                    text = text.substring(0, text.lastIndexOf('\\'));
                }
                i++;
                text = text + " " + rawLines[i].replace("\t", "    ").trim();
            }
            i++;
            String noComment = stripComment(text);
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

    /** Removes a # comment that is outside any string literal. */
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

    private static int parenDepth(String s) {
        String t = stripComment(s);
        char quote = 0;
        int depth = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth--;
        }
        return depth;
    }

    /** Index of the first top-level (outside strings/parens) occurrence of target, or -1. */
    private static int topLevelIndexOf(String s, char target) {
        char quote = 0;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth--;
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
            else if (c == '(' || c == '[') depth++;
            else if (c == ')' || c == ']') depth--;
            else if (c == delimiter && depth == 0) {
                parts.add(s.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(s.substring(start));
        return parts;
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
                "global", "nonlocal", "del", "assert", "raise", "yield", "async", "await", "as", "is"};
        for (String k : kw) if (k.equals(s)) return true;
        return false;
    }

    // --------------------------------------------------------------- parser

    private static final class Parser {
        final List<Line> lines;
        int idx = 0;
        Parser(List<Line> lines) { this.lines = lines; }

        List<Stmt> parseProgram() {
            if (lines.isEmpty()) return new ArrayList<Stmt>();
            List<Stmt> stmts = parseBlock(lines.get(0).indent);
            if (idx < lines.size()) {
                throw new MiniError(lines.get(idx).no, "مسافة بادئة غير متوقعة");
            }
            return stmts;
        }

        private List<Stmt> parseBlock(int indent) {
            List<Stmt> stmts = new ArrayList<Stmt>();
            while (idx < lines.size()) {
                Line l = lines.get(idx);
                if (l.indent < indent) break;
                if (l.indent > indent) {
                    throw new MiniError(l.no, "مسافة بادئة زائدة غير متوقعة، راجع محاذاة هذا السطر");
                }
                stmts.add(parseStatement());
            }
            return stmts;
        }

        /** Body of if/for/while/def: inline suite after ':' or an indented block. */
        private List<Stmt> parseBody(Line header, String inline) {
            if (inline != null && !inline.trim().isEmpty()) {
                List<Stmt> one = new ArrayList<Stmt>();
                one.add(parseStatementText(inline.trim(), header.no, header.indent + 4));
                return one;
            }
            if (idx >= lines.size() || lines.get(idx).indent <= header.indent) {
                throw new MiniError(header.no, "يُتوقع كتلة مُزاحة بمسافات بعد هذا السطر");
            }
            return parseBlock(lines.get(idx).indent);
        }

        private Stmt parseStatement() {
            Line l = lines.get(idx);
            idx++;
            return parseStatementText(l.text, l.no, l.indent);
        }

        private Stmt parseStatementText(String text, int no, int indent) {
            String first = firstWord(text);

            if ("if".equals(first)) return parseIf(text, no, indent);
            if ("elif".equals(first) || "else".equals(first)) {
                throw new MiniError(no, "«" + first + "» دون «if» مطابقة قبلها");
            }
            if ("while".equals(first)) {
                String[] h = splitHeader(text, no);
                String condText = h[0].substring("while".length()).trim();
                if (condText.isEmpty()) throw new MiniError(no, "ينقص شرط حلقة while");
                Expr cond = parseExpr(condText, no);
                List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
                return new WhileStmt(cond, body, no);
            }
            if ("for".equals(first)) {
                String[] h = splitHeader(text, no);
                String head = h[0].trim();
                // for <name> in <expr>
                String rest = head.substring("for".length()).trim();
                int sp = indexOfWhitespace(rest);
                if (sp < 0) throw new MiniError(no, "صيغة for غير صحيحة، مثال: for i in range(5):");
                String var = rest.substring(0, sp);
                String afterVar = rest.substring(sp).trim();
                if (!isName(var) || isKeyword(var) || !afterVar.startsWith("in ")
                        && !afterVar.equals("in")) {
                    throw new MiniError(no, "صيغة for غير صحيحة، مثال: for i in range(5):");
                }
                String iterText = afterVar.substring(2).trim();
                if (iterText.isEmpty()) throw new MiniError(no, "ينقص ما تدور عليه حلقة for");
                Expr iterable = parseExpr(iterText, no);
                List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
                return new ForStmt(var, iterable, body, no);
            }
            if ("def".equals(first)) return parseDef(text, no, indent);
            if ("return".equals(first)) {
                String rest = text.substring("return".length()).trim();
                return new ReturnStmt(rest.isEmpty() ? null : parseExpr(rest, no), no);
            }
            if ("break".equals(text) || "continue".equals(text) || "pass".equals(text)) {
                return new FlowStmt(text, no);
            }
            if (isUnsupportedKeyword(first)) {
                throw new MiniError(no, "«" + first + "» غير مدعومة في هذا المفسر الجزئي");
            }

            // Simple statements separated by ';'
            List<String> parts = splitTopLevel(text, ';');
            if (parts.size() > 1) {
                List<Stmt> stmts = new ArrayList<Stmt>();
                for (String p : parts) {
                    if (!p.trim().isEmpty()) stmts.add(parseStatementText(p.trim(), no, indent));
                }
                return new BlockStmt(stmts, no);
            }

            // Augmented assignment: name op= expr
            int augAt = augmentedAssignIndex(text);
            if (augAt > 0) {
                String lhs = text.substring(0, augAt).trim();
                String op = text.substring(augAt, text.indexOf('=', augAt));
                String rhs = text.substring(text.indexOf('=', augAt) + 1).trim();
                if (!isName(lhs) || isKeyword(lhs)) {
                    throw new MiniError(no, "الإسناد يكون لمتغير واحد فقط في هذا المفسر الجزئي");
                }
                if (rhs.isEmpty()) throw new MiniError(no, "ينقص التعبير بعد علامة الإسناد");
                return new AssignStmt(lhs, op, parseExpr(rhs, no), no);
            }

            // Plain assignment: name = expr  (single top-level '=')
            int eq = assignmentIndex(text);
            if (eq > 0) {
                String lhs = text.substring(0, eq).trim();
                String rhs = text.substring(eq + 1).trim();
                if (!isName(lhs) || isKeyword(lhs)) {
                    throw new MiniError(no, "الإسناد يكون لمتغير واحد فقط في هذا المفسر الجزئي");
                }
                if (rhs.isEmpty()) throw new MiniError(no, "ينقص التعبير بعد علامة الإسناد");
                return new AssignStmt(lhs, null, parseExpr(rhs, no), no);
            }

            return new ExprStmt(parseExpr(text, no), no);
        }

        private Stmt parseIf(String text, int no, int indent) {
            List<Expr> conditions = new ArrayList<Expr>();
            List<List<Stmt>> bodies = new ArrayList<List<Stmt>>();
            String[] h = splitHeader(text, no);
            String condText = h[0].substring("if".length()).trim();
            if (condText.isEmpty()) throw new MiniError(no, "ينقص شرط if");
            conditions.add(parseExpr(condText, no));
            bodies.add(parseBody(new Line(indent, text, no), h[1]));

            while (idx < lines.size() && lines.get(idx).indent == indent) {
                Line next = lines.get(idx);
                String w = firstWord(next.text);
                if ("elif".equals(w)) {
                    idx++;
                    String[] eh = splitHeader(next.text, next.no);
                    String ec = eh[0].substring("elif".length()).trim();
                    if (ec.isEmpty()) throw new MiniError(next.no, "ينقص شرط elif");
                    conditions.add(parseExpr(ec, next.no));
                    bodies.add(parseBody(next, eh[1]));
                } else if ("else".equals(w)) {
                    idx++;
                    String[] eh = splitHeader(next.text, next.no);
                    if (!eh[0].trim().equals("else")) {
                        throw new MiniError(next.no, "صيغة else غير صحيحة، تُكتب: else:");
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

        private Stmt parseDef(String text, int no, int indent) {
            String[] h = splitHeader(text, no);
            String head = h[0].trim();
            int open = head.indexOf('(');
            int close = head.lastIndexOf(')');
            if (open < 0 || close < open) {
                throw new MiniError(no, "صيغة def غير صحيحة، مثال: def add(a, b):");
            }
            String name = head.substring("def".length(), open).trim();
            if (!isName(name) || isKeyword(name)) {
                throw new MiniError(no, "اسم الدالة «" + name + "» غير صالح");
            }
            String paramsText = head.substring(open + 1, close).trim();
            List<String> params = new ArrayList<String>();
            List<Expr> defaults = new ArrayList<Expr>();
            boolean seenDefault = false;
            if (!paramsText.isEmpty()) {
                for (String p : splitTopLevel(paramsText, ',')) {
                    String part = p.trim();
                    if (part.isEmpty()) continue;
                    int eq = assignmentIndex(part);
                    String pname = (eq > 0 ? part.substring(0, eq) : part).trim();
                    if (!isName(pname) || isKeyword(pname)) {
                        throw new MiniError(no, "اسم الوسيط «" + pname + "» غير صالح");
                    }
                    if (params.contains(pname)) {
                        throw new MiniError(no, "الوسيط «" + pname + "» مكرر في تعريف الدالة");
                    }
                    params.add(pname);
                    if (eq > 0) {
                        seenDefault = true;
                        defaults.add(parseExpr(part.substring(eq + 1).trim(), no));
                    } else {
                        if (seenDefault) {
                            throw new MiniError(no, "الوسيط بلا قيمة افتراضية لا يأتي بعد وسيط له قيمة افتراضية");
                        }
                        defaults.add(null);
                    }
                }
            }
            List<Stmt> body = parseBody(new Line(indent, text, no), h[1]);
            return new DefStmt(new Function(name, params, defaults, body, no), no);
        }

        /** Splits "header: inline" at the first top-level colon. */
        private String[] splitHeader(String text, int no) {
            int colon = topLevelIndexOf(text, ':');
            if (colon < 0) {
                throw new MiniError(no, "ينقص «:» في نهاية هذا السطر");
            }
            return new String[]{text.substring(0, colon), text.substring(colon + 1)};
        }

        private static String firstWord(String text) {
            int i = 0;
            while (i < text.length()
                    && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i++;
            return text.substring(0, i);
        }

        private static int indexOfWhitespace(String s) {
            for (int i = 0; i < s.length(); i++) {
                if (Character.isWhitespace(s.charAt(i))) return i;
            }
            return -1;
        }

        private static boolean isUnsupportedKeyword(String w) {
            String[] kw = {"import", "from", "class", "try", "except", "finally", "with",
                    "lambda", "global", "nonlocal", "del", "assert", "raise", "yield",
                    "async", "await"};
            for (String k : kw) if (k.equals(w)) return true;
            return false;
        }

        /** Index of a top-level plain '=' (not ==, <=, >=, !=, += ...), or -1. */
        private static int assignmentIndex(String s) {
            char quote = 0;
            int depth = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (c == '=' && depth == 0) {
                    char prev = i > 0 ? s.charAt(i - 1) : 0;
                    char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
                    if (next == '=' || prev == '=' || prev == '!' || prev == '<' || prev == '>'
                            || prev == '+' || prev == '-' || prev == '*' || prev == '/' || prev == '%') {
                        continue;
                    }
                    return i;
                }
            }
            return -1;
        }

        /** Start index of the operator in "name op= ...", or -1. */
        private static int augmentedAssignIndex(String s) {
            String[] ops = {"**=", "//=", "+=", "-=", "*=", "/=", "%="};
            char quote = 0;
            int depth = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quote != 0) {
                    if (c == '\\') i++;
                    else if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (depth == 0) {
                    for (String op : ops) {
                        if (s.startsWith(op, i)) {
                            // make sure this is not a comparison like a == b handled elsewhere
                            return i;
                        }
                    }
                }
            }
            return -1;
        }

        private Expr parseExpr(String text, int no) {
            ExprParser ep = new ExprParser(tokenize(text, no), no);
            Expr e = ep.parseOr();
            ep.expectEnd();
            return e;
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

            // f-string
            if ((c == 'f' || c == 'F') && i + 1 < s.length()
                    && (s.charAt(i + 1) == '\'' || s.charAt(i + 1) == '"')) {
                char q = s.charAt(i + 1);
                int j = i + 2;
                StringBuilder raw = new StringBuilder();
                boolean closed = false;
                while (j < s.length()) {
                    char d = s.charAt(j);
                    if (d == '\\' && j + 1 < s.length()) {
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
                if (!closed) throw new MiniError(line, "نص غير مغلق، ينقص علامة التنصيص");
                toks.add(new Tok("FSTR", raw.toString(), raw.toString()));
                i = j;
                continue;
            }

            // string
            if (c == '\'' || c == '"') {
                int j = i + 1;
                StringBuilder raw = new StringBuilder();
                boolean closed = false;
                while (j < s.length()) {
                    char d = s.charAt(j);
                    if (d == '\\' && j + 1 < s.length()) {
                        raw.append(d).append(s.charAt(j + 1));
                        j += 2;
                    } else if (d == c) {
                        closed = true;
                        j++;
                        break;
                    } else {
                        raw.append(d);
                        j++;
                    }
                }
                if (!closed) throw new MiniError(line, "نص غير مغلق، ينقص علامة التنصيص");
                String value = unescape(raw.toString());
                checkStringLength(value, line);
                toks.add(new Tok("STR", value, value));
                i = j;
                continue;
            }

            // number
            if (Character.isDigit(c) || (c == '.' && i + 1 < s.length()
                    && Character.isDigit(s.charAt(i + 1)))) {
                int j = i;
                boolean dot = false;
                while (j < s.length()) {
                    char d = s.charAt(j);
                    if (Character.isDigit(d) || d == '_') { j++; }
                    else if (d == '.' && !dot) { dot = true; j++; }
                    else if ((d == 'e' || d == 'E') && j + 1 < s.length()
                            && (Character.isDigit(s.charAt(j + 1))
                            || s.charAt(j + 1) == '+' || s.charAt(j + 1) == '-')) {
                        dot = true;
                        j += 2;
                        while (j < s.length() && Character.isDigit(s.charAt(j))) j++;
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
                    throw new MiniError(line, "عدد غير صالح: " + num);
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

            // operators
            String[] multi = {"**", "//", "==", "!=", "<=", ">="};
            boolean matched = false;
            for (String op : multi) {
                if (s.startsWith(op, i)) {
                    toks.add(new Tok("OP", op, op));
                    i += op.length();
                    matched = true;
                    break;
                }
            }
            if (matched) continue;
            if ("+-*/%<>=(),:".indexOf(c) >= 0) {
                toks.add(new Tok("OP", String.valueOf(c), String.valueOf(c)));
                i++;
                continue;
            }
            if (c == '[' || c == ']' || c == '{' || c == '}') {
                throw new MiniError(line, "القوائم والقواميس والفهرسة غير مدعومة في هذا المفسر الجزئي");
            }
            if (c == '.') {
                throw new MiniError(line, "الوصول إلى الخصائص بالنقطة غير مدعوم في هذا المفسر الجزئي");
            }
            throw new MiniError(line, "رمز غير متوقع: «" + c + "»");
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

    private static final class ExprParser {
        final List<Tok> toks;
        final int line;
        int pos = 0;
        ExprParser(List<Tok> toks, int line) { this.toks = toks; this.line = line; }

        Tok peek() { return toks.get(pos); }
        Tok next() { return toks.get(pos++); }
        boolean isOp(String op) { return "OP".equals(peek().kind) && op.equals(peek().text); }
        boolean isName(String n) { return "NAME".equals(peek().kind) && n.equals(peek().text); }

        void expectEnd() {
            if (!"EOF".equals(peek().kind)) {
                throw new MiniError(line, "جزء زائد غير مفهوم في نهاية التعبير: «" + peek().text + "»");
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
            if (isName("not")) {
                next();
                return new Unary("not", parseNot(), line);
            }
            return parseComparison();
        }

        Expr parseComparison() {
            Expr left = parseAdditive();
            if ("OP".equals(peek().kind) && isComparison(peek().text)) {
                String op = next().text;
                Expr right = parseAdditive();
                if ("OP".equals(peek().kind) && isComparison(peek().text)) {
                    throw new MiniError(line, "المقارنات المتسلسلة مثل 1 < x < 5 غير مدعومة، استخدم and");
                }
                return new Binary(op, left, right, line);
            }
            if (isName("in") || isName("is")) {
                throw new MiniError(line, "«" + peek().text + "» في المقارنات غير مدعومة في هذا المفسر الجزئي");
            }
            return left;
        }

        private boolean isComparison(String op) {
            return "==".equals(op) || "!=".equals(op) || "<".equals(op)
                    || "<=".equals(op) || ">".equals(op) || ">=".equals(op);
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
            if (isOp("-") || isOp("+")) {
                String op = next().text;
                return new Unary(op, parseUnary(), line);
            }
            return parsePower();
        }

        Expr parsePower() {
            Expr base = parseAtom();
            if (isOp("**")) {
                next();
                // ** is right-associative and binds tighter than unary minus on its left
                return new Binary("**", base, parseUnary(), line);
            }
            return base;
        }

        Expr parseAtom() {
            Tok t = next();
            if ("NUM".equals(t.kind) || "STR".equals(t.kind)) {
                return new Literal(t.value, line);
            }
            if ("FSTR".equals(t.kind)) {
                return parseFString(t.text);
            }
            if ("OP".equals(t.kind) && "(".equals(t.text)) {
                Expr inner = parseOr();
                if (!isOp(")")) throw new MiniError(line, "ينقص قوس إغلاق «)»");
                next();
                if (isOp(",")) {
                    throw new MiniError(line, "المجموعات (tuples) غير مدعومة في هذا المفسر الجزئي");
                }
                return inner;
            }
            if ("NAME".equals(t.kind)) {
                if ("True".equals(t.text)) return new Literal(Boolean.TRUE, line);
                if ("False".equals(t.text)) return new Literal(Boolean.FALSE, line);
                if ("None".equals(t.text)) return new Literal(null, line);
                if (isKeyword(t.text)) {
                    throw new MiniError(line, "«" + t.text + "» غير مدعومة هنا في هذا المفسر الجزئي");
                }
                if (isOp("(")) {
                    next();
                    List<Expr> args = new ArrayList<Expr>();
                    if (!isOp(")")) {
                        while (true) {
                            args.add(parseOr());
                            if (isOp(",")) {
                                next();
                                if (isOp(")")) break; // trailing comma
                                continue;
                            }
                            break;
                        }
                    }
                    if (!isOp(")")) throw new MiniError(line, "ينقص قوس إغلاق «)» بعد وسائط الدالة");
                    next();
                    return new Call(t.text, args, line);
                }
                return new Var(t.text, line);
            }
            if ("EOF".equals(t.kind)) {
                throw new MiniError(line, "تعبير ناقص في نهاية السطر");
            }
            throw new MiniError(line, "رمز غير متوقع في التعبير: «" + t.text + "»");
        }

        private Expr parseFString(String raw) {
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
                    int close = raw.indexOf('}', i + 1);
                    if (close < 0) throw new MiniError(line, "قوس «{» غير مغلق في النص المنسق f-string");
                    String inside = raw.substring(i + 1, close).trim();
                    if (inside.isEmpty() || topLevelIndexOf(inside, ':') >= 0
                            || inside.contains("!")) {
                        throw new MiniError(line, "تنسيق f-string المتقدم غير مدعوم، اكتب تعبيرًا بسيطًا داخل { }");
                    }
                    if (literal.length() > 0) {
                        parts.add(unescape(literal.toString()));
                        literal.setLength(0);
                    }
                    ExprParser sub = new ExprParser(tokenize(inside, line), line);
                    Expr e = sub.parseOr();
                    sub.expectEnd();
                    parts.add(e);
                    i = close + 1;
                } else {
                    literal.append(c);
                    i++;
                }
            }
            if (literal.length() > 0) parts.add(unescape(literal.toString()));
            return new FString(parts, line);
        }
    }
}
