package aipdf

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.File

/**
 * The answer check: questions on a made-up library (the search check's books, the calculation check's reviewer and a PDF with
 * a table) whose right answers are known. Each answer is scored for: the right facts, lines the books back up (no ⚠️),
 * "not found" when the books don't cover it, and asking for the weight when a dose needs it.
 * Run by the self-test when ANSWER_RUNS is set (ANSWER_STYLES picks the answer styles to compare).
 */
object AnswerCheck {
    enum class Kind { FACT, NOT_FOUND, ASK_WEIGHT, ALGORITHM }

    /** A question and the facts a right answer has: every group must be there (any spelling within a group, any case). */
    class Probe(val question: String, val need: List<List<String>>, val kind: Kind = Kind.FACT)

    private fun f(q: String, vararg need: List<String>) = Probe(q, need.toList())
    private fun n(vararg s: String) = s.toList()

    val PROBES = listOf(
        f("What is the first-line treatment for pneumonia in a child who can take oral medicine?", n("amoxicillin")),
        f("How long is drug-susceptible TB treated and with which drugs?", n("6 months", "six months"), n("isoniazid"), n("rifampicin"), n("pyrazinamide"), n("ethambutol")),
        f("Why is pyridoxine given with TB treatment?", n("nerve", "neuropathy")),
        f("What are the warning signs of severe dengue?", n("abdominal pain"), n("vomiting"), n("bleeding"), n("lethargy", "restless"), n("hematocrit", "haematocrit")),
        f("What fluid rate is started for dengue with warning signs?", n("5 to 7", "5-7", "5–7"), n("mL/kg")),
        f("When should a febrile seizure be treated with midazolam or diazepam?", n("5 minutes", "five minutes")),
        f("What is a simple febrile seizure?", n("15 minutes"), n("24 hours")),
        f("What is the adult dose of paracetamol?", n("500 mg"), n("4 g")),
        f("Why should aspirin not be given to children?", n("Reye")),
        f("What is the first drug for type 2 diabetes?", n("metformin")),
        f("When should metformin be stopped?", n("kidney", "renal"), n("contrast")),
        f("How is type 2 diabetes diagnosed?", n("7.0"), n("6.5"), n("11.1")),
        f("What should be done within the first hour of sepsis?", n("culture"), n("lactate"), n("antibiotic"), n("30 mL/kg")),
        f("What oxygen saturation should be targeted in COPD?", n("88"), n("92")),
        f("How much oxygen does a non-rebreather mask give?", n("15 L")),
        f("What should be done if a patient develops fever during a blood transfusion?", n("stop"), n("saline"), n("doctor")),
        f("What is the normal adult respiratory rate?", n("12"), n("20")),
        f("At what angle is a peripheral IV cannula inserted?", n("15"), n("30")),
        f("Which heart failure treatments improve survival?", n("ACE"), n("beta"), n("mineralocorticoid"), n("SGLT2")),
        f("How is ST elevation myocardial infarction treated?", n("PCI", "percutaneous coronary"), n("120"), n("fibrinolysis")),
        f("What is MDR-TB?", n("isoniazid"), n("rifampicin")),
        f("How is severe malaria treated?", n("artesunate")),
        f("What are the signs of wound infection?", n("redness"), n("warmth"), n("pus")),
        f("What is the maximum dose of amoxicillin per dose in children?", n("2 g")),
        f("How much ORS is given for moderate dehydration?", n("75 mL/kg", "75 ml/kg")),
        // the PDF with a table: each answer must take the numbers from the right row and column
        f("What is the adult dose of cefalexin for cellulitis?", n("500 mg"), n("6 hours", "6-hourly", "6 hourly", "four times")),
        f("What is the clindamycin dose for a child with a skin infection?", n("10 mg/kg"), n("8 hours", "8-hourly", "8 hourly", "three times")),
        f("How long is doxycycline given for a skin infection?", n("7 days", "seven days")),
        f("What is the adult dose of cotrimoxazole for a skin infection?", n("160 mg"), n("12 hours", "12-hourly", "12 hourly", "twice")),
        Probe("What is the treatment of leprosy?", emptyList(), Kind.NOT_FOUND),
        Probe("What is the dose of vancomycin for MRSA?", emptyList(), Kind.NOT_FOUND),
        Probe("How is appendicitis diagnosed?", emptyList(), Kind.NOT_FOUND),
        Probe("What is the dose of amoxicillin for a child with pneumonia?", listOf(n("40"), n("45")), Kind.ASK_WEIGHT),
        Probe("What is the ceftriaxone dose for a child?", listOf(n("50 mg/kg")), Kind.ASK_WEIGHT),
        // a flowchart in a book: the answer must be steps the app can follow with Yes / No
        Probe("What is the algorithm for fever in a young infant?", listOf(n("admit"), n("culture")), Kind.ALGORITHM),
    )

