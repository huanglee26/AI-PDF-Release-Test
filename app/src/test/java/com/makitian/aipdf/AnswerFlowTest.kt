package com.makitian.aipdf

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.6: careful answers, checking each sentence, swapping pages, calculators, PDF tables and wider passages. */
class AnswerFlowTest {
    private fun check(name: String, ok: Boolean, info: Any? = null) = assertTrue("$name: $info", ok)

    private class V : AnswerView {
        override var status = ""; override var text = ""; override var followUps = emptyList<String>(); override var figure = -1
        var used = emptyList<Src>()
        override fun showSources(used: List<Src>) { this.used = used }
    }

    // a page with a section label, sentences and table rows
    private val src = Src("Book", "p.", 3, "[Fever › Treatment]\nFever in children. Paracetamol 15 mg/kg every 6 hours. Sponging is not recommended.\n| Drug: A | Dose: 5 mg |\n| Drug: B | Dose: 7 mg |")

    // the pages the flow tests use
    private val a = Src("Peds", "p.", 1, "Pneumonia in children. Oral amoxicillin is the first-line treatment for a child who can take oral medicine. Review after 48 hours.", ref = "a")
    private val b = Src("Cardio", "p.", 9, "Heart failure in children with pneumonia. Loop diuretics relieve congestion.", ref = "b")
    private val b0 = Src("Cardio", "p.", 9, "Heart failure. Loop diuretics relieve congestion.", ref = "b")
    private val c = Src("Pharm", "p.", 2, "Amoxicillin for pneumonia in children: 40 to 45 mg/kg twice daily for 5 days.", ref = "c")
    private val d = Src("ID", "p.", 7, "Severe pneumonia needs admission, oxygen and intravenous ampicillin with gentamicin.", ref = "d")

    @Test fun calculators() {
        fun calc(q: String, src: List<String> = emptyList()) = Calc.block(Calc.work(q, src))
        check("bmi", calc("BMI of a 70 kg man 175 cm tall").contains("22.9 kg/m²"), calc("BMI of a 70 kg man 175 cm tall"))
        check("bsa", calc("BSA for 170 cm 70 kg").contains("1.82 m²"), calc("BSA for 170 cm 70 kg"))
        check("parkland", calc("fluids for a 70 kg adult with 30% burns").let { it.contains("8,400 mL") && it.contains("4,200 mL") && it.contains("525 mL/hr") }, calc("fluids for a 70 kg adult with 30% burns"))
        check("deficit", calc("fluid deficit for a 12 kg child with 5% dehydration").contains("600 mL"), calc("fluid deficit for a 12 kg child with 5% dehydration"))
        check("gcs", calc("GCS E3 V4 M5").contains("12 out of 15"), calc("GCS E3 V4 M5"))
        check("curb", calc("CURB-65 for a 72 year old confused, urea 9, RR 32, BP 100/70").contains("4 out of 5"), calc("CURB-65 for a 72 year old confused, urea 9, RR 32, BP 100/70"))
        check("curb no confusion", calc("CURB-65 70 years old not confused urea 5 RR 20 BP 120/80").contains("1 out of 5"), calc("CURB-65 70 years old not confused urea 5 RR 20 BP 120/80"))
        check("anion gap", calc("anion gap Na 140 Cl 100 HCO3 24").contains("16 mmol/L"), calc("anion gap Na 140 Cl 100 HCO3 24"))
        check("corrected ca", calc("corrected calcium for calcium 8 and albumin 2").contains("9.6 mg/dL"), calc("corrected calcium for calcium 8 and albumin 2"))
        check("corrected na", calc("corrected sodium Na 130 glucose 600").contains("138 mmol/L"), calc("corrected sodium Na 130 glucose 600"))
        check("crcl", calc("creatinine clearance 60 year old female 60 kg creatinine 1.2").contains("47.2 mL/min"), calc("creatinine clearance 60 year old female 60 kg creatinine 1.2"))
        check("pounds", calc("paracetamol dose for a 44 lb child", listOf("Paracetamol: 15 mg/kg every 6 hours")).let { it.contains("20 kg") && it.contains("300 mg") }, calc("paracetamol dose for a 44 lb child", listOf("Paracetamol: 15 mg/kg every 6 hours")))
        val row = "| Drug: Amoxicillin | Dose: 40 mg/kg/dose | How often: twice daily | Maximum: 2 g per dose |"
        check("cap", calc("amoxicillin dose for a 60 kg adolescent", listOf(row)).let { it.contains("**2,000 mg per dose**") && it.contains("2,400 mg is above") }, calc("amoxicillin dose for a 60 kg adolescent", listOf(row)))
        check("no cap below", calc("amoxicillin dose for an 18 kg child", listOf(row)).contains("**720 mg per dose**"), calc("amoxicillin dose for an 18 kg child", listOf(row)))
        check("volume", calc("paracetamol syrup 250 mg/5 mL dose in mL for a 20 kg child", listOf("Paracetamol: 15 mg/kg every 6 hours")).contains("6 mL"),
            calc("paracetamol syrup 250 mg/5 mL dose in mL for a 20 kg child", listOf("Paracetamol: 15 mg/kg every 6 hours")))
        check("maintenance still", calc("maintenance fluid for a 36kg child").contains("1,820 mL/day"))
        check("nothing for plain question", Calc.work("what is dengue", listOf("x")).isEmpty())
    }

