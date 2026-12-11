package io.github.dezer04.sb3umodstudio.core

/**
 * A tiny GLSL interpreter for the TEV body Gx.tevFragment writes (declarations, assignments, blocks, vec3 / vec4 /
 * float values, swizzles, clamp / mix / texture2D, + - * /, comparisons and && || in the alpha test, discard), so the
 * shader text can be run on the PC and compared with the CPU TEV (Gx.evalTev).
 */
class GlslMini(private val src: String, private val sample: (Int, Int) -> DoubleArray, ras0: DoubleArray, ras1: DoubleArray = DoubleArray(4)) {
    private val vars = HashMap<String, DoubleArray>()
    var discarded = false; private set
    init { vars["ras0"] = ras0; vars["ras1"] = ras1 }

    private val toks: List<String> = run {
        val out = ArrayList<String>(); var i = 0; val s = src
        while (i < s.length) {
            val c = s[i]
            when {
                c.isWhitespace() -> i++
                c == '/' && i + 1 < s.length && s[i + 1] == '/' -> { while (i < s.length && s[i] != '\n') i++ }
                c.isLetter() || c == '_' -> { val st = i; while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++; out.add(s.substring(st, i)) }
                c.isDigit() || (c == '.' && i + 1 < s.length && s[i + 1].isDigit()) -> {
                    val st = i
                    while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || ((s[i] == '-' || s[i] == '+') && (s[i - 1] == 'e')))) i++
                    out.add(s.substring(st, i))
                }
                i + 1 < s.length && s.substring(i, i + 2) in setOf("==", "!=", "<=", ">=", "&&", "||") -> { out.add(s.substring(i, i + 2)); i += 2 }
                else -> { out.add(c.toString()); i++ }
            }
        }
        out
    }
    private var p = 0
    private fun peek() = toks.getOrNull(p) ?: ""
    private fun next() = toks[p++]
    private fun expect(t: String) { val n = next(); require(n == t) { "expected $t, got $n at token $p" } }

    /** runs the body; returns tevOut */
    fun run(): DoubleArray {
        while (p < toks.size) statement()
        return vars["tevOut"] ?: error("no tevOut")
    }

    private fun statement() {
        val t = peek()
        when {
            t == "{" -> { next(); while (peek() != "}") statement(); next() }
            t == "if" -> {
                next(); expect("("); val c = expr(); expect(")")
                if (peek() == "discard") { next(); expect(";"); if (c[0] != 0.0) discarded = true } else error("if without discard")
            }
            t == "vec3" || t == "vec4" || t == "float" -> {
                next()
                while (true) {
                    val name = next()
                    if (peek() == "=") { next(); vars[name] = expr() } else vars[name] = DoubleArray(if (t == "vec3") 3 else if (t == "vec4") 4 else 1)
                    if (peek() == ",") { next(); continue }
                    expect(";"); break
                }
            }
            else -> {
                val name = next()
                if (peek() == ".") error("swizzled assignment not supported")
                expect("="); vars[name] = expr(); expect(";")
            }
        }
    }

    private fun expr(): DoubleArray = or()
    private fun or(): DoubleArray { var a = and(); while (peek() == "||") { next(); val b = and(); a = b1(a[0] != 0.0 || b[0] != 0.0) }; return a }
    private fun and(): DoubleArray { var a = eq(); while (peek() == "&&") { next(); val b = eq(); a = b1(a[0] != 0.0 && b[0] != 0.0) }; return a }
    private fun eq(): DoubleArray {
        var a = rel()
        while (peek() == "==" || peek() == "!=") { val op = next(); val b = rel(); a = b1(if (op == "==") a.contentEquals(b) else !a.contentEquals(b)) }
        return a
    }
    private fun rel(): DoubleArray {
        var a = add()
        while (peek() in setOf("<", ">", "<=", ">=")) {
            val op = next(); val b = add()
            a = b1(when (op) { "<" -> a[0] < b[0]; ">" -> a[0] > b[0]; "<=" -> a[0] <= b[0]; else -> a[0] >= b[0] })
        }
        return a
    }
    private fun b1(v: Boolean) = doubleArrayOf(if (v) 1.0 else 0.0)
    private fun add(): DoubleArray {
        var a = mul()
        while (peek() == "+" || peek() == "-") { val op = next(); val b = mul(); a = zip(a, b) { x, y -> if (op == "+") x + y else x - y } }
        return a
    }
    private fun mul(): DoubleArray {
        var a = unary()
        while (peek() == "*" || peek() == "/") { val op = next(); val b = unary(); a = zip(a, b) { x, y -> if (op == "*") x * y else x / y } }
        return a
    }
    private fun unary(): DoubleArray = when (peek()) {
        "-" -> { next(); unary().map { -it }.toDoubleArray() }
        "!" -> { next(); b1(unary()[0] == 0.0) }
        else -> postfix()
    }
    private fun postfix(): DoubleArray {
        var v = primary()
        while (peek() == ".") {
            next(); val sw = next()
            v = DoubleArray(sw.length) { k -> v["rgbaxyzw".indexOf(sw[k]) % 4] }
        }
        return v
    }
    private fun primary(): DoubleArray {
        val t = next()
        if (t == "(") { val v = expr(); expect(")"); return v }
        if (t[0].isDigit() || t[0] == '.') return doubleArrayOf(t.toDouble())
        if (t == "true") return b1(true)
        if (t == "false") return b1(false)
        if (peek() == "(") {
            next()
            if (t == "texture2D") {
                val sm = next(); expect(","); val tc = next(); expect(")")
                return sample(sm.removePrefix("tMap").toInt(), tc.removePrefix("texcoord").toInt())
            }
            val args = ArrayList<DoubleArray>()
            if (peek() != ")") while (true) { args.add(expr()); if (peek() == ",") { next(); continue }; break }
            expect(")")
            return when (t) {
                "vec3", "vec4" -> { val n = if (t == "vec3") 3 else 4; val flat = args.flatMap { it.toList() }; if (flat.size == 1) DoubleArray(n) { flat[0] } else DoubleArray(n) { flat[it] } }
                "clamp" -> zip(zip(args[0], args[1]) { x, lo -> maxOf(x, lo) }, args[2]) { x, hi -> minOf(x, hi) }
                "mix" -> { val a = args[0]; val b = args[1]; val s = args[2]; val n = maxOf(a.size, b.size); DoubleArray(n) { k -> val tt = s[if (s.size == 1) 0 else k]; a[if (a.size == 1) 0 else k] * (1 - tt) + b[if (b.size == 1) 0 else k] * tt } }
                else -> error("function $t")
            }
        }
        return vars[t] ?: error("variable $t")
    }
    private fun zip(a: DoubleArray, b: DoubleArray, f: (Double, Double) -> Double): DoubleArray {
        val n = maxOf(a.size, b.size)
        return DoubleArray(n) { k -> f(a[if (a.size == 1) 0 else k], b[if (b.size == 1) 0 else k]) }
    }
}
