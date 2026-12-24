import com.walibra.local.MiniPython;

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
        expectContains("list unsupported", "x = [1, 2]", "غير مدعومة");
        expectContains("input unsupported", "x = input()", "غير مدعومة");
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
        System.out.println("---");
        System.out.println(passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