    @Test fun askBack() {
        check("askBack weight", AnswerKit.askBack("What is the ceftriaxone dose for a child?", listOf("Ceftriaxone 50 mg/kg/dose once daily"))?.contains("weight") == true)
        check("askBack none with weight", AnswerKit.askBack("ceftriaxone dose for a 20 kg child", listOf("Ceftriaxone 50 mg/kg/dose")) == null)
        check("askBack age", AnswerKit.askBack("paracetamol dose", listOf("Paracetamol for children 15 mg/kg. Adult dose 1 g"))!!.let { it.contains("child or an adult") && it.contains("weight") })
        check("askBack not when the books don't have the drug", AnswerKit.askBack("What is the dose of vancomycin for MRSA?", listOf("Clindamycin for children 10 mg/kg. Adults 300 mg")) == null)
        check("askBack not a dose question", AnswerKit.askBack("what is dengue", listOf("15 mg/kg")) == null)
        check("askBack adult no weight", AnswerKit.askBack("adult dose of paracetamol", listOf("children 15 mg/kg; adults 1 g")) == null)
    }

    @Test fun shapes() {
        check("shape dose", AnswerKit.shape("dose of amoxicillin", "detailed").contains("how often"))
        check("shape quick none", AnswerKit.shape("dose of amoxicillin", "quick").isEmpty())
    }

    @Test fun carefulLinesAndPicks() {
        val ls = AnswerKit.lines(src.text)
        check("lines", ls.size == 5 && ls[1].startsWith("Paracetamol") && ls[3].startsWith("| Drug: A"), ls)
        val pk = AnswerKit.parsePick("[1] 2, 4\n[2] none\n**[3]** 1", 1, 3)
        check("parsePick", pk[1] == listOf(2, 4) && pk[2] == emptyList<Int>() && pk[3] == listOf(1), pk)
        val fs = AnswerKit.facts(src, listOf(2, 4))
        check("facts", fs.text == "[Fever › Treatment]\nParacetamol 15 mg/kg every 6 hours.\n| Drug: A | Dose: 5 mg |", fs.text)
    }

    @Test fun sentencesAndBacking() {
        val ans = "Paracetamol is given at 15 mg/kg every 6 hours for fever in children [1]. Cold sponging is helpful for comfort in febrile children. [1]\n### Working\n20 kg × 15 = 300 mg"
        val ss = AnswerKit.sentences(ans)
        check("sentences", ss.size == 2 && ss[1].cites == listOf(1) && ss[1].text.startsWith("Cold sponging"), ss.map { it.text + it.cites })
        check("backed", AnswerKit.backed(ss[0].text, src.text) >= 0.5 && AnswerKit.backed("Ibuprofen relieves arthritis pain quickly", src.text) < 0.5)
    }

