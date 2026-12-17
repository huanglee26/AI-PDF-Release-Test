package com.makitian.aipdf

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Sums the app works out itself, so they don't depend on a small AI's arithmetic:
 * maintenance fluids (Holliday–Segar / 4-2-1) for the weight asked; "per kg" amounts (mg/kg, mL/kg) read from the passages found,
 * times the weight asked, kept under the book's maximum and turned into mL of a liquid when asked; and standard formulas
 * (BMI, body surface area, Parkland, fluid deficit, Glasgow Coma Scale, CURB-65, anion gap, corrected calcium and sodium,
 * eGFR by CKD-EPI 2021, creatinine clearance by Cockcroft–Gault) when the question gives their values.
 * Shown as "Calculated by the app" above the AI's explanation, and given to the AI as fixed numbers.
 */
object Calc {
    /**
     * One worked line: what was calculated, the working, the result, which source (1-based; 0 = a standard formula), a note,
     * and what the result means (a standard category, such as "Obese class I").
     */
    data class Line(val what: String, val working: String, val result: String, val source: Int, val note: String = "", val means: String = "")

    private val WEIGHT = Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*(kg|kilos?|kilograms?)\\b")
    private val POUNDS = Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*(lbs?|pounds?)\\b")

    /** The weight in the question, in kg (pounds are turned into kg; null if none). */
    fun weight(q: String): Double? = WEIGHT.find(q)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it in 0.3..250.0 }
        ?: POUNDS.find(q)?.groupValues?.get(1)?.toDoubleOrNull()?.let { r1(it / 2.2046) }?.takeIf { it in 0.3..250.0 }

    /** "36kg" → "36 kg", so the AI (and the reader) can't misread it. */
    fun spaced(q: String) = q.replace(Regex("(?i)(\\d)(kg|g|mg|mcg|ml|l|lbs?|cm|hrs?|h|yrs?|y/o|mos?|wks?|days?|%)\\b")) { m ->
        if (m.groupValues[2] == "%") m.value else m.groupValues[1] + " " + m.groupValues[2]
    }

    fun num(x: Double): String {
        val r = (x * 100).roundToLong() / 100.0
        return if (abs(r - r.roundToLong()) < 1e-9) String.format(java.util.Locale.US, "%,d", r.roundToLong()) else r.toString().trimEnd('0').trimEnd('.')
    }
    private fun plain(x: Double) = num(x).replace(",", "")
    private fun r1(x: Double) = Math.round(x * 10) / 10.0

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
        "a", "an", "of", "in", "is", "to", "do", "does", "need", "needs", "mg", "ml", "starting", "start", "total", "max", "maximum", "iv", "fluid", "fluids",
        "syrup", "suspension", "liquid", "drops", "elixir", "lbs", "pounds", "form", "volume", "weighing", "weighs", "old", "year", "years",
        "weight", "body", "follow-up", "follow", "male", "female", "man", "woman", "boy", "girl", "patient's", "child's")

    // what is said about the patient isn't what the amount is for ("no kidney problems": not the line on urine output per kg)
    private val PATIENT = Regex("\\b(?:(?:no|not|without|normal|with|has)\\s+)?(?:known\\s+|any\\s+)?(?:kidneys?|renal|liver|hepatic)\\s+(?:problems?|disease|function|failure|impairment|issues?)\\b|\\b(?:not\\s+)?(?:pregnant|breast-?feeding|lactating)\\b")
    private val SEVERITY = Regex("(?i)\\b(?:mild|moderate|severe|some|minimal)\\b")
    private val OVER = Regex("(?i)^[^.;|\\d]{0,30}?\\b(over\\s+(?:the\\s+(?:first|next)\\s+)?\\d+(?:\\s*(?:-|–|to)\\s*\\d+)?\\s*(?:hours?|hrs?|h|min(?:ute)?s?))\\b")

    /** The question's own subject words ("paracetamol", "bolus", "moderate"…), with short stems. */
    private fun subject(q: String) = Regex("[\\p{L}][\\p{L}-]+").findAll(q.lowercase().replace(PATIENT, " ")).map { it.value }
        .filter { it.length >= 3 && it !in GENERIC }.map { if (it.length > 6) it.take(it.length - 2) else it }.distinct().toList()

    /** A passage gives a per-kg amount (mg/kg, mL/kg) for what the question asks about: the dose then needs the weight. */
    fun perKgFor(q: String, sources: List<String>): Boolean {
        val subj = subject(q)
        return subj.isNotEmpty() && sources.any { s -> s.split(Regex("\\n|(?<=[.;])\\s+(?=[A-Z])")).any { l -> PER_KG.containsMatchIn(l) && subj.any { l.lowercase().contains(it) } } }
    }

    /**
     * "Per kg" amounts for the weight asked, from the passages: the line (a table row or a sentence) that names what was
     * asked about, and the mg/kg or mL/kg value in it closest to that name (or in its Maximum column when the maximum was asked).
     */
    fun perKg(q: String, w: Double, sources: List<String>): List<Line> {
        val all = perKgLines(q, w, sources)
        // fluids: when the pages give different amounts ("some" and "severe" dehydration) and the question doesn't say which, all of them
        return if (all.size > 1 && all.map { it.first().working }.distinct().size > 1) all.flatten() else all.firstOrNull().orEmpty()
    }
    private fun perKgLines(q: String, w: Double, sources: List<String>): List<List<Line>> {
        val subj = subject(q)
        if (subj.isEmpty()) return emptyList()
        val urine = Regex("(?i)urin|oligur").containsMatchIn(q)
        val wantMax = Regex("(?i)\\bmax(imum)?\\b").containsMatchIn(q)
        data class Cand(val src: Int, val line: String, val hits: Int)
        val cands = sources.flatMapIndexed { i, s ->
            s.split(Regex("\\n|(?<=[.;])\\s+(?=[A-Z])")).filter { PER_KG.containsMatchIn(it) }.map { l ->
                val low = l.lowercase(); Cand(i + 1, l.trim(), subj.count { low.contains(it) })
            }
        }.filter { it.hits > 0 }
            // how much urine a patient should pass (mL/kg/hr) is not an amount to give
            .filter { urine || !(Regex("(?i)\\burine\\b|\\burinary\\b|oliguria|diuresis").containsMatchIn(it.line) && Regex("(?i)ml\\s*/\\s*kg\\s*/\\s*h").containsMatchIn(it.line)) }
        val top = cands.maxByOrNull { it.hits } ?: return emptyList()
        fun volume(c: Cand) = PER_KG.find(c.line)?.let { it.groupValues[3].equals("ml", true) && it.groupValues[4].isEmpty() } == true
        val ties = if (!volume(top) || wantMax || SEVERITY.containsMatchIn(q)) listOf(top) else cands.filter { it.hits == top.hits && volume(it) }.distinctBy { it.line }.take(4)
        return ties.map { best -> perKgLine(q, w, sources, subj, wantMax, best.src, best.line, ties.size > 1) }.filter { it.isNotEmpty() }.distinctBy { it.first().let { l -> l.what + l.working } }
    }
    private fun perKgLine(q: String, w: Double, sources: List<String>, subj: List<String>, wantMax: Boolean, from: Int, text: String, several: Boolean): List<Line> {
        class Best(val src: Int, val line: String)
        val best = Best(from, text)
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
            // several amounts: say what each one is for
            .let { n -> if (!several) n else {
                val pre = best.line.substring(0, chosen.range.first).substringAfterLast('|').takeLast(60).let { if (it.length == 60) it.substringAfter(' ') else it }.substringAfterLast(';').trim().trimEnd(',', ':', ' ')
                val post = best.line.substring(chosen.range.last + 1).substringBefore('|').take(50).let { if (it.length == 50) it.substringBeforeLast(' ') + "…" else it }.trimEnd('.', ' ')
                (if (cells.isNotEmpty()) "$n: " else "") + "“$pre …$post”" } }
        val rate = chosen.value.replace(Regex("\\s+"), " ")
        val perText = if (per.isNotEmpty()) " per $per" else if (unit == "mL") OVER.find(best.line.substring(chosen.range.last + 1))?.let { " " + it.groupValues[1].replace(Regex("(\\d)(?=h|m)"), "$1 ") } ?: "" else ""
        // the book's maximum in the same row or sentence ("max 500 mg/dose", "Maximum: 2 g per dose"): the dose never goes above it
        val cap = if (wantMax) null else maxCap(best.line.substring(chosen.range.last + 1), unit, per)
        var a = lo * w; var b = hi?.times(w)
        var note = ""
        if (cap != null && (b ?: a) > cap.first) {
            note = "${if (b != null) "${num(a)}–${num(b)}" else num(a)} $unit is above the book's maximum of ${cap.second}"
            if (a >= cap.first) { a = cap.first; b = null } else b = cap.first
        }
        val amount = if (b != null) "${num(a)}–${num(b)} $unit" else "${num(a)} $unit"
        val out = arrayListOf(Line(name, "$rate × ${plain(w)} kg", amount + perText, best.src, note))
        // asked in mL of a syrup or suspension: the volume of the strength in the question or the book ("250 mg/5 mL")
        if (unit == "mg" && Regex("(?i)\\bml\\b|syrup|suspension|liquid|drops|elixir").containsMatchIn(q)) {
            val conc = CONC.find(q)?.let { it to 0 } ?: CONC.find(sources[best.src - 1])?.let { it to best.src }
            if (conc != null) {
                val c = conc.first.groupValues[1].toDouble(); val v = conc.first.groupValues[2].toDouble()
                if (c > 0 && v > 0) {
                    val vol = if (b != null) "${num(a / c * v)}–${num(b / c * v)} mL" else "${num(a / c * v)} mL"
                    out += Line("Volume of the ${plain(c)} mg/${plain(v)} mL form", "${amount.substringBefore(" $unit")} mg ÷ ${plain(c)} mg × ${plain(v)} mL", vol + perText, conc.second)
                }
            }
        }
        return out
    }

    private val CONC = Regex("(?i)(\\d+(?:\\.\\d+)?)\\s*mg\\s*(?:/|per|in)\\s*(\\d+(?:\\.\\d+)?)\\s*ml\\b")
    private val CAP = Regex("(?i)\\b(?:max(?:imum)?\\.?|not (?:to )?exceed(?:ing)?|up to)\\s*(?:of\\s*|:\\s*)?(\\d+(?:\\.\\d+)?)\\s*(mg|g|mcg|µg|ml)\\b(?!\\s*/\\s*kg)" +
        "(?:\\s*(?:/|per|a|each|in)\\s*(dose|day|24\\s*h(?:ours?)?))?")

    /** The maximum written after a per-kg dose, in the dose's own unit, if it's for the same period (per dose, per day). */
    private fun maxCap(after: String, unit: String, per: String): Pair<Double, String>? {
        val m = CAP.find(after) ?: return null
        val v = m.groupValues[1].toDouble()
        val u = m.groupValues[2].lowercase().replace("µg", "mcg")
        val p = m.groupValues[3].lowercase().let { if (it.startsWith("24")) "day" else it }
        if (p.isNotEmpty() && per.isNotEmpty() && p != per) return null
        val factor = when (unit.lowercase() to u) {
            "mg" to "mg", "g" to "g", "mcg" to "mcg", "ml" to "ml" -> 1.0
            "mg" to "g" -> 1000.0; "mcg" to "mg" -> 1000.0; "g" to "mg" -> 0.001; "mg" to "mcg" -> 0.001
            else -> return null
        }
        return v * factor to m.value.substringAfter(m.groupValues[1]).let { "${m.groupValues[1]}$it".trim() }
    }

    /** All the sums for a question (empty when there's nothing the app can work out). */
    fun work(q0: String, sources: List<String>): List<Line> {
        val q = spaced(q0)
        val std = standard(q)
        val w = weight(q)
        val sums = std.ifEmpty {
            if (w == null) emptyList()
            else if (MAINT.containsMatchIn(q)) maintenance(w, Regex("(?i)5\\s*%|plus 5\\b").containsMatchIn(q)) else perKg(q, w, sources)
        }
        if (sums.isEmpty()) return emptyList()
        // a weight in pounds: show the kg it was worked out with
        val lb = if (WEIGHT.find(q) == null) POUNDS.find(q) else null
        return (if (lb != null && w != null) listOf(Line("Weight in kg", "${lb.groupValues[1]} lb ÷ 2.2046", "${num(w)} kg", 0)) else emptyList()) + sums
    }

    // ---------------- standard formulas, when the question gives their values ----------------

    /** The height in the question, in cm. */
    private fun height(q: String): Double? =
        Regex("(?i)(\\d{2,3}(?:\\.\\d+)?)\\s*cm\\b").find(q)?.groupValues?.get(1)?.toDouble()?.takeIf { it in 30.0..250.0 }
            ?: Regex("(?i)\\b(\\d\\.\\d{1,2})\\s*(?:m|meters?|metres?)\\b").find(q)?.groupValues?.get(1)?.toDouble()?.times(100)?.takeIf { it in 30.0..250.0 }

    /** The age in years. */
    private fun age(q: String): Double? = Regex("(?i)\\b(\\d{1,3})\\s*-?\\s*(?:years?|yrs?|y/?o|year-old)\\b|\\bage[ds]?\\s*(?:of\\s*)?(\\d{1,3})\\b").find(q)
        ?.let { (it.groupValues[1].ifEmpty { it.groupValues[2] }).toDoubleOrNull() }?.takeIf { it in 0.0..120.0 }

    /** The value written after a name ("Na 140", "sodium of 128", "urea = 9.5"). */
    private fun value(q: String, names: String): Double? =
        Regex("(?i)\\b(?:$names)(?![a-z])\\s*(?:of|is|was|level|=|:)?\\s*(\\d+(?:\\.\\d+)?)").find(q)?.groupValues?.get(1)?.toDoubleOrNull()

    /** The standard formulas the question asks for, with the values it gives. */
    fun standard(q: String): List<Line> {
        val low = q.lowercase()
        val out = ArrayList<Line>()
        val w = weight(q); val h = height(q)
        if (Regex("\\bbmi\\b|body mass").containsMatchIn(low) && w != null && h != null) out += bmi(w, h)
        if (Regex("\\bbsa\\b|body surface").containsMatchIn(low) && w != null && h != null) out += bsa(w, h)
        val pct = Regex("(\\d+(?:\\.\\d+)?)\\s*%").find(q)?.groupValues?.get(1)?.toDoubleOrNull()
        val burn = Regex("\\bburns?\\b|\\bburned\\b|\\bparkland\\b|\\btbsa\\b").containsMatchIn(low)
        if (burn && w != null && pct != null && pct in 1.0..100.0) out += parkland(w, pct)
        if (!burn && Regex("\\bdeficit\\b|dehydrat").containsMatchIn(low) && w != null && pct != null && pct in 1.0..15.0) out += deficit(w, pct)
        Regex("(?i)\\bE\\s*([1-4])\\s*,?\\s*V\\s*([1-5]|T)\\s*,?\\s*M\\s*([1-6])\\b").find(q)?.let { m ->
            out += gcs(m.groupValues[1].toInt(), m.groupValues[2].toIntOrNull(), m.groupValues[3].toInt())
        }
        if (Regex("\\bcurb").containsMatchIn(low)) {
            val urea = value(q, "urea"); val bun = value(q, "bun|blood urea nitrogen")
            val rr = value(q, "rr|respiratory rate|resp rate|breathing rate")
            val bp = Regex("\\b(\\d{2,3})\\s*/\\s*(\\d{2,3})\\b(?!\\s*(?:mg|ml|mmol|kg))").find(q)
            val confused = Regex("confus|disorient").containsMatchIn(low) && !Regex("\\b(no|not|without)\\s+(\\w+\\s+)?(confus|disorient)").containsMatchIn(low)
            val a = age(q)
            if (listOf(a, urea ?: bun, rr, bp).count { it != null } >= 2)
                out += curb65(confused, urea, bun, rr, bp?.groupValues?.get(1)?.toDouble(), bp?.groupValues?.get(2)?.toDouble(), a)
        }
        if (Regex("anion gap").containsMatchIn(low)) {
            val na = value(q, "na\\+?|sodium"); val cl = value(q, "cl-?|chloride"); val hco3 = value(q, "hco3-?|bicarbonate|bicarb|tco2")
            if (na != null && cl != null && hco3 != null) out += anionGap(na, cl, hco3)
        }
        if (Regex("corrected (calcium|ca)\\b").containsMatchIn(low)) {
            val ca = value(q, "calcium|ca"); val alb = value(q, "albumin|alb")
            if (ca != null && alb != null) correctedCalcium(ca, alb)?.let { out += it }
        }
        if (Regex("corrected (sodium|na)\\b").containsMatchIn(low)) {
            val na = value(q, "sodium|na"); val g = value(q, "glucose|sugar|rbs|fbs|cbg")
            if (na != null && g != null) out += correctedSodium(na, g, g < 40)
        }
        if (Regex("creatinine clearance|\\bcrcl\\b|cockcroft|\\be?gfr\\b|glomerular filtration|kidney function|renal function").containsMatchIn(low)) {
            val a = age(q); val cr = value(q, "serum creatinine|creatinine|creat|scr|cr")
            if (a != null && cr != null) {
                val stated = Regex("µmol|umol|micromol|mg/dl").containsMatchIn(low)
                val umol = Regex("µmol|umol|micromol").containsMatchIn(low) || (!low.contains("mg/dl") && cr > 20)
                val male = Regex("\\b(male|man|men|boy|he|his|mr)\\b").containsMatchIn(low)
                val female = Regex("\\b(female|woman|women|girl|she|her|mrs|ms|pregnant)\\b").containsMatchIn(low)
                out += kidney(a, cr, umol, !stated, if (male == female) null else female, w)
            }
        }
        return out
    }

    // ---------------- the calculators (for questions, and in the calculator picker) ----------------

    private fun band(v: Double, vararg bands: Pair<Double, String>) = bands.firstOrNull { v < it.first }?.second ?: bands.last().second

    fun bmi(w: Double, hCm: Double): List<Line> {
        val m = hCm / 100; val b = r1(w / (m * m))
        val who = band(b, 18.5 to "underweight", 25.0 to "normal", 30.0 to "overweight", 35.0 to "obese class I", 40.0 to "obese class II", Double.MAX_VALUE to "obese class III")
        val asian = band(b, 18.5 to "underweight", 23.0 to "normal", 25.0 to "overweight", Double.MAX_VALUE to "obese")
        return listOf(Line("BMI", "${plain(w)} kg ÷ (${plain(m)} m)²", "${num(b)} kg/m²", 0, means = "WHO: $who; Asia-Pacific cut-offs: $asian"))
    }

    fun bsa(w: Double, hCm: Double) = listOf(Line("Body surface area (Mosteller)", "√(${plain(hCm)} cm × ${plain(w)} kg ÷ 3600)", "${num(sqrt(hCm * w / 3600))} m²", 0))

    fun parkland(w: Double, pct: Double): List<Line> {
        val total = 4 * w * pct
        return listOf(
            Line("Fluid for the first 24 hours (Parkland)", "4 mL × ${plain(w)} kg × ${plain(pct)} (% burned)", "${num(total)} mL", 0),
            Line("First 8 hours from the burn (half)", "${num(total)} mL ÷ 2", "${num(total / 2)} mL (about ${num(r1(total / 2 / 8))} mL/hr)", 0),
            Line("Next 16 hours (the other half)", "${num(total)} mL ÷ 2", "${num(total / 2)} mL (about ${num(r1(total / 2 / 16))} mL/hr)", 0),
        )
    }

    fun deficit(w: Double, pct: Double) = listOf(Line("Fluid deficit", "${plain(pct)} (% dehydration) × ${plain(w)} kg × 10", "${num(pct * w * 10)} mL", 0))

    /** Glasgow Coma Scale; [v] null when intubated (V "T"). */
    fun gcs(e: Int, v: Int?, m: Int): Line = if (v == null) Line("Glasgow Coma Scale", "E$e + V(intubated) + M$m", "${e + m}T", 0)
        else (e + v + m).let { t -> Line("Glasgow Coma Scale", "E$e + V$v + M$m", "$t out of 15", 0, means = band(t.toDouble(), 9.0 to "severe (3–8)", 13.0 to "moderate (9–12)", 16.0 to "mild (13–15)")) }

    /** CURB-65; a sign that isn't given counts 0. Urea in mmol/L, or BUN in mg/dL. */
    fun curb65(confused: Boolean, urea: Double?, bun: Double?, rr: Double?, sbp: Double?, dbp: Double?, age: Double?): Line {
        val parts = listOf(
            "confusion" to (if (confused) 1 else 0),
            (if (bun != null && urea == null) "BUN ${plain(bun)} (>19)" else if (urea != null) "urea ${plain(urea)} (>7)" else "urea not given") to
                (if ((urea ?: 0.0) > 7 || (bun ?: 0.0) > 19) 1 else 0),
            (if (rr != null) "RR ${plain(rr)} (≥30)" else "RR not given") to (if ((rr ?: 0.0) >= 30) 1 else 0),
            (if (sbp != null && dbp != null) "BP ${plain(sbp)}/${plain(dbp)} (<90 or ≤60)" else "BP not given") to
                (if ((sbp != null && sbp < 90) || (dbp != null && dbp <= 60)) 1 else 0),
            (if (age != null) "age ${plain(age)} (≥65)" else "age not given") to (if ((age ?: 0.0) >= 65) 1 else 0),
        )
        val t = parts.sumOf { it.second }
        return Line("CURB-65", parts.joinToString(" + ") { "${it.second} ${it.first}" }, "$t out of 5", 0,
            means = when { t <= 1 -> "low risk: may be treated at home"; t == 2 -> "moderate risk: consider hospital treatment"; else -> "high risk: hospital care; consider ICU if 4–5" })
    }

    fun anionGap(na: Double, cl: Double, hco3: Double): Line = (na - cl - hco3).let { g ->
        Line("Anion gap", "${plain(na)} − (${plain(cl)} + ${plain(hco3)})", "${num(g)} mmol/L", 0,
            means = (if (g > 12) "raised" else if (g < 8) "low" else "within the usual range") + " (usual range about 8–12 mmol/L without potassium; labs differ)")
    }

    /** Corrected calcium: mg/dL with albumin in g/dL, or mmol/L with albumin in g/L ([mmol]; null: told apart by the values). */
    fun correctedCalcium(ca: Double, alb: Double, mmol: Boolean? = null): Line? = when (mmol ?: if (ca < 4 && alb > 10) true else if (ca >= 4 && alb <= 10) false else null) {
        true -> (ca + 0.02 * (40 - alb)).let { c ->
            Line("Corrected calcium", "${plain(ca)} + 0.02 × (40 − ${plain(alb)} g/L)", "${num(c)} mmol/L", 0, means = range(c, 2.1, 2.6, "2.1–2.6 mmol/L", "low", "high")) }
        false -> (ca + 0.8 * (4 - alb)).let { c ->
            Line("Corrected calcium", "${plain(ca)} + 0.8 × (4 − ${plain(alb)} g/dL)", "${num(c)} mg/dL", 0, means = range(c, 8.5, 10.5, "8.5–10.5 mg/dL", "low", "high")) }
        null -> null
    }

    /** Corrected sodium for a high glucose (mg/dL, or mmol/L when [mmol]). */
    fun correctedSodium(na: Double, g0: Double, mmol: Boolean): Line {
        val g = if (mmol) g0 * 18 else g0
        val c = na + 1.6 * (g - 100) / 100
        return Line("Corrected sodium", "${plain(na)} + 1.6 × (${if (mmol) "${plain(g0)} mmol/L × 18" else plain(g0)} − 100) ÷ 100", "${num(c)} mmol/L", 0,
            means = range(c, 135.0, 145.0, "135–145 mmol/L", "low (hyponatraemia)", "high (hypernatraemia)"))
    }

    private fun range(v: Double, lo: Double, hi: Double, text: String, low: String, high: String) =
        (if (v < lo) low else if (v > hi) high else "within the usual range") + " (usual range $text)"

    /**
     * Kidney function from the creatinine, age and sex: eGFR by CKD-EPI 2021 (no weight needed), and creatinine clearance by
     * Cockcroft–Gault when the weight is given. [umol]: the creatinine is in µmol/L (÷ 88.4 for mg/dL); [assumed]: the unit wasn't
     * given, and the box says so. [female] null: the eGFR is given for both. Adults only (18 and over).
     */
    fun kidney(age: Double, cr0: Double, umol: Boolean, assumed: Boolean, female: Boolean?, w: Double?): List<Line> {
        if (age < 18 || cr0 <= 0) return emptyList()
        val cr = if (umol) cr0 / 88.4 else cr0
        val out = ArrayList<Line>()
        if (umol) out += Line("Creatinine in mg/dL", "${plain(cr0)} µmol/L ÷ 88.4", "${num(cr)} mg/dL", 0, if (assumed) "${plain(cr0)} taken as µmol/L" else "")
        fun egfr(f: Boolean): Line {
            val k = if (f) 0.7 else 0.9; val al = if (f) -0.241 else -0.302
            val r = cr / k
            val v = Math.round(142 * Math.pow(minOf(r, 1.0), al) * Math.pow(maxOf(r, 1.0), -1.2) * Math.pow(0.9938, age) * if (f) 1.012 else 1.0)
            return Line("eGFR (CKD-EPI 2021${if (female == null) if (f) ", if female" else ", if male" else ""})",
                "142 × min(${num(cr)} ÷ $k, 1)^${al} × max(${num(cr)} ÷ $k, 1)^−1.200 × 0.9938^${plain(age)}" + if (f) " × 1.012" else "",
                "$v mL/min/1.73 m²", 0, means = "KDIGO " + band(v.toDouble(), 15.0 to "G5: kidney failure", 30.0 to "G4: severely decreased",
                    45.0 to "G3b: moderately to severely decreased", 60.0 to "G3a: mildly to moderately decreased", 90.0 to "G2: mildly decreased",
                    Double.MAX_VALUE to "G1: normal or high") + if (v >= 60) " (CKD only with other signs of kidney damage)" else "")
        }
        if (female == null) { out += egfr(false); out += egfr(true) } else out += egfr(female)
        if (w != null) {
            val v = (140 - age) * w / (72 * cr) * if (female == true) 0.85 else 1.0
            out += Line("Creatinine clearance (Cockcroft–Gault)", "(140 − ${plain(age)}) × ${plain(w)} kg ÷ (72 × ${num(cr)} mg/dL)" +
                if (female == true) " × 0.85" else "", "${num(r1(v))} mL/min", 0, means = "used for adjusting drug doses")
        }
        return out
    }

    /** A dose by weight for the calculator picker: [perKg] (to [hi]) × weight, kept under [max], and in mL of a [strength] mg per [inMl] mL form. */
    fun byWeight(perKg: Double, hi: Double?, unit: String, per: String, w: Double, max: Double?, strength: Double?, inMl: Double?): List<Line> {
        var a = perKg * w; var b = hi?.times(w)
        var note = ""
        if (max != null && max > 0 && (b ?: a) > max) {
            note = "${if (b != null) "${num(a)}–${num(b)}" else num(a)} $unit is above the maximum of ${num(max)} $unit"
            if (a >= max) { a = max; b = null } else b = max
        }
        val perText = if (per.isNotEmpty()) " $per" else ""
        val amount = if (b != null) "${num(a)}–${num(b)} $unit" else "${num(a)} $unit"
        val out = arrayListOf(Line("Dose", "${plain(perKg)}${if (hi != null) "–${plain(hi)}" else ""} $unit/kg × ${plain(w)} kg", amount + perText, 0, note))
        if (unit == "mg" && strength != null && inMl != null && strength > 0 && inMl > 0)
            out += Line("Volume of the ${plain(strength)} mg/${plain(inMl)} mL form", "${amount.substringBefore(" $unit")} mg ÷ ${plain(strength)} mg × ${plain(inMl)} mL",
                (if (b != null) "${num(a / strength * inMl)}–${num(b / strength * inMl)} mL" else "${num(a / strength * inMl)} mL") + perText, 0)
        return out
    }

    // ---------------- more calculators (v1.7) ----------------

    /** Serum osmolality: 2 × Na + glucose + urea, in mg/dL (÷ 18 and ÷ 2.8) or in mmol/L. */
    fun osmolality(na: Double, glucose: Double, urea: Double, mgdl: Boolean): Line {
        val v = if (mgdl) 2 * na + glucose / 18 + urea / 2.8 else 2 * na + glucose + urea
        return Line("Serum osmolality (calculated)", if (mgdl) "2 × ${plain(na)} + ${plain(glucose)} ÷ 18 + ${plain(urea)} (BUN) ÷ 2.8" else
            "2 × ${plain(na)} + ${plain(glucose)} + ${plain(urea)}", "${num(r1(v))} mOsm/kg", 0, means = range(v, 275.0, 295.0, "275–295 mOsm/kg", "low", "high"))
    }

    private val TBW = mapOf("Child" to 0.6, "Adult man" to 0.6, "Adult woman" to 0.5, "Older man" to 0.5, "Older woman" to 0.45)

    /** Free water deficit: total body water × (Na ÷ 140 − 1). */
    fun freeWater(na: Double, w: Double, who: String): Line? {
        val f = TBW[who] ?: return null
        val tbw = w * f
        val v = tbw * (na / 140 - 1)
        return Line("Free water deficit", "${plain(w)} kg × $f (total body water) × (${plain(na)} ÷ 140 − 1)", "${num(r1(v))} L", 0,
            means = if (v <= 0) "no free water deficit (sodium not high)" else "replace slowly; lower sodium by no more than about 10 mmol/L in 24 hours")
    }

    /** The fluids for the Adrogué–Madias formula: sodium and potassium in mmol/L. */
    val INFUSATES = linkedMapOf("3% saline" to (513.0 to 0.0), "0.9% saline" to (154.0 to 0.0), "Ringer's lactate" to (130.0 to 4.0),
        "0.45% saline" to (77.0 to 0.0), "5% dextrose" to (0.0 to 0.0))

    /** Adrogué–Madias: the change in serum sodium from 1 L of a fluid = (fluid Na + K − serum Na) ÷ (total body water + 1). */
    fun adrogue(na: Double, w: Double, who: String, fluid: String): Line? {
        val f = TBW[who] ?: return null
        val (fna, fk) = INFUSATES[fluid] ?: return null
        val tbw = w * f
        val v = (fna + fk - na) / (tbw + 1)
        return Line("Change in sodium from 1 L of $fluid (Adrogué–Madias)", "(${plain(fna)}${if (fk > 0) " + ${plain(fk)}" else ""} − ${plain(na)}) ÷ (${plain(w)} kg × $f + 1)",
            "${if (v > 0) "+" else ""}${num(r1(v))} mmol/L", 0,
            means = "keep the change within about 8–10 mmol/L in 24 hours (less if at high risk of osmotic demyelination); recheck sodium often")
    }

    fun meanArterial(sbp: Double, dbp: Double): Line = ((sbp + 2 * dbp) / 3).let { v ->
        Line("Mean arterial pressure", "(${plain(sbp)} + 2 × ${plain(dbp)}) ÷ 3", "${Math.round(v)} mmHg", 0, means = if (v < 65) "below the usual target of 65 mmHg" else "at or above the usual target of 65 mmHg")
    }

    /** QTc from the QT (ms) and heart rate: Bazett (QT ÷ √RR) and Fridericia (QT ÷ ∛RR), RR = 60 ÷ heart rate (s). */
    fun qtc(qt: Double, hr: Double): List<Line> {
        val rr = 60 / hr
        val means = { v: Double -> if (v > 500) "markedly prolonged (> 500 ms)" else if (v > 470) "prolonged (> 470 ms in women, > 450 ms in men)" else if (v > 450) "prolonged in men (> 450 ms)" else "not prolonged" }
        val b = qt / sqrt(rr); val f = qt / Math.cbrt(rr)
        return listOf(Line("QTc (Bazett)", "${plain(qt)} ÷ √(60 ÷ ${plain(hr)})", "${Math.round(b)} ms", 0, means = means(b)),
            Line("QTc (Fridericia)", "${plain(qt)} ÷ ∛(60 ÷ ${plain(hr)})", "${Math.round(f)} ms", 0, means = means(f)))
    }

    /** A–a gradient at sea level: FiO₂ × (760 − 47) − PaCO₂ ÷ 0.8 − PaO₂; expected about age ÷ 4 + 4. */
    fun aaGradient(fio2pct: Double, pao2: Double, paco2: Double, age: Double?): Line {
        val pA = fio2pct / 100 * 713 - paco2 / 0.8
        val g = pA - pao2
        val expected = age?.let { it / 4 + 4 }
        return Line("A–a gradient", "${plain(fio2pct / 100)} × 713 − ${plain(paco2)} ÷ 0.8 − ${plain(pao2)}", "${num(r1(g))} mmHg", 0,
            means = expected?.let { "expected for age about ${num(r1(it))} mmHg: " + if (g > it) "raised" else "normal" } ?: "raised if above about (age ÷ 4) + 4")
    }

    /** CHA₂DS₂-VASc. */
    fun chadsVasc(age: Double, female: Boolean, chf: Boolean, htn: Boolean, dm: Boolean, stroke: Boolean, vascular: Boolean): Line {
        val parts = listOf("heart failure" to (if (chf) 1 else 0), "hypertension" to (if (htn) 1 else 0),
            "age ${plain(age)}" to (if (age >= 75) 2 else if (age >= 65) 1 else 0), "diabetes" to (if (dm) 1 else 0),
            "stroke/TIA/embolism" to (if (stroke) 2 else 0), "vascular disease" to (if (vascular) 1 else 0), "female" to (if (female) 1 else 0))
        val t = parts.sumOf { it.second }
        val men = if (female) t - 1 else t
        return Line("CHA₂DS₂-VASc", parts.filter { it.second > 0 }.joinToString(" + ") { "${it.second} ${it.first}" }.ifEmpty { "0" }, "$t", 0,
            means = when { men <= 0 -> "low risk: no anticoagulation usually"; men == 1 -> "consider anticoagulation"; else -> "anticoagulation usually recommended" } +
                " (check your current guideline)")
    }

    /** Centor score with the McIsaac age points. */
    fun centor(exudate: Boolean, nodes: Boolean, fever: Boolean, noCough: Boolean, age: Double): Line {
        val ageP = if (age < 15) 1 else if (age >= 45) -1 else 0
        val t = listOf(exudate, nodes, fever, noCough).count { it } + ageP
        return Line("Centor (McIsaac)", listOf("exudate/swelling" to exudate, "tender anterior nodes" to nodes, "fever > 38 °C" to fever, "no cough" to noCough)
            .joinToString(" + ") { "${if (it.second) 1 else 0} ${it.first}" } + " + ${ageP} age ${plain(age)}", "$t", 0,
            means = when { t <= 1 -> "strep throat unlikely: no test or antibiotic"; t <= 3 -> "test (rapid strep test or culture)"; else -> "test, or treat as your guideline says" })
    }

    fun apgar(vararg items: Int): Line = items.sum().let { t ->
        Line("APGAR", "appearance ${items[0]} + pulse ${items[1]} + grimace ${items[2]} + activity ${items[3]} + respiration ${items[4]}", "$t out of 10", 0,
            means = if (t >= 7) "reassuring (7–10)" else if (t >= 4) "moderately abnormal (4–6)" else "low (0–3): needs immediate help")
    }

    /** Child-Pugh from bilirubin (mg/dL), albumin (g/dL), INR, ascites and encephalopathy (1 = none … 3 = severe). */
    fun childPugh(bili: Double, alb: Double, inr: Double, ascites: Int, enceph: Int): Line {
        val b = if (bili < 2) 1 else if (bili <= 3) 2 else 3
        val a = if (alb > 3.5) 1 else if (alb >= 2.8) 2 else 3
        val i = if (inr < 1.7) 1 else if (inr <= 2.3) 2 else 3
        val t = b + a + i + ascites + enceph
        return Line("Child-Pugh", "$b bilirubin + $a albumin + $i INR + $ascites ascites + $enceph encephalopathy", "$t points", 0,
            means = if (t <= 6) "class A (5–6)" else if (t <= 9) "class B (7–9)" else "class C (10–15)")
    }

    /** MELD (original): 3.78 ln(bilirubin) + 11.2 ln(INR) + 9.57 ln(creatinine) + 6.43; values under 1 count as 1, creatinine at most 4 (4 on dialysis). */
    fun meld(bili0: Double, inr0: Double, cr0: Double, dialysis: Boolean): Line {
        val bili = maxOf(bili0, 1.0); val inr = maxOf(inr0, 1.0); val cr = if (dialysis) 4.0 else cr0.coerceIn(1.0, 4.0)
        val v = Math.round(3.78 * kotlin.math.ln(bili) + 11.2 * kotlin.math.ln(inr) + 9.57 * kotlin.math.ln(cr) + 6.43)
        return Line("MELD", "3.78 × ln(${plain(bili)}) + 11.2 × ln(${plain(inr)}) + 9.57 × ln(${plain(cr)}) + 6.43", "$v", 0,
            means = "3-month mortality roughly " + when { v < 10 -> "2%"; v < 20 -> "6%"; v < 30 -> "20%"; v < 40 -> "53%"; else -> "71%" })
    }

    // ---------------- more calculators (v1.8) ----------------

    /** Winter's formula: the PaCO₂ expected in a metabolic acidosis = 1.5 × HCO₃ + 8 (± 2). */
    fun winter(hco3: Double, paco2: Double?): Line {
        val e = 1.5 * hco3 + 8
        return Line("Expected PaCO₂ (Winter's formula)", "1.5 × ${plain(hco3)} + 8 ± 2", "${num(r1(e - 2))}–${num(r1(e + 2))} mmHg", 0,
            means = paco2?.let { "measured ${plain(it)} mmHg: " + when { it > e + 2 -> "higher than expected, so a respiratory acidosis too"
                it < e - 2 -> "lower than expected, so a respiratory alkalosis too"; else -> "as expected: the breathing makes up for the acidosis" } }
                ?: "a measured PaCO₂ outside this range means a second (respiratory) problem")
    }

    /** Delta ratio: (anion gap − 12) ÷ (24 − HCO₃). */
    fun deltaRatio(na: Double, cl: Double, hco3: Double): Line? {
        if (hco3 >= 24) return null
        val ag = na - cl - hco3
        val d = (ag - 12) / (24 - hco3)
        return Line("Delta ratio", "(anion gap ${plain(ag)} − 12) ÷ (24 − ${plain(hco3)})", num((d * 100).roundToLong() / 100.0), 0,
            means = when { d < 0.4 -> "under 0.4: normal anion gap (hyperchloraemic) acidosis"; d < 0.8 -> "0.4–0.8: high and normal anion gap acidosis together"
                d <= 2 -> "0.8–2: high anion gap acidosis alone"; else -> "over 2: high anion gap acidosis with a metabolic alkalosis (or a compensated respiratory acidosis)" })
    }

    /** Fractional excretion of sodium (creatinine in the same unit in urine and blood). */
    fun fena(una: Double, pna: Double, ucr: Double, pcr: Double): Line = (una * pcr / (pna * ucr) * 100).let { v ->
        Line("FENa", "(${plain(una)} × ${plain(pcr)}) ÷ (${plain(pna)} × ${plain(ucr)}) × 100", "${num((v * 100).roundToLong() / 100.0)}%", 0,
            note = "urine and blood creatinine in the same unit",
            means = (if (v < 1) "under 1%: pre-renal" else if (v > 2) "over 2%: intrinsic kidney injury (e.g. ATN)" else "1–2%: in between") + "; after diuretics use FEUrea")
    }

    /** Fractional excretion of urea: better than FENa after diuretics. */
    fun feurea(uurea: Double, purea: Double, ucr: Double, pcr: Double): Line = (uurea * pcr / (purea * ucr) * 100).let { v ->
        Line("FEUrea", "(${plain(uurea)} × ${plain(pcr)}) ÷ (${plain(purea)} × ${plain(ucr)}) × 100", "${num(r1(v))}%", 0, note = "same units in urine and blood",
            means = if (v <= 35) "35% or less: pre-renal" else if (v > 50) "over 50%: intrinsic kidney injury" else "35–50%: in between")
    }

    /** Osmolal gap: measured − calculated osmolality. */
    fun osmolalGap(measured: Double, na: Double, glucose: Double, urea: Double, mgdl: Boolean): List<Line> {
        val calc = osmolality(na, glucose, urea, mgdl)
        val c = calc.result.substringBefore(" ").replace(",", "").toDouble()
        val g = measured - c
        return listOf(calc, Line("Osmolal gap", "${plain(measured)} measured − ${num(c)} calculated", "${num(r1(g))} mOsm/kg", 0,
            means = if (g > 10) "over 10: raised (think of toxic alcohols such as methanol or ethylene glycol, or ethanol)" else "10 or less: normal"))
    }

    /** Ideal body weight (Devine) and adjusted body weight (ideal + 0.4 × the extra). */
    fun bodyWeights(cm: Double, female: Boolean, actual: Double?): List<Line> {
        val inches = cm / 2.54
        val ibw = (if (female) 45.5 else 50.0) + 2.3 * (inches - 60)
        val out = arrayListOf(Line("Ideal body weight (Devine)", "${if (female) "45.5" else "50"} + 2.3 × (${num(r1(inches))} in − 60)", "${num(r1(ibw))} kg", 0,
            note = if (cm < 152.4) "less reliable under 152 cm (5 ft)" else ""))
        if (actual != null && actual > 0) out += if (actual > ibw) Line("Adjusted body weight", "${num(r1(ibw))} + 0.4 × (${plain(actual)} − ${num(r1(ibw))})",
            "${num(r1(ibw + 0.4 * (actual - ibw)))} kg", 0, means = "actual weight is ${Math.round(actual / ibw * 100)}% of ideal; adjusted weight is used for some drug doses in obesity")
            else Line("Weight to use", "actual ${plain(actual)} kg is not above ideal", "${plain(actual)} kg", 0, means = "use the actual weight")
        return out
    }

    /** Absolute neutrophil count = WBC × (neutrophils + bands) %. */
    fun anc(wbc: Double, segs: Double, bands: Double): Line = (wbc * (segs + bands) / 100).let { v ->
        Line("Absolute neutrophil count", "${plain(wbc)} × (${plain(segs)}% + ${plain(bands)}%)", "${num((v * 100).roundToLong() / 100.0)} × 10⁹/L (${num(Math.round(v * 1000).toDouble())} cells/µL)", 0,
            means = when { v >= 1.5 -> "1.5 or more: normal"; v >= 1.0 -> "1.0–1.5: mild neutropenia"; v >= 0.5 -> "0.5–1.0: moderate neutropenia"; else -> "under 0.5: severe neutropenia (high infection risk)" })
    }

    /** Corrected reticulocyte count and reticulocyte production index. */
    fun reticulocytes(retic: Double, hct: Double): List<Line> {
        val c = retic * hct / 45
        val mat = when { hct >= 40 -> 1.0; hct >= 35 -> 1.5; hct >= 25 -> 2.0; hct >= 15 -> 2.5; else -> 3.0 }
        val rpi = c / mat
        return listOf(Line("Corrected reticulocyte count", "${plain(retic)}% × ${plain(hct)} ÷ 45", "${num((c * 100).roundToLong() / 100.0)}%", 0),
            Line("Reticulocyte production index", "${num((c * 100).roundToLong() / 100.0)} ÷ ${plain(mat)} (maturation time for a haematocrit of ${plain(hct)}%)",
                num((rpi * 100).roundToLong() / 100.0), 0,
                means = if (rpi < 2) "under 2: the marrow is not making enough (low production: iron, B12/folate, marrow problem)" else "2 or more: the marrow is responding (blood loss or haemolysis)"))
    }

    /** LDL cholesterol (Friedewald): total − HDL − triglycerides ÷ 5 (mg/dL) or ÷ 2.2 (mmol/L). */
    fun ldl(tc: Double, hdl: Double, tg: Double, mmol: Boolean): Line? {
        if (tg > (if (mmol) 4.5 else 400.0)) return Line("LDL cholesterol (Friedewald)", "triglycerides ${plain(tg)} ${if (mmol) "mmol/L" else "mg/dL"}", "not valid", 0,
            means = "the formula is not valid with triglycerides over ${if (mmol) "4.5 mmol/L" else "400 mg/dL"}: measure LDL directly")
        val v = tc - hdl - tg / (if (mmol) 2.2 else 5.0)
        val mg = if (mmol) v * 38.67 else v
        return Line("LDL cholesterol (Friedewald)", "${plain(tc)} − ${plain(hdl)} − ${plain(tg)} ÷ ${if (mmol) "2.2" else "5"}",
            if (mmol) "${num((v * 100).roundToLong() / 100.0)} mmol/L" else "${Math.round(v)} mg/dL", 0,
            means = when { mg < 100 -> "optimal (under 100 mg/dL, 2.6 mmol/L)"; mg < 130 -> "near optimal (100–129 mg/dL)"; mg < 160 -> "borderline high (130–159 mg/dL)"
                mg < 190 -> "high (160–189 mg/dL)"; else -> "very high (190 mg/dL, 4.9 mmol/L or more)" } + "; targets depend on the patient's risk")
    }

    /** Pack-years = cigarettes a day ÷ 20 × years smoked. */
    fun packYears(perDay: Double, years: Double): Line = (perDay / 20 * years).let { v ->
        Line("Pack-years", "${plain(perDay)} cigarettes a day ÷ 20 × ${plain(years)} years", num(r1(v)), 0,
            means = if (v >= 20) "20 or more: meets the pack-year criterion for yearly lung cancer screening (USPSTF: age 50–80, still smoking or quit within 15 years)"
                else "under 20 pack-years")
    }

    /** Equal anti-inflammatory doses of the corticosteroids. */
    val STEROIDS = linkedMapOf("Hydrocortisone" to 20.0, "Prednisone" to 5.0, "Prednisolone" to 5.0, "Methylprednisolone" to 4.0,
        "Triamcinolone" to 4.0, "Dexamethasone" to 0.75, "Betamethasone" to 0.6)

    fun steroids(drug: String, mg: Double): List<Line> {
        val base = STEROIDS[drug] ?: return emptyList()
        return STEROIDS.filterKeys { it != drug }.map { (d, eq) ->
            Line(d, "${plain(mg)} mg ÷ ${plain(base)} × ${plain(eq)}", "${num(mg / base * eq)} mg", 0)
        }.let { it.dropLast(1) + it.last().copy(means = "same anti-inflammatory effect; salt-retaining effect and how long each lasts differ") }
    }

    /** qSOFA. */
    fun qsofa(rr22: Boolean, mental: Boolean, sbp100: Boolean): Line = listOf(rr22, mental, sbp100).count { it }.let { t ->
        Line("qSOFA", "${if (rr22) 1 else 0} breathing 22/min or more + ${if (mental) 1 else 0} altered mental state + ${if (sbp100) 1 else 0} systolic 100 or less", "$t out of 3", 0,
            means = if (t >= 2) "2 or more: higher risk of a poor outcome; look for sepsis and organ dysfunction" else "under 2: lower risk, but it does not rule out sepsis")
    }

    private fun points(parts: List<Pair<String, Double>>) =
        parts.filter { it.second != 0.0 }.joinToString(" + ") { "${plain(it.second)} ${it.first}" }.replace("+ -", "− ").ifEmpty { "0" } to parts.sumOf { it.second }

    /** Wells score for pulmonary embolism. */
    fun wellsPe(dvt: Boolean, likely: Boolean, hr: Boolean, immob: Boolean, prior: Boolean, haemoptysis: Boolean, cancer: Boolean): Line {
        val (w, t) = points(listOf("signs of DVT" to (if (dvt) 3.0 else 0.0), "PE most likely" to (if (likely) 3.0 else 0.0), "heart rate over 100" to (if (hr) 1.5 else 0.0),
            "immobilised or recent surgery" to (if (immob) 1.5 else 0.0), "previous DVT/PE" to (if (prior) 1.5 else 0.0),
            "haemoptysis" to (if (haemoptysis) 1.0 else 0.0), "cancer" to (if (cancer) 1.0 else 0.0)))
        return Line("Wells (PE)", w, plain(t), 0, means = (if (t > 4) "over 4: PE likely, image (CT pulmonary angiogram)" else "4 or less: PE unlikely, D-dimer first") +
            "; three levels: " + (if (t > 6) "high (over 6)" else if (t >= 2) "moderate (2–6)" else "low (under 2)"))
    }

    /** Wells score for deep vein thrombosis. */
    fun wellsDvt(items: List<Boolean>, other: Boolean): Line {
        val names = listOf("cancer", "paralysis or recent cast", "bedridden or recent surgery", "tender along deep veins", "whole leg swollen",
            "calf 3 cm bigger", "pitting oedema of that leg", "collateral veins", "previous DVT")
        val (w, t) = points(names.zip(items).map { (n, b) -> n to (if (b) 1.0 else 0.0) } + ("other diagnosis as likely" to (if (other) -2.0 else 0.0)))
        return Line("Wells (DVT)", w, plain(t), 0, means = if (t >= 2) "2 or more: DVT likely, ultrasound" else "under 2: DVT unlikely, D-dimer first")
    }

    /** HAS-BLED bleeding risk on anticoagulation. */
    fun hasBled(items: List<Boolean>): Line {
        val names = listOf("hypertension", "kidney disease", "liver disease", "stroke", "bleeding", "labile INR", "age over 65", "drugs", "alcohol")
        val (w, t) = points(names.zip(items).map { (n, b) -> n to (if (b) 1.0 else 0.0) })
        return Line("HAS-BLED", w, "${t.toInt()} out of 9", 0, means = if (t >= 3) "3 or more: high bleeding risk; correct what can be corrected and review often (not by itself a reason to stop anticoagulation)"
            else "0–2: lower bleeding risk")
    }

    /** Alvarado score (MANTRELS) for appendicitis. */
    fun alvarado(items: List<Boolean>): Line {
        val names = listOf("pain moved to right lower quadrant" to 1.0, "anorexia" to 1.0, "nausea/vomiting" to 1.0, "right lower quadrant tenderness" to 2.0,
            "rebound" to 1.0, "temperature 37.3 °C or more" to 1.0, "WBC over 10,000" to 2.0, "neutrophils over 75%" to 1.0)
        val (w, t) = points(names.zip(items).map { (n, b) -> n.first to (if (b) n.second else 0.0) })
        return Line("Alvarado", w, "${t.toInt()} out of 10", 0, means = when { t <= 4 -> "1–4: appendicitis unlikely"; t <= 6 -> "5–6: possible (observe, consider imaging)"
            t <= 8 -> "7–8: probable"; else -> "9–10: very probable" })
    }

    /** Bishop score from the cervix: each item 0–3 (consistency and position 0–2). */
    fun bishop(dil: Int, eff: Int, station: Int, consistency: Int, position: Int): Line {
        val t = dil + eff + station + consistency + position
        return Line("Bishop score", "$dil dilation + $eff effacement + $station station + $consistency consistency + $position position", "$t out of 13", 0,
            means = if (t >= 8) "8 or more: favourable cervix (induction likely to succeed)" else if (t <= 6) "6 or less: unfavourable (cervical ripening usually needed)" else "7: in between")
    }

    /** A child's weight (APLS formulas) and tracheal tube size from the age. */
    fun childByAge(age: Double, months: Boolean): List<Line> {
        val m = if (months) age else age * 12
        if (m < 0 || m > 12 * 12) return emptyList()
        val y = m / 12
        val w = when { m < 12 -> Line("Weight estimate (APLS)", "0.5 × ${plain(m)} months + 4", "${num(r1(0.5 * m + 4))} kg", 0)
            y < 6 -> Line("Weight estimate (APLS)", "2 × ${plain(r1(y))} years + 8", "${num(r1(2 * y + 8))} kg", 0)
            else -> Line("Weight estimate (APLS)", "3 × ${plain(r1(y))} years + 7", "${num(r1(3 * y + 7))} kg", 0) }
        val out = arrayListOf(w.copy(note = "weigh the child when you can"))
        if (y >= 1) {
            val un = y / 4 + 4; val cu = y / 4 + 3.5
            out += Line("Tracheal tube size (internal diameter)", "${plain(r1(y))} ÷ 4 + 4 uncuffed; ÷ 4 + 3.5 cuffed", "${num(Math.round(un * 2) / 2.0)} mm uncuffed, ${num(Math.round(cu * 2) / 2.0)} mm cuffed", 0)
            out += Line("Tube depth at the lips (oral)", "${plain(r1(y))} ÷ 2 + 12", "${num(r1(y / 2 + 12))} cm", 0, means = "check placement clinically and with CO₂ detection")
        }
        return out
    }

    /** Light's criteria: an exudate if any one is met. */
    fun lights(pProt: Double, sProt: Double, pLdh: Double, sLdh: Double, uln: Double?): Line {
        val a = pProt / sProt; val b = pLdh / sLdh
        val parts = listOf("protein ratio ${num((a * 100).roundToLong() / 100.0)}${if (a > 0.5) " > 0.5 ✓" else ""}",
            "LDH ratio ${num((b * 100).roundToLong() / 100.0)}${if (b > 0.6) " > 0.6 ✓" else ""}") +
            listOfNotNull(uln?.let { "fluid LDH ${plain(pLdh)} vs ⅔ of upper limit ${num(r1(it * 2 / 3))}${if (pLdh > it * 2 / 3) " ✓" else ""}" })
        val ex = a > 0.5 || b > 0.6 || (uln != null && pLdh > uln * 2 / 3)
        return Line("Light's criteria (pleural fluid)", parts.joinToString("; "), if (ex) "exudate" else "transudate", 0,
            means = if (ex) "at least one criterion met: exudate (infection, cancer, inflammation)" else "no criterion met: transudate (heart failure, cirrhosis, nephrotic syndrome)")
    }

    /** PHQ-9 depression screen. [items]: 9 answers 0–3. */
    fun phq9(items: List<Int>): Line {
        val t = items.sum()
        return Line("PHQ-9", items.joinToString(" + "), "$t out of 27", 0,
            means = when { t <= 4 -> "0–4: minimal"; t <= 9 -> "5–9: mild"; t <= 14 -> "10–14: moderate"; t <= 19 -> "15–19: moderately severe"; else -> "20–27: severe" } +
                " depression symptoms" + if (items.getOrElse(8) { 0 } > 0) ". ⚠️ The last question (thoughts of death or self-harm) is not 0: ask about suicide risk now, whatever the total" else "")
    }

    /** GAD-7 anxiety screen. [items]: 7 answers 0–3. */
    fun gad7(items: List<Int>): Line = items.sum().let { t ->
        Line("GAD-7", items.joinToString(" + "), "$t out of 21", 0,
            means = when { t <= 4 -> "0–4: minimal"; t <= 9 -> "5–9: mild"; t <= 14 -> "10–14: moderate"; else -> "15–21: severe" } + " anxiety" +
                if (t >= 10) "; 10 or more: assess further" else "")
    }

    // ---------------- more calculators (v1.9) ----------------

    /** NEWS2 (SpO₂ scale 1). */
    fun news2(rr: Double, spo2: Double, oxygen: Boolean, sbp: Double, hr: Double, alert: Boolean, temp: Double): Line {
        val parts = listOf(
            "breathing" to when { rr <= 8 -> 3; rr <= 11 -> 1; rr <= 20 -> 0; rr <= 24 -> 2; else -> 3 },
            "SpO₂" to when { spo2 <= 91 -> 3; spo2 <= 93 -> 2; spo2 <= 95 -> 1; else -> 0 },
            "oxygen" to if (oxygen) 2 else 0,
            "systolic" to when { sbp <= 90 -> 3; sbp <= 100 -> 2; sbp <= 110 -> 1; sbp < 220 -> 0; else -> 3 },
            "pulse" to when { hr <= 40 -> 3; hr <= 50 -> 1; hr <= 90 -> 0; hr <= 110 -> 1; hr <= 130 -> 2; else -> 3 },
            "consciousness" to if (alert) 0 else 3,
            "temperature" to when { temp <= 35.0 -> 3; temp <= 36.0 -> 1; temp <= 38.0 -> 0; temp <= 39.0 -> 1; else -> 2 })
        val t = parts.sumOf { it.second }
        return Line("NEWS2", parts.joinToString(" + ") { "${it.second} ${it.first}" }, "$t", 0,
            note = "SpO₂ scale 1 (use scale 2 for known hypercapnic respiratory failure)",
            means = when { t >= 7 -> "7 or more: high, emergency response"; t >= 5 -> "5–6: medium, urgent response"
                parts.any { it.second == 3 } -> "low total but one item scores 3: urgent ward review"; else -> "0–4: low" })
    }

    /** PERC rule: all eight absent (with a low clinical chance) rules out PE without testing. */
    fun perc(items: List<Boolean>): Line {
        val n = items.count { it }
        return Line("PERC rule", "$n of 8 criteria present", if (n == 0) "negative" else "positive", 0,
            means = if (n == 0) "all absent: with a low clinical chance (under 15%), PE is ruled out without more tests" else "one or more present: PERC can't rule out PE (use Wells / D-dimer)")
    }

    /** BISAP for acute pancreatitis. */
    fun bisap(items: List<Boolean>): Line = items.count { it }.let { t ->
        Line("BISAP", "BUN, mental state, SIRS, age over 60, pleural effusion: $t present", "$t out of 5", 0,
            means = if (t >= 3) "3 or more: higher risk of death and organ failure" else "0–2: lower risk")
    }

    /** HEART score for chest pain. */
    fun heart(history: Int, ecg: Int, age: Double, risk: Int, troponin: Int): Line {
        val a = when { age < 45 -> 0; age < 65 -> 1; else -> 2 }
        val t = history + ecg + a + risk + troponin
        return Line("HEART score", "$history history + $ecg ECG + $a age + $risk risk factors + $troponin troponin", "$t out of 10", 0,
            means = when { t <= 3 -> "0–3: low risk of a major cardiac event in 6 weeks (about 2%)"; t <= 6 -> "4–6: moderate risk (about 12–17%)"; else -> "7–10: high risk (50–65%)" })
    }

    /** ABCD² after a TIA. */
    fun abcd2(age60: Boolean, bp: Boolean, clinical: Int, duration: Int, diabetes: Boolean): Line {
        val t = (if (age60) 1 else 0) + (if (bp) 1 else 0) + clinical + duration + (if (diabetes) 1 else 0)
        return Line("ABCD²", "${if (age60) 1 else 0} age + ${if (bp) 1 else 0} blood pressure + $clinical clinical + $duration duration + ${if (diabetes) 1 else 0} diabetes",
            "$t out of 7", 0, means = when { t <= 3 -> "0–3: low 2-day stroke risk (about 1%)"; t <= 5 -> "4–5: moderate (about 4%)"; else -> "6–7: high (about 8%)" })
    }

    /** Glasgow-Blatchford score for upper GI bleeding. [urea] in mmol/L. */
    fun blatchford(urea: Double, hb: Double, female: Boolean, sbp: Double, pulse100: Boolean, melaena: Boolean, syncope: Boolean, liver: Boolean, heartFailure: Boolean): Line {
        val u = when { urea < 6.5 -> 0; urea < 8 -> 2; urea < 10 -> 3; urea < 25 -> 4; else -> 6 }
        val h = if (female) when { hb >= 12 -> 0; hb >= 10 -> 1; else -> 6 } else when { hb >= 13 -> 0; hb >= 12 -> 1; hb >= 10 -> 3; else -> 6 }
        val b = when { sbp >= 110 -> 0; sbp >= 100 -> 1; sbp >= 90 -> 2; else -> 3 }
        val o = (if (pulse100) 1 else 0) + (if (melaena) 1 else 0) + (if (syncope) 2 else 0) + (if (liver) 2 else 0) + (if (heartFailure) 2 else 0)
        val t = u + h + b + o
        return Line("Glasgow-Blatchford", "$u urea + $h haemoglobin + $b systolic + $o other", "$t", 0,
            means = if (t == 0) "0: low risk; outpatient care can be considered" else "1 or more: more likely to need a transfusion or endoscopic treatment (higher scores, higher risk)")
    }

    /** Serum–ascites albumin gradient. */
    fun saag(serum: Double, ascites: Double): Line = (serum - ascites).let { g ->
        Line("SAAG", "${plain(serum)} − ${plain(ascites)}", "${num((g * 100).roundToLong() / 100.0)} g/dL", 0,
            means = if (g >= 1.1) "1.1 or more: portal hypertension (cirrhosis, heart failure, Budd-Chiari)" else "under 1.1: not portal hypertension (peritoneal cancer, TB, pancreatitis, nephrotic)")
    }

    /** Due date (Naegele: first day of the last period + 280 days) and age of gestation today. */
    fun dueDate(lmp: java.time.LocalDate, today: java.time.LocalDate = java.time.LocalDate.now()): List<Line> {
        val f = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)
        val edd = lmp.plusDays(280)
        val days = java.time.temporal.ChronoUnit.DAYS.between(lmp, today)
        val out = arrayListOf(Line("Due date (Naegele)", "${lmp.format(f)} + 280 days", edd.format(f), 0))
        if (days in 0..320) out += Line("Age of gestation today", "${today.format(f)} − ${lmp.format(f)} = $days days", "${days / 7} weeks ${days % 7} days", 0,
            means = when { days < 98 -> "first trimester"; days < 196 -> "second trimester"; days < 259 -> "third trimester (preterm before 37 weeks)"; days < 294 -> "term (37–41 weeks)"; else -> "post-term (42 weeks or more)" })
        return out
    }

    /** Anion gap corrected for a low albumin: + 2.5 for each g/dL under 4. */
    fun anionGapAlbumin(na: Double, cl: Double, hco3: Double, alb: Double): Line {
        val ag = na - cl - hco3
        val c = ag + 2.5 * (4.0 - alb)
        return Line("Anion gap corrected for albumin", "${plain(ag)} + 2.5 × (4 − ${plain(alb)})", "${num(r1(c))} mmol/L", 0,
            means = if (c > 12) "raised (over about 12): a high anion gap acidosis may be hidden by the low albumin" else "normal (about 12 or less)")
    }

    /** FIB-4 for liver fibrosis. */
    fun fib4(age: Double, ast: Double, alt: Double, plt: Double): Line = (age * ast / (plt * Math.sqrt(alt))).let { v ->
        Line("FIB-4", "(${plain(age)} × ${plain(ast)}) ÷ (${plain(plt)} × √${plain(alt)})", num((v * 100).roundToLong() / 100.0), 0,
            means = when { v < 1.3 -> "under 1.3: advanced fibrosis unlikely" + if (age >= 65) " (age 65 or more: use 2.0 as the lower cut-off)" else ""
                v > 2.67 -> "over 2.67: advanced fibrosis likely; refer or do elastography"; else -> "1.3–2.67: in between; elastography helps" })
    }

    /** APRI: AST over its upper limit × 100 ÷ platelets. */
    fun apri(ast: Double, uln: Double, plt: Double): Line = (ast / uln * 100 / plt).let { v ->
        Line("APRI", "(${plain(ast)} ÷ ${plain(uln)}) × 100 ÷ ${plain(plt)}", num((v * 100).roundToLong() / 100.0), 0,
            means = when { v > 2 -> "over 2: cirrhosis likely (WHO)"; v < 0.5 -> "under 0.5: significant fibrosis unlikely"; else -> "0.5–2: in between" })
    }

    // ---------------- general calculators (any course) ----------------

    private fun fmt(v: Double, dp: Int = 2): String {
        val f = Math.pow(10.0, dp.toDouble()); val r = Math.round(v * f) / f
        return if (abs(r - r.roundToLong()) < 1e-9) String.format(java.util.Locale.US, "%,d", r.roundToLong()) else String.format(java.util.Locale.US, "%,." + dp + "f", r).trimEnd('0').trimEnd('.')
    }
    /** "90, 85; 88 92" → the numbers. */
    fun numbers(t: String): List<Double> {
        // "90,100,85" is three numbers; "1,200 1,350" (something else between them) is two
        val s = if (Regex("[\\s;]").containsMatchIn(t.trim())) t.replace(Regex("(?<=\\d),(?=\\d{3}\\b)"), "") else t
        return Regex("-?\\d+(?:\\.\\d+)?").findAll(s).map { it.value.toDouble() }.toList()
    }

    fun percent(mode: Int, x: Double, y: Double): Line? = when (mode) {
        0 -> Line("Percentage", "${fmt(x)}% of ${fmt(y)} = ${fmt(x)} ÷ 100 × ${fmt(y)}", fmt(x / 100 * y), 0)
        1 -> if (y == 0.0) null else Line("Percentage", "${fmt(x)} ÷ ${fmt(y)} × 100", "${fmt(x / y * 100)}%", 0)
        else -> if (x == 0.0) null else Line("Percent change", "(${fmt(y)} − ${fmt(x)}) ÷ ${fmt(x)} × 100", "${if (y >= x) "+" else ""}${fmt((y - x) / x * 100)}%", 0,
            means = if (y >= x) "an increase" else "a decrease")
    }

    /** Units: factor to the base unit of each kind (m, g, mL, s); temperatures handled apart. */
    private val UNITS: List<Triple<String, String, Double>> = listOf(
        Triple("mm", "length", 0.001), Triple("cm", "length", 0.01), Triple("m", "length", 1.0), Triple("km", "length", 1000.0),
        Triple("in", "length", 0.0254), Triple("ft", "length", 0.3048), Triple("yd", "length", 0.9144), Triple("mi", "length", 1609.344),
        Triple("mcg", "mass", 0.000001), Triple("mg", "mass", 0.001), Triple("g", "mass", 1.0), Triple("kg", "mass", 1000.0), Triple("oz", "mass", 28.349523125), Triple("lb", "mass", 453.59237),
        Triple("mL", "volume", 1.0), Triple("L", "volume", 1000.0), Triple("tsp", "volume", 4.92892159375), Triple("tbsp", "volume", 14.78676478125),
        Triple("fl oz", "volume", 29.5735295625), Triple("cup", "volume", 236.5882365), Triple("gal", "volume", 3785.411784),
        Triple("min", "time", 60.0), Triple("hour", "time", 3600.0), Triple("day", "time", 86400.0), Triple("week", "time", 604800.0),
        Triple("°C", "temperature", 0.0), Triple("°F", "temperature", 0.0), Triple("K", "temperature", 0.0))
    val UNIT_NAMES = UNITS.map { it.first }
    /** The converter's kinds, each with the two units it starts on. Only units of the chosen kind are offered. */
    val UNIT_START = linkedMapOf("Length" to ("cm" to "in"), "Weight" to ("mg" to "g"), "Volume" to ("tbsp" to "mL"), "Time" to ("hour" to "min"), "Temperature" to ("°C" to "°F"))
    /** "mg" → "Weight" (null: not a unit). */
    fun unitKind(u: String?): String? = UNITS.firstOrNull { it.first == u }?.let { if (it.second == "mass") "Weight" else it.second.replaceFirstChar { c -> c.uppercase() } }
    fun unitsOf(kind: String): List<String> = UNIT_NAMES.filter { unitKind(it) == kind }

    /** Like [fmt], but a small number keeps 6 figures instead of being rounded away (20 mg is 0.00002 kg, not 0). */
    private fun fine(v: Double): String = if (v == 0.0 || abs(v) >= 1) fmt(v, 4) else
        java.math.BigDecimal(v).round(java.math.MathContext(6)).stripTrailingZeros().toPlainString()

    fun convert(v: Double, from: String, to: String): Line? {
        val a = UNITS.firstOrNull { it.first == from } ?: return null; val b = UNITS.firstOrNull { it.first == to } ?: return null
        if (a.second != b.second) return Line("Unit converter", "$from is ${a.second}, $to is ${b.second}", "can't convert", 0, means = "pick two units of the same kind")
        if (a.second == "temperature") {
            val c = when (from) { "°F" -> (v - 32) * 5 / 9; "K" -> v - 273.15; else -> v }
            val r = when (to) { "°F" -> c * 9 / 5 + 32; "K" -> c + 273.15; else -> c }
            return Line("Unit converter", "${fmt(v)} $from", "${fmt(r)} $to", 0)
        }
        return Line("Unit converter", "${fine(v)} $from × ${fine(a.third / b.third)}", "${fine(v * a.third / b.third)} $to", 0)
    }

    fun stats(xs: List<Double>): List<Line> {
        if (xs.isEmpty()) return emptyList()
        val n = xs.size; val mean = xs.average(); val s = xs.sorted()
        val med = if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
        val out = arrayListOf(Line("Count", "", "$n", 0), Line("Mean", "${fmt(xs.sum())} ÷ $n", fmt(mean, 3), 0), Line("Median", "middle of the sorted values", fmt(med, 3), 0),
            Line("Lowest – highest", "", "${fmt(s.first(), 3)} – ${fmt(s.last(), 3)}", 0))
        if (n >= 2) out += Line("Standard deviation (sample)", "√(Σ(x − mean)² ÷ ${n - 1})", fmt(Math.sqrt(xs.sumOf { (it - mean) * (it - mean) } / (n - 1)), 3), 0)
        return out
    }

    fun weighted(values: List<Double>, weights: List<Double>): Line? {
        if (values.isEmpty() || values.size != weights.size || weights.sum() == 0.0) return null
        return Line("Weighted average", "Σ(value × weight) ÷ Σweight = ${fmt(values.zip(weights).sumOf { it.first * it.second })} ÷ ${fmt(weights.sum())}",
            fmt(values.zip(weights).sumOf { it.first * it.second } / weights.sum(), 4), 0)
    }

    fun proportion(a: Double, b: Double, c: Double): Line? = if (a == 0.0) null else Line("Proportion", "${fmt(a)} : ${fmt(b)} = ${fmt(c)} : x → x = ${fmt(b)} × ${fmt(c)} ÷ ${fmt(a)}", fmt(b * c / a, 4), 0)

    /** "15/6/2026", "2026-06-15" or "15 6 2026" → a date (day first unless the year comes first). */
    fun date(t: String): java.time.LocalDate? = runCatching {
        val n = Regex("\\d+").findAll(t).map { it.value.toInt() }.toList()
        if (n.size != 3) return null
        if (n[0] > 31) java.time.LocalDate.of(n[0], n[1], n[2]) else java.time.LocalDate.of(if (n[2] < 100) 2000 + n[2] else n[2], n[1], n[0])
    }.getOrNull()

    fun daysBetween(a: java.time.LocalDate, b: java.time.LocalDate): Line {
        val d = java.time.temporal.ChronoUnit.DAYS.between(a, b)
        return Line("Days between", "$a to $b", "${fmt(abs(d).toDouble())} days", 0, means = "${abs(d) / 7} weeks ${abs(d) % 7} days" + if (d < 0) " (the second date is earlier)" else "")
    }

    fun interest(p: Double, ratePct: Double, years: Double, perYear: Int): List<Line> {
        val r = ratePct / 100
        val amount = if (perYear == 0) p * (1 + r * years) else p * Math.pow(1 + r / perYear, perYear * years)
        val how = if (perYear == 0) "${fmt(p)} × (1 + ${fmt(r, 4)} × ${fmt(years)})" else "${fmt(p)} × (1 + ${fmt(r, 4)} ÷ $perYear)^($perYear × ${fmt(years)})"
        return listOf(Line(if (perYear == 0) "Simple interest: amount" else "Compound interest: amount", how, fmt(amount), 0),
            Line("Interest earned", "${fmt(amount)} − ${fmt(p)}", fmt(amount - p), 0))
    }

    /** Calculators any course can use; the rest are medical (Settings → Medical tools). */
    val GENERAL = setOf("Percentage", "Unit converter", "Average and spread", "Weighted average (GWA)", "Proportion", "Days between dates", "Interest")
    fun isMedical(c: Calculator) = c.name !in GENERAL && c.name !in ResearchCalc.NAMES

    /** The groups shown in the Calculators tab. */
    fun group(c: Calculator): String = when (c.name) {
        in GENERAL -> "General"
        in ResearchCalc.NAMES -> "Research"
        "BMI", "Body surface area", "Ideal and adjusted body weight", "Dose by weight", "Steroid equivalents", "Pack-years" -> "Body and doses"
        "Maintenance fluids", "Burns fluid (Parkland)", "Fluid deficit", "Corrected sodium", "Corrected calcium", "Anion gap", "Delta ratio", "Winter's formula",
        "Serum osmolality", "Osmolal gap", "Free water deficit", "Sodium change per litre (Adrogué–Madias)", "Anion gap corrected for albumin" -> "Fluids and electrolytes"
        "eGFR and creatinine clearance", "FENa", "FEUrea", "Child-Pugh", "MELD", "FIB-4", "APRI", "SAAG", "eGFR in children (Schwartz)", "Glasgow-Blatchford", "BISAP", "Alvarado" -> "Kidney, liver and gut"
        "Mean arterial pressure", "QTc", "A–a gradient", "CHA₂DS₂-VASc", "HAS-BLED", "Wells (PE)", "Wells (DVT)", "PERC rule", "HEART score", "Absolute neutrophil count",
        "Reticulocyte index", "LDL cholesterol (Friedewald)", "Light's criteria", "CURB-65" -> "Heart, lungs and blood"
        "Glasgow Coma Scale", "qSOFA", "SOFA", "NEWS2", "ABCD²", "Centor (McIsaac)" -> "Scores and triage"
        "APGAR", "Bishop score", "Child by age", "Due date and age of gestation" -> "Women and children"
        "PHQ-9", "GAD-7" -> "Mental health"
        else -> "Other"
    }
    val GROUPS = listOf("General", "Research", "Body and doses", "Fluids and electrolytes", "Kidney, liver and gut", "Heart, lungs and blood", "Scores and triage",
        "Women and children", "Mental health", "Other")

    // ---------------- the calculator picker's list ----------------

    /** A value to fill in: a number, or one of [choices]. */
    /** [text]: typed freely (a list of numbers, a date), not just one number. */
    class Field(val key: String, val label: String, val unit: String = "", val choices: List<String> = emptyList(), val optional: Boolean = false,
                val text: Boolean = false)

    /** A calculator: its name, what it's for, what to fill in, and the working for the values given (empty until they're all there). */
    class Calculator(val name: String, val about: String, val fields: List<Field>, val run: (Map<String, String>) -> List<Line>)

    private val GROUPED = Regex("-?[1-9][0-9]{0,2}(?:,[0-9]{3})+(?:\\.[0-9]*)?")
    private val DECIMAL_COMMA = Regex("-?(?:[0-9]+,[0-9]{1,2}|0,[0-9]+)")
    /** A typed number: "10,000" is ten thousand, "1,5" is one and a half; anything unclear ("10,0000") is not a number. */
    fun typed(s: String?): Double? {
        val t = s?.trim() ?: return null
        return when { ',' !in t -> t; GROUPED.matches(t) -> t.replace(",", ""); DECIMAL_COMMA.matches(t) -> t.replace(",", "."); else -> return null }.toDoubleOrNull()
    }
    /** Under a box with a comma in it: how the app read the number, so it's never silently wrong. */
    fun commaHint(s: String?): String? = if (s == null || ',' !in s) null else typed(s)?.let { "Read as ${fine(it)}" } ?: "Check the comma in this number"
    private fun Map<String, String>.n(k: String) = typed(this[k])

    private val PCT = listOf("X% of Y", "X is what % of Y", "% change from X to Y")
    private val INTEREST = listOf("Simple", "Compounded yearly", "Compounded quarterly", "Compounded monthly", "Compounded daily")
    private val PERC = listOf("a" to "Age 50 or more", "h" to "Pulse 100 or more", "s" to "SpO₂ under 95%", "l" to "One leg swollen", "b" to "Coughing up blood",
        "su" to "Surgery or trauma in the past 4 weeks", "p" to "Previous DVT or PE", "o" to "Oestrogen (pill, HRT)")
    private val BISAP = listOf("b" to "BUN over 25 mg/dL (urea over 8.9 mmol/L)", "m" to "Impaired mental state", "s" to "SIRS (2 or more criteria)", "a" to "Age over 60", "p" to "Pleural effusion")
    private val HEART = mapOf("h" to listOf("Slightly suspicious", "Moderately suspicious", "Highly suspicious"),
        "e" to listOf("Normal", "Non-specific repolarisation changes", "Significant ST deviation"),
        "r" to listOf("None known", "1–2 risk factors", "3 or more, or known atherosclerotic disease"),
        "t" to listOf("Normal", "1–3 × normal limit", "Over 3 × normal limit"))
    private val ABCD = mapOf("c" to listOf("Other", "Speech problem without weakness", "One-sided weakness"),
        "d" to listOf("Under 10 minutes", "10–59 minutes", "60 minutes or more"))
    private val GBS = listOf("p" to "Pulse 100 or more", "m" to "Melaena", "sy" to "Fainted (syncope)", "l" to "Liver disease", "hf" to "Heart failure")
    private val OFTEN = listOf("0 Not at all", "1 Several days", "2 More than half the days", "3 Nearly every day")
    private val PHQ9 = listOf("Little interest or pleasure in doing things", "Feeling down, depressed or hopeless", "Trouble sleeping, or sleeping too much",
        "Feeling tired or having little energy", "Poor appetite or overeating", "Feeling bad about yourself, or a failure",
        "Trouble concentrating", "Moving or speaking slowly, or being restless", "Thoughts of being better off dead or of self-harm")
    private val GAD7 = listOf("Feeling nervous, anxious or on edge", "Not able to stop or control worrying", "Worrying too much about different things",
        "Trouble relaxing", "So restless that it's hard to sit still", "Easily annoyed or irritable", "Feeling afraid as if something awful might happen")
    private val WELLS_PE = listOf("dvt" to "Signs of DVT (leg swelling, pain on the deep veins)", "lk" to "PE is the most likely diagnosis",
        "hr" to "Heart rate over 100", "im" to "Bedridden 3+ days or surgery in the past 4 weeks", "pr" to "Previous DVT or PE", "hm" to "Coughing up blood", "ca" to "Cancer (treated in the past 6 months)")
    private val WELLS_DVT = listOf("ca" to "Active cancer", "pa" to "Paralysis, weakness or recent cast of the leg", "bd" to "Bedridden 3+ days or major surgery in the past 12 weeks",
        "td" to "Tender along the deep veins", "sw" to "Whole leg swollen", "cf" to "Calf 3 cm bigger than the other", "pe" to "Pitting oedema in that leg only",
        "cv" to "Collateral (non-varicose) surface veins", "pv" to "Previous DVT", "ot" to "Another diagnosis is at least as likely")
    private val HAS_BLED = listOf("h" to "Hypertension (systolic over 160)", "k" to "Kidney disease (dialysis, transplant, creatinine ≥ 200 µmol/L)",
        "l" to "Liver disease (cirrhosis, or bilirubin > 2× and enzymes > 3× normal)", "s" to "Stroke before", "b" to "Major bleeding before, or a bleeding tendency",
        "i" to "Labile INR (in range under 60% of the time)", "e" to "Age over 65", "d" to "Antiplatelets or NSAIDs", "a" to "Alcohol (8 or more drinks a week)")
    private val ALVARADO = listOf("mg" to "Pain moved to the right lower quadrant", "an" to "Anorexia", "nv" to "Nausea or vomiting", "rt" to "Right lower quadrant tenderness",
        "rb" to "Rebound tenderness", "tp" to "Temperature 37.3 °C or more", "wb" to "WBC over 10,000", "sh" to "Neutrophils over 75%")
    private val BISHOP = listOf(Triple("d", "Dilation", listOf("Closed", "1–2 cm", "3–4 cm", "5 cm or more")),
        Triple("e", "Effacement", listOf("0–30%", "40–50%", "60–70%", "80% or more")), Triple("s", "Station", listOf("−3", "−2", "−1 or 0", "+1 or +2")),
        Triple("c", "Consistency", listOf("Firm", "Medium", "Soft")), Triple("p", "Position", listOf("Posterior", "Mid", "Anterior")))

    private val SOFA = listOf(
        Triple("r", "Lungs: PaO₂ ÷ FiO₂, mmHg", listOf("400 or more", "300–399", "200–299 (or lower without breathing support)", "100–199 with breathing support", "Under 100 with breathing support")),
        Triple("p", "Blood: platelets, ×10³/µL", listOf("150 or more", "100–149", "50–99", "20–49", "Under 20")),
        Triple("l", "Liver: bilirubin, mg/dL", listOf("Under 1.2", "1.2–1.9", "2.0–5.9", "6.0–11.9", "12 or more")),
        Triple("h", "Heart: pressure and drugs (mcg/kg/min)", listOf("MAP 70 or more", "MAP under 70", "Dopamine up to 5, or any dobutamine", "Dopamine over 5, or (nor)epinephrine up to 0.1", "Dopamine over 15, or (nor)epinephrine over 0.1")),
        Triple("g", "Brain: Glasgow Coma Scale", listOf("15", "13–14", "10–12", "6–9", "Under 6")),
        Triple("k", "Kidneys: creatinine, mg/dL, or urine", listOf("Under 1.2", "1.2–1.9", "2.0–3.4", "3.5–4.9, or urine under 500 mL/day", "5.0 or more, or urine under 200 mL/day")))
    /** The original SOFA score, worst values of the day. */
    fun sofa(x: List<Int>): Line = x.sum().let { t ->
        Line("SOFA", listOf("lungs", "blood", "liver", "heart", "brain", "kidneys").mapIndexed { i, o -> "${x[i]} $o" }.joinToString(" + "), "$t out of 24", 0,
            note = "original 1996 score, the one in the Sepsis-3 definition; SOFA-2 (2025) uses other cut-offs",
            means = "with an infection, a rise of 2 or more from the patient's usual score means sepsis (Sepsis-3; taken as 0 when no organ problem was known before)")
    }
    /** Bedside Schwartz (CKiD 2009): 0.413 × height ÷ creatinine in mg/dL. */
    fun schwartz(cm: Double, cr: Double, umol: Boolean): Line {
        val c = if (umol) cr / 88.4 else cr; val g = 0.413 * cm / c
        return Line("eGFR (bedside Schwartz)", "0.413 × ${fmt(cm)} ÷ ${fmt(c)}", "${num(r1(g))} mL/min/1.73 m²", 0, note = "ages 1 to 16 with an enzymatic creatinine",
            means = (when { g >= 90 -> "90 or more: normal"; g >= 60 -> "60–89: mildly decreased"; g >= 45 -> "45–59: mildly to moderately decreased"; g >= 30 -> "30–44: moderately to severely decreased"; g >= 15 -> "15–29: severely decreased"; else -> "under 15: kidney failure" }) + " (from age 2)")
    }

    val CALCULATORS: List<Calculator> = listOf(
        Calculator("BMI", "Body mass index, with the WHO and Asia-Pacific categories",
            listOf(Field("w", "Weight", "kg"), Field("h", "Height", "cm"))) { v -> val w = v.n("w"); val h = v.n("h"); if (w != null && h != null && w > 0 && h > 0) bmi(w, h) else emptyList() },
        Calculator("Body surface area", "Mosteller formula",
            listOf(Field("w", "Weight", "kg"), Field("h", "Height", "cm"))) { v -> val w = v.n("w"); val h = v.n("h"); if (w != null && h != null && w > 0 && h > 0) bsa(w, h) else emptyList() },
        Calculator("Maintenance fluids", "Holliday–Segar per day and the 4-2-1 rule per hour",
            listOf(Field("w", "Weight", "kg"))) { v -> v.n("w")?.takeIf { it > 0 }?.let { maintenance(it, false) } ?: emptyList() },
        Calculator("Dose by weight", "A per-kg dose for the weight, kept under the maximum, and the mL of a liquid",
            listOf(Field("d", "Dose per kg"), Field("hi", "Up to (for a range)", optional = true), Field("u", "Unit", choices = listOf("mg", "mcg", "g", "mL", "units")),
                Field("p", "How often", choices = listOf("per dose", "per day")), Field("w", "Weight", "kg"), Field("max", "Maximum (same unit)", optional = true),
                Field("s", "Liquid strength", "mg", optional = true), Field("ml", "in", "mL", optional = true))) { v ->
            val d = v.n("d"); val w = v.n("w")
            if (d != null && w != null && d > 0 && w > 0) byWeight(d, v.n("hi")?.takeIf { it > d }, v["u"] ?: "mg", v["p"] ?: "per dose", w, v.n("max"), v.n("s"), v.n("ml")) else emptyList()
        },
        Calculator("eGFR and creatinine clearance", "CKD-EPI 2021 (adults), and Cockcroft–Gault when the weight is given",
            listOf(Field("a", "Age", "years"), Field("sex", "Sex", choices = listOf("Male", "Female")), Field("cr", "Creatinine"),
                Field("cu", "Creatinine unit", choices = listOf("µmol/L", "mg/dL")), Field("w", "Weight (for Cockcroft–Gault)", "kg", optional = true))) { v ->
            val a = v.n("a"); val cr = v.n("cr")
            if (a != null && cr != null) kidney(a, cr, v["cu"] != "mg/dL", false, v["sex"] == "Female", v.n("w")) else emptyList()
        },
        Calculator("Burns fluid (Parkland)", "4 mL × kg × % burned, half in the first 8 hours",
            listOf(Field("w", "Weight", "kg"), Field("pct", "Burned", "%"))) { v -> val w = v.n("w"); val p = v.n("pct"); if (w != null && p != null && w > 0 && p in 1.0..100.0) parkland(w, p) else emptyList() },
        Calculator("Fluid deficit", "% dehydration × kg × 10",
            listOf(Field("w", "Weight", "kg"), Field("pct", "Dehydration", "%"))) { v -> val w = v.n("w"); val p = v.n("pct"); if (w != null && p != null && w > 0 && p > 0) deficit(w, p) else emptyList() },
        Calculator("Glasgow Coma Scale", "Eyes, verbal and motor response",
            listOf(Field("e", "Eyes", choices = listOf("1", "2", "3", "4")), Field("v", "Verbal", choices = listOf("1", "2", "3", "4", "5", "T (intubated)")),
                Field("m", "Motor", choices = listOf("1", "2", "3", "4", "5", "6")))) { v ->
            val e = v["e"]?.toIntOrNull(); val m = v["m"]?.toIntOrNull(); val vb = v["v"]
            if (e != null && m != null && vb != null) listOf(gcs(e, vb.toIntOrNull(), m)) else emptyList()
        },
        Calculator("CURB-65", "Pneumonia severity; a sign left empty counts 0",
            listOf(Field("c", "Confusion", choices = listOf("No", "Yes")), Field("urea", "Urea", "mmol/L", optional = true), Field("bun", "or BUN", "mg/dL", optional = true),
                Field("rr", "Respiratory rate", "/min", optional = true), Field("sbp", "Systolic BP", "mmHg", optional = true), Field("dbp", "Diastolic BP", "mmHg", optional = true),
                Field("a", "Age", "years", optional = true))) { v ->
            if (v["c"] == null) emptyList() else listOf(curb65(v["c"] == "Yes", v.n("urea"), v.n("bun"), v.n("rr"), v.n("sbp"), v.n("dbp"), v.n("a")))
        },
        Calculator("Anion gap", "Na − (Cl + HCO₃)",
            listOf(Field("na", "Sodium", "mmol/L"), Field("cl", "Chloride", "mmol/L"), Field("hco3", "Bicarbonate", "mmol/L"))) { v ->
            val na = v.n("na"); val cl = v.n("cl"); val b = v.n("hco3"); if (na != null && cl != null && b != null) listOf(anionGap(na, cl, b)) else emptyList()
        },
        Calculator("Corrected calcium", "For a low albumin",
            listOf(Field("ca", "Calcium"), Field("alb", "Albumin"), Field("u", "Units", choices = listOf("mg/dL and g/dL", "mmol/L and g/L")))) { v ->
            val ca = v.n("ca"); val alb = v.n("alb")
            if (ca == null || alb == null || v["u"] == null) emptyList() else listOfNotNull(correctedCalcium(ca, alb, v["u"] == "mmol/L and g/L"))
        },
        Calculator("Serum osmolality", "2 × Na + glucose + urea",
            listOf(Field("na", "Sodium", "mmol/L"), Field("g", "Glucose"), Field("u", "Urea / BUN"), Field("unit", "Units", choices = listOf("mg/dL (BUN)", "mmol/L")))) { v ->
            val na = v.n("na"); val g = v.n("g"); val u = v.n("u"); if (na != null && g != null && u != null && v["unit"] != null) listOf(osmolality(na, g, u, v["unit"] != "mmol/L")) else emptyList()
        },
        Calculator("Free water deficit", "For a high sodium",
            listOf(Field("na", "Sodium", "mmol/L"), Field("w", "Weight", "kg"), Field("who", "Patient", choices = TBW.keys.toList()))) { v ->
            val na = v.n("na"); val w = v.n("w"); if (na != null && w != null && w > 0) listOfNotNull(freeWater(na, w, v["who"] ?: "")) else emptyList()
        },
        Calculator("Sodium change per litre (Adrogué–Madias)", "How much 1 L of a fluid changes the sodium",
            listOf(Field("na", "Sodium now", "mmol/L"), Field("w", "Weight", "kg"), Field("who", "Patient", choices = TBW.keys.toList()),
                Field("fl", "Fluid", choices = INFUSATES.keys.toList()))) { v ->
            val na = v.n("na"); val w = v.n("w"); if (na != null && w != null && w > 0) listOfNotNull(adrogue(na, w, v["who"] ?: "", v["fl"] ?: "")) else emptyList()
        },
        Calculator("Mean arterial pressure", "(systolic + 2 × diastolic) ÷ 3",
            listOf(Field("s", "Systolic", "mmHg"), Field("d", "Diastolic", "mmHg"))) { v -> val s0 = v.n("s"); val d = v.n("d"); if (s0 != null && d != null) listOf(meanArterial(s0, d)) else emptyList() },
        Calculator("QTc", "Bazett and Fridericia",
            listOf(Field("qt", "QT interval", "ms"), Field("hr", "Heart rate", "/min"))) { v -> val qt = v.n("qt"); val hr = v.n("hr"); if (qt != null && hr != null && hr > 0) qtc(qt, hr) else emptyList() },
        Calculator("A–a gradient", "At sea level",
            listOf(Field("f", "FiO₂", "%"), Field("o", "PaO₂", "mmHg"), Field("c", "PaCO₂", "mmHg"), Field("a", "Age", "years", optional = true))) { v ->
            val f = v.n("f"); val o = v.n("o"); val c = v.n("c"); if (f != null && o != null && c != null && f in 21.0..100.0) listOf(aaGradient(f, o, c, v.n("a"))) else emptyList()
        },
        Calculator("CHA₂DS₂-VASc", "Stroke risk in atrial fibrillation",
            listOf(Field("a", "Age", "years"), Field("sex", "Sex", choices = listOf("Male", "Female"))) +
                listOf("chf" to "Heart failure", "htn" to "Hypertension", "dm" to "Diabetes", "st" to "Stroke, TIA or embolism before", "vasc" to "Vascular disease (MI, PAD, plaque)")
                    .map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v ->
            val a = v.n("a")
            if (a == null || v["sex"] == null) emptyList()
            else listOf(chadsVasc(a, v["sex"] == "Female", v["chf"] == "Yes", v["htn"] == "Yes", v["dm"] == "Yes", v["st"] == "Yes", v["vasc"] == "Yes"))
        },
        Calculator("Centor (McIsaac)", "Sore throat: chance of strep",
            listOf("ex" to "Tonsillar exudate or swelling", "nd" to "Tender, swollen anterior neck nodes", "fv" to "Fever over 38 °C", "nc" to "No cough")
                .map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) } + Field("a", "Age", "years")) { v ->
            val a = v.n("a"); if (a != null) listOf(centor(v["ex"] == "Yes", v["nd"] == "Yes", v["fv"] == "Yes", v["nc"] == "Yes", a)) else emptyList()
        },
        Calculator("APGAR", "Newborn at 1 and 5 minutes",
            listOf(Field("ap", "Appearance (colour)", choices = listOf("0 blue/pale", "1 blue hands/feet", "2 pink")),
                Field("pu", "Pulse", choices = listOf("0 none", "1 under 100", "2 100 or more")),
                Field("gr", "Grimace (reflexes)", choices = listOf("0 none", "1 grimace", "2 cries/pulls away")),
                Field("ac", "Activity (tone)", choices = listOf("0 limp", "1 some flexion", "2 active")),
                Field("re", "Respiration", choices = listOf("0 none", "1 weak/irregular", "2 good cry")))) { v ->
            val xs = listOf("ap", "pu", "gr", "ac", "re").map { v[it]?.take(1)?.toIntOrNull() }
            if (xs.any { it == null }) emptyList() else listOf(apgar(*xs.map { it!! }.toIntArray()))
        },
        Calculator("Child-Pugh", "Liver cirrhosis severity",
            listOf(Field("b", "Bilirubin", "mg/dL"), Field("al", "Albumin", "g/dL"), Field("i", "INR"),
                Field("as", "Ascites", choices = listOf("None", "Mild", "Moderate–severe")),
                Field("en", "Encephalopathy", choices = listOf("None", "Grade 1–2", "Grade 3–4")))) { v ->
            val b = v.n("b"); val al = v.n("al"); val i = v.n("i")
            val asc = listOf("None", "Mild", "Moderate–severe").indexOf(v["as"]); val en = listOf("None", "Grade 1–2", "Grade 3–4").indexOf(v["en"])
            if (b != null && al != null && i != null && asc >= 0 && en >= 0) listOf(childPugh(b, al, i, asc + 1, en + 1)) else emptyList()
        },
        Calculator("MELD", "Liver disease: 3-month mortality",
            listOf(Field("b", "Bilirubin", "mg/dL"), Field("i", "INR"), Field("c", "Creatinine", "mg/dL"), Field("d", "Dialysis twice in the past week", choices = listOf("No", "Yes")))) { v ->
            val b = v.n("b"); val i = v.n("i"); val c = v.n("c"); if (b != null && i != null && c != null && b > 0 && i > 0 && c > 0) listOf(meld(b, i, c, v["d"] == "Yes")) else emptyList()
        },
        Calculator("Percentage", "A percent of a number, what percent one is of another, or the change",
            listOf(Field("m", "Find", choices = PCT), Field("x", "X"), Field("y", "Y"))) { v ->
            val x = v.n("x"); val y = v.n("y"); val m = PCT.indexOf(v["m"]); if (x == null || y == null || m < 0) emptyList() else listOfNotNull(percent(m, x, y))
        },
        Calculator("Unit converter", "Length, weight, volume, time and temperature",
            listOf(Field("v", "Value"), Field("f", "From", choices = UNIT_NAMES), Field("t", "To", choices = UNIT_NAMES))) { v ->
            val x = v.n("v"); val f = v["f"]; val t = v["t"]; if (x == null || f == null || t == null) emptyList() else listOfNotNull(convert(x, f, t))
        },
        Calculator("Average and spread", "Mean, median, range and standard deviation of a list",
            listOf(Field("x", "Numbers (separated by commas or spaces)", text = true))) { v -> stats(numbers(v["x"] ?: "")) },
        Calculator("Weighted average (GWA)", "Grades weighted by units (or any values by weights)",
            listOf(Field("x", "Grades or values", text = true), Field("w", "Units or weights, in the same order", text = true))) { v ->
            listOfNotNull(weighted(numbers(v["x"] ?: ""), numbers(v["w"] ?: "")))
        },
        Calculator("Proportion", "a : b = c : x (rule of three)",
            listOf(Field("a", "a"), Field("b", "b"), Field("c", "c"))) { v -> val a = v.n("a"); val b = v.n("b"); val c = v.n("c"); if (a != null && b != null && c != null) listOfNotNull(proportion(a, b, c)) else emptyList() },
        Calculator("Days between dates", "Day/month/year, e.g. 15/6/2026",
            listOf(Field("a", "From", text = true), Field("b", "To", text = true))) { v ->
            val a = date(v["a"] ?: ""); val b = date(v["b"] ?: ""); if (a != null && b != null) listOf(daysBetween(a, b)) else emptyList()
        },
        Calculator("Interest", "Simple or compound interest on an amount",
            listOf(Field("p", "Amount"), Field("r", "Rate", "% a year"), Field("y", "Years"), Field("k", "Interest", choices = INTEREST))) { v ->
            val p0 = v.n("p"); val r = v.n("r"); val y = v.n("y"); val k = INTEREST.indexOf(v["k"])
            if (p0 == null || r == null || y == null || k < 0) emptyList() else interest(p0, r, y, listOf(0, 1, 4, 12, 365)[k])
        },
        Calculator("NEWS2", "Early warning score for an acutely ill adult",
            listOf(Field("rr", "Breathing rate", "/min"), Field("s", "SpO₂", "%"), Field("o", "On oxygen", choices = listOf("No", "Yes")), Field("bp", "Systolic BP", "mmHg"),
                Field("hr", "Pulse", "/min"), Field("c", "Consciousness", choices = listOf("Alert", "New confusion, voice, pain or unresponsive")), Field("t", "Temperature", "°C"))) { v ->
            val rr = v.n("rr"); val sp = v.n("s"); val bp = v.n("bp"); val hr = v.n("hr"); val t = v.n("t")
            if (rr == null || sp == null || bp == null || hr == null || t == null || v["o"] == null || v["c"] == null) emptyList() else listOf(news2(rr, sp, v["o"] == "Yes", bp, hr, v["c"] == "Alert", t))
        },
        Calculator("PERC rule", "Rule out PE without tests when the clinical chance is low",
            PERC.map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v -> if (PERC.any { v[it.first] == null }) emptyList() else listOf(perc(PERC.map { v[it.first] == "Yes" })) },
        Calculator("BISAP", "Severity of acute pancreatitis",
            BISAP.map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v -> if (BISAP.any { v[it.first] == null }) emptyList() else listOf(bisap(BISAP.map { v[it.first] == "Yes" })) },
        Calculator("HEART score", "Chest pain: risk of a major cardiac event",
            listOf(Field("h", "History", choices = HEART.getValue("h")), Field("e", "ECG", choices = HEART.getValue("e")), Field("a", "Age", "years"),
                Field("r", "Risk factors", choices = HEART.getValue("r")), Field("t", "Troponin", choices = HEART.getValue("t")))) { v ->
            val a = v.n("a"); val idx = listOf("h", "e", "r", "t").map { k -> HEART.getValue(k).indexOf(v[k]) }
            if (a == null || idx.any { it < 0 }) emptyList() else listOf(heart(idx[0], idx[1], a, idx[2], idx[3]))
        },
        Calculator("ABCD²", "Stroke risk in the 2 days after a TIA",
            listOf(Field("a", "Age 60 or more", choices = listOf("No", "Yes")), Field("b", "BP 140/90 or more at first check", choices = listOf("No", "Yes")),
                Field("c", "Clinical features", choices = ABCD.getValue("c")), Field("d", "Duration", choices = ABCD.getValue("d")),
                Field("dm", "Diabetes", choices = listOf("No", "Yes")))) { v ->
            val c = ABCD.getValue("c").indexOf(v["c"]); val d = ABCD.getValue("d").indexOf(v["d"])
            if (c < 0 || d < 0 || listOf("a", "b", "dm").any { v[it] == null }) emptyList() else listOf(abcd2(v["a"] == "Yes", v["b"] == "Yes", c, d, v["dm"] == "Yes"))
        },
        Calculator("Glasgow-Blatchford", "Upper GI bleeding: who needs treatment",
            listOf(Field("u", "Urea / BUN"), Field("uu", "Unit", choices = listOf("Urea mmol/L", "BUN mg/dL")), Field("hb", "Haemoglobin", "g/dL"), Field("sex", "Sex", choices = listOf("Male", "Female")),
                Field("bp", "Systolic BP", "mmHg")) + GBS.map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v ->
            val u = v.n("u"); val hb = v.n("hb"); val bp = v.n("bp")
            if (u == null || hb == null || bp == null || v["uu"] == null || v["sex"] == null || GBS.any { v[it.first] == null }) emptyList()
            else listOf(blatchford(if (v["uu"] == "BUN mg/dL") u * 0.357 else u, hb, v["sex"] == "Female", bp, v["p"] == "Yes", v["m"] == "Yes", v["sy"] == "Yes", v["l"] == "Yes", v["hf"] == "Yes"))
        },
        Calculator("SAAG", "Serum–ascites albumin gradient",
            listOf(Field("s", "Serum albumin", "g/dL"), Field("a", "Ascitic fluid albumin", "g/dL"))) { v -> val a = v.n("s"); val b = v.n("a"); if (a != null && b != null) listOf(saag(a, b)) else emptyList() },
        Calculator("Due date and age of gestation", "From the first day of the last period (Naegele)",
            listOf(Field("d", "Day"), Field("m", "Month (1–12)"), Field("y", "Year"))) { v ->
            val d = v.n("d")?.toInt(); val m = v.n("m")?.toInt(); val y = v.n("y")?.toInt()
            if (d == null || m == null || y == null) emptyList() else runCatching { dueDate(java.time.LocalDate.of(if (y < 100) 2000 + y else y, m, d)) }.getOrDefault(emptyList())
        },
        Calculator("Anion gap corrected for albumin", "A low albumin hides a high anion gap",
            listOf(Field("na", "Sodium", "mmol/L"), Field("cl", "Chloride", "mmol/L"), Field("hco3", "Bicarbonate", "mmol/L"), Field("alb", "Albumin", "g/dL"))) { v ->
            val na = v.n("na"); val cl = v.n("cl"); val b = v.n("hco3"); val al = v.n("alb"); if (na != null && cl != null && b != null && al != null) listOf(anionGapAlbumin(na, cl, b, al)) else emptyList()
        },
        Calculator("FIB-4", "Liver fibrosis from age, AST, ALT and platelets",
            listOf(Field("a", "Age", "years"), Field("ast", "AST", "U/L"), Field("alt", "ALT", "U/L"), Field("p", "Platelets", "× 10⁹/L"))) { v ->
            val a = v.n("a"); val s0 = v.n("ast"); val l = v.n("alt"); val p0 = v.n("p"); if (a != null && s0 != null && l != null && p0 != null && l > 0 && p0 > 0) listOf(fib4(a, s0, l, p0)) else emptyList()
        },
        Calculator("APRI", "AST to platelet ratio: liver fibrosis",
            listOf(Field("ast", "AST", "U/L"), Field("u", "AST upper limit of normal", "U/L"), Field("p", "Platelets", "× 10⁹/L"))) { v ->
            val a = v.n("ast"); val u = v.n("u"); val p0 = v.n("p"); if (a != null && u != null && p0 != null && u > 0 && p0 > 0) listOf(apri(a, u, p0)) else emptyList()
        },
        Calculator("Winter's formula", "The PaCO₂ expected in a metabolic acidosis",
            listOf(Field("b", "Bicarbonate", "mmol/L"), Field("c", "Measured PaCO₂", "mmHg", optional = true))) { v -> v.n("b")?.let { listOf(winter(it, v.n("c"))) } ?: emptyList() },
        Calculator("Delta ratio", "Is there a second acid–base problem with a high anion gap?",
            listOf(Field("na", "Sodium", "mmol/L"), Field("cl", "Chloride", "mmol/L"), Field("hco3", "Bicarbonate", "mmol/L"))) { v ->
            val na = v.n("na"); val cl = v.n("cl"); val b = v.n("hco3"); if (na != null && cl != null && b != null) listOfNotNull(anionGap(na, cl, b), deltaRatio(na, cl, b)) else emptyList()
        },
        Calculator("FENa", "Fractional excretion of sodium: pre-renal or kidney injury",
            listOf(Field("un", "Urine sodium", "mmol/L"), Field("pn", "Blood sodium", "mmol/L"), Field("uc", "Urine creatinine"), Field("pc", "Blood creatinine (same unit)"))) { v ->
            val un = v.n("un"); val pn = v.n("pn"); val uc = v.n("uc"); val pc = v.n("pc"); if (un != null && pn != null && uc != null && pc != null && pn > 0 && uc > 0) listOf(fena(un, pn, uc, pc)) else emptyList()
        },
        Calculator("FEUrea", "Fractional excretion of urea: for a patient on diuretics",
            listOf(Field("uu", "Urine urea"), Field("pu", "Blood urea (same unit)"), Field("uc", "Urine creatinine"), Field("pc", "Blood creatinine (same unit)"))) { v ->
            val uu = v.n("uu"); val pu = v.n("pu"); val uc = v.n("uc"); val pc = v.n("pc"); if (uu != null && pu != null && uc != null && pc != null && pu > 0 && uc > 0) listOf(feurea(uu, pu, uc, pc)) else emptyList()
        },
        Calculator("Osmolal gap", "Measured minus calculated osmolality",
            listOf(Field("m", "Measured osmolality", "mOsm/kg"), Field("na", "Sodium", "mmol/L"), Field("g", "Glucose"), Field("u", "Urea / BUN"),
                Field("unit", "Units", choices = listOf("mg/dL (BUN)", "mmol/L")))) { v ->
            val m = v.n("m"); val na = v.n("na"); val g = v.n("g"); val u = v.n("u"); if (m != null && na != null && g != null && u != null && v["unit"] != null) osmolalGap(m, na, g, u, v["unit"] != "mmol/L") else emptyList()
        },
        Calculator("Ideal and adjusted body weight", "Devine formula; adjusted weight for obesity",
            listOf(Field("h", "Height", "cm"), Field("sex", "Sex", choices = listOf("Male", "Female")), Field("w", "Actual weight", "kg", optional = true))) { v ->
            val h = v.n("h"); if (h != null && h > 0 && v["sex"] != null) bodyWeights(h, v["sex"] == "Female", v.n("w")) else emptyList()
        },
        Calculator("Absolute neutrophil count", "WBC × (neutrophils + bands)",
            listOf(Field("w", "WBC", "× 10⁹/L"), Field("s", "Neutrophils (segs)", "%"), Field("b", "Bands", "%", optional = true))) { v ->
            val w = v.n("w"); val s0 = v.n("s"); if (w != null && s0 != null) listOf(anc(w, s0, v.n("b") ?: 0.0)) else emptyList()
        },
        Calculator("Reticulocyte index", "Corrected count and production index: is the marrow keeping up?",
            listOf(Field("r", "Reticulocytes", "%"), Field("h", "Haematocrit", "%"))) { v -> val r = v.n("r"); val h = v.n("h"); if (r != null && h != null && h > 0) reticulocytes(r, h) else emptyList() },
        Calculator("LDL cholesterol (Friedewald)", "From total cholesterol, HDL and triglycerides",
            listOf(Field("tc", "Total cholesterol"), Field("hdl", "HDL"), Field("tg", "Triglycerides"), Field("u", "Units", choices = listOf("mg/dL", "mmol/L")))) { v ->
            val tc = v.n("tc"); val h = v.n("hdl"); val tg = v.n("tg"); if (tc != null && h != null && tg != null && v["u"] != null) listOfNotNull(ldl(tc, h, tg, v["u"] == "mmol/L")) else emptyList()
        },
        Calculator("Pack-years", "Smoking history",
            listOf(Field("c", "Cigarettes a day"), Field("y", "Years smoked"))) { v -> val c = v.n("c"); val y = v.n("y"); if (c != null && y != null && c > 0 && y > 0) listOf(packYears(c, y)) else emptyList() },
        Calculator("Steroid equivalents", "The same dose in other corticosteroids",
            listOf(Field("d", "Steroid", choices = STEROIDS.keys.toList()), Field("mg", "Dose", "mg"))) { v ->
            val mg = v.n("mg"); if (mg != null && mg > 0) steroids(v["d"] ?: "", mg) else emptyList()
        },
        Calculator("qSOFA", "Quick check for poor outcome in suspected sepsis",
            listOf(Field("rr", "Breathing 22/min or more", choices = listOf("No", "Yes")), Field("m", "Altered mental state", choices = listOf("No", "Yes")),
                Field("s", "Systolic 100 mmHg or less", choices = listOf("No", "Yes")))) { v ->
            if (listOf("rr", "m", "s").any { v[it] == null }) emptyList() else listOf(qsofa(v["rr"] == "Yes", v["m"] == "Yes", v["s"] == "Yes"))
        },
        Calculator("Wells (PE)", "Chance of pulmonary embolism",
            WELLS_PE.map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v ->
            if (WELLS_PE.any { v[it.first] == null }) emptyList()
            else WELLS_PE.map { v[it.first] == "Yes" }.let { b -> listOf(wellsPe(b[0], b[1], b[2], b[3], b[4], b[5], b[6])) }
        },
        Calculator("Wells (DVT)", "Chance of deep vein thrombosis",
            WELLS_DVT.map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v ->
            if (WELLS_DVT.any { v[it.first] == null }) emptyList() else WELLS_DVT.map { v[it.first] == "Yes" }.let { b -> listOf(wellsDvt(b.dropLast(1), b.last())) }
        },
        Calculator("HAS-BLED", "Bleeding risk on anticoagulation",
            HAS_BLED.map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v ->
            if (HAS_BLED.any { v[it.first] == null }) emptyList() else listOf(hasBled(HAS_BLED.map { v[it.first] == "Yes" }))
        },
        Calculator("Alvarado", "Appendicitis score (MANTRELS)",
            ALVARADO.map { (k, l) -> Field(k, l, choices = listOf("No", "Yes")) }) { v ->
            if (ALVARADO.any { v[it.first] == null }) emptyList() else listOf(alvarado(ALVARADO.map { v[it.first] == "Yes" }))
        },
        Calculator("Bishop score", "Is the cervix ready for induction?",
            BISHOP.map { (k, l, c) -> Field(k, l, choices = c) }) { v ->
            val xs = BISHOP.map { (k, _, c) -> c.indexOf(v[k]) }
            if (xs.any { it < 0 }) emptyList() else listOf(bishop(xs[0], xs[1], xs[2], xs[3], xs[4]))
        },
        Calculator("Child by age", "Weight estimate (APLS) and tracheal tube size, up to 12 years",
            listOf(Field("a", "Age"), Field("u", "In", choices = listOf("years", "months")))) { v ->
            val a = v.n("a"); if (a != null && a >= 0 && v["u"] != null) childByAge(a, v["u"] == "months") else emptyList()
        },
        Calculator("Light's criteria", "Pleural fluid: exudate or transudate",
            listOf(Field("pp", "Fluid protein", "g/dL"), Field("sp", "Serum protein", "g/dL"), Field("pl", "Fluid LDH", "U/L"), Field("sl", "Serum LDH", "U/L"),
                Field("ul", "Upper limit of normal serum LDH", "U/L", optional = true))) { v ->
            val pp = v.n("pp"); val sp = v.n("sp"); val pl = v.n("pl"); val sl = v.n("sl")
            if (pp != null && sp != null && pl != null && sl != null && sp > 0 && sl > 0) listOf(lights(pp, sp, pl, sl, v.n("ul"))) else emptyList()
        },
        Calculator("PHQ-9", "Depression screen: over the last 2 weeks, how often…",
            PHQ9.mapIndexed { i, l -> Field("q$i", l, choices = OFTEN) }) { v ->
            val xs = PHQ9.indices.map { OFTEN.indexOf(v["q$it"]) }; if (xs.any { it < 0 }) emptyList() else listOf(phq9(xs))
        },
        Calculator("GAD-7", "Anxiety screen: over the last 2 weeks, how often…",
            GAD7.mapIndexed { i, l -> Field("q$i", l, choices = OFTEN) }) { v ->
            val xs = GAD7.indices.map { OFTEN.indexOf(v["q$it"]) }; if (xs.any { it < 0 }) emptyList() else listOf(gad7(xs))
        },
        Calculator("SOFA", "Organ failure in the critically ill (original score): the worst values of the day", SOFA.map { (k, l, c) -> Field(k, l, choices = c) }) { v ->
            val x = SOFA.map { (k, _, c) -> c.indexOf(v[k]) }; if (x.any { it < 0 }) emptyList() else listOf(sofa(x))
        },
        Calculator("eGFR in children (Schwartz)", "From height and creatinine (bedside Schwartz)",
            listOf(Field("h", "Height", "cm"), Field("cr", "Creatinine"), Field("cu", "Creatinine unit", choices = listOf("mg/dL", "µmol/L")))) { v ->
            val h = v.n("h"); val cr = v.n("cr"); val u = v["cu"]; if (h == null || cr == null || u == null || h <= 0 || cr <= 0) emptyList() else listOf(schwartz(h, cr, u == "µmol/L"))
        },
        Calculator("Corrected sodium", "For a high glucose",
            listOf(Field("na", "Sodium", "mmol/L"), Field("g", "Glucose"), Field("gu", "Glucose unit", choices = listOf("mg/dL", "mmol/L")))) { v ->
            val na = v.n("na"); val g = v.n("g"); if (na != null && g != null && v["gu"] != null) listOf(correctedSodium(na, g, v["gu"] == "mmol/L")) else emptyList()
        },
    ) + ResearchCalc.ALL

    /** The working and what it means, as the picker shows it (no "Calculated by the app" title). */
    fun shown(lines: List<Line>) = lines.joinToString("\n") { l ->
        "${l.what}: ${l.working} = **${l.result}**" + (if (l.note.isNotEmpty()) " (${l.note})" else "") + (if (l.means.isNotEmpty()) "\n→ ${l.means}" else "")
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
            "- ${l.what}: ${l.working} = **${l.result}**" + (if (l.source > 0) " [${l.source}]" else " (standard formula" + (if (l.note.isNotEmpty()) "; ${l.note}" else "") + ")") +
                (if (l.source > 0 && l.note.isNotEmpty()) " (${l.note})" else "") + if (l.means.isNotEmpty()) " → ${l.means} (standard categories)" else ""
        }

    /** The same, for the AI: fixed numbers to use, not to redo. */
    fun forAi(lines: List<Line>): String = if (lines.isEmpty()) "" else
        "APP CALCULATION (already worked out exactly; use these results as they are, explain them, do not recalculate):\n" +
            lines.joinToString("\n") { l -> "- ${l.what}: ${l.working} = ${l.result}" + (if (l.note.isNotEmpty()) " (${l.note})" else "") + if (l.means.isNotEmpty()) "; this means: ${l.means}" else "" }
}

