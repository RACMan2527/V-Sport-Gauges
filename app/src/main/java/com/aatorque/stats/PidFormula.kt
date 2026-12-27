// Arithmetic parser adapted from zakwakian/obd2-reader CustomReading.kt (MIT).
// See assets/licenses/obd2-reader.txt.
package com.aatorque.stats

/** Compile bounded arithmetic into a reusable expression. No scripts or function calls. */
internal class PidFormula private constructor(private val expression: (DoubleArray) -> Double, val width: Int) {
    fun evaluate(bytes: IntArray): Double? {
        if (bytes.size != width || bytes.any { it !in 0..255 }) return null
        return calculate(DoubleArray(width) { bytes[it].toDouble() })
    }

    fun calculate(inputs: DoubleArray): Double? {
        if (inputs.size != width || inputs.any { !it.isFinite() }) return null
        return expression(inputs).takeIf { it.isFinite() }
    }

    companion object {
        fun compile(text: String, width: Int): PidFormula = parse(text,width,null)

        fun compileNamed(text: String, names: List<String>): PidFormula =
            parse(text,names.size,names)

        private fun parse(text: String, width: Int, names: List<String>?): PidFormula {
            require(width in 1..8 && text.length in 1..128)
            val parser = Parser(text,width,names)
            val expression = parser.expression(0)
            require(parser.next() == null) { "Trailing formula input" }
            return PidFormula(expression,width)
        }
    }

    private class Parser(val text: String, val width: Int, val names: List<String>?) {
        var pos = 0
        fun next(): Char? {
            while (text.getOrNull(pos) == ' ') pos++
            return text.getOrNull(pos)
        }

        fun expression(depth: Int): (DoubleArray) -> Double {
            var lhs = term(depth)
            while (true) {
                val op = next()
                if (op != '+' && op != '-') return lhs
                pos++
                val left = lhs
                val right = term(depth)
                lhs = { b -> if (op == '+') left(b)+right(b) else left(b)-right(b) }
            }
        }
        fun term(depth: Int): (DoubleArray) -> Double {
            var lhs = factor(depth)
            while (true) {
                val op = next()
                if (op != '*' && op != '/') return lhs
                pos++
                val left = lhs
                val right = factor(depth)
                lhs = { b ->
                    val v = if (op == '*') left(b)*right(b) else left(b)/right(b)
                    if (v.isFinite()) v else Double.NaN
                }
            }
        }
        fun factor(depth: Int): (DoubleArray) -> Double {
            require(depth <= 16)
            val ch = requireNotNull(next())
            pos++
            if (names != null && ch in 'a'..'z') {
                val start = pos-1
                while (pos < text.length && text[pos] in "abcdefghijklmnopqrstuvwxyz0123456789_") pos++
                val index = names.indexOf(text.substring(start,pos))
                require(index >= 0)
                return { b -> b[index] }
            }
            when (ch) {
                '-' -> {
                    val x = factor(depth+1)
                    return { b -> -x(b) }
                }
                '(' -> {
                    val x = expression(depth+1)
                    require(next() == ')')
                    pos++
                    return x
                }
                in 'A'..'H', in 'a'..'h' -> {
                    val index = ch.uppercaseChar()-'A'
                    require(names == null && index < width)
                    return { b -> b[index].toDouble() }
                }
                else -> {
                    require(ch in '0'..'9' || ch == '.')
                    val start = pos-1
                    while (pos < text.length && text[pos] in "0123456789.") pos++
                    val number = text.substring(start,pos).toDouble()
                    require(number.isFinite())
                    return { number }
                }
            }
        }
    }
}
