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
    /** One worked line: what was calculated, the working, the result, which source (1-based; 0 = a standard formula), and a note. */
    data class Line(val what: String, val working: String, val result: String, val source: Int, val note: String = "")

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

    fun standard(q: String): List<Line> {
        val low = q.lowercase()
        val out = ArrayList<Line>()
        val w = weight(q); val h = height(q)
        if (Regex("\\bbmi\\b|body mass").containsMatchIn(low) && w != null && h != null) {
            val m = h / 100
            out += Line("BMI", "${plain(w)} kg ÷ (${plain(m)} m)²", "${num(r1(w / (m * m)))} kg/m²", 0)
        }
        if (Regex("\\bbsa\\b|body surface").containsMatchIn(low) && w != null && h != null)
            out += Line("Body surface area (Mosteller)", "√(${plain(h)} cm × ${plain(w)} kg ÷ 3600)", "${num(sqrt(h * w / 3600))} m²", 0)
        val pct = Regex("(\\d+(?:\\.\\d+)?)\\s*%").find(q)?.groupValues?.get(1)?.toDoubleOrNull()
        val burn = Regex("\\bburns?\\b|\\bburned\\b|\\bparkland\\b|\\btbsa\\b").containsMatchIn(low)
        if (burn && w != null && pct != null && pct in 1.0..100.0) {
            val total = 4 * w * pct
            out += Line("Fluid for the first 24 hours (Parkland)", "4 mL × ${plain(w)} kg × ${plain(pct)} (% burned)", "${num(total)} mL", 0)
            out += Line("First 8 hours from the burn (half)", "${num(total)} mL ÷ 2", "${num(total / 2)} mL (about ${num(r1(total / 2 / 8))} mL/hr)", 0)
            out += Line("Next 16 hours (the other half)", "${num(total)} mL ÷ 2", "${num(total / 2)} mL (about ${num(r1(total / 2 / 16))} mL/hr)", 0)
        }
        if (!burn && Regex("\\bdeficit\\b|dehydrat").containsMatchIn(low) && w != null && pct != null && pct in 1.0..15.0)
            out += Line("Fluid deficit", "${plain(pct)} (% dehydration) × ${plain(w)} kg × 10", "${num(pct * w * 10)} mL", 0)
        Regex("(?i)\\bE\\s*([1-4])\\s*,?\\s*V\\s*([1-5]|T)\\s*,?\\s*M\\s*([1-6])\\b").find(q)?.let { m ->
            val e = m.groupValues[1].toInt(); val v = m.groupValues[2]; val mo = m.groupValues[3].toInt()
            out += if (v.equals("T", true)) Line("Glasgow Coma Scale", "E$e + V(intubated) + M$mo", "${e + mo}T", 0)
                else Line("Glasgow Coma Scale", "E$e + V$v + M$mo", "${e + v.toInt() + mo} out of 15", 0)
        }
        if (Regex("\\bcurb").containsMatchIn(low)) curb65(q, low)?.let { out += it }
        if (Regex("anion gap").containsMatchIn(low)) {
            val na = value(q, "na\\+?|sodium"); val cl = value(q, "cl-?|chloride"); val hco3 = value(q, "hco3-?|bicarbonate|bicarb|tco2")
            if (na != null && cl != null && hco3 != null) out += Line("Anion gap", "${plain(na)} − (${plain(cl)} + ${plain(hco3)})", "${num(na - cl - hco3)} mmol/L", 0)
        }
        if (Regex("corrected (calcium|ca)\\b").containsMatchIn(low)) {
            val ca = value(q, "calcium|ca"); val alb = value(q, "albumin|alb")
            if (ca != null && alb != null) {
                if (ca < 4 && alb > 10) out += Line("Corrected calcium", "${plain(ca)} + 0.02 × (40 − ${plain(alb)} g/L)", "${num(ca + 0.02 * (40 - alb))} mmol/L", 0)
                else if (ca >= 4 && alb <= 10) out += Line("Corrected calcium", "${plain(ca)} + 0.8 × (4 − ${plain(alb)} g/dL)", "${num(ca + 0.8 * (4 - alb))} mg/dL", 0)
            }
        }
        if (Regex("corrected (sodium|na)\\b").containsMatchIn(low)) {
            val na = value(q, "sodium|na"); val g0 = value(q, "glucose|sugar|rbs|fbs|cbg")
            if (na != null && g0 != null) {
                val mmol = g0 < 40
                val g = if (mmol) g0 * 18 else g0
                out += Line("Corrected sodium", "${plain(na)} + 1.6 × (${if (mmol) "${plain(g0)} mmol/L × 18" else plain(g0)} − 100) ÷ 100", "${num(na + 1.6 * (g - 100) / 100)} mmol/L", 0)
            }
        }
        if (Regex("creatinine clearance|\\bcrcl\\b|cockcroft|\\be?gfr\\b|glomerular filtration|kidney function|renal function").containsMatchIn(low)) kidney(q, low, w)?.let { out += it }
        return out
    }

    /**
     * Kidney function from the creatinine, age and sex: eGFR by CKD-EPI 2021 (no weight needed), and creatinine clearance by
     * Cockcroft–Gault when the weight is given. A creatinine above 20 is taken as µmol/L (÷ 88.4 for mg/dL), and the box says so.
     * Without the sex, the eGFR is given for both. Adults only (18 and over).
     */
    private fun kidney(q: String, low: String, w: Double?): List<Line>? {
        val a = age(q) ?: return null
        val cr0 = value(q, "serum creatinine|creatinine|creat|scr|cr") ?: return null
        if (a < 18 || cr0 <= 0) return null
        val umol = Regex("µmol|umol|micromol").containsMatchIn(low) || (!low.contains("mg/dl") && cr0 > 20)
        val cr = if (umol) cr0 / 88.4 else cr0
        val male = Regex("\\b(male|man|men|boy|he|his|mr)\\b").containsMatchIn(low)
        val female = Regex("\\b(female|woman|women|girl|she|her|mrs|ms|pregnant)\\b").containsMatchIn(low)
        val out = ArrayList<Line>()
        if (umol) out += Line("Creatinine in mg/dL", "${plain(cr0)} µmol/L ÷ 88.4", "${num(cr)} mg/dL", 0,
            if (low.contains("mol")) "" else "${plain(cr0)} taken as µmol/L")
        fun egfr(f: Boolean): Line {
            val k = if (f) 0.7 else 0.9; val al = if (f) -0.241 else -0.302
            val r = cr / k
            val v = 142 * Math.pow(minOf(r, 1.0), al) * Math.pow(maxOf(r, 1.0), -1.2) * Math.pow(0.9938, a) * if (f) 1.012 else 1.0
            return Line("eGFR (CKD-EPI 2021${if (male == female) if (f) ", if female" else ", if male" else ""})",
                "142 × min(${num(cr)} ÷ $k, 1)^${al} × max(${num(cr)} ÷ $k, 1)^−1.200 × 0.9938^${plain(a)}" + if (f) " × 1.012" else "",
                "${Math.round(v)} mL/min/1.73 m²", 0)
        }
        if (female && !male) out += egfr(true) else if (male && !female) out += egfr(false) else { out += egfr(false); out += egfr(true) }
        if (w != null) {
            val v = (140 - a) * w / (72 * cr) * if (female && !male) 0.85 else 1.0
            out += Line("Creatinine clearance (Cockcroft–Gault)", "(140 − ${plain(a)}) × ${plain(w)} kg ÷ (72 × ${num(cr)} mg/dL)" +
                if (female && !male) " × 0.85" else "", "${num(r1(v))} mL/min", 0)
        }
        return out
    }

    /** CURB-65 from what the question says; a sign it doesn't mention counts 0. */
    private fun curb65(q: String, low: String): Line? {
        val a = age(q)
        val urea = value(q, "urea"); val bun = value(q, "bun|blood urea nitrogen")
        val rr = value(q, "rr|respiratory rate|resp rate|breathing rate")
        val bp = Regex("\\b(\\d{2,3})\\s*/\\s*(\\d{2,3})\\b(?!\\s*(?:mg|ml|mmol|kg))").find(q)
        val confused = Regex("confus|disorient").containsMatchIn(low) && !Regex("\\b(no|not|without)\\s+(\\w+\\s+)?(confus|disorient)").containsMatchIn(low)
        if (listOf(a, urea ?: bun, rr, bp).count { it != null } < 2) return null
        val parts = listOf(
            "confusion" to (if (confused) 1 else 0),
            (if (bun != null && urea == null) "BUN ${plain(bun)} (>19)" else if (urea != null) "urea ${plain(urea)} (>7)" else "urea not given") to
                (if ((urea ?: 0.0) > 7 || (bun ?: 0.0) > 19) 1 else 0),
            (if (rr != null) "RR ${plain(rr)} (≥30)" else "RR not given") to (if ((rr ?: 0.0) >= 30) 1 else 0),
            (if (bp != null) "BP ${bp.value} (<90 or ≤60)" else "BP not given") to
                (if (bp != null && (bp.groupValues[1].toInt() < 90 || bp.groupValues[2].toInt() <= 60)) 1 else 0),
            (if (a != null) "age ${plain(a)} (≥65)" else "age not given") to (if ((a ?: 0.0) >= 65) 1 else 0),
        )
        return Line("CURB-65", parts.joinToString(" + ") { "${it.second} ${it.first}" }, "${parts.sumOf { it.second }} out of 5", 0)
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
                if (l.source > 0 && l.note.isNotEmpty()) " (${l.note})" else ""
        }

    /** The same, for the AI: fixed numbers to use, not to redo. */
    fun forAi(lines: List<Line>): String = if (lines.isEmpty()) "" else
        "APP CALCULATION (already worked out exactly; use these results as they are, explain them, do not recalculate):\n" +
            lines.joinToString("\n") { l -> "- ${l.what}: ${l.working} = ${l.result}" + if (l.note.isNotEmpty()) " (${l.note})" else "" }
}