/**
 * Formulas for a research paper or thesis: sample size, tests and measures of agreement. They belong to any course, so they stay when
 * the medical tools are off. Checked against SciPy (CalcTest).
 */
object ResearchCalc {
    private val CL = listOf("90%", "95%", "99%")
    private val Z = mapOf("90%" to 1.6448536, "95%" to 1.9599640, "99%" to 2.5758293)
    private val POWER = listOf("80%", "90%", "95%")
    private val ZB = mapOf("80%" to 0.8416212, "90%" to 1.2815516, "95%" to 1.6448536)

    private fun f(v: Double, dp: Int = 2): String {
        val k = Math.pow(10.0, dp.toDouble()); val r = Math.round(v * k) / k
        val s = String.format(java.util.Locale.US, "%,." + dp + "f", if (r == 0.0) 0.0 else r)
        return if ('.' in s) s.trimEnd('0').trimEnd('.') else s
    }
    private fun pc(v: Double) = f(v * 100, 1) + "%"
    private fun up(v: Double) = Math.ceil(v - 1e-9)
    private fun pText(p: Double) = if (p < 0.001) "p < 0.001" else "p = " + f(p, if (p < 0.1) 4 else 3)
    private fun verdict(p: Double, what: String) = if (p < 0.05) "p under 0.05: the $what is statistically significant" else "p is 0.05 or more: no statistically significant $what was shown (that isn't proof there is none)"