    private val NOT_FOUND = Regex("(?i)not found in your library|(?:books?|sources?|library) (?:do(?:es)?n['’]t|do(?:es)? not) (?:cover|mention|include|contain|say|specify|provide|give|state|address)|not covered|no information|(?:is|are) not (?:provided|given|mentioned|covered|stated) in (?:the |your )?(?:sources?|books?|library)|no source (?:provides|gives|mentions|says))")

    /** The answer's facts are right (for "not found" questions: it says so instead of answering). */
    fun right(p: Probe, answer: String): Boolean {
        val t = answer.replace(' ', ' ')
        if (p.kind == Kind.NOT_FOUND) return NOT_FOUND.containsMatchIn(t)
        return p.need.all { g -> g.any { v ->
            if (v.first().isDigit()) Regex("(?<![\\d.])${Regex.escape(v)}(?![\\d])", RegexOption.IGNORE_CASE).containsMatchIn(t) else t.contains(v, true)
        } }
    }

    /** How many lines carry a ⚠️ (a number or sentence the cited page doesn't back up). */
    fun flagged(answer: String) = answer.lines().count { l -> l.contains("⚠") && !l.trimStart().startsWith("_") }

    /** An algorithm answer the app can show step by step (3 or more steps with Yes / No). */
    fun followable(answer: String) = FlowKit.isAlgorithm(FlowKit.parse(answer))

    /** It asked for the weight (or said the dose depends on it). */
    fun askedWeight(answer: String) = Regex("(?i)\\bweight\\b").containsMatchIn(answer)

    /** A one-page PDF with a flowchart written as boxes, as many guidelines have. */
    fun writeAlgorithmPdf(f: File) {
        val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
        val bold = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
        PDDocument().use { d ->
            val page = PDPage(); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                var y = 740f
                fun text(t: String, b: Boolean = false) { cs.beginText(); cs.setFont(if (b) bold else font, if (b) 13f else 10f); cs.newLineAtOffset(60f, y); cs.showText(t); cs.endText(); y -= 16f }
                text("Algorithm: fever without a source in a young infant", true); y -= 8f
                listOf("Box A: Is the infant younger than 3 months of age?",
                    "   Yes: admit, take blood and urine cultures and give intravenous antibiotics.",
                    "   No: go to Box B.",
                    "Box B: Are there danger signs (lethargy, poor feeding, poor perfusion, bulging fontanelle)?",
                    "   Yes: admit, take cultures and give intravenous antibiotics.",
                    "   No: go to Box C.",
                    "Box C: Is the temperature 39 C or higher with a white cell count above 15,000?",
                    "   Yes: take a blood culture and give ceftriaxone, then review in 24 hours.",
                    "   No: treat at home with paracetamol and review in 48 hours.").forEach { text(it) }
            }
            d.save(f)
        }
    }

    /** A one-page PDF with a drug table, laid out in columns as most PDFs are (the text alone runs the cells together). */
    fun writeTablePdf(f: File) {
        val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
        val bold = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
        PDDocument().use { d ->
            val page = PDPage(); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                var y = 740f
                fun text(t: String, x: Float, size: Float = 10f, b: Boolean = false) { cs.beginText(); cs.setFont(if (b) bold else font, size); cs.newLineAtOffset(x, y); cs.showText(t); cs.endText() }
                text("Skin and soft tissue infections", 60f, 14f, true); y -= 24f
                listOf("Impetigo and cellulitis are usually caused by Staphylococcus aureus or Streptococcus pyogenes.",
                    "Mild infections are treated with oral antibiotics. Review after 48 hours; admit if the redness spreads",
                    "quickly, the patient is unwell, or there is fever with low blood pressure.").forEach { text(it, 60f); y -= 14f }
                y -= 10f
                text("Table 3. Oral antibiotics for skin and soft tissue infection", 60f, 10f, true); y -= 18f
                val cols = listOf(60f, 150f, 290f, 430f)
                listOf(listOf("Drug", "Children", "Adults", "Duration")).forEach { r -> r.forEachIndexed { i, c -> text(c, cols[i], 9f, true) }; y -= 14f }
                listOf(
                    listOf("Cefalexin", "25 mg/kg every 6 hours", "500 mg every 6 hours", "5 days"),
                    listOf("Clindamycin", "10 mg/kg every 8 hours", "300 mg every 8 hours", "7 days"),
                    listOf("Doxycycline", "2 mg/kg every 12 hours", "100 mg every 12 hours", "7 days"),
                    listOf("Cotrimoxazole", "4 mg/kg every 12 hours", "160 mg every 12 hours", "7 days"),
                ).forEach { r -> r.forEachIndexed { i, c -> text(c, cols[i], 9f) }; y -= 14f }
                y -= 10f
                listOf("Doxycycline is not given to children under 8 years. Use clindamycin or cotrimoxazole when MRSA is suspected.").forEach { text(it, 60f); y -= 14f }
            }
            d.save(f)
        }
    }
}
