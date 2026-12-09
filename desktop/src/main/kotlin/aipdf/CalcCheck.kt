package aipdf

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The calculation check: a made-up reviewer (Word file with real tables, laid out like a typical dengue/fluids reviewer)
 * and 20 calculation questions whose right answers are known. Each question is asked [runs] times with the real AI;
 * the report says how many answers had the right numbers. Run by the self-test when CALC_RUNS is set.
 */
object CalcCheck {
    /** A question and the numbers a right answer contains: every group must be there (any spelling within a group). */
    class Probe(val question: String, val need: List<List<String>>, val weight: String)

    private fun p(q: String, w: String, vararg need: List<String>) = Probe(q, need.toList(), w)
    private fun n(vararg s: String) = s.toList()

    val PROBES = listOf(
        p("maintenance fluid for a 36kg child", "36", n("1820", "1,820", "76")),
        p("maintenance IV fluid rate per hour for a 25 kg child", "25", n("65")),
        p("daily maintenance fluid requirement of a 12 kg child", "12", n("1100", "1,100")),
        p("how much maintenance fluid does an 8 kg infant need in a day", "8", n("800")),
        p("maintenance fluids for 15kg", "15", n("1250", "1,250", "50 mL/h", "50 mL/hr", "50 ml/hr", "50 mL per hour")),
        p("hourly maintenance rate for an 18 kg child", "18", n("56")),
        p("maintenance fluid for a 6 kg baby", "6", n("600", "24")),
        p("maintenance fluid for a 45 kg adolescent", "45", n("2000", "2,000", "85")),
        p("compute the maintenance IVF of a 30 kg patient", "30", n("1700", "1,700", "70")),
        p("total daily fluid for a 25 kg child with dengue: maintenance plus 5%", "25", n("1680", "1,680")),
        p("paracetamol dose for a 20 kg child", "20", n("300")),
        p("maximum daily paracetamol for a 20 kg child", "20", n("1200", "1,200")),
        p("amoxicillin dose for an 18 kg child", "18", n("720")),
        p("fluid bolus for a 15 kg child in shock", "15", n("300")),
        p("starting IV fluid rate for a 20 kg child with dengue warning signs", "20", n("100"), n("140")),
        p("ORS for moderate dehydration in a 10 kg child", "10", n("750")),
        p("salbutamol nebulisation dose for a 12 kg child", "12", n("1.8")),
        p("ceftriaxone dose for a 22 kg child", "22", n("1100", "1,100")),
        p("packed red cell transfusion volume for a 16 kg child", "16", n("160")),
        p("hourly maintenance fluid for a 36 kg child", "36", n("76")),
        // asked on a phone (v1.6): the AI's own working came out garbled, and a creatinine without its unit
        p("maintenance fluid for a 37kg", "37", n("1840", "1,840"), n("77")),
        p("if the creatinine is 105, what is the gfr of a 65 year old male", "105", n("68")),
        p("compute for BMI 70kg and 149cm", "70", n("31.5")),
    )

    /** No garbled working left in the answer: no Working section with ⚠️ numbers, no run-on digits. */
    fun clean(answer: String) = !Regex("(\\d)\\1{5,}").containsMatchIn(answer) &&
        answer.lines().none { l -> Regex("⚠").findAll(l).count() >= 3 } && !Regex("\\b19\\.0 kg/m").containsMatchIn(answer)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun para(t: String, style: String? = null) =
        "<w:p>" + (style?.let { "<w:pPr><w:pStyle w:val=\"$it\"/></w:pPr>" } ?: "") + "<w:r><w:t xml:space=\"preserve\">${esc(t)}</w:t></w:r></w:p>"
    private fun table(rows: List<List<String>>) = "<w:tbl><w:tblGrid>" + rows[0].joinToString("") { "<w:gridCol w:w=\"3000\"/>" } + "</w:tblGrid>" +
        rows.joinToString("") { r -> "<w:tr>" + r.joinToString("") { c -> "<w:tc>${para(c)}</w:tc>" } + "</w:tr>" } + "</w:tbl>"

