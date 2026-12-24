import com.walibra.local.MiniPython;
import java.util.Arrays;
import java.util.List;

/**
 * Host-side tests for MiniPython.
 * Compile & run:
 *   ~/tools/jdk17/bin/javac -encoding UTF-8 -d /tmp/mp-test \
 *       app/src/main/java/com/walibra/local/MiniPython.java tests/MiniPythonTest.java
 *   ~/tools/jdk17/bin/java -cp /tmp/mp-test MiniPythonTest
 * Prints pass/fail per case and exits non-zero if any case fails.
 */
public class MiniPythonTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void expect(String name, String code, String expected) {
        String actual;
        try {
            actual = MiniPython.run(code);
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL - " + name + " (threw " + t + ")");
            return;
        }
        if (expected.equals(actual)) {
            passed++;
            System.out.println("pass - " + name);
        } else {
            failed++;
            System.out.println("FAIL - " + name);
            System.out.println("  expected: " + escape(expected));
            System.out.println("  actual:   " + escape(actual));
        }
    }

    private static void expectContains(String name, String code, String needle) {
        String actual;
        try {
            actual = MiniPython.run(code);
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL - " + name + " (threw " + t + ")");
            return;
        }
        if (actual.contains(needle)) {
            passed++;
            System.out.println("pass - " + name);
        } else {
            failed++;
            System.out.println("FAIL - " + name);
            System.out.println("  expected to contain: " + escape(needle));
            System.out.println("  actual:              " + escape(actual));
        }
    }

    private static void expectIn(String name, String code, List<String> inputs,
                                 String expected) {
        String actual;
        try {
            actual = MiniPython.run(code, inputs);
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL - " + name + " (threw " + t + ")");
            return;
        }
        if (expected.equals(actual)) {
            passed++;
            System.out.println("pass - " + name);
        } else {
            failed++;
            System.out.println("FAIL - " + name);
            System.out.println("  expected: " + escape(expected));
            System.out.println("  actual:   " + escape(actual));
        }
    }

    private static void check(String name, boolean condition, String detail) {
        if (condition) {
            passed++;
            System.out.println("pass - " + name);
        } else {
            failed++;
            System.out.println("FAIL - " + name + " (" + detail + ")");
        }
    }

    private static String escape(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\n", "\\n") + "\"";
    }

    public static void main(String[] args) {
        // --- print & arithmetic ---
        expect("print text", "print('مرحبا')", "مرحبا\n");
        expect("print multiple args", "print('a', 1, True, None)", "a 1 True None\n");
        expect("print empty", "print()", "\n");
        expect("precedence", "print(2 + 3 * 4)", "14\n");
        expect("parentheses", "print((2 + 3) * 4)", "20\n");
        expect("power right assoc", "print(2 ** 3 ** 2)", "512\n");
        expect("unary vs power", "print(-2 ** 2)", "-4\n");
        expect("negative exponent", "print(2 ** -1)", "0.5\n");
        expect("true division", "print(7 / 2)\nprint(4 / 2)", "3.5\n2.0\n");
        expect("floor division python semantics", "print(7 // 2)\nprint(-7 // 2)", "3\n-4\n");
        expect("modulo python semantics", "print(7 % 2)\nprint(-7 % 2)", "1\n1\n");
        expect("float arithmetic", "print(1.5 + 2.25)", "3.75\n");

        // --- variables & strings ---
        expect("assignment", "x = 5\ny = x * 2\nprint(y)", "10\n");
        expect("augmented assignment", "x = 5\nx += 3\nx *= 2\nx -= 1\nprint(x)", "15\n");
        expect("string concat", "s = 'سلا' + 'م'\nprint(s)", "سلام\n");
        expect("string repeat", "print('ab' * 3)", "ababab\n");
        expect("string escapes", "print('a\\nb')", "a\nb\n");
        expect("f-string", "name = 'وليد'\nage = 20\nprint(f'{name} عمره {age + 1}')",
                "وليد عمره 21\n");
        expect("builtins", "print(len('سلام'), str(42) + '!', int('7') + 1, abs(-3), max(1, 9, 4), min(1, 9, 4))",
                "4 42! 8 3 9 1\n");
        expect("comment and semicolon", "# تعليق\nx = 1; y = 2  # آخر\nprint(x + y)", "3\n");

        // --- comparisons & logic ---
        expect("comparisons", "print(3 > 2, 3 == 3.0, 3 != 3, 'a' < 'b')",
                "True True False True\n");
        expect("and or not", "print(True and False, True or False, not False)",
                "False True True\n");
        expect("short circuit", "print(False and undefined_var)\nprint(True or undefined_var)",
                "False\nTrue\n");

        // --- if / elif / else ---
        expect("if else", "x = 7\nif x > 10:\n    print('كبير')\nelse:\n    print('صغير')",
                "صغير\n");
        expect("elif chain",
                "x = 5\nif x == 1:\n    print('واحد')\nelif x == 5:\n    print('خمسة')\nelse:\n    print('غيره')",
                "خمسة\n");
        expect("nested if", "x = 3\nif x > 0:\n    if x > 2:\n        print('أكبر من 2')",
                "أكبر من 2\n");
        expect("inline if", "x = 1\nif x == 1: print('نعم')", "نعم\n");

        // --- loops ---
        expect("for range", "for i in range(3):\n    print(i)", "0\n1\n2\n");
        expect("for range start stop step",
                "total = 0\nfor i in range(1, 10, 2):\n    total += i\nprint(total)", "25\n");
        expect("for range negative step",
                "for i in range(3, 0, -1):\n    print(i)", "3\n2\n1\n");
        expect("for over string", "for c in 'ab':\n    print(c)", "a\nb\n");
        expect("nested loops",
                "count = 0\nfor i in range(3):\n    for j in range(3):\n        count += 1\nprint(count)",
                "9\n");
        expect("break continue",
                "for i in range(10):\n    if i == 2:\n        continue\n    if i == 4:\n        break\n    print(i)",
                "0\n1\n3\n");
        expect("while loop", "i = 0\nwhile i < 3:\n    print(i)\n    i += 1", "0\n1\n2\n");

        // --- functions ---
        expect("def return", "def add(a, b):\n    return a + b\nprint(add(2, 3))", "5\n");
        expect("def default arg",
                "def greet(name, mark='!'):\n    return 'أهلا ' + name + mark\nprint(greet('سارة'))\nprint(greet('سارة', '?'))",
                "أهلا سارة!\nأهلا سارة?\n");
        expect("def recursion factorial",
                "def fact(n):\n    if n <= 1:\n        return 1\n    return n * fact(n - 1)\nprint(fact(5))",
                "120\n");
        expect("def local scope",
                "x = 10\ndef f():\n    x = 99\n    return x\nprint(f())\nprint(x)",
                "99\n10\n");
        expect("def reads global",
                "x = 4\ndef f():\n    return x * 2\nprint(f())", "8\n");
        expect("def no return", "def f():\n    print('داخل')\nprint(f())", "داخل\nNone\n");

        // --- errors are Arabic and keep prior output ---
        expectContains("undefined variable", "print(nope)", "خطأ في السطر 1");
        expectContains("undefined variable arabic", "print(nope)", "غير معرّف");
        expectContains("division by zero", "print(1 / 0)", "القسمة على صفر");
        expectContains("output before error kept", "print('قبل')\nprint(1 / 0)", "قبل\nخطأ");
        expectContains("syntax error", "x = ", "خطأ في السطر 1");
        expectContains("missing colon", "if True\n    print(1)", "ينقص «:»");
        expectContains("bad indentation", "if True:\nprint(1)", "كتلة مُزاحة");
        expectContains("import unsupported", "import os", "غير مدعومة");
        expect("list literal", "x = [1, 2]\nprint(x)", "[1, 2]\n");
        expectContains("input without predefined inputs", "x = input()", "غير مدعومة");
        expectContains("type error", "print('a' - 1)", "خطأ في السطر 1");
        expectContains("wrong arg count", "def f(a):\n    return a\nprint(f())", "ينقص وسيط");
        expectContains("return outside function", "return 5", "خارج دالة");
        expect("empty code", "", "");
        expect("only comments", "# لا شيء\n", "");

        // --- safety limits ---
        long t0 = System.currentTimeMillis();
        expectContains("while True hits loop limit",
                "i = 0\nwhile True:\n    i += 1", "حد تكرار الحلقة");
        long elapsed = System.currentTimeMillis() - t0;
        if (elapsed < 5000) {
            passed++;
            System.out.println("pass - infinite loop stopped quickly (" + elapsed + "ms)");
        } else {
            failed++;
            System.out.println("FAIL - infinite loop took " + elapsed + "ms");
        }
        expectContains("output limit",
                "for i in range(10000):\n    print('0123456789')", "حد المخرجات");
        expectContains("recursion limit",
                "def f(n):\n    return f(n + 1)\nprint(f(0))", "حد عمق الاستدعاء");
        expectContains("huge string repeat blocked", "print('x' * 100000)", "حد طول النص");
        expectContains("huge range blocked", "for i in range(100000):\n    pass", "حد تكرار الحلقة");

        
        expectContains("huge print args bounded", "s='x'*10000\nprint(" + "s,".repeat(2000) + "s)", "تجاوز حد المخرجات");
        expectContains("default recursion depth", "def f(x=f()):\n    return x\nprint(f())", "عمق الاستدعاء");
        expectContains("break does not leak from function", "for i in range(3):\n    def f():\n        break\n    f()\n    print(i)\nprint('after')", "break");
        expect("range break immediate", "for i in range(100000):\n    break\nprint('done')", "done\n");
        expect("emoji len codepoint", "print(len('😀'))", "1\n");
        expect("round half even", "print(round(0.5), round(2.5))", "0 2\n");
        expectContains("pow overflow consistent", "print(2 ** 1001)", "كبير");
        expect("min single string", "print(min('cab'))", "a\n");

        // --- lists / tuples / dicts / sets ---
        expect("list index slice", "xs = [10, 20, 30, 40]\nprint(xs[0], xs[-1], xs[1:3], xs[::-1])",
                "10 40 [20, 30] [40, 30, 20, 10]\n");
        expect("list methods",
                "xs = [3, 1, 2]\nxs.append(4)\nxs.sort()\nprint(xs)\nprint(xs.pop(), len(xs))\nxs.insert(0, 0)\nxs.remove(2)\nprint(xs, xs.index(3), xs.count(1))",
                "[1, 2, 3, 4]\n4 3\n[0, 1, 3] 2 1\n");
        expect("list assign aug", "xs = [1, 2]\nxs[0] = 9\nxs += [3]\nys = xs\nxs += [4]\nprint(xs, ys)",
                "[9, 2, 3, 4] [9, 2, 3, 4]\n");
        expect("list concat repeat", "print([1] + [2], [0] * 3, (1, 2) + (3,), (5,) * 2)",
                "[1, 2] [0, 0, 0] (1, 2, 3) (5, 5)\n");
        expect("tuple unpack swap", "a, b = 1, 2\na, b = b, a\nprint(a, b)\nfirst, *rest = [1, 2, 3]\nprint(first, rest)",
                "2 1\n1 [2, 3]\n");
        expect("dict basics",
                "d = {'a': 1, 'b': 2}\nd['c'] = 3\nprint(d, d['a'], d.get('z', 9), list(d.keys()))\nprint(sorted(d.items()))",
                "{'a': 1, 'b': 2, 'c': 3} 1 9 ['a', 'b', 'c']\n[('a', 1), ('b', 2), ('c', 3)]\n");
        expect("dict update merge", "d = {'a': 1}\nd.update({'b': 2}, c=3)\nprint(d | {'d': 4})",
                "{'a': 1, 'b': 2, 'c': 3, 'd': 4}\n");
        expect("set ops", "a = {1, 2, 3}\nb = {2, 3, 4}\nprint(sorted(a | b), sorted(a & b), sorted(a - b), sorted(a ^ b))\na.add(5)\na.discard(1)\nprint(sorted(a), 2 in a)",
                "[1, 2, 3, 4] [2, 3] [1] [1, 4]\n[2, 3, 5] True\n");
        expect("membership chained is",
                "print(2 in [1, 2], 'x' not in {'a': 1}, 1 < 2 < 3, None is None, 5 is not None)",
                "True True True True True\n");
        expect("string index slice methods",
                "s = 'سلام'\nprint(s[0], s[1:], len(s))\nprint('a,b,c'.split(','), '-'.join(['x', 'y']), '  hi '.strip().upper())",
                "س لام 4\n['a', 'b', 'c'] x-y HI\n");
        expect("nested containers repr", "print([[1, 'a'], {'k': (2,)}])",
                "[[1, 'a'], {'k': (2,)}]\n");
        expectContains("index error arabic", "xs = [1]\nprint(xs[5])", "خارج النطاق");
        expectContains("key error arabic", "d = {}\nprint(d['x'])", "غير موجود");
        expectContains("unhashable key", "d = {[1]: 2}", "غير قابل");

        // --- comprehensions ---
        expect("list comprehension", "print([x * x for x in range(5) if x % 2 == 0])",
                "[0, 4, 16]\n");
        expect("dict set comprehension",
                "print({x: x * 2 for x in range(3)})\nprint(sorted({x % 3 for x in range(7)}))",
                "{0: 0, 1: 2, 2: 4}\n[0, 1, 2]\n");
        expect("nested comprehension", "print([(i, j) for i in range(2) for j in range(2) if i != j])",
                "[(0, 1), (1, 0)]\n");
        expect("generator sum", "print(sum(x for x in range(101)))", "5050\n");
        expect("comprehension scope", "x = 99\nys = [x for x in range(3)]\nprint(x, ys)",
                "99 [0, 1, 2]\n");

        // --- builtins: sorted/min/max/sum/len/range/enumerate/zip ---
        expect("sorted key reverse",
                "words = ['bbb', 'a', 'cc']\nprint(sorted(words, key=len), sorted([3, 1, 2], reverse=True))",
                "['a', 'cc', 'bbb'] [3, 2, 1]\n");
        expect("min max sum over iterable",
                "print(min([4, 2, 8]), max('cab'), sum([1, 2, 3], 10), sum(range(5)))",
                "2 c 16 10\n");
        expect("range as value", "r = range(1, 10, 3)\nprint(r, list(r), len(r), 4 in r)",
                "range(1, 10, 3) [1, 4, 7] 3 True\n");
        expect("enumerate zip",
                "for i, c in enumerate('ab', 1):\n    print(i, c)\nprint(list(zip([1, 2, 3], 'xy')))",
                "1 a\n2 b\n[(1, 'x'), (2, 'y')]\n");
        expect("any all reversed", "print(any([0, '', 3]), all([1, 'a']), list(reversed([1, 2, 3])))",
                "True True [3, 2, 1]\n");
        expect("lambda kwargs args",
                "def f(a, b=2, *rest, **kw):\n    return (a, b, rest, kw)\nprint(f(1, 3, 4, x=5))\nprint(sorted(['bb', 'a'], key=lambda w: len(w)))",
                "(1, 3, (4,), {'x': 5})\n['a', 'bb']\n");
        expect("print sep end", "print('a', 'b', sep='-', end='!\\n')", "a-b!\n");
        expect("fstring format spec", "x = 3.14159\nprint(f'{x:.2f} {42:>5} {0.5:.0%}')",
                "3.14    42 50%\n");
        expect("ternary", "print('نعم' if 1 < 2 else 'لا')", "نعم\n");

        // --- input() from predefined list ---
        expectIn("input predefined",
                "name = input('الاسم: ')\nage = int(input())\nprint(name, age + 1)",
                Arrays.asList("وليد", "20"), "الاسم: وليد 21\n");
        expectIn("input exhausted is EOFError catchable",
                "try:\n    x = input()\nexcept EOFError:\n    print('انتهت')",
                Arrays.asList(), "انتهت\n");

        // --- simulated imports ---
        expect("import math",
                "import math\nprint(math.floor(3.7), math.ceil(3.2), math.sqrt(16), math.gcd(12, 18), math.factorial(5))",
                "3 4 4.0 6 120\n");
        expect("from math import",
                "from math import pi, sqrt as root\nprint(round(pi, 2), root(9))",
                "3.14 3.0\n");
        expect("import random deterministic seed",
                "import random\nrandom.seed(7)\na = random.randint(1, 100)\nrandom.seed(7)\nb = random.randint(1, 100)\nprint(a == b, 1 <= a <= 100)\nprint(random.choice(['x']))",
                "True True\nx\n");
        expect("random shuffle sample",
                "import random\nrandom.seed(1)\nxs = [1, 2, 3, 4]\nrandom.shuffle(xs)\nprint(sorted(xs), len(random.sample(xs, 2)))",
                "[1, 2, 3, 4] 2\n");
        expect("import statistics",
                "import statistics\nprint(statistics.mean([1, 2, 3]), statistics.median([1, 3, 2]), statistics.mode([1, 2, 2]))",
                "2 2 2\n");
        expect("import time virtual",
                "import time\nprint(time.time())\ntime.sleep(2.5)\nprint(time.time(), time.monotonic())",
                "0.0\n2.5 2.5\n");
        expectContains("import os still blocked", "import os", "غير مدعومة");
        expectContains("from os import blocked", "from os import path", "غير مدعومة");

        // --- classes ---
        expect("class init method str",
                "class Point:\n    def __init__(self, x, y):\n        self.x = x\n        self.y = y\n    def total(self):\n        return self.x + self.y\n    def __str__(self):\n        return f'({self.x}, {self.y})'\np = Point(2, 3)\nprint(p, p.total(), p.x)",
                "(2, 3) 5 2\n");
        expect("class inheritance super",
                "class Animal:\n    def __init__(self, name):\n        self.name = name\n    def sound(self):\n        return '...'\nclass Cat(Animal):\n    def __init__(self, name):\n        super().__init__(name)\n    def sound(self):\n        return 'مياو'\nc = Cat('لولو')\nprint(c.name, c.sound(), isinstance(c, Animal))",
                "لولو مياو True\n");
        expect("class attribute and eq len",
                "class Bag:\n    kind = 'حقيبة'\n    def __init__(self, items):\n        self.items = items\n    def __len__(self):\n        return len(self.items)\n    def __eq__(self, other):\n        return self.items == other.items\nprint(Bag.kind, len(Bag([1, 2])), Bag([1]) == Bag([1]))",
                "حقيبة 2 True\n");
        expectContains("dunder escape blocked", "class A:\n    pass\na = A()\nprint(a.__class__)",
                "ليس فيه");
        expectContains("module attr blocked", "import math\nprint(math.os)", "ليس فيها");

        // --- try / except / finally / raise ---
        expect("try except value error",
                "try:\n    x = int('abc')\nexcept ValueError as e:\n    print('خطأ قيمة')\nfinally:\n    print('انتهى')",
                "خطأ قيمة\nانتهى\n");
        expect("try except tuple else",
                "try:\n    y = [1][5]\nexcept (IndexError, KeyError):\n    print('فهرس')\nelse:\n    print('سليم')",
                "فهرس\n");
        expect("raise custom exception class",
                "class MyError(Exception):\n    pass\ntry:\n    raise MyError('رسالة')\nexcept MyError as e:\n    print('التقطت', e)",
                "التقطت رسالة\n");
        expect("raise builtin and rereraise",
                "try:\n    try:\n        raise ValueError('x')\n    except ValueError:\n        raise\nexcept ValueError:\n    print('أعيد')",
                "أعيد\n");
        expect("assert ok and fail caught",
                "assert 1 < 2\ntry:\n    assert False, 'لا'\nexcept AssertionError as e:\n    print(e)",
                "لا\n");
        expect("finally on return",
                "def f():\n    try:\n        return 1\n    finally:\n        print('أخيرًا')\nprint(f())",
                "أخيرًا\n1\n");
        expectContains("limit error not catchable",
                "try:\n    while True:\n        pass\nexcept Exception:\n    print('التقطت')",
                "حد تكرار الحلقة");

        // --- with ---
        expect("with context manager class",
                "class CM:\n    def __enter__(self):\n        print('دخول')\n        return 42\n    def __exit__(self, t, e, tb):\n        print('خروج')\n        return False\nwith CM() as v:\n    print(v)",
                "دخول\n42\nخروج\n");
        expect("with suppress exception",
                "class Quiet:\n    def __enter__(self):\n        return self\n    def __exit__(self, t, e, tb):\n        return True\nwith Quiet():\n    raise ValueError('x')\nprint('بعد')",
                "بعد\n");
        expect("with virtual file",
                "with open('notes.txt', 'w') as f:\n    f.write('سطر1\\nسطر2')\nwith open('notes.txt') as f:\n    print(f.read())",
                "سطر1\nسطر2\n");
        expectContains("virtual file missing", "open('nope.txt')", "غير موجود");

        // --- misc language ---
        expect("global nonlocal",
                "count = 0\ndef inc():\n    global count\n    count += 1\ninc()\ninc()\nprint(count)\ndef outer():\n    n = 1\n    def inner():\n        nonlocal n\n        n = 2\n    inner()\n    return n\nprint(outer())",
                "2\n2\n");
        expect("del statement", "d = {'a': 1, 'b': 2}\ndel d['a']\nxs = [1, 2, 3]\ndel xs[0]\nprint(d, xs)",
                "{'b': 2} [2, 3]\n");
        expect("for else while else",
                "for i in range(3):\n    pass\nelse:\n    print('اكتمل')\ni = 0\nwhile i < 1:\n    i += 1\n    break\nelse:\n    print('لن يظهر')\nprint('تم')",
                "اكتمل\nتم\n");
        expect("dict iteration items",
                "total = 0\nfor k, v in {'a': 1, 'b': 2}.items():\n    total += v\nprint(total)",
                "3\n");
        expect("bitwise", "print(6 & 3, 6 | 3, 6 ^ 3, 1 << 4, 32 >> 2, ~5)",
                "2 7 5 16 8 -6\n");
        expect("type isinstance", "print(type([1]), type({'a': 1}), isinstance(True, int), isinstance('x', (int, str)))",
                "<class 'list'> <class 'dict'> True True\n");

        // --- safety limits for new features ---
        expectContains("collection size limit", "xs = [0] * 10001", "حد حجم المجموعة");
        expectContains("comprehension size limit",
                "xs = [x for x in range(100000)]", "حد");
        expectContains("nested allocation bounded",
                "xs = [[0] * 1000 for i in range(1000)]\nprint(len(xs))", "حد");
        expectContains("virtual sleep limit",
                "import time\ntime.sleep(100000)", "حد النوم الافتراضي");
        expectContains("sorted huge range bounded", "print(sorted(range(100000)))", "حد");

        // --- trace / result / step session / stop ---
        MiniPython.Result traced = MiniPython.run("x = 1\ny = x + 2\nprint(y)",
                new MiniPython.Options().trace(true));
        check("trace result output", traced.isSuccess() && "3\n".equals(traced.output()),
                traced.output());
        check("trace lines", traced.trace().size() == 3
                && traced.trace().get(0).line() == 1
                && traced.trace().get(1).line() == 2
                && traced.trace().get(2).line() == 3,
                String.valueOf(traced.trace().size()));
        check("trace variables snapshot",
                "1".equals(traced.trace().get(1).variables().get("x"))
                        && "3".equals(traced.trace().get(2).variables().get("y")),
                String.valueOf(traced.trace().get(2).variables()));
        check("result final variables", "3".equals(traced.variables().get("y")),
                String.valueOf(traced.variables()));

        MiniPython.StepSession session = MiniPython.stepSession("x = 1\ny = x + 2\nprint(y)");
        check("step starts at line 1", session.currentLine() == 1
                && !session.variables().containsKey("x"),
                session.currentLine() + " " + session.variables());
        boolean advanced = session.next();
        check("step to line 2 sees x", advanced && session.currentLine() == 2
                && "1".equals(session.variables().get("x")),
                session.currentLine() + " " + session.variables());
        session.next();
        check("step to line 3 sees y", session.currentLine() == 3
                && "3".equals(session.variables().get("y")),
                session.currentLine() + " " + session.variables());
        boolean more = session.next();
        check("step finishes with output", !more && session.isFinished()
                && "3\n".equals(session.output()),
                session.output());
        session.close();

        MiniPython.StepSession stoppedSession = MiniPython.stepSession(
                "for i in range(100):\n    print(i)");
        stoppedSession.stop();
        check("step session stop", stoppedSession.isFinished()
                && stoppedSession.result() != null && stoppedSession.result().isStopped(),
                String.valueOf(stoppedSession.output()));
        stoppedSession.close();

        MiniPython.CancellationToken token = new MiniPython.CancellationToken();
        token.stop();
        MiniPython.Result stoppedRun = MiniPython.run("print('لن يظهر')",
                new MiniPython.Options().stopToken(token));
        check("pre-stopped token", stoppedRun.isStopped()
                && stoppedRun.output().contains("أُوقف"),
                stoppedRun.output());

        MiniPython.Result withInputs = MiniPython.run("a = input()\nb = input()\nprint(a, b)",
                new MiniPython.Options().inputs(Arrays.asList("١", "٢")));
        check("result inputs consumed", withInputs.isSuccess()
                && withInputs.inputsConsumed() == 2,
                withInputs.output());


        expect("multiline list with comment", "xs = [1, # واحد\n 2,\n 3]\nprint(xs)",
                "[1, 2, 3]\n");
        expect("property staticmethod classmethod",
                "class Temp:\n    def __init__(self, c):\n        self._c = c\n    def get_f(self):\n        return self._c * 9 / 5 + 32\n    def set_f(self, f):\n        self._c = (f - 32) * 5 / 9\n    f = property(get_f, set_f)\n    def zero():\n        return Temp(0)\n    zero = staticmethod(zero)\n    def make(cls, c):\n        return cls(c)\n    make = classmethod(make)\nt = Temp(100)\nprint(t.f)\nt.f = 32\nprint(t._c, Temp.zero()._c, Temp.make(5)._c)",
                "212.0\n0.0 0 5\n");
        expect("closure counter",
                "def make():\n    n = [0]\n    def inc():\n        n[0] += 1\n        return n[0]\n    return inc\nf = make()\nprint(f(), f())",
                "1 2\n");
        expect("cyclic list repr", "xs = [1]\nxs.append(xs)\nprint(xs)", "[1, [...]]\n");
        expectContains("deep expression bounded",
                "print(" + "(".repeat(500) + "1" + ")".repeat(500) + ")", "عمق");
        expect("slice assignment", "xs = [1, 2, 3, 4]\nxs[1:3] = [9]\nprint(xs)",
                "[1, 9, 4]\n");
        expect("star kwargs call",
                "def f(a, b, x=0):\n    return a + b + x\nprint(f(*[1, 2], **{'x': 3}))",
                "6\n");

        // step session enters function bodies line by line
        MiniPython.StepSession fnSession = MiniPython.stepSession(
                "def f(x):\n    y = x + 1\n    return y\nprint(f(1))");
        java.util.List<Integer> seenLines = new java.util.ArrayList<Integer>();
        seenLines.add(fnSession.currentLine());
        while (fnSession.next()) {
            seenLines.add(fnSession.currentLine());
        }
        check("step into function lines",
                seenLines.equals(Arrays.asList(1, 4, 2, 3)),
                String.valueOf(seenLines));
        check("step function output", "2\n".equals(fnSession.output()),
                fnSession.output());
        fnSession.close();

        // stop token from another thread during a long run
        final MiniPython.CancellationToken liveToken = new MiniPython.CancellationToken();
        Thread stopper = new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(30); } catch (InterruptedException e) { }
                liveToken.stop();
            }
        });
        stopper.start();
        MiniPython.Result liveStopped = MiniPython.run(
                "total = 0\nfor i in range(10000):\n    for j in range(10000):\n        total += 1\nprint(total)",
                new MiniPython.Options().stopToken(liveToken));
        try { stopper.join(2000); } catch (InterruptedException e) { }
        check("stop token from another thread",
                liveStopped.isStopped() || liveStopped.error() != null,
                liveStopped.output());


        // ---- expanded offline standard library (simulated, bounded) ----
        expect("json dumps loads",
                "import json\nprint(json.dumps({'a': [1, 2.5, True, None]}, sort_keys=True))\nprint(json.loads('{\"x\": [1, 2]}'))",
                "{\"a\": [1, 2.5, true, null]}\n{'x': [1, 2]}\n");
        expectContains("json circular rejected",
                "import json\nx = []\nx.append(x)\nprint(json.dumps(x))", "دائري");
        expectContains("json deep rejected",
                "import json\nprint(json.loads('[' * 500 + ']' * 500))", "عمق JSON");
        expect("re findall search sub",
                "import re\nprint(re.findall(r'\\d+', 'a12 b345'))\nm = re.search(r'(?P<w>\\w+)@(\\w+)', 'user@host')\nprint(m.group('w'), m.group(2))\nprint(re.sub(r'\\s+', '-', 'a b  c'))",
                "['12', '345']\nuser host\na-b-c\n");
        expectContains("re catastrophic rejected",
                "import re\nprint(re.search(r'(a+)+$', 'aaaaab'))", "تراجع");
        expect("datetime date timedelta",
                "from datetime import date, timedelta\nd = date(2026, 12, 24)\nprint(d.isoformat(), d.weekday(), d + timedelta(days=7))",
                "2026-12-24 3 2026-12-31\n");
        expect("datetime strftime fromisoformat",
                "from datetime import datetime\ndt = datetime.fromisoformat('2026-01-02T03:04:05')\nprint(dt.strftime('%Y-%m-%d %H:%M'))",
                "2026-01-02 03:04\n");
        expect("collections counter defaultdict deque",
                "from collections import Counter, defaultdict, deque\nc = Counter('banana')\nprint(c.most_common(2), c['z'])\ndd = defaultdict(list)\ndd['k'].append(1)\nprint(dict(dd))\ndq = deque([1, 2, 3], maxlen=3)\ndq.appendleft(0)\nprint(list(dq))",
                "[('a', 3), ('n', 2)] 0\n{'k': [1]}\n[0, 1, 2]\n");
        expect("collections namedtuple ordered chainmap",
                "from collections import namedtuple, OrderedDict, ChainMap\nPoint = namedtuple('Point', ['x', 'y'])\npt = Point(3, 4)\nprint(pt.x, pt[1], pt._asdict())\nprint(OrderedDict([('b', 2), ('a', 1)]))\nprint(ChainMap({'a': 1}, {'a': 2, 'b': 3})['b'])",
                "3 4 {'x': 3, 'y': 4}\nOrderedDict({'b': 2, 'a': 1})\n3\n");
        expect("itertools basics",
                "import itertools\nprint(list(itertools.islice(itertools.count(10, 5), 3)))\nprint(list(itertools.combinations('abc', 2)))\nprint(list(itertools.accumulate([1, 2, 3, 4])))",
                "[10, 15, 20]\n[('a', 'b'), ('a', 'c'), ('b', 'c')]\n[1, 3, 6, 10]\n");
        expectContains("itertools infinite bounded",
                "import itertools\nprint(list(itertools.count()))", "حد حجم المجموعة");
        expect("string template capwords",
                "import string\nprint(string.capwords('hello world'))\nprint(string.Template('hi $name').substitute(name='walid'))",
                "Hello World\nhi walid\n");
        expect("textwrap wrap shorten",
                "import textwrap\nprint(textwrap.wrap('one two three four five', width=7))\nprint(textwrap.shorten('hello beautiful world', width=12))",
                "['one two', 'three', 'four', 'five']\nhello [...]\n");
        expect("fractions arithmetic",
                "from fractions import Fraction\nf = Fraction(6, 8)\nprint(f, f + Fraction(1, 4), float(f), Fraction(1, 3) * 3 == 1)",
                "3/4 1 0.75 True\n");
        expectContains("fractions huge exponent bounded",
                "from fractions import Fraction\nprint(Fraction(2) ** 100000)", "حد أس Fraction");
        expect("decimal arithmetic context",
                "from decimal import Decimal, getcontext\nprint(Decimal('0.1') + Decimal('0.2'))\nctx = getcontext()\nctx.prec = 5\nprint(Decimal(10) / Decimal(3))",
                "0.3\n3.3333\n");
        expect("heapq bisect",
                "import heapq, bisect\nh = [5, 1, 3]\nheapq.heapify(h)\nprint(heapq.heappop(h), heapq.nlargest(2, [1, 9, 4, 7]))\na = [1, 3, 5]\nbisect.insort(a, 4)\nprint(a, bisect.bisect_left(a, 3))",
                "1 [9, 7]\n[1, 3, 4, 5] 1\n");
        expect("operator getters",
                "import operator\nprint(operator.add(2, 3), operator.itemgetter(1)([10, 20]))\nprint(sorted([('b', 2), ('a', 1)], key=operator.itemgetter(1)))",
                "5 20\n[('a', 1), ('b', 2)]\n");
        expect("unicodedata basics",
                "import unicodedata\nprint(unicodedata.name('A'), unicodedata.category('5'))\nprint(unicodedata.lookup('ARABIC LETTER BEH'))",
                "LATIN CAPITAL LETTER A Nd\nب\n");
        expect("calendar copy pprint html",
                "import calendar, copy, pprint, html\nprint(calendar.monthrange(2026, 2), calendar.isleap(2024))\nx = [[1]]\ny = copy.deepcopy(x)\ny[0].append(2)\nprint(x, y)\nprint(html.escape('<a>&'), html.unescape('&lt;b&gt;'))",
                "(6, 28) True\n[[1]] [[1, 2]]\n&lt;a&gt;&amp; <b>\n");
        expect("base64 hashlib bytes literal",
                "import base64, hashlib\nprint(base64.b64encode(b'hi'), base64.b64decode('aGk='))\nprint(hashlib.sha256(b'abc').hexdigest()[:16])",
                "b'aGk=' b'hi'\nba7816bf8f01cfea\n");
        expectContains("hashlib pbkdf2 bounded",
                "import hashlib\nprint(hashlib.pbkdf2_hmac('sha256', b'pw', b'salt', 99999999))",
                "حد تكرار pbkdf2_hmac");
        expect("functools partial reduce lru decorator",
                "import functools, operator\nprint(functools.reduce(lambda a, b: a + b, [1, 2, 3], 10))\nprint(functools.partial(operator.add, 5)(3))\n@functools.lru_cache(maxsize=10)\ndef fib(n):\n    return n if n < 2 else fib(n - 1) + fib(n - 2)\nprint(fib(20))",
                "16\n8\n6765\n");
        expect("array pathlib",
                "from array import array\narr = array('i', [1, 2, 3])\narr.append(4)\nprint(arr.tolist(), arr.typecode)\nfrom pathlib import PurePosixPath\np = PurePosixPath('/a/b/c.txt')\nprint(p.name, p.suffix, p.parent)",
                "[1, 2, 3, 4] i\nc.txt .txt /a/b\n");
        expect("urllib parse dotted import",
                "import urllib.parse\nprint(urllib.parse.quote('a b'), urllib.parse.unquote('a%20b'))\nprint(urllib.parse.parse_qsl('a=1&b=2'))\nfrom urllib.parse import urljoin\nprint(urljoin('https://example.com/a/b', '../c'))",
                "a%20b a b\n[('a', '1'), ('b', '2')]\nhttps://example.com/c\n");
        expect("contextlib fnmatch",
                "import contextlib, fnmatch\nwith contextlib.suppress(ValueError):\n    raise ValueError('x')\nprint('ok', fnmatch.fnmatch('file.txt', '*.txt'))",
                "ok True\n");
        expect("math random statistics time extras",
                "import math, statistics, time\nprint(math.comb(5, 2), math.perm(5, 2))\nprint(statistics.quantiles([1, 2, 3, 4, 5], n=4))\nprint(time.strftime('%Y', time.gmtime(0)))",
                "10 20\n[1.5, 3.0, 4.5]\n1970\n");
        expect("bytes bytearray encode",
                "print(b'abc'[0], bytearray(b'ab')[1], bytes([104, 105]).decode())\nprint('سلام'.encode('utf-8').decode('utf-8'))",
                "97 98 hi\nسلام\n");
        expect("number and str extra methods",
                "print((5).bit_length(), (3.0).is_integer(), 'Ab'.casefold())\nprint('hello'.removeprefix('he'), 'x'.encode())",
                "3 True ab\nllo b'x'\n");
        expectContains("os import blocked",
                "import os", "غير مدعومة");
        expectContains("native dunder blocked",
                "from collections import Counter\nprint(Counter.__class__)", "ليس فيها");
        expect("isinstance native types",
                "from collections import Counter, deque\nfrom fractions import Fraction\nprint(isinstance(Counter(), dict), isinstance(deque(), list), isinstance(Fraction(1, 2), Fraction))",
                "True False True\n");
        expect("from import star json",
                "from json import dumps, loads\nprint(loads(dumps({'a': 1})))",
                "{'a': 1}\n");

        System.out.println("---");
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