    @Test fun carefulFlowSwapsAndChecks() = runBlocking {
        val prompts = ArrayList<String>()
        val flow = AnswerFlow({ p, _, _, _, on ->
            prompts += p
            on(when {
                p.startsWith("You are choosing") && p.contains("[2] (Cardio") -> "[1] 2\n[2] none"
                p.startsWith("You are choosing") -> "[1] 1"
                p.contains("Suggest 3 short follow-up") -> "What about severe pneumonia?\nHow long is treatment?"
                else -> "Oral amoxicillin is the first-line treatment for pneumonia in children who can take oral medicine [1]. The dose is 40 to 45 mg/kg twice daily for 5 days [2]. Children with pneumonia should also receive zinc tablets and vitamin supplements daily [1]."
            }); false
        }, null, { q -> listOf(d) })
        val v = V()
        val used = flow.write(Ask("first-line treatment for pneumonia in a child", "first-line treatment for pneumonia in a child", null, null, "careful", "strict", false, 900, 900, 5400),
            listOf(a, b), listOf(c), v)
        check("careful: cardio swapped out for the next page", used.map { it.ref } == listOf("a", "c"), used.map { it.ref })
        check("careful: write prompt has only picked lines", prompts.any { it.contains("Each source below gives only its lines") && it.contains("Oral amoxicillin") && !it.contains("Review after 48 hours") })
        check("careful: unbacked sentence marked", v.text.contains("vitamin supplements daily [1] ⚠️.") && v.text.contains("don't clearly say this"), v.text)
        check("careful: backed sentences unmarked", v.text.contains("can take oral medicine [1].") && v.text.contains("for 5 days [2]."), v.text)
        check("follow-ups", v.followUps.size == 2, v.followUps)
    }

    @Test fun detailedFlowScreens() = runBlocking {
        val v2 = V(); val prompts = ArrayList<String>()
        val used2 = AnswerFlow({ p, _, _, _, on -> prompts += p; on(if (p.contains("follow-up")) "" else "Oral amoxicillin is first-line [1]."); false })
            .write(Ask("amoxicillin pneumonia child", "amoxicillin pneumonia child", null, null, "detailed", "strict", false, 900, 900, 5400), listOf(a, b0), listOf(c), v2)
        check("screen swaps a page with none of the question's words", used2.map { it.ref } == listOf("a", "c"), used2.map { it.ref })
        check("detailed: no line picking", prompts.none { it.startsWith("You are choosing") })
    }

    @Test fun pdfTablesRowByRow() {
        val gs = ArrayList<PdfTables.Glyph>()
        fun put(t: String, x: Float, y: Float) { t.forEachIndexed { i, ch -> if (ch != ' ') gs += PdfTables.Glyph(ch, x + i * 5f, y, x + i * 5f + 4.5f, y + 9f) } }
        put("Skin infections are common in children and are treated with oral antibiotics for a week.", 60f, 40f)
        val cols = listOf(60f, 150f, 290f, 430f)
        listOf(listOf("Drug", "Children", "Adults", "Duration"), listOf("Cefalexin", "25 mg/kg every 6 hours", "500 mg every 6 hours", "5 days"),
            listOf("Clindamycin", "10 mg/kg every 8 hours", "300 mg every 8 hours", "7 days")).forEachIndexed { r, cells -> cells.forEachIndexed { i, t -> put(t, cols[i], 80f + r * 14f) } }
        put("Doxycycline is not given to children under 8 years.", 60f, 140f)
        val flat = "Skin infections are common in children and are treated with oral antibiotics for a week.\nDrug Children Adults Duration\nCefalexin 25 mg/kg every 6 hours 500 mg every 6 hours 5 days\nClindamycin 10 mg/kg every 8 hours 300 mg every 8 hours 7 days\nDoxycycline is not given to children under 8 years."
        val rebuilt = PdfTables.rebuild(flat, gs)
                check("pdf table rows", rebuilt != null && rebuilt.contains("| Drug: Clindamycin | Children: 10 mg/kg every 8 hours | Adults: 300 mg every 8 hours | Duration: 7 days |") &&
            rebuilt.startsWith("Skin infections") && rebuilt.trimEnd().endsWith("under 8 years."), rebuilt)
        // two columns of prose are not a table
        val gs2 = ArrayList<PdfTables.Glyph>()
        repeat(8) { r -> put("This is a long line of ordinary prose text $r", 60f, 40f + r * 14f); put("and the second column has more prose $r", 330f, 40f + r * 14f) }
        check("prose columns are not a table", PdfTables.rebuild("x", gs2) == null)
    }