    /** The made-up reviewer: tables of fluids and doses among other text, like a real one. */
    fun writeBook(f: File) {
        val body = listOf(
            para("Dengue: High-Yield Reviewer", "Title"),
            para("Phases of illness", "Heading1"),
            para("Febrile phase lasts 2 to 7 days. The critical phase is around defervescence, days 3 to 7, with plasma leakage; a platelet count below 100,000/mm3 and a rising hematocrit of 20% or more are warning findings. Recovery follows within 48 to 72 hours."),
            para("Fluid management", "Heading1"),
            para("Encourage oral fluids. If not tolerated, start intravenous fluids at a maintenance rate. For obese patients use the ideal body weight."),
            para("The Holliday-Segar 4-2-1 Rule (Maintenance Hourly Fluid/Water Requirements)", "Heading2"),
            table(listOf(
                listOf("Weight (kg)", "Hourly", "Daily"),
                listOf("<10 kg", "4 mL/kg/hr", "100 mL/kg/day"),
                listOf("10-20 kg", "40 mL + 2 mL/kg for every kg >10 kg", "1000 mL + 50 mL/kg/day for every kg >10"),
                listOf(">20 kg", "60 mL + 1 mL/kg for every kg >20 kg", "1500 mL + 20 mL/kg/day for every kg >20"),
            )),
            para("Example: 25 kg patient. First 10 kg: 10 x 100 mL = 1,000 mL; next 10 kg: 10 x 50 mL = 500 mL; remaining 5 kg: 5 x 20 mL = 100 mL. Total daily requirement 1,600 mL; for dengue give maintenance + 5% = 1,680 mL/day."),
            para("Dengue with warning signs: start isotonic crystalloid at 5-7 mL/kg/hr for 1-2 hours, then reduce to 3-5 mL/kg/hr for 2-4 hours, then 2-3 mL/kg/hr."),
            para("Compensated shock: give a bolus of 20 mL/kg isotonic crystalloid over 15 minutes. If bleeding, transfuse packed red cells 10 mL/kg or fresh whole blood 20 mL/kg."),
            para("Dehydration", "Heading1"),
            table(listOf(
                listOf("Degree", "Oral rehydration solution"),
                listOf("Mild", "50 mL/kg over 4 hours"),
                listOf("Moderate", "75 mL/kg over 4 hours"),
                listOf("Severe", "IV 100 mL/kg (Plan C)"),
            )),
            para("Common drug doses", "Heading1"),
            table(listOf(
                listOf("Drug", "Dose", "How often", "Maximum"),
                listOf("Paracetamol", "15 mg/kg/dose", "every 6 hours", "60 mg/kg/day"),
                listOf("Amoxicillin", "40 mg/kg/dose", "twice daily", "2 g per dose"),
                listOf("Ceftriaxone", "50 mg/kg/dose", "once daily", "2 g/day"),
                listOf("Salbutamol (nebulised)", "0.15 mg/kg/dose", "every 20 minutes for 3 doses", "5 mg per dose"),
            )),
            para("Avoid NSAIDs and aspirin in dengue. Platelet transfusion is not routinely given unless there is significant bleeding."),
        ).joinToString("")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("[Content_Types].xml")); z.write("<?xml version=\"1.0\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>".toByteArray())
            z.putNextEntry(ZipEntry("word/document.xml"))
            z.write(("<?xml version=\"1.0\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body</w:body></w:document>").toByteArray())
        }
    }

    /** Right if every needed number is there and the answer is about the weight asked. */
    fun right(p: Probe, answer: String): Boolean {
        val t = answer.replace(' ', ' ')
        val uses = Regex("(?<![\\d.])${Regex.escape(p.weight)}(?![\\d])").containsMatchIn(t)
        return uses && p.need.all { g -> g.any { v -> Regex("(?<![\\d.,])${Regex.escape(v)}(?![\\d])").containsMatchIn(t) } }
    }
}
