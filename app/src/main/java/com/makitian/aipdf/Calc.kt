package com.makitian.aipdf

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Sums the app works out itself, so they don't depend on a small AI's arithmetic:
 * maintenance fluids (Holliday–Segar / 4-2-1) for the weight asked, and "per kg" amounts
 * (mg/kg, mL/kg) read from the passages found, times the weight asked.
 * Shown as "Calculated by the app" above the AI's explanation, and given to the AI as fixed numbers.
 */
object Calc {
    /** One worked line: what was calculated, the working, the result, and which source (1-based; 0 = a standard formula). */
    data class Line(val what: String, val working: String, val result: String, val source: Int)

    private val WEIGHT = Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*(kg|kilos?|kilograms?)\\b")

    /** The weight in the question, in kg (null if none). */
    fun weight(q: String): Double? = WEIGHT.find(q)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it in 0.3..250.0 }

    /** "36kg" → "36 kg", so the AI (and the reader) can't misread it. */
    fun spaced(q: String) = q.replace(Regex("(?i)(\\d)(kg|g|mg|mcg|ml|l|hrs?|h|yrs?|y/o|mos?|wks?|days?|%)\\b")) { m ->
        if (m.groupValues[2] == "%") m.value else m.groupValues[1] + " " + m.groupValues[2]
    }

    fun num(x: Double): String {
        val r = (x * 100).roundToLong() / 100.0
        return if (abs(r - r.roundToLong()) < 1e-9) "%,d".format(r.roundToLong()) else r.toString().trimEnd('0').trimEnd('.')
    }
    private fun plain(x: Double) = num(x).replace(",", "")

    private val MAINT = Regex("(?i)\\bmaintenance\\b|\\bmivf\\b|holliday|4-2-1|\\bivf\\b")

    /** Maintenance fluids for [w] kg: daily by 100/50/20 mL/kg/day and hourly by 4-2-1. */
    fun maintenance(w: Double, plus5: Boolean): List<Line> {
        val a = minOf(w, 10.0); val b = (w - 10).coerceIn(0.0, 10.0); val c = maxOf(w - 20, 0.0)
        val day = 100 * a + 50 * b + 20 * c
        val hour = 4 * a + 2 * b + 1 * c
        fun part(k: Double, rate: Int, unit: String) = "${plain(k)} kg × $rate $unit"
        val dayWork = listOfNotNull(part(a, 100, "mL"), if (b > 0) part(b, 50, "mL") else null, if (c > 0) part(c, 20, "mL") else null).joinToString(" + ")
        val hourWork = listOfNotNull(part(a, 4, "mL"), if (b > 0) part(b, 2, "mL") else null, if (c > 0) part(c, 1, "mL") else null).joinToString(" + ")
        val out = arrayListOf(
            Line("Maintenance fluid per day (Holliday–Segar)", dayWork, "${num(day)} mL/day", 0),
            Line("Maintenance rate per hour (4-2-1 rule)", hourWork, "${num(hour)} mL/hr", 0),
        )
        if (plus5) out += Line("Maintenance + 5%", "${num(day)} mL × 1.05", "${num(day * 1.05)} mL/day", 0)
        return out
    }

    private val PER_KG = Regex("(?i)(\\d+(?:\\.\\d+)?)(?:\\s*(?:-|–|to)\\s*(\\d+(?:\\.\\d+)?))?\\s*(mg|mcg|µg|g|ml|mL|units?|IU|mEq|mmol)\\s*/\\s*kg(\\s*/\\s*(?:dose|day|d|hr|hour|h|min))?")
    private val GENERIC = setOf("dose", "doses", "dosage", "child", "children", "kid", "kids", "infant", "baby", "patient", "adult", "adolescent", "for", "the", "what",
        "how", "much", "many", "give", "given", "calculate", "compute", "kg", "with", "and", "per", "daily", "day", "hour", "hourly", "rate", "amount", "volume",
        "a", "an", "of", "in", "is", "to", "do", "does", "need", "needs", "mg", "ml", "starting", "start", "total", "max", "maximum", "iv", "fluid", "fluids")

    /** The question's own subject words ("paracetamol", "bolus", "moderate"…), with short stems. */
    private fun subject(q: String) = Regex("[\\p{L}][\\p{L}-]+").findAll(q.lowercase()).map { it.value }
        .filter { it.length >= 3 && it !in GENERIC }.map { if (it.length > 6) it.take(it.length - 2) else it }.distinct().toList()

    /**
     * "Per kg" amounts for the weight asked, from the passages: the line (a table row or a sentence) that names what was
     * asked about, and the mg/kg or mL/kg value in it closest to that name (or in its Maximum column when the maximum was asked).
     */
    fun perKg(q: String, w: Double, sources: List<String>): List<Line> {
        val subj = subject(q)
        if (subj.isEmpty()) return emptyList()
        val wantMax = Regex("(?i)\\bmax(imum)?\\b").containsMatchIn(q)
        data class Cand(val src: Int, val line: String, val hits: Int)
        val cands = sources.flatMapIndexed { i, s ->
            s.split(Regex("\\n|(?<=[.;])\\s+(?=[A-Z])")).filter { PER_KG.containsMatchIn(it) }.map { l ->
                val low = l.lowercase(); Cand(i + 1, l.trim(), subj.count { low.contains(it) })
            }
        }.filter { it.hits > 0 }
        val best = cands.maxByOrNull { it.hits } ?: return emptyList()
        val low = best.line.lowercase()
        val at = subj.mapNotNull { s -> low.indexOf(s).takeIf { it >= 0 } }
        val ms = PER_KG.findAll(best.line).toList()
        if (ms.isEmpty()) return emptyList()
        // in a table row, the column names tell which value is the maximum
        val cells = if (best.line.trimStart().startsWith("|")) best.line.split('|').map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
        fun column(m: MatchResult) = cells.firstOrNull { c -> c.contains(m.value) }?.substringBefore(':', "")?.trim()?.takeIf { it.length in 2..40 }
        val chosen = when {
            wantMax -> ms.firstOrNull { m -> column(m)?.contains("max", true) == true || low.substring(maxOf(0, m.range.first - 25), m.range.first).contains("max") } ?: ms.last()
            cells.isNotEmpty() -> ms.firstOrNull { m -> column(m)?.contains("max", true) != true } ?: ms.first()
            else -> ms.minByOrNull { m -> at.minOfOrNull { abs(it - m.range.first) } ?: 0 } ?: ms.first()
        }
        val lo = chosen.groupValues[1].toDouble(); val hi = chosen.groupValues[2].toDoubleOrNull()
        val unit = chosen.groupValues[3].let { if (it.equals("ml", true)) "mL" else it }
        val per = chosen.groupValues[4].replace(Regex("\\s"), "").removePrefix("/").let { when (it.lowercase()) { "d" -> "day"; "h", "hour" -> "hr"; else -> it } }
        val lead = best.line.substringBefore(':', "").trim().takeIf { it.length in 3..40 && it.none { c -> c.isDigit() } && !it.startsWith("|") }
        val name = (cells.firstOrNull()?.substringAfter(':')?.trim()?.takeIf { it.length in 2..40 } ?: lead ?: column(chosen) ?: "From the source")
            .let { if (wantMax) "$it (maximum)" else it }
        val amount = if (hi != null) "${num(lo * w)}–${num(hi * w)} $unit" else "${num(lo * w)} $unit"
        val rate = chosen.value.replace(Regex("\\s+"), " ")
        return listOf(Line(name, "$rate × ${plain(w)} kg", amount + if (per.isNotEmpty()) " per $per".replace("per dose", "per dose") else "", best.src))
    }

    /** All the sums for a question (empty when there's nothing the app can work out). */
    fun work(q0: String, sources: List<String>): List<Line> {
        val q = spaced(q0)
        val w = weight(q) ?: return emptyList()
        return if (MAINT.containsMatchIn(q)) maintenance(w, Regex("(?i)5\\s*%|plus 5\\b").containsMatchIn(q)) else perKg(q, w, sources)
    }

    private val AMOUNT = Regex("(?i)(\\d[\\d,]*(?:\\.\\d+)?)(?:\\s*(?:-|–|to)\\s*(\\d[\\d,]*(?:\\.\\d+)?))?\\s*(mg|mL|ml|g|mcg)(?!\\s*/\\s*kg)(?:\\s*/\\s*|\\s+per\\s+)?(day|24\\s*h(?:ours?)?|hr|hour|h|dose)?\\b")
    private fun period(p: String) = p.lowercase().let { when { it.startsWith("day") || it.startsWith("24") -> "day"; it.startsWith("h") -> "hr"; it == "dose" -> "dose"; else -> "" } }
    private fun amounts(t: String) = AMOUNT.findAll(t).flatMap { m ->
        val unit = m.groupValues[3].lowercase(); val per = period(m.groupValues[4])
        listOfNotNull(m.groupValues[1], m.groupValues[2].ifEmpty { null }).mapNotNull { it.replace(",", "").toDoubleOrNull()?.let { v -> Triple(v, unit, per) } }
    }.toList()

    /**
     * True when the AI's bold result ("**Total: 1216 mL/day**") is a different amount, in the same unit, from the app's
     * own calculation: then the answer says so, so the reader trusts the sum done by the formula.
     */
    fun disagrees(lines: List<Line>, answer: String): Boolean {
        if (lines.isEmpty()) return false
        val ours = lines.flatMap { amounts(it.result) }
        val bold = Regex("\\*\\*([^*\\n]{1,120})\\*\\*").findAll(answer).map { it.groupValues[1] }.filter { b -> !b.contains("Calculated by the app") }
        return bold.flatMap { amounts(it) }.any { (v, unit, per) ->
            val same = ours.filter { it.second == unit && (it.third == per || it.third.isEmpty() || per.isEmpty()) }
            same.isNotEmpty() && same.none { abs(it.first - v) < 0.6 }
        }
    }
    const val DISAGREE = "_⚠️ The AI's own working gives a different amount from the app's calculation at the top. " +
        "The app's sum follows the formula and your book's numbers: check the AI's steps before using them._"

    /** The block shown above the answer. */
    fun block(lines: List<Line>): String = if (lines.isEmpty()) "" else
        "**Calculated by the app** (check it against the source):\n" + lines.joinToString("\n") { l ->
            "- ${l.what}: ${l.working} = **${l.result}**" + if (l.source > 0) " [${l.source}]" else " (standard formula)"
        }

    /** The same, for the AI: fixed numbers to use, not to redo. */
    fun forAi(lines: List<Line>): String = if (lines.isEmpty()) "" else
        "APP CALCULATION (already worked out exactly; use these results as they are, explain them, do not recalculate):\n" +
            lines.joinToString("\n") { l -> "- ${l.what}: ${l.working} = ${l.result}" }
}