    // ---- distributions ----
    private fun lgamma(x: Double): Double {
        val c = doubleArrayOf(76.18009172947146, -86.50532032941677, 24.01409824083091, -1.231739572450155, 0.1208650973866179e-2, -0.5395239384953e-5)
        var y = x; val t = x + 5.5 - (x + 0.5) * Math.log(x + 5.5); var s = 1.000000000190015
        for (a in c) { y += 1; s += a / y }
        return -t + Math.log(2.5066282746310005 * s / x)
    }
    /** The incomplete beta function (continued fraction). */
    private fun beta(a: Double, b: Double, x: Double): Double {
        if (x <= 0) return 0.0; if (x >= 1) return 1.0
        val front = Math.exp(lgamma(a + b) - lgamma(a) - lgamma(b) + a * Math.log(x) + b * Math.log(1 - x))
        fun cf(a: Double, b: Double, x: Double): Double {
            val tiny = 1e-300; var c = 1.0; var d = 1 - (a + b) * x / (a + 1); if (Math.abs(d) < tiny) d = tiny; d = 1 / d; var h = d
            for (m in 1..20_000) {
                val m2 = 2 * m
                var aa = m * (b - m) * x / ((a - 1 + m2) * (a + m2))
                d = 1 + aa * d; if (Math.abs(d) < tiny) d = tiny; c = 1 + aa / c; if (Math.abs(c) < tiny) c = tiny; d = 1 / d; h *= d * c
                aa = -(a + m) * (a + b + m) * x / ((a + m2) * (a + 1 + m2))
                d = 1 + aa * d; if (Math.abs(d) < tiny) d = tiny; c = 1 + aa / c; if (Math.abs(c) < tiny) c = tiny; d = 1 / d
                val e = d * c; h *= e; if (Math.abs(e - 1) < 1e-12) break
            }
            return h
        }
        return if (x < (a + 1) / (a + b + 2)) front * cf(a, b, x) / a else 1 - front * cf(b, a, 1 - x) / b
    }
    /** Two-sided p of a t value. */
    fun tP(t: Double, df: Double) = beta(df / 2, 0.5, df / (df + t * t))
    /** The t value that leaves (1 − confidence) in the two tails together. */
    fun tFor(cl: String, df: Double): Double {
        val want = 1 - cl.removeSuffix("%").toDouble() / 100; var lo = 0.0; var hi = 1000.0
        repeat(200) { val m = (lo + hi) / 2; if (tP(m, df) > want) lo = m else hi = m }
        return (lo + hi) / 2
    }
    /** p of a chi-square value with 1 degree of freedom. */
    fun chiP(x: Double): Double {
        val z = Math.sqrt(x / 2); val t = 1 / (1 + 0.5 * z)
        return t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 + t * (-0.18628806 + t * (0.27886807 +
            t * (-1.13520398 + t * (1.48851587 + t * (-0.82215223 + t * 0.17087277)))))))))
    }
    /** Fisher's exact test, two-sided. */
    fun fisher(a: Int, b: Int, c: Int, d: Int): Double {
        fun lf(n: Int) = lgamma(n + 1.0)
        val r1 = a + b; val r2 = c + d; val c1 = a + c; val n = r1 + r2
        fun lp(x: Int) = lf(r1) + lf(r2) + lf(c1) + lf(n - c1) - lf(n) - lf(x) - lf(r1 - x) - lf(c1 - x) - lf(r2 - c1 + x)
        val seen = lp(a)
        return (maxOf(0, c1 - r2)..minOf(r1, c1)).map { lp(it) }.filter { it <= seen + 1e-7 }.sumOf { Math.exp(it) }.coerceAtMost(1.0)
    }
    /** Wilson's interval for x of n. */
    fun wilson(x: Double, n: Double, z: Double): Pair<Double, Double> {
        val p = x / n; val d = 1 + z * z / n; val m = (p + z * z / 2 / n) / d; val h = z * Math.sqrt(p * (1 - p) / n + z * z / 4 / n / n) / d
        return maxOf(0.0, m - h) to minOf(1.0, m + h)
    }

    // ---- sample size ----
    /** A needed number, then corrected for a small population, the design and people who don't answer (those that were given). */
    private fun needed(what: String, how: String, n0: Double, each: String, pop: Double?, deff: Double?, lost: Double?, note: String): List<Calc.Line> {
        val out = arrayListOf(Calc.Line(what, how, f(up(n0)) + each, 0, note = note)); var n = n0
        if (pop != null && pop > 0) { n = n0 / (1 + (n0 - 1) / pop); out += Calc.Line("For a population of ${f(pop)}", "${f(n0, 1)} ÷ (1 + (${f(n0, 1)} − 1) ÷ ${f(pop)})", f(up(n)) + each, 0) }
        if (deff != null && deff > 0 && deff != 1.0) { out += Calc.Line("For the design (clusters)", "${f(n, 1)} × ${f(deff)}", f(up(n * deff)) + each, 0); n *= deff }
        if (lost != null && lost > 0 && lost < 100) { val m = up(up(n) / (1 - lost / 100)); out += Calc.Line("With ${f(lost)}% not answering or lost", "${f(up(n))} ÷ (1 − ${f(lost / 100, 3)})", f(m) + each, 0) }
        return out
    }

    private fun Map<String, String>.n(k: String) = Calc.typed(this[k])
    private fun Map<String, String>.count(k: String) = n(k)?.takeIf { it >= 0 && it % 1.0 == 0.0 && it < 1e8 }
    private val clField = Calc.Field("cl", "Confidence", choices = CL)
    private val powerField = Calc.Field("pw", "Power", choices = POWER)
    private val lostField = Calc.Field("nr", "Expected non-response or loss", "%", optional = true)

    /** Fisher's exact test is right to 4 figures up to this many people (compared with SciPy). */
    private const val BIG = 10_000_000

    private fun twoByTwo(a0: Double, b0: Double, c0: Double, d0: Double): List<Calc.Line> {
        val r1 = a0 + b0; val r2 = c0 + d0; val n = r1 + r2; val k1 = a0 + c0; val k2 = b0 + d0
        if (r1 == 0.0 || r2 == 0.0 || k1 == 0.0 || k2 == 0.0) return emptyList()
        val z = Z.getValue("95%"); val zero = listOf(a0, b0, c0, d0).any { it == 0.0 }; val h = if (zero) 0.5 else 0.0
        val a = a0 + h; val b = b0 + h; val c = c0 + h; val d = d0 + h; val note = if (zero) "0.5 added to each box because one is 0" else ""
        fun span(v: Double, se: Double) = "${f(v)} (95% CI ${f(Math.exp(Math.log(v) - z * se))}–${f(Math.exp(Math.log(v) + z * se))})"
        fun says(v: Double, se: Double, what: String): String { val lo = Math.log(v) - z * se; val hi = Math.log(v) + z * se
            return if (lo > 0) "above 1: higher $what with the exposure" else if (hi < 0) "below 1: lower $what with the exposure" else "the interval includes 1: no clear association" }
        val or = a * d / (b * c); val so = Math.sqrt(1 / a + 1 / b + 1 / c + 1 / d)
        val rr = a / (a + b) / (c / (c + d)); val sr = Math.sqrt(1 / a - 1 / (a + b) + 1 / c - 1 / (c + d))
        val p1 = a0 / r1; val p2 = c0 / r2; val rd = p1 - p2; val sd = Math.sqrt(p1 * (1 - p1) / r1 + p2 * (1 - p2) / r2)
        val chi = n * Math.pow(a0 * d0 - b0 * c0, 2.0) / (r1 * r2 * k1 * k2); val p = chiP(chi)
        val few = minOf(r1, r2) * minOf(k1, k2) / n < 5
        val out = arrayListOf(
            Calc.Line("Odds ratio (case-control or cross-sectional)", "(${f(a)} × ${f(d)}) ÷ (${f(b)} × ${f(c)})", span(or, so), 0, note, says(or, so, "odds")),
            Calc.Line("Relative risk (cohort or trial)", "(${f(a)} ÷ ${f(a + b)}) ÷ (${f(c)} ÷ ${f(c + d)})", span(rr, sr), 0, note, says(rr, sr, "risk")),
            Calc.Line("Risk difference", "${pc(p1)} − ${pc(p2)}", "${f(rd * 100, 1)} points (95% CI ${f((rd - z * sd) * 100, 1)} to ${f((rd + z * sd) * 100, 1)})", 0,
                means = if (rd == 0.0) "" else "one ${if (rd > 0) "more" else "fewer"} case for every ${f(up(1 / Math.abs(rd)))} people exposed"),
            Calc.Line("Chi-square (no correction)", "${f(n)} × (${f(a0)} × ${f(d0)} − ${f(b0)} × ${f(c0)})² ÷ (${f(r1)} × ${f(r2)} × ${f(k1)} × ${f(k2)})", "${f(chi)}, ${pText(p)}", 0,
                means = if (few) "an expected count is under 5: use Fisher's exact test ${if (n <= BIG) "below" else "(in a statistics program)"} instead" else verdict(p, "association")))
        if (few && n <= BIG) fisher(a0.toInt(), b0.toInt(), c0.toInt(), d0.toInt()).let { out += Calc.Line("Fisher's exact test", "two-sided", pText(it), 0, means = verdict(it, "association")) }
        return out
    }

    private fun accuracy(tp: Double, fp: Double, fn: Double, tn: Double, prev: Double?): List<Calc.Line> {
        val ill = tp + fn; val well = fp + tn; if (ill == 0.0 || well == 0.0 || tp + fp == 0.0 || tn + fn == 0.0) return emptyList()
        val z = Z.getValue("95%"); val se = tp / ill; val sp = tn / well
        fun ci(x: Double, n: Double) = wilson(x, n, z).let { (a, b) -> "${pc(x / n)} (95% CI ${pc(a)}–${pc(b)})" }
        val out = arrayListOf(Calc.Line("Sensitivity", "${f(tp)} ÷ (${f(tp)} + ${f(fn)})", ci(tp, ill), 0), Calc.Line("Specificity", "${f(tn)} ÷ (${f(tn)} + ${f(fp)})", ci(tn, well), 0),
            Calc.Line("Positive predictive value", "${f(tp)} ÷ (${f(tp)} + ${f(fp)})", ci(tp, tp + fp), 0), Calc.Line("Negative predictive value", "${f(tn)} ÷ (${f(tn)} + ${f(fn)})", ci(tn, tn + fn), 0,
                means = "predictive values hold only where the condition is as common as in this sample (${pc(ill / (ill + well))})"))
        if (sp < 1) out += Calc.Line("Likelihood ratio +", "${f(se, 3)} ÷ (1 − ${f(sp, 3)})", f(se / (1 - sp)), 0, means = if (se / (1 - sp) >= 10) "10 or more: a positive result is strong evidence for the condition" else "")
        if (sp > 0) out += Calc.Line("Likelihood ratio −", "(1 − ${f(se, 3)}) ÷ ${f(sp, 3)}", f((1 - se) / sp, 3), 0, means = if ((1 - se) / sp <= 0.1) "0.1 or less: a negative result is strong evidence against it" else "")
        out += Calc.Line("Accuracy", "(${f(tp)} + ${f(tn)}) ÷ ${f(ill + well)}", pc((tp + tn) / (ill + well)), 0)
        if (prev != null && prev > 0 && prev < 100) { val q = prev / 100
            val ppv = se * q / (se * q + (1 - sp) * (1 - q)); val npv = sp * (1 - q) / (sp * (1 - q) + (1 - se) * q)
            if (!ppv.isNaN() && !npv.isNaN()) out += Calc.Line("Where ${f(prev)}% have the condition", "from sensitivity, specificity and ${f(prev)}%", "PPV ${pc(ppv)}, NPV ${pc(npv)}", 0) }
        return out
    }

    private fun twoMeans(m1: Double, s1: Double, n1: Double, m2: Double, s2: Double, n2: Double): List<Calc.Line> {
        val v1 = s1 * s1 / n1; val v2 = s2 * s2 / n2; val se = Math.sqrt(v1 + v2); if (se == 0.0) return emptyList()
        val df = (v1 + v2) * (v1 + v2) / (v1 * v1 / (n1 - 1) + v2 * v2 / (n2 - 1)); val diff = m1 - m2; val t = diff / se; val p = tP(t, df); val q = tFor("95%", df)
        val sp = Math.sqrt(((n1 - 1) * s1 * s1 + (n2 - 1) * s2 * s2) / (n1 + n2 - 2)); val d = Math.abs(diff) / sp
        return listOf(Calc.Line("Difference of the means", "${f(m1, 3)} − ${f(m2, 3)}", "${f(diff, 3)} (95% CI ${f(diff - q * se, 3)} to ${f(diff + q * se, 3)})", 0),
            Calc.Line("Welch's t-test", "${f(diff, 3)} ÷ ${f(se, 3)}", "t = ${f(t)}, df = ${f(df, 1)}, ${pText(p)}", 0, note = "for two separate groups, not before and after in the same people", means = verdict(p, "difference")),
            Calc.Line("Effect size (Cohen's d)", "${f(Math.abs(diff), 3)} ÷ ${f(sp, 3)}", f(d), 0, means = when { d < 0.2 -> "under 0.2: very small"; d < 0.5 -> "0.2–0.5: small"; d < 0.8 -> "0.5–0.8: medium"; else -> "0.8 or more: large" }))
    }

    private fun correlation(x: List<Double>, y: List<Double>): List<Calc.Line> {
        if (x.size < 3 || y.size < 3) return emptyList()
        if (x.size != y.size) return listOf(Calc.Line("Check the lists", "${x.size} values of X and ${y.size} of Y", "each X needs its Y", 0))
        val n = x.size; val mx = x.average(); val my = y.average()
        val sxy = x.indices.sumOf { (x[it] - mx) * (y[it] - my) }; val sxx = x.sumOf { (it - mx) * (it - mx) }; val syy = y.sumOf { (it - my) * (it - my) }
        if (sxx == 0.0 || syy == 0.0) return emptyList()
        val r = (sxy / Math.sqrt(sxx * syy)).coerceIn(-1.0, 1.0); val b = sxy / sxx; val a = my - b * mx; val df = n - 2.0
        val p = if (1 - r * r < 1e-14) 0.0 else tP(r * Math.sqrt(df / (1 - r * r)), df); val s = Math.abs(r)
        return listOf(Calc.Line("Pearson correlation", "$n pairs", "r = ${f(r, 3)}, ${pText(p)}", 0, means = (if (s < 0.1) "hardly any" else (if (s < 0.3) "weak" else if (s < 0.5) "moderate" else "strong") + (if (r > 0) " positive" else " negative")) +
                " linear relation; " + verdict(p, "correlation") + ". It doesn't show that one causes the other"),
            Calc.Line("Regression line", "least squares", "Y = ${f(a, 3)} ${if (b < 0) "−" else "+"} ${f(Math.abs(b), 3)} × X", 0), Calc.Line("R²", "${f(r, 3)}²", f(r * r, 3), 0, means = "X accounts for ${pc(r * r)} of the variation in Y"))
    }

    private val LIKERT = listOf("5" to "Strongly agree (5)", "4" to "Agree (4)", "3" to "Neutral (3)", "2" to "Disagree (2)", "1" to "Strongly disagree (1)")

    val ALL: List<Calc.Calculator> = listOf(
        Calc.Calculator("Sample size: one proportion", "Surveys and prevalence studies (Cochran), also for a small population or clusters",
            listOf(clField, Calc.Field("p", "Expected proportion (50 if not known)", "%"), Calc.Field("d", "Margin of error", "%"), Calc.Field("N", "Population size", optional = true),
                Calc.Field("de", "Design effect, for cluster samples", optional = true), lostField)) { v ->
            val z = Z[v["cl"]]; val p = v.n("p"); val d = v.n("d")
            if (z == null || p == null || d == null || p <= 0 || p >= 100 || d <= 0 || d >= 100) emptyList() else { val q = p / 100; val e = d / 100
                needed("Sample size", "${f(z)}² × ${f(q, 4)} × ${f(1 - q, 4)} ÷ ${f(e, 4)}²", z * z * q * (1 - q) / (e * e), "", v.n("N"), v.n("de"), v.n("nr"), "rounded up") }
        },
        Calc.Calculator("Sample size: Slovin's formula", "n = N ÷ (1 + N × e²), from the population and the margin of error",
            listOf(Calc.Field("N", "Population size"), Calc.Field("e", "Margin of error", "%"), lostField)) { v ->
            val n = v.n("N"); val e = v.n("e")
            if (n == null || e == null || n < 1 || e <= 0 || e >= 100) emptyList() else needed("Sample size (Slovin)", "${f(n)} ÷ (1 + ${f(n)} × ${f(e / 100, 4)}²)", n / (1 + n * e * e / 10000), "", null, null, v.n("nr"), "rounded up")
                .let { l -> listOf(l[0].copy(means = "It assumes 95% confidence and a 50% proportion in a simple random sample. It doesn't fit comparing groups or means; a panel may ask for the one-proportion formula instead")) + l.drop(1) }
        },
        Calc.Calculator("Sample size: one mean", "To estimate an average within a margin of error",
            listOf(clField, Calc.Field("s", "Standard deviation (from earlier studies)"), Calc.Field("d", "Margin of error (same unit)"), Calc.Field("N", "Population size", optional = true), lostField)) { v ->
            val z = Z[v["cl"]]; val s = v.n("s"); val d = v.n("d")
            if (z == null || s == null || d == null || s <= 0 || d <= 0) emptyList() else needed("Sample size", "(${f(z)} × ${f(s, 4)} ÷ ${f(d, 4)})²", (z * s / d) * (z * s / d), "", v.n("N"), null, v.n("nr"), "rounded up")
        },
        Calc.Calculator("Sample size: compare two proportions", "Two equal groups, two-sided",
            listOf(clField, powerField, Calc.Field("p1", "Proportion in group 1", "%"), Calc.Field("p2", "Proportion in group 2", "%"), lostField)) { v ->
            val z = Z[v["cl"]]; val zb = ZB[v["pw"]]; val a = v.n("p1")?.div(100); val b = v.n("p2")?.div(100)
            if (z == null || zb == null || a == null || b == null || a <= 0 || a >= 1 || b <= 0 || b >= 1 || a == b) emptyList() else
                needed("Sample size", "(${f(z)} + ${f(zb)})² × (${f(a, 4)} × ${f(1 - a, 4)} + ${f(b, 4)} × ${f(1 - b, 4)}) ÷ (${f(a, 4)} − ${f(b, 4)})²", (z + zb) * (z + zb) * (a * (1 - a) + b * (1 - b)) / ((a - b) * (a - b)), " in each group", null, null, v.n("nr"),
                    "rounded up; programs that add a continuity correction give slightly more")
        },
        Calc.Calculator("Sample size: compare two means", "Two equal groups, two-sided",
            listOf(clField, powerField, Calc.Field("s", "Standard deviation"), Calc.Field("d", "Smallest difference that matters (same unit)"), lostField)) { v ->
            val z = Z[v["cl"]]; val zb = ZB[v["pw"]]; val s = v.n("s"); val d = v.n("d")
            if (z == null || zb == null || s == null || d == null || s <= 0 || d <= 0) emptyList() else
                needed("Sample size", "2 × (${f(z)} + ${f(zb)})² × ${f(s, 4)}² ÷ ${f(d, 4)}²", 2 * (z + zb) * (z + zb) * s * s / (d * d), " in each group", null, null, v.n("nr"), "rounded up; add 1 or 2 for very small groups")
        },
        Calc.Calculator("Odds ratio and relative risk (2×2 table)", "With 95% confidence intervals, chi-square and Fisher's exact test",
            listOf(Calc.Field("a", "Exposed, with the outcome"), Calc.Field("b", "Exposed, without it"), Calc.Field("c", "Not exposed, with the outcome"), Calc.Field("d", "Not exposed, without it"))) { v ->
            val a = v.count("a"); val b = v.count("b"); val c = v.count("c"); val d = v.count("d"); if (a == null || b == null || c == null || d == null) emptyList() else twoByTwo(a, b, c, d)
        },
        Calc.Calculator("Diagnostic test accuracy", "Sensitivity, specificity, predictive values and likelihood ratios",
            listOf(Calc.Field("tp", "True positives"), Calc.Field("fp", "False positives"), Calc.Field("fn", "False negatives"), Calc.Field("tn", "True negatives"),
                Calc.Field("pr", "How common it is where the test will be used", "%", optional = true))) { v ->
            val a = v.count("tp"); val b = v.count("fp"); val c = v.count("fn"); val d = v.count("tn"); if (a == null || b == null || c == null || d == null) emptyList() else accuracy(a, b, c, d, v.n("pr"))
        },
        Calc.Calculator("Confidence interval: proportion", "Wilson's interval for a prevalence or percentage",
            listOf(clField, Calc.Field("x", "How many had it"), Calc.Field("n", "Out of"))) { v ->
            val z = Z[v["cl"]]; val x = v.count("x"); val n = v.count("n")
            if (z == null || x == null || n == null || n < 1 || x > n) emptyList() else wilson(x, n, z).let { (a, b) -> listOf(Calc.Line("Proportion", "${f(x)} ÷ ${f(n)}", "${pc(x / n)} (${v["cl"]} CI ${pc(a)}–${pc(b)})", 0)) }
        },
        Calc.Calculator("Confidence interval: mean", "From the mean, standard deviation and sample size (t distribution)",
            listOf(clField, Calc.Field("m", "Mean"), Calc.Field("s", "Standard deviation"), Calc.Field("n", "Sample size"))) { v ->
            val cl = v["cl"]; val m = v.n("m"); val s = v.n("s"); val n = v.count("n")
            if (cl == null || cl !in CL || m == null || s == null || n == null || n < 2 || s <= 0) emptyList() else { val t = tFor(cl, n - 1); val e = t * s / Math.sqrt(n)
                listOf(Calc.Line("Mean", "${f(m, 3)} ± ${f(t, 3)} × ${f(s, 3)} ÷ √${f(n)}", "${f(m, 3)} ($cl CI ${f(m - e, 3)} to ${f(m + e, 3)})", 0)) }
        },
        Calc.Calculator("Compare two means (t-test)", "Welch's t-test from each group's mean, standard deviation and size, with Cohen's d",
            listOf(Calc.Field("m1", "Mean of group 1"), Calc.Field("s1", "SD of group 1"), Calc.Field("n1", "Size of group 1"), Calc.Field("m2", "Mean of group 2"), Calc.Field("s2", "SD of group 2"), Calc.Field("n2", "Size of group 2"))) { v ->
            val m1 = v.n("m1"); val s1 = v.n("s1"); val n1 = v.count("n1"); val m2 = v.n("m2"); val s2 = v.n("s2"); val n2 = v.count("n2")
            if (m1 == null || s1 == null || n1 == null || m2 == null || s2 == null || n2 == null || s1 < 0 || s2 < 0 || n1 < 2 || n2 < 2) emptyList() else twoMeans(m1, s1, n1, m2, s2, n2)
        },
        Calc.Calculator("Correlation and regression", "Pearson's r, its p value and the line through the points",
            listOf(Calc.Field("x", "X values (separated by commas or spaces)", text = true), Calc.Field("y", "Y values, in the same order", text = true))) { v -> correlation(Calc.numbers(v["x"] ?: ""), Calc.numbers(v["y"] ?: "")) },
        Calc.Calculator("Cronbach's alpha", "Do the items of a questionnaire belong together?",
            listOf(Calc.Field("k", "Number of items"), Calc.Field("si", "Sum of the items' variances"), Calc.Field("st", "Variance of the total scores"))) { v ->
            val k = v.count("k"); val si = v.n("si"); val st = v.n("st")
            if (k == null || si == null || st == null || k < 2 || si <= 0 || st <= 0) emptyList() else { val a = k / (k - 1) * (1 - si / st)
                listOf(Calc.Line("Cronbach's alpha", "${f(k)} ÷ ${f(k - 1)} × (1 − ${f(si, 3)} ÷ ${f(st, 3)})", f(a, 3), 0, means = when { a > 1 -> "above 1 can't be right: check the variances"; a >= 0.9 -> "0.9 or more: excellent (above 0.95 some items may repeat each other)"
                    a >= 0.8 -> "0.8–0.9: good"; a >= 0.7 -> "0.7–0.8: acceptable"; a >= 0.6 -> "0.6–0.7: questionable"; else -> "under 0.6: poor" })) }
        },
        Calc.Calculator("Cohen's kappa", "Agreement of two raters (yes or no), beyond chance",
            listOf(Calc.Field("a", "Both said yes"), Calc.Field("b", "Only rater 1 said yes"), Calc.Field("c", "Only rater 2 said yes"), Calc.Field("d", "Both said no"))) { v ->
            val a = v.count("a"); val b = v.count("b"); val c = v.count("c"); val d = v.count("d"); val n = (a ?: 0.0) + (b ?: 0.0) + (c ?: 0.0) + (d ?: 0.0)
            if (a == null || b == null || c == null || d == null || n == 0.0) emptyList() else { val po = (a + d) / n; val pe = ((a + b) * (a + c) + (c + d) * (b + d)) / (n * n)
                if (pe >= 1) emptyList() else { val k = (po - pe) / (1 - pe); listOf(Calc.Line("Cohen's kappa", "(${f(po, 3)} − ${f(pe, 3)}) ÷ (1 − ${f(pe, 3)})", f(k, 3), 0, note = "they agreed on ${pc(po)}; ${pc(pe)} is expected by chance",
                    means = when { k <= 0 -> "no better than chance"; k <= 0.2 -> "slight agreement"; k <= 0.4 -> "fair agreement"; k <= 0.6 -> "moderate agreement"; k <= 0.8 -> "substantial agreement"; else -> "almost perfect agreement" } + " (Landis and Koch)")) } }
        },
        Calc.Calculator("Weighted mean (Likert scale)", "For a 5-point survey item, from how many chose each answer",
            LIKERT.map { (k, l) -> Calc.Field(k, l) }) { v ->
            val xs = LIKERT.map { (k, _) -> v.count(k)?.let { k.toDouble() to it } }; val n = xs.sumOf { it?.second ?: 0.0 }
            if (xs.any { it == null } || n == 0.0) emptyList() else { val l = xs.filterNotNull(); val m = l.sumOf { it.first * it.second } / n
                val out = arrayListOf(Calc.Line("Weighted mean", "(" + l.joinToString(" + ") { "${f(it.first)} × ${f(it.second)}" } + ") ÷ ${f(n)}", f(m), 0, means = when { m > 4.2 -> "4.21–5.00: strongly agree"; m > 3.4 -> "3.41–4.20: agree"; m > 2.6 -> "2.61–3.40: neutral"
                    m > 1.8 -> "1.81–2.60: disagree"; else -> "1.00–1.80: strongly disagree" } + " (the usual cut-offs; use your own paper's if they differ)"))
                if (n >= 2) out += Calc.Line("Standard deviation", "of the ${f(n)} answers", f(Math.sqrt(l.sumOf { it.second * (it.first - m) * (it.first - m) } / (n - 1))), 0)
                out }
        },
    )
    val NAMES: Set<String> by lazy { ALL.map { it.name }.toSet() }
}