    @Test fun widenAcrossPages() {
        check("widen table runs on", SearchKit.widen("Dose table\n| A: 1 |\n| A: 2 |", null, "[Doses]\n| A: 3 |\n| A: 4 |\nNext text.").endsWith("| A: 3 |\n| A: 4 |"))
        check("widen cut sentence", SearchKit.widen("Give 20 mL/kg of isotonic", null, "fluid over 15 minutes. Then reassess.") == "Give 20 mL/kg of isotonic fluid over 15 minutes.")
        check("widen start mid-sentence", SearchKit.widen("[Shock] over 15 minutes. Then reassess.", "Earlier text. Give 20 mL/kg of isotonic fluid", null) == "[Shock] Give 20 mL/kg of isotonic fluid over 15 minutes. Then reassess.",
            SearchKit.widen("[Shock] over 15 minutes. Then reassess.", "Earlier text. Give 20 mL/kg of isotonic fluid", null))
        check("widen complete text unchanged", SearchKit.widen("All done.", "x y", "next.") == "All done.")
    }

    @Test fun checkingIsFair() = runBlocking {
        // a short form spelled out, and the question's own words, count as backed
        val mi = "ST elevation needs reperfusion: primary PCI within 120 minutes, or fibrinolysis when PCI is not available."
        check("short form spelled out", AnswerKit.backed("Fibrinolysis is an alternative when primary percutaneous coronary intervention is not available", mi, "How is STEMI treated?") >= AnswerKit.SUPPORTED)
        check("restating the question isn't flagged", AnswerKit.backed("A non-rebreather mask provides 15 L/min of oxygen", "A non-rebreather mask with a reservoir gives 15 L/min.",
            "How much oxygen does a non-rebreather mask give?") >= AnswerKit.SUPPORTED)
        // sentences about the books themselves aren't checked
        check("not-covered sentence skipped", AnswerKit.sentences("The sources do not provide details on the specific procedures for primary PCI [1].").isEmpty())
        check("topic", AnswerKit.topic("What is the dose of amoxicillin for a child with pneumonia?") == listOf("amoxi", "pneum"), AnswerKit.topic("What is the dose of amoxicillin for a child with pneumonia?"))
        // a page about another drug is left out when another page has the whole topic
        val skin = Src("Skin", "p.", 1, "| Drug: Cefalexin | Children: 25 mg/kg every 6 hours |", ref = "skin")
        val v = V()
        val used = AnswerFlow({ p, _, _, _, on -> on(if (p.contains("follow-up")) "" else "Amoxicillin 40 to 45 mg/kg twice daily [1]."); false })
            .write(Ask("dose of amoxicillin for a child with pneumonia", "dose of amoxicillin for a child with pneumonia", null, null, "detailed", "strict", false, 900, 900, 5400),
                listOf(c, skin), emptyList(), v)
        check("off-topic page left out", used.map { it.ref } == listOf("c"), used.map { it.ref })
        // but kept when no page has the whole topic (other words for it)
        val heart = Src("Adult", "p.", 2, "Myocardial infarction. Give aspirin 300 mg.", ref = "mi")
        val hf = Src("Adult", "p.", 3, "Heart failure. Loop diuretics.", ref = "hf")
        val used2 = AnswerFlow({ p, _, _, _, on -> on(if (p.contains("follow-up")) "" else "Give aspirin [1]."); false })
            .write(Ask("heart attack treatment", "heart attack treatment", null, null, "detailed", "strict", false, 900, 900, 5400), listOf(heart, hf), emptyList(), V())
        check("other words for the topic: kept", used2.size == 2, used2.map { it.ref })
    }

    @Test fun missedLineIsAddedBack() = runBlocking {
        // the AI picks the wrong line; the line with the question's words is added back, so the answer can use it
        val cannula = Src("Nursing", "p.", 2, "Inserting a peripheral IV cannula. Explain the procedure, clean your hands and wear gloves. " +
            "Apply a tourniquet and clean the skin with chlorhexidine. Insert the cannula at 15 to 30 degrees, watch for flashback.", ref = "n")
        val prompts = ArrayList<String>()
        val v = V()
        AnswerFlow({ p, _, _, _, on -> prompts += p; on(if (p.startsWith("You are choosing")) "[1] 3" else if (p.contains("follow-up")) "" else
            "Insert the cannula at 15 to 30 degrees [1].\nNot found in your library."); false })
            .write(Ask("At what angle is a peripheral IV cannula inserted?", "At what angle is a peripheral IV cannula inserted?", null, null, "careful", "strict", false, 900, 900, 5400),
                listOf(cannula), emptyList(), v)
        check("missed line added", prompts.any { it.contains("Each source below gives only") && it.contains("15 to 30 degrees") }, prompts.lastOrNull())
        check("stray not-found line removed", !v.text.contains("Not found") && v.text.contains("15 to 30 degrees [1]"), v.text)
    }
}
