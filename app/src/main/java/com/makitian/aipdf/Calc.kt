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
        return if (abs(r - r.roundToLong()) < 1e-9) "%,d".format(r.roundToLong()) else r.toString().trimEnd('0').trimEnd('.')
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

    /** The question's own subject words ("paracetamol", "bolus", "moderate"…), with short stems. */
    private fun subject(q: String) = Regex("[\\p{L}][\\p{L}-]+").findAll(q.lowercase()).map { it.value }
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
        val rate = chosen.value.replace(Regex("\\s+"), " ")
        val perText = if (per.isNotEmpty()) " per $per" else ""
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

    // ---------------- the calculator picker's list ----------------

    /** A value to fill in: a number, or one of [choices]. */
    class Field(val key: String, val label: String, val unit: String = "", val choices: List<String> = emptyList(), val optional: Boolean = false)

    /** A calculator: its name, what it's for, what to fill in, and the working for the values given (empty until they're all there). */
    class Calculator(val name: String, val about: String, val fields: List<Field>, val run: (Map<String, String>) -> List<Line>)

    private fun Map<String, String>.n(k: String) = this[k]?.trim()?.replace(",", ".")?.toDoubleOrNull()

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
        Calculator("Corrected sodium", "For a high glucose",
            listOf(Field("na", "Sodium", "mmol/L"), Field("g", "Glucose"), Field("gu", "Glucose unit", choices = listOf("mg/dL", "mmol/L")))) { v ->
            val na = v.n("na"); val g = v.n("g"); if (na != null && g != null && v["gu"] != null) listOf(correctedSodium(na, g, v["gu"] == "mmol/L")) else emptyList()
        },
    )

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