/** The calculator a question needs, shown in the chat under its answer. */
object CalcPick {
    /** [fromBooks]: the amounts come from the pages of the answer, not from a standard formula. */
    class Pick(val calc: Calc.Calculator, val filled: Map<String, String>, val fromBooks: Boolean)

    private val NAMED = listOf(
        "\\bbmi\\b|body mass index" to "BMI", "\\bbsa\\b|body surface area" to "Body surface area", "maintenance (?:iv )?fluid|holliday|4-2-1" to "Maintenance fluids",
        "parkland|fluids? (?:for|in) (?:a )?burn|burns? fluid" to "Burns fluid (Parkland)", "fluid deficit|dehydration deficit" to "Fluid deficit",
        "schwartz|(?:\\be?gfr\\b|creatinine clearance).*\\b(?:child|infant|pediatric|paediatric)|\\b(?:child|infant|pediatric|paediatric).*\\be?gfr\\b" to "eGFR in children (Schwartz)",
        "\\be?gfr\\b|creatinine clearance|cockcroft|\\bcrcl\\b" to "eGFR and creatinine clearance", "glasgow coma|\\bgcs\\b" to "Glasgow Coma Scale", "\\bcurb-?\\s?65" to "CURB-65",
        "anion gap.*albumin|albumin.*anion gap" to "Anion gap corrected for albumin", "anion gap" to "Anion gap", "corrected calcium" to "Corrected calcium", "corrected (?:sodium|na)\\b" to "Corrected sodium",
        "osmol(?:al|ar) gap" to "Osmolal gap", "serum osmol" to "Serum osmolality", "free water deficit" to "Free water deficit", "adrogu" to "Sodium change per litre (Adrogué–Madias)",
        "mean arterial pressure" to "Mean arterial pressure", "\\bqtc\\b|corrected qt" to "QTc", "\\ba.a gradient|alveolar.arterial" to "A–a gradient", "cha[2₂]ds[2₂]|chads" to "CHA₂DS₂-VASc", "\\bcentor\\b|mcisaac" to "Centor (McIsaac)",
        "\\bapgar\\b" to "APGAR", "child.pugh" to "Child-Pugh", "\\bmeld\\b" to "MELD", "\\bnews ?2\\b|national early warning" to "NEWS2", "\\bperc rule" to "PERC rule", "\\bbisap\\b" to "BISAP", "\\bheart score" to "HEART score",
        "\\babcd ?[2²]" to "ABCD²", "blatchford" to "Glasgow-Blatchford", "\\bsaag\\b" to "SAAG", "\\bdue date\\b|n[ae]+gele|age of gestation" to "Due date and age of gestation", "\\bfib-?4\\b" to "FIB-4", "\\bapri\\b" to "APRI",
        "winter.?s formula" to "Winter's formula", "delta (?:ratio|gap)" to "Delta ratio", "\\bfena\\b|excretion of sodium" to "FENa", "\\bfeurea\\b|excretion of urea" to "FEUrea", "(?:ideal|adjusted) body weight" to "Ideal and adjusted body weight",
        "absolute neutrophil" to "Absolute neutrophil count", "reticulocyte (?:production )?index" to "Reticulocyte index", "friedewald" to "LDL cholesterol (Friedewald)", "pack.years?\\b" to "Pack-years",
        "steroid equivalen|equivalent dose of (?:prednis|dexameth|hydrocort|methylpred)" to "Steroid equivalents", "\\bqsofa\\b" to "qSOFA", "\\bsofa\\b" to "SOFA", "\\bwells\\b.*(?:dvt|deep vein)" to "Wells (DVT)", "\\bwells\\b.*(?:\\bpe\\b|pulmonary emb)" to "Wells (PE)",
        "\\bhas-?bled\\b" to "HAS-BLED", "\\balvarado\\b" to "Alvarado", "\\bbishop score" to "Bishop score", "\\blight.?s criteria" to "Light's criteria", "\\bphq-?9" to "PHQ-9", "\\bgad-?7" to "GAD-7",
        "\\bslovin" to "Sample size: Slovin's formula", "sample size.*(?:two|2|compar\\w*) (?:means|averages)" to "Sample size: compare two means", "sample size.*(?:two|2|compar\\w*) (?:proportions|percentages|groups)" to "Sample size: compare two proportions",
        "sample size.*\\b(?:mean|average)\\b" to "Sample size: one mean", "sample size" to "Sample size: one proportion", "odds ratio|relative risk|risk ratio" to "Odds ratio and relative risk (2×2 table)",
        "sensitivity and specificity|predictive values?|likelihood ratio" to "Diagnostic test accuracy", "cronbach" to "Cronbach's alpha", "\\bkappa\\b" to "Cohen's kappa", "\\blikert\\b" to "Weighted mean (Likert scale)",
        "confidence interval.*\\bmean\\b" to "Confidence interval: mean", "confidence interval" to "Confidence interval: proportion", "\\bt.test\\b" to "Compare two means (t-test)", "\\bpearson|correlation coefficient" to "Correlation and regression",
    ).map { (p, n) -> Regex("(?i)$p") to n }
    internal val NAMES get() = NAMED.map { it.second }

    private val ABOUT_IT = Regex("(?i)\\bcalculat|\\bcomput|\\bformula|\\bscor|\\bestimat")

    /** The calculator for question [q] (joined to the one before when it goes on from it), from a name in it or from a per-kg amount on the pages [texts]. */
    fun forQuestion(q: String, texts: List<String>, medical: Boolean): Pick? {
        NAMED.firstOrNull { it.first.containsMatchIn(q) }?.let { (_, n) -> Calc.CALCULATORS.firstOrNull { it.name == n } }?.let { c ->
            val side = SearchKit.qtype(q).let { it == SearchKit.QType.TREAT || it == SearchKit.QType.CAUSE || it == SearchKit.QType.SIGNS }
            if ((medical || !Calc.isMedical(c)) && (!side || ABOUT_IT.containsMatchIn(q))) return Pick(c, filled(c, q), false)
        }
        if (!medical || SearchKit.qtype(q) != SearchKit.QType.DOSE || !Calc.perKgFor(q, texts)) return null
        val c = Calc.Calculator("Amount for your patient", "Worked out from the pages above", listOf(Calc.Field("w", "Weight", "kg"))) { v ->
            val w = Calc.typed(v["w"]); if (w == null || w !in 0.3..250.0) emptyList() else Calc.perKg(q, w, texts).map { l -> l.copy(note = listOf(l.note, "source ${l.source}").filter { it.isNotEmpty() }.joinToString("; ")) }
        }
        // nothing on the pages the app can multiply: no empty box
        return if (c.run(mapOf("w" to "10")).isEmpty()) null else Pick(c, filled(c, q), true)
    }

    private fun filled(c: Calc.Calculator, q: String): Map<String, String> = buildMap {
        c.fields.forEach { f ->
            val v = if (f.choices.isNotEmpty() || f.text) null else if (f.label.startsWith("Weight") && f.unit == "kg") Calc.weight(q)
                else if (f.label == "Age" && f.unit == "years") Regex("(?i)\\b(\\d{1,3})\\s*-?\\s*(?:years?|yrs?|y/?o)\\b").find(q)?.groupValues?.get(1)?.toDoubleOrNull() else null
            if (v != null) put(f.key, if (v % 1.0 == 0.0) v.toInt().toString() else v.toString())
        }
    }
}
