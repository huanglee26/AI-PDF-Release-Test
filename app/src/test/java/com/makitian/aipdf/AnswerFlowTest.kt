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

    @Test fun kidneyFunctionAndFollowUps() = runBlocking {
        val q1 = "if the creatinine is 105, what is the gfr of a 65 year old male"
        val one = Calc.block(Calc.work(q1, emptyList()))
        check("eGFR CKD-EPI 2021", one.contains("**68 mL/min/1.73 m²**") && one.contains("1.19 mg/dL") && one.contains("105 taken as µmol/L"), one)
        val q2 = AnswerKit.followUp("the weight is 70kg", q1)
        check("follow-up joined", q2 == "the weight is 70kg (follow-up to: $q1)", q2)
        val two = Calc.block(Calc.work(q2, emptyList()))
        check("follow-up keeps age, sex and creatinine; Cockcroft-Gault with the weight", two.contains("**68 mL/min/1.73 m²**") && two.contains("**61.4 mL/min**"), two)
        check("no sex given: both", Calc.block(Calc.work("egfr of a 50 year old with creatinine 1.0 mg/dL", emptyList())).let { it.contains("if male") && it.contains("if female") })
        check("children: no adult equation", Calc.work("gfr of a 10 year old creatinine 0.5", emptyList()).isEmpty())
        // "weight" alone is not something to multiply a per-kg amount for
        check("no guessed per-kg sum", Calc.work("the weight is 70kg", listOf("Normal BMI 18.5–25.0 mg/kg of weight")).isEmpty())
        // the patient is the one asked about
        check("child → patient", AnswerKit.samePatient("The sources do not cover the GFR for a 70 kg child.", q2) == "The sources do not cover the GFR for a 70 kg patient.")
        check("a child asked about stays", AnswerKit.samePatient("For a 20 kg child give 300 mg.", "paracetamol for a 20 kg child") == "For a 20 kg child give 300 mg.")
        check("male kept", AnswerKit.samePatient("For a 65-year-old male the eGFR is 68.", q1) == "For a 65-year-old male the eGFR is 68.")
        // the app did the sum: the AI's working goes, and the prompt doesn't ask for one
        val p = AnswerKit.prompt(q1, listOf(Src("B", "p.", 1, "eGFR")), null, null, "detailed", 900, calc = "APP CALCULATION: x")
        check("prompt: no working asked when the app calculated", !p.contains("### Working\" with one step") && p.contains("Do not write a Working section"))
        check("drop working", AnswerKit.dropWorking("Answer [1].\n\n### Working\n10.377 kg × 10000000 mL = 18444\n\n### Notes\nMore.") == "Answer [1].\n\n### Notes\nMore.")
        check("garbled working replaced", AnswerKit.dropGarbled("A.\n### Working\n1⚠️ + 2⚠️ + 3⚠️ = 6\n### B\nx").contains(AnswerKit.GARBLED_NOTE))
        check("run-on digits stop the AI", AnswerKit.looping("Maintenance 10.377 kg × 10000000 mL") && !AnswerKit.looping("Platelets 150,000 and 100000 cells"))
        // the whole flow: the AI writes its own garbled working anyway, and invents a child
        val v = V()
        AnswerFlow({ pr, _, _, _, on -> on(if (pr.contains("follow-up questions")) "" else
            "For a 70 kg child the kidney function is estimated from creatinine [1].\n\n### Working\n(40 - 65) × 70 / 1.19 × 7 = 10000\n"); false })
            .write(Ask(q2, q2, q1, "x", "detailed", "strict", false, 900, 900, 5400), listOf(Src("Harrison", "p.", 9, "eGFR is estimated from serum creatinine with CKD-EPI.")), emptyList(), v)
        check("flow: app box, no AI working, right patient", v.text.startsWith("**Calculated by the app**") && v.text.contains("68 mL/min/1.73 m²") &&
            !v.text.contains("### Working") && v.text.contains("70 kg patient"), v.text)
    }

    @Test fun resultsAgreeWithTheApp() = runBlocking {
        // the phone's BMI answer (v1.6): a wrong result in a sentence, a garbled working, and useful bullets after it
        val q = "compute for BMI 70kg and 149cm"
        val ai = "The Body Mass Index (BMI) for a patient weighing 70 kg and measuring 149 cm is 19.0 kg/m².\n\n### Working\nBMI = weight (in kg) / [height (in m)]²\n" +
            "BMI = 70 kg / (1.49 m)²\nBMI = 70 / 2.2201\n**BMI: 19.0 kg/m²** [1]\n\n- The formula for BMI is the weight in kilograms divided by the square of the height in meters [1].\n" +
            "- A BMI <18.5 kg/m² is considered underweight [2]."
        val v = V()
        AnswerFlow({ p, _, _, _, on -> on(if (p.contains("follow-up questions")) "" else ai); false })
            .write(Ask(q, q, null, null, "detailed", "strict", false, 900, 900, 5400),
                listOf(Src("Harrison", "p.", 1, "BMI is the weight in kilograms divided by the square of the height in meters."),
                    Src("Nutrition", "p.", 2, "A BMI <18.5 kg/m2 is underweight; 18.5-24.9 normal; 25-29.9 overweight; 30 or more obese.")), emptyList(), v)
        check("app's BMI and what it means", v.text.contains("**31.5 kg/m²**") && v.text.contains("obese class I") && v.text.contains("Asia-Pacific cut-offs: obese"), v.text)
        check("AI's sentence corrected to the app's number", v.text.contains("149 cm is 31.5 kg/m²") && !v.text.contains("19.0") && v.text.contains(AnswerKit.CORRECTED_NOTE), v.text)
        check("working gone, bullets kept", !v.text.contains("2.2201") && v.text.contains("square of the height") && v.text.contains("<18.5 kg/m² is considered underweight"), v.text)
        // a book's rule with the same unit isn't changed
        check("book rule kept", AnswerKit.toApp("For the first 10 kg, give 1000 mL/day [1].", listOf("1,840 mL/day"), "maintenance fluid for a 37kg").first == "For the first 10 kg, give 1000 mL/day [1].")
        check("patient result corrected", AnswerKit.toApp("A 37 kg child needs 1500 mL/day [1].", listOf("1,840 mL/day"), "maintenance fluid for a 37kg").first == "A 37 kg child needs 1,840 mL/day [1].")
        check("mL/min not taken for mL/min/1.73 m²", AnswerKit.toApp("For this patient the eGFR is 70 mL/min/1.73 m².", listOf("61.4 mL/min", "68 mL/min/1.73 m²"), "x").first ==
            "For this patient the eGFR is 68 mL/min/1.73 m².")
        // the calculator picker's calculators
        val bmiCalc = Calc.CALCULATORS.first { it.name == "BMI" }
        check("picker BMI", Calc.shown(bmiCalc.run(mapOf("w" to "70", "h" to "149"))).contains("**31.5 kg/m²**\n→ WHO: obese class I"), Calc.shown(bmiCalc.run(mapOf("w" to "70", "h" to "149"))))
        check("picker waits for all values", bmiCalc.run(mapOf("w" to "70")).isEmpty())
        val kid = Calc.CALCULATORS.first { it.name.startsWith("eGFR") }.run(mapOf("a" to "65", "sex" to "Male", "cr" to "105", "cu" to "µmol/L", "w" to "70"))
        check("picker eGFR", Calc.shown(kid).let { it.contains("68 mL/min/1.73 m²") && it.contains("KDIGO G2") && it.contains("61.4 mL/min") }, Calc.shown(kid))
        val dose = Calc.CALCULATORS.first { it.name == "Dose by weight" }.run(mapOf("d" to "40", "u" to "mg", "p" to "per dose", "w" to "60", "max" to "2000", "s" to "250", "ml" to "5"))
        check("picker dose with maximum and syrup", Calc.shown(dose).let { it.contains("**2,000 mg per dose**") && it.contains("**40 mL per dose**") }, Calc.shown(dose))
        check("picker GCS", Calc.shown(Calc.CALCULATORS.first { it.name == "Glasgow Coma Scale" }.run(mapOf("e" to "2", "v" to "2", "m" to "4"))).contains("8 out of 15**\n→ severe"))
        check("picker CURB-65", Calc.shown(Calc.CALCULATORS.first { it.name == "CURB-65" }.run(mapOf("c" to "Yes", "urea" to "9", "a" to "70"))).contains("3 out of 5**\n→ high risk"))
        check("picker corrected calcium mmol", Calc.shown(Calc.CALCULATORS.first { it.name == "Corrected calcium" }.run(mapOf("ca" to "2.0", "alb" to "30", "u" to "mmol/L and g/L"))).contains("2.2 mmol/L"))
        check("every calculator runs on empty values", Calc.CALCULATORS.all { c -> runCatching { c.run(emptyMap()) }.getOrNull()?.isEmpty() == true })
    }

    @Test fun algorithmsAreFollowable() {
        val a = "### Approach to fever in a young infant\n1. **Is the infant younger than 3 months?** [1]\n   - If yes → Admit, take blood and urine cultures and give antibiotics [1].\n" +
            "   - If no → Go to step 2.\n2. Are there danger signs (lethargy, poor feeding)? If yes → admit. If no → go to step 3.\n3. Look for a focus of infection and treat it.\n" +
            "   - Review after 48 hours.\n\n_Check the source._"
        val s = FlowKit.parse(a)
        check("three steps", s.map { it.label } == listOf("1", "2", "3"), s.map { it.label })
        check("block branches", s[0].text == "Is the infant younger than 3 months?" && s[0].yes?.text?.startsWith("Admit, take blood") == true && s[0].no?.label == "2", s[0].text)
        check("inline branches", s[1].text.startsWith("Are there danger signs") && s[1].yes?.text == "Admit" && s[1].no?.label == "3", s[1].text + " / " + s[1].yes?.text)
        check("details kept", s[2].text.contains("Review after 48 hours"), s[2].text)
        check("an algorithm", FlowKit.isAlgorithm(s))
        check("plain lists are not", !FlowKit.isAlgorithm(FlowKit.parse("1. Fever\n2. Rash\n3. Joint pain")))
        // the real AI's answer (v1.6.2 check): the book's boxes as bullets, "If yes," inline, "No: go to Box B." under them, then a summary
        val real = "The algorithm for fever in a young infant is as follows:\n- Box A: Is the infant younger than 3 months of age? If yes, admit, take blood and urine cultures, and give intravenous antibiotics [1].\n" +
            "- No: go to Box B.\n- Box B: Are there danger signs (lethargy, poor feeding, poor perfusion, bulging fontanelle)? If yes, admit, take cultures, and give intravenous antibiotics [1].\n" +
            "- No: go to Box C.\n- Box C: Is the temperature 39 C or higher with a white cell count above 15,000? If yes, take a blood culture and give ceftriaxone, then review in 24 hours [1].\n" +
            "- No: treat at home with paracetamol and review in 48 hours [1].\n\nThe algorithm is structured as a series of decision boxes:\n" +
            "- Box A asks if the infant is younger than 3 months of age; if yes, the infant should be admitted [1].\n- If the condition in Box C is not met, treat at home [1]."
        val r = FlowKit.parse(real)
        check("boxes", r.map { it.kind + " " + it.label } == listOf("Box A", "Box B", "Box C"), r.map { it.kind + " " + it.label })
        check("box branches", r[0].text == "Is the infant younger than 3 months of age?" && r[0].yes?.text?.startsWith("Admit, take blood") == true && r[0].no?.label == "B" &&
            r[2].no?.text == "Treat at home with paracetamol and review in 48 hours", r.map { "${it.text} Y=${it.yes?.text} N=${it.no?.label ?: it.no?.text}" })
        check("the summary isn't more steps", FlowKit.isAlgorithm(r) && r.size == 3)
    }

    @Test fun scannedPagesAreLeftAlone() {
        // a scanned page's text layer: letters spaced unevenly, a full stop sitting low, a fraction across two lines
        val gs = ArrayList<PdfTables.Glyph>()
        val rnd = java.util.Random(7)
        fun put(t: String, x0: Float, y: Float) { var x = x0; t.forEach { ch ->
            val w = 4.5f; val gap = if (ch == ' ') 6f else 0.5f + rnd.nextFloat() * 4.5f
            if (ch != ' ') gs += if (ch == '.') PdfTables.Glyph(ch, x, y + 7f, x + 1.5f, y + 9f) else PdfTables.Glyph(ch, x, y, x + w, y + 9f)
            x += (if (ch == ' ') 0f else w) + gap } }
        put("Target K for cardiac patients is usually 4.0; otherwise a target of 3.5 is used.", 60f, 40f)
        put("For other cases, the potassium deficit is estimated at 2.0 mmol/L fall in serum K.", 60f, 60f)
        put("Desired K - Actual K", 120f, 80f); put("x 100", 300f, 85f); put("0.27", 160f, 95f)
        put("This formula is used for non-redistributive hypokalemia in adults and older children.", 60f, 120f)
        val flat = "Target K for cardiac patients is usually 4.0; otherwise a target of 3.5 is used.\nFor other cases, the potassium deficit is estimated at 2.0 mmol/L fall in serum K.\n" +
            "Desired K - Actual K x 100\n0.27\nThis formula is used for non-redistributive hypokalemia in adults and older children."
        check("uneven text layer left as it is", PdfTables.rebuild(flat, gs) == null, PdfTables.rebuild(flat, gs))
        check("uneven words noticed", PdfTables.uneven("Target | K for c ardi ac p ati ents | i s u sually 4 0 ; otherwi s e | a targ et o f 3 5 i s us e d and then the s erum le vel is ch ecked"))
        check("normal words aren't", !PdfTables.uneven("Target K for cardiac patients is usually 4.0; otherwise a target of 3.5 is used. For other cases the deficit is estimated at 2.0 mmol/L."))
        // a clean table still works, and a full stop in a number stays in it
        val t = ArrayList<PdfTables.Glyph>()
        fun row(cells: List<String>, y: Float) { cells.forEachIndexed { i, c -> var x = listOf(60f, 150f, 290f)[i]; c.forEach { ch ->
            if (ch != ' ') t += if (ch == '.') PdfTables.Glyph(ch, x, y + 7f, x + 1.5f, y + 9f) else PdfTables.Glyph(ch, x, y, x + 4.5f, y + 9f); x += 5f } } }
        row(listOf("Drug", "Dose", "Maximum"), 40f); row(listOf("Salbutamol", "0.15 mg/kg", "5 mg"), 54f); row(listOf("Paracetamol", "15 mg/kg", "60 mg/kg/day"), 68f)
        val tf = "Drug Dose Maximum\nSalbutamol 0.15 mg/kg 5 mg\nParacetamol 15 mg/kg 60 mg/kg/day"
        val r = PdfTables.rebuild(tf, t)
        check("clean table", r == "\n| Drug: Salbutamol | Dose: 0.15 mg/kg | Maximum: 5 mg |\n| Drug: Paracetamol | Dose: 15 mg/kg | Maximum: 60 mg/kg/day |\n" || r?.trim() ==
            "| Drug: Salbutamol | Dose: 0.15 mg/kg | Maximum: 5 mg |\n| Drug: Paracetamol | Dose: 15 mg/kg | Maximum: 60 mg/kg/day |", r)
    }

    @Test fun badlyReadScansAreNoted() = runBlocking {
        val scan = "K• deficit= Desired K• -Actual K· XIOO K• deficit= | 2 | 0 mmo l/L fall in s erum | K• | Target K• for c ardi ac p ati ents i s u sually 4 0 ; " +
            "otherwi s e a targ et o f 3 5 i s us e d in the s erum of the p ati ent and th en we che ck it ag ain"
        check("damaged", AnswerKit.damaged(scan))
        check("a clean page isn't", !AnswerKit.damaged("Target K+ for cardiac patients is usually 4.0; otherwise a target of 3.5 is used. The deficit is estimated at 2.0 mmol/L fall in serum K+ per 100 mmol."))
        val v = V()
        AnswerFlow({ p, _, _, _, on -> on(if (p.contains("follow-up questions")) "" else "The target potassium for cardiac patients is 4.0 mmol/L [1]."); false })
            .write(Ask("target potassium for cardiac patients", "target potassium for cardiac patients", null, null, "quick", "strict", false, 900, 900, 5400),
                listOf(Src("IM Platinum", "p.", 160, scan)), emptyList(), v)
        check("note under the answer", v.text.contains("Source [1] is a scanned page whose text may be misread"), v.text)
    }

    @Test fun ownSumsGoWhenTheAppCalculated() {
        val a = "The hourly maintenance rate for an 18 kg child is 56 mL/hr. This uses the 4-2-1 rule [1].\n\n" +
            "The rate is found with the 4-2-1 rule [1]. For an 18 kg child, this results in 18 kg × 4 mL/kg + (18 kg - 10 kg) × 2 mL/kg = 72 mL + 16 mL = 88 mL/hr. " +
            "However, the provided calculation in the prompt states the rate is 56 mL/hr [1].\n- Give it as isotonic fluid [1]."
        val d = AnswerKit.dropSums(a)
        check("own sum and prompt remark gone", !d.contains("88 mL/hr") && !d.contains("prompt") && d.contains("is 56 mL/hr") && d.contains("found with the 4-2-1 rule") &&
            d.contains("isotonic fluid"), d)
    }

    @Test fun moreCalculators() {
        fun run(name: String, v: Map<String, String>) = Calc.shown(Calc.CALCULATORS.first { it.name == name }.run(v))
        check("osmolality", run("Serum osmolality", mapOf("na" to "140", "g" to "90", "u" to "14", "unit" to "mg/dL (BUN)")).contains("**290 mOsm/kg**"))
        check("free water", run("Free water deficit", mapOf("na" to "160", "w" to "70", "who" to "Adult man")).contains("**6 L**"), run("Free water deficit", mapOf("na" to "160", "w" to "70", "who" to "Adult man")))
        check("Adrogué–Madias", run("Sodium change per litre (Adrogué–Madias)", mapOf("na" to "120", "w" to "70", "who" to "Adult man", "fl" to "3% saline")).contains("**+9.1 mmol/L**"))
        check("MAP", run("Mean arterial pressure", mapOf("s" to "120", "d" to "80")).contains("**93 mmHg**"))
        check("QTc", run("QTc", mapOf("qt" to "400", "hr" to "90")).let { it.contains("**490 ms**") && it.contains("**458 ms**") }, run("QTc", mapOf("qt" to "400", "hr" to "90")))
        check("A–a gradient", run("A–a gradient", mapOf("f" to "21", "o" to "90", "c" to "40", "a" to "40")).let { it.contains("**9.7 mmHg**") && it.contains("normal") })
        check("CHA2DS2-VASc", run("CHA₂DS₂-VASc", mapOf("a" to "76", "sex" to "Female", "htn" to "Yes")).let { it.contains("= **4**") && it.contains("recommended") })
        check("Centor", run("Centor (McIsaac)", mapOf("ex" to "Yes", "nd" to "Yes", "fv" to "Yes", "nc" to "Yes", "a" to "10")).contains("= **5**"))
        check("APGAR", run("APGAR", mapOf("ap" to "2 pink", "pu" to "2 100 or more", "gr" to "2 cries/pulls away", "ac" to "2 active", "re" to "2 good cry")).contains("**10 out of 10**"))
        check("Child-Pugh", run("Child-Pugh", mapOf("b" to "2.5", "al" to "3.0", "i" to "1.5", "as" to "Mild", "en" to "None")).let { it.contains("**8 points**") && it.contains("class B") })
        check("MELD", run("MELD", mapOf("b" to "2", "i" to "1.5", "c" to "1.2", "d" to "No")).contains("= **15**"), run("MELD", mapOf("b" to "2", "i" to "1.5", "c" to "1.2", "d" to "No")))
        check("every calculator waits for its values", Calc.CALCULATORS.all { c -> runCatching { c.run(emptyMap()) }.getOrNull()?.isEmpty() == true })
    }

    @Test fun twentyMoreCalculators() {
        fun run(name: String, v: Map<String, String>) = Calc.shown(Calc.CALCULATORS.first { it.name == name }.run(v))
        fun yes(vararg k: String) = k.associateWith { "Yes" }
        fun all(name: String, yes: Set<String>) = Calc.CALCULATORS.first { it.name == name }.fields.associate { it.key to if (it.key in yes) "Yes" else "No" }
        val r = mapOf(
            "winter" to run("Winter's formula", mapOf("b" to "12", "c" to "35")),
            "delta" to run("Delta ratio", mapOf("na" to "140", "cl" to "100", "hco3" to "10")),
            "fena" to run("FENa", mapOf("un" to "40", "pn" to "140", "uc" to "20", "pc" to "2")),
            "feurea" to run("FEUrea", mapOf("uu" to "300", "pu" to "60", "uc" to "100", "pc" to "2")),
            "gap" to run("Osmolal gap", mapOf("m" to "320", "na" to "140", "g" to "90", "u" to "14", "unit" to "mg/dL (BUN)")),
            "ibw" to run("Ideal and adjusted body weight", mapOf("h" to "170", "sex" to "Male", "w" to "100")),
            "anc" to run("Absolute neutrophil count", mapOf("w" to "4", "s" to "20", "b" to "5")),
            "retic" to run("Reticulocyte index", mapOf("r" to "6", "h" to "30")),
            "ldl" to run("LDL cholesterol (Friedewald)", mapOf("tc" to "200", "hdl" to "50", "tg" to "150", "u" to "mg/dL")),
            "ldlbad" to run("LDL cholesterol (Friedewald)", mapOf("tc" to "200", "hdl" to "50", "tg" to "500", "u" to "mg/dL")),
            "pack" to run("Pack-years", mapOf("c" to "20", "y" to "30")),
            "steroid" to run("Steroid equivalents", mapOf("d" to "Prednisone", "mg" to "40")),
            "qsofa" to run("qSOFA", mapOf("rr" to "Yes", "m" to "No", "s" to "Yes")),
            "pe" to run("Wells (PE)", all("Wells (PE)", setOf("dvt", "hr"))),
            "dvt" to run("Wells (DVT)", all("Wells (DVT)", setOf("ca", "sw", "ot"))),
            "hasbled" to run("HAS-BLED", all("HAS-BLED", setOf("h", "e", "d"))),
            "alvarado" to run("Alvarado", all("Alvarado", setOf("mg", "rt", "wb", "tp"))),
            "bishop" to run("Bishop score", mapOf("d" to "3–4 cm", "e" to "60–70%", "s" to "−1 or 0", "c" to "Soft", "p" to "Mid")),
            "child" to run("Child by age", mapOf("a" to "4", "u" to "years")),
            "baby" to run("Child by age", mapOf("a" to "6", "u" to "months")),
            "lights" to run("Light's criteria", mapOf("pp" to "4", "sp" to "7", "pl" to "100", "sl" to "200")),
            "phq" to run("PHQ-9", (0..8).associate { "q$it" to if (it == 8) "1 Several days" else "2 More than half the days" }),
            "gad" to run("GAD-7", (0..6).associate { "q$it" to "1 Several days" }),
        )
        fun has(k: String, vararg s: String) = check(k, s.all { r.getValue(k).contains(it) }, r.getValue(k))
        has("winter", "**24–28 mmHg**", "respiratory acidosis")
        has("delta", "= **30 mmol/L**", "= **1.29**", "alone")
        has("fena", "**2.86%**", "intrinsic")
        has("feurea", "**10%**", "pre-renal")
        has("gap", "**290 mOsm/kg**", "**30 mOsm/kg**", "raised")
        has("ibw", "**65.9 kg**", "**79.6 kg**")
        has("anc", "**1 × 10⁹/L (1,000 cells/µL)**", "mild")
        has("retic", "**4%**", "= **2**", "responding")
        has("ldl", "**120 mg/dL**", "near optimal"); has("ldlbad", "not valid")
        has("pack", "= **30**", "screening")
        has("steroid", "Methylprednisolone: 40 mg ÷ 5 × 4 = **32 mg**", "Dexamethasone: 40 mg ÷ 5 × 0.75 = **6 mg**", "Hydrocortisone: 40 mg ÷ 5 × 20 = **160 mg**")
        has("qsofa", "**2 out of 3**", "higher risk")
        has("pe", "= **4.5**", "PE likely", "moderate")
        has("dvt", "= **0**", "unlikely")
        has("hasbled", "**3 out of 9**", "high bleeding risk")
        has("alvarado", "**6 out of 10**", "possible")
        has("bishop", "**9 out of 13**", "favourable")
        has("child", "**16 kg**", "**5 mm uncuffed, 4.5 mm cuffed**", "**14 cm**")
        has("baby", "**7 kg**"); check("no tube under 1 year", !r.getValue("baby").contains("tube"))
        has("lights", "**exudate**")
        has("phq", "**17 out of 27**", "moderately severe", "suicide risk")
        has("gad", "**7 out of 21**", "mild")
        check("21 new", Calc.CALCULATORS.size >= 44, Calc.CALCULATORS.size.toString())
        check("every calculator waits for its values", Calc.CALCULATORS.all { c -> runCatching { c.run(emptyMap()) }.getOrNull()?.isEmpty() == true })
    }

    @Test fun shortTitlesAndParts() {
        fun eq(raw: String, want: String, meta: String? = null) = TitleKit.suggest(raw, meta).let { check("title: $raw", it == want, it) }
        eq("[Robbins Pathology] Vinay Kumar, Abul Abbas, Jon Aster - Robbins & Cotran Pathologic Basis of Disease (2020, Elsevier) - libgen.li p631-730.pdf",
            "Robbins & Cotran Pathologic Basis of Disease")
        eq("549966496-Textbook-of-Palliative-Medicine-and-Supportive-Care.pdf", "Textbook of Palliative Medicine and Supportive Care")
        eq("Robbins.pdf", "Robbins")
        eq("Harrison's Principles of Internal Medicine, 21e (Vol.1 & Vol.2) [True PDF] (z-lib.org).pdf", "Harrison's Principles of Internal Medicine, 21e (Vol.1 & Vol.2)")
        eq("Nelson_Textbook_of_Pediatrics_21st_Edition.pdf", "Nelson Textbook of Pediatrics 21st Edition")
        eq("Guyton and Hall Textbook of Medical Physiology 14th ed - John E. Hall.pdf", "Guyton and Hall Textbook of Medical Physiology 14th ed")
        eq("pathology-book (1).pdf", "pathology book")
        // a real stored title wins; a junk one doesn't
        eq("549966496-Textbook-of-Pa.pdf", "Oxford Textbook of Palliative Medicine", "Oxford Textbook of Palliative Medicine")
        eq("Robbins Basic Pathology.pdf", "Robbins Basic Pathology", "Microsoft Word - final_v3.docx")
        eq("Robbins Basic Pathology.pdf", "Robbins Basic Pathology", "Chapter 1 Cell injury")
        check("long subtitle cut", TitleKit.suggest("Clinical Medicine: A Comprehensive Guide to Diagnosis, Management and Prevention in Primary Care Settings.pdf") == "Clinical Medicine")
        check("safe file name", TitleKit.safeFile("A: B/C?") == "A B C")
        val p = TitleKit.parts(975, 100)
        check("parts", p.size == 10 && p.first() == 1..100 && p.last() == 901..975, p.toString())
        check("part name", TitleKit.partName("Robbins & Cotran", 631..730) == "Robbins & Cotran p631-730")
        check("AI reply", TitleKit.parseAi("Title: **Robbins Basic Pathology, 10th edition**\nmore") == "Robbins Basic Pathology, 10th edition")
        check("AI refusal", TitleKit.parseAi("Sorry, I can't tell.") == null)
        val md = AiText.file("Robbins", "p.", listOf(AiText.Page(1, "Cell injury", "Cells die.\n\n\n\nBy necrosis."), AiText.Page(2, "Cell injury", "Apoptosis."), AiText.Page(3, null, " ")))
        check("ai text", md.startsWith("# Robbins\n") && md.contains("## Robbins, p. 1 · Cell injury\n\nCells die.\n\nBy necrosis.") &&
            md.contains("## Robbins, p. 2\n\nApoptosis.") && !md.contains("p. 3"), md)
        check("label split", AiText.splitLabel("[Dengue › Treatment] Give fluids.") == ("Dengue › Treatment" to "Give fluids."))
        check("size words", AiText.size(85_400) == "about 85,000 tokens")
    }

    @Test fun searchResultsAreGroupedByBook() {
        val hits = listOf(
            ResultKit.In(1, "WHO Pocket Book", "Pedia", "pdf", 45, "[Dengue › Management] Dengue is a viral infection spread by mosquitoes. " +
                "Give Ringer's lactate 10 mL/kg over 1 hour for warning signs. The weather was fine that year.", 0),
            ResultKit.In(2, "Pharmacology Pocket", "Pharma", "pdf", 2, "Drug | Dose | Maximum\nAmoxicillin | 40 mg/kg/dose | 2 g per dose\nParacetamol | 15 mg/kg | 60 mg/kg/day", 1),
            ResultKit.In(1, "WHO Pocket Book", "Pedia", "pdf", 44, "Warning signs of dengue: abdominal pain, persistent vomiting, mucosal bleeding.", 2),
        )
        val g = ResultKit.group("dengue fluid with warning signs", listOf("dengue", "fluid", "warning", "signs", "ringer"), hits)
        check("best book first", g.map { it.book } == listOf("WHO Pocket Book", "Pharmacology Pocket"), g.map { it.book }.toString())
        check("two matches", g[0].matches == 2 && g[0].section == "Dengue › Management")
        check("definition first", g[0].lines.first().definition && g[0].lines.first().text.startsWith("Dengue is"), g[0].lines.map { it.text }.toString())
        check("no stray sentence", g[0].lines.none { it.text.contains("weather") })
        val amox = ResultKit.group("max dose amoxicillin", listOf("amoxicillin", "dose", "maximum"), hits.drop(1).take(1))
        check("table row", amox[0].lines.first().table && amox[0].lines.first().text == "Amoxicillin | 40 mg/kg/dose | 2 g per dose" && amox[0].hasTable, amox[0].lines.map { it.text }.toString())
        check("table header kept", amox[0].lines.first().header == "Drug | Dose | Maximum" && amox[0].lines.none { it.text.startsWith("Drug") })
        check("bold", ResultKit.bold("Give Ringer's lactate 10 mL/kg over 1 hour", listOf("ringer")) == "Give **Ringer**'s lactate **10 mL/kg** over **1 hour**",
            ResultKit.bold("Give Ringer's lactate 10 mL/kg over 1 hour", listOf("ringer")))
        check("table likely", PdfTables.likely("Drug Dose Max\nAmoxicillin 40 mg 2 g\nParacetamol 15 mg 60 mg\nIbuprofen 10 mg 40 mg") && !PdfTables.likely("Dengue is a viral infection. It is spread by mosquitoes in 2 or 3 days."))
        check("abbreviations", Learn.abbreviations("Severe dengue includes dengue haemorrhagic fever (DHF) and dengue shock syndrome (DSS). See the WHO (2009).")
            .let { it.contains("dhf" to "dengue haemorrhagic fever") && it.contains("dss" to "dengue shock syndrome") && it.size == 2 },
            Learn.abbreviations("Severe dengue includes dengue haemorrhagic fever (DHF) and dengue shock syndrome (DSS). See the WHO (2009).").toString())
        check("abbreviation with small words", Learn.abbreviations("chronic obstructive pulmonary disease (COPD) and the Ministry of Health (MOH)").contains("moh" to "ministry of health"))
        val idx = (listOf("INDEX", "Abdominal pain, 12, 45–47", "Amoxicillin, 210", "Anaemia, 88-90, 301") + (1..12).map { "Topic ${"abcdefghijkl"[it - 1]}, ${it * 3}" }).joinToString("\n")
        check("index page", Learn.isIndexPage(idx) && !Learn.isIndexPage("Dengue is a viral infection.\nGive fluids 10 mL/kg."))
        check("index entries", Learn.indexEntries(idx).let { e -> e.contains("abdominal pain" to listOf(12, 45, 46, 47)) && e.contains("anaemia" to listOf(88, 89, 90, 301)) },
            Learn.indexEntries(idx).take(4).toString())
        check("index fits", Learn.fits("abdominal pain", setOf("abdominal", "pain", "child")) && !Learn.fits("abdominal pain", setOf("chest", "pain")))
        val pack = ResultKit.forAi("dengue fluids?", g, { "p." })
        check("pack for an online AI", pack.contains("Question: dengue fluids?") && pack.contains("[1] WHO Pocket Book, p. 45 (Dengue › Management)") &&
            pack.contains("[2] Pharmacology Pocket, p. 2") && pack.contains("[3] WHO Pocket Book, p. 44") && pack.contains("ONLY the passages"), pack)
        val table = "| Drug: Amoxicillin | Dose: 40 mg/kg/dose | How often: twice daily | Maximum: 2 g per dose |\n| Drug: Paracetamol | Dose: 15 mg/kg/dose | Maximum: 60 mg/kg/day |"
        check("maximum added", AnswerKit.maxNote("What is the maximum dose of amoxicillin per dose in children?", "It is 40 mg/kg/dose [2].", listOf("other", table)) ==
            "_The book's maximum: **2 g per dose** [2]._", AnswerKit.maxNote("What is the maximum dose of amoxicillin per dose in children?", "It is 40 mg/kg/dose [2].", listOf("other", table)))
        check("maximum already there", AnswerKit.maxNote("max dose of amoxicillin", "Up to 2 g per dose [1].", listOf(table)) == null)
        check("not a maximum question", AnswerKit.maxNote("dose of amoxicillin", "40 mg/kg/dose", listOf(table)) == null)
        check("other drug's maximum not used", AnswerKit.maxNote("maximum dose of paracetamol", "15 mg/kg", listOf(table)) == "_The book's maximum: **60 mg/kg/day** [1]._")
        check("text for the AI engine", AnswerKit.forEngine("📘 Dose of 𝑥 is 5 mg ⚠️ ok") == " Dose of x is 5 mg ⚠️ ok", AnswerKit.forEngine("📘 Dose of 𝑥 is 5 mg ⚠️ ok"))
        val md = ResultKit.markdown(g, listOf("dengue"), { "p." })
        check("markdown", ResultKit.isResults(md) && md.contains("📘 **WHO Pocket Book** · 2 matches") && md.contains("(p. 45)"), md)
    }

    @Test fun meaningSearchScalesToAThousandBooks() {
        // 800,000 passages (about 1,000 books of 400 pages) with 100-number vectors
        val dim = 100; val n = 800_000
        val rnd = java.util.Random(7)
        val vi = VecIndex(dim)
        val t0 = System.nanoTime()
        val tmp = FloatArray(dim)
        for (i in 0 until n) { var norm = 0f; for (j in 0 until dim) { tmp[j] = rnd.nextGaussian().toFloat(); norm += tmp[j] * tmp[j] }
            val s = kotlin.math.sqrt(norm); vi.add(i * 3L + 1, (i / 800).toLong()) { tmp[it] / s } }
        val load = (System.nanoTime() - t0) / 1_000_000
        val q = FloatArray(dim) { j -> vi.data[123_456 * dim + j] / 127f }
        val t1 = System.nanoTime()
        val top = vi.top(q, 60)
        val ms = (System.nanoTime() - t1) / 1_000_000
        check("finds itself first", top.first() == 123_456 * 3L + 1 && top.size == 60, top.take(3).toString())
        check("index of", vi.indexOf(123_456 * 3L + 1) == 123_456 && vi.indexOf(2) == -1)
        val only = vi.top(q, 10, setOf(5L, 154L)); check("only chosen books", only.all { id -> ((id - 1) / 3 / 800) in setOf(5L, 154L) } && only.first() == 123_456 * 3L + 1, only.toString())
        println("VECTORS: $n passages, ${vi.data.size / 1_000_000} MB of numbers, loaded in $load ms, one search $ms ms")
        check("fast enough", ms < 1500, ms.toString())
    }

    @Test fun pictureCacheStaysUnderItsLimit() {
        val root = kotlin.io.path.createTempDirectory("pics").toFile()
        val cache = java.io.File(root, "figs"); val kept = java.io.File(root, "pictures")
        // five 300 KB pictures, oldest first
        (1..5).forEach { i -> PicStore.target(cache, 7, i).writeBytes(ByteArray(300_000)); PicStore.target(cache, 7, i).setLastModified(1_000_000L * i) }
        java.io.File(cache, "7_9.png").writeBytes(ByteArray(10))
        check("found", PicStore.find(cache, kept, 7, 3)?.name == "7_3.jpg" && PicStore.find(cache, kept, 7, 9)?.name == "7_9.png" && PicStore.find(cache, kept, 7, 8) == null)
        // page 3 was just used: it stays; the oldest others go first
        val gone = PicStore.trim(cache, 1_000_000)
        check("trimmed", gone == 2 && PicStore.size(cache) <= 1_000_000 && java.io.File(cache, "7_3.jpg").exists() && !java.io.File(cache, "7_1.jpg").exists(), "$gone ${cache.list()?.toList()}")
        val p = PicStore.list(cache, kept).first { it.page == 4 }
        val k = PicStore.keep(cache, kept, p)
        check("kept", k.kept && java.io.File(kept, "7_4.jpg").exists() && !java.io.File(cache, "7_4.jpg").exists())
        PicStore.clear(cache)
        check("kept survives clearing", PicStore.list(cache, kept).map { it.page } == listOf(4) && PicStore.find(cache, kept, 7, 4)?.parentFile == kept)
        val back = PicStore.unkeep(cache, PicStore.list(cache, kept).first())
        check("unkept", !back.kept && java.io.File(cache, "7_4.jpg").exists() && kept.list().isNullOrEmpty())
        check("no limit", PicStore.trim(cache, 0) == 0)
        check("visual question", PicStore.VISUAL.containsMatchIn("show me the dengue algorithm") && !PicStore.VISUAL.containsMatchIn("dose of amoxicillin"))
        root.deleteRecursively()
    }

    @Test fun elevenMoreCalculators() {
        fun run(name: String, v: Map<String, String>) = Calc.shown(Calc.CALCULATORS.first { it.name == name }.run(v))
        fun all(name: String, yes: Set<String>, extra: Map<String, String> = emptyMap()) =
            Calc.CALCULATORS.first { it.name == name }.fields.filter { it.choices == listOf("No", "Yes") }.associate { it.key to if (it.key in yes) "Yes" else "No" } + extra
        fun has(r: String, vararg s: String) = check(s.first(), s.all { r.contains(it) }, r)
        has(run("NEWS2", mapOf("rr" to "22", "s" to "94", "o" to "No", "bp" to "105", "hr" to "115", "c" to "Alert", "t" to "38.5")), "= **7**", "high")
        has(run("NEWS2", mapOf("rr" to "16", "s" to "98", "o" to "No", "bp" to "120", "hr" to "80", "c" to "New confusion, voice, pain or unresponsive", "t" to "37")), "= **3**", "urgent ward review")
        has(run("PERC rule", all("PERC rule", emptySet())), "**negative**", "ruled out")
        has(run("PERC rule", all("PERC rule", setOf("a"))), "**positive**")
        has(run("BISAP", all("BISAP", setOf("b", "a", "p"))), "**3 out of 5**", "higher risk")
        has(run("HEART score", mapOf("h" to "Moderately suspicious", "e" to "Normal", "a" to "58", "r" to "1–2 risk factors", "t" to "Normal")), "**3 out of 10**", "low risk")
        has(run("ABCD²", mapOf("a" to "Yes", "b" to "Yes", "c" to "One-sided weakness", "d" to "60 minutes or more", "dm" to "No")), "**6 out of 7**", "high")
        has(run("Glasgow-Blatchford", all("Glasgow-Blatchford", setOf("m"), mapOf("u" to "30", "uu" to "BUN mg/dL", "hb" to "11", "sex" to "Male", "bp" to "105"))), "= **9**")
        has(run("Glasgow-Blatchford", all("Glasgow-Blatchford", emptySet(), mapOf("u" to "5", "uu" to "Urea mmol/L", "hb" to "14", "sex" to "Male", "bp" to "120"))), "= **0**", "outpatient")
        has(run("SAAG", mapOf("s" to "3.0", "a" to "1.2")), "**1.8 g/dL**", "portal hypertension")
        has(Calc.shown(Calc.dueDate(java.time.LocalDate.of(2026, 3, 1), java.time.LocalDate.of(2026, 6, 15))), "**6 Dec 2026**", "**15 weeks 1 days**", "second trimester")
        has(run("Anion gap corrected for albumin", mapOf("na" to "140", "cl" to "105", "hco3" to "24", "alb" to "2")), "**16 mmol/L**", "raised")
        has(run("FIB-4", mapOf("a" to "50", "ast" to "40", "alt" to "25", "p" to "200")), "= **2**", "in between")
        has(run("APRI", mapOf("ast" to "120", "u" to "40", "p" to "100")), "= **3**", "cirrhosis likely")
        check("every calculator waits for its values", Calc.CALCULATORS.all { c -> runCatching { c.run(emptyMap()) }.getOrNull()?.isEmpty() == true })
    }

    @Test fun generalCalculators() {
        fun run(name: String, v: Map<String, String>) = Calc.shown(Calc.CALCULATORS.first { it.name == name }.run(v))
        fun has(r: String, vararg s: String) = check(s.first(), s.all { r.contains(it) }, r)
        has(run("Percentage", mapOf("m" to "X% of Y", "x" to "15", "y" to "200")), "= **30**")
        has(run("Percentage", mapOf("m" to "X is what % of Y", "x" to "45", "y" to "60")), "**75%**")
        has(run("Percentage", mapOf("m" to "% change from X to Y", "x" to "80", "y" to "60")), "**-25%**", "decrease")
        has(run("Unit converter", mapOf("v" to "5", "f" to "ft", "t" to "cm")), "**152.4 cm**")
        has(run("Unit converter", mapOf("v" to "98.6", "f" to "°F", "t" to "°C")), "**37 °C**")
        has(run("Unit converter", mapOf("v" to "1", "f" to "kg", "t" to "cm")), "can't convert")
        has(run("Average and spread", mapOf("x" to "2, 4, 4, 4, 5, 5, 7, 9")), "Mean", "= **5**", "Median", "= **4.5**", "**2.138**")
        has(run("Weighted average (GWA)", mapOf("x" to "1.25, 1.5, 2.0", "w" to "3, 3, 2")), "**1.5313**")
        has(run("Proportion", mapOf("a" to "2", "b" to "3", "c" to "10")), "= **15**")
        has(run("Days between dates", mapOf("a" to "1/1/2026", "b" to "15/3/2026")), "**73 days**", "10 weeks 3 days")
        has(run("Interest", mapOf("p" to "10000", "r" to "5", "y" to "2", "k" to "Compounded yearly")), "**11,025**", "**1,025**")
        has(run("Interest", mapOf("p" to "10000", "r" to "5", "y" to "2", "k" to "Simple")), "**11,000**")
        check("general set", Calc.CALCULATORS.count { Calc.group(it) == "General" } == 7 && Calc.CALCULATORS.filter { !Calc.isMedical(it) }.map { Calc.group(it) }.toSet() == setOf("General", "Research"))
        check("every calculator has a group", Calc.CALCULATORS.none { Calc.group(it) == "Other" }, Calc.CALCULATORS.filter { Calc.group(it) == "Other" }.map { it.name }.toString())
        check("numbers keep 1,000 style", Calc.num(1000.0) == "1,000")
        check("every calculator waits for its values", Calc.CALCULATORS.all { c -> runCatching { c.run(emptyMap()) }.getOrNull()?.isEmpty() == true })
    }

    @Test fun falseNotCoveredIsLookedAtAgain() = runBlocking {
        val gina = Src("GINA", "p.", 221, "Severe exacerbation: give ipratropium bromide with SABA, oral corticosteroids (prednisolone 40–50 mg), controlled oxygen, " +
            "and arrange transfer to acute care. Consider magnesium sulfate for severe exacerbations not responding to initial treatment.")
        val ans = "Give SABA 4 puffs by spacer [1].\n\nThe sources do not cover additional options for moderately severe or severe exacerbations."
        check("found", AnswerKit.falseGaps(ans, listOf(gina.text), "asthma exacerbation management").size == 1)
        // full mode: one more look fills it in
        val v = V()
        AnswerFlow({ p, _, _, _, on -> on(when { p.contains("Answer ONLY this part") -> "- Add ipratropium bromide and oral corticosteroids [1]."
            p.contains("follow-up questions") -> ""; else -> ans }); false })
            .write(Ask("asthma exacerbation management", "asthma exacerbation management", null, null, "quick", "strict", false, 900, 900, 5400), listOf(gina), emptyList(), v)
        check("filled in", v.text.contains("ipratropium bromide and oral corticosteroids [1]") && !v.text.contains("do not cover"), v.text)
        // light mode: no extra AI pass; the wrong claim is taken out, and no follow-ups are written
        val prompts = ArrayList<String>(); val v2 = V()
        AnswerFlow({ p, _, _, _, on -> prompts += p; on(ans); false })
            .write(Ask("asthma exacerbation management", "asthma exacerbation management", null, null, "detailed", "strict", false, 900, 900, 5400, light = true), listOf(gina), emptyList(), v2)
        check("light: one pass, claim gone", prompts.size == 1 && !v2.text.contains("do not cover") && v2.followUps.isEmpty(), prompts.size.toString() + " / " + v2.text)
        check("a real gap stays", AnswerKit.falseGaps("The sources do not cover vancomycin dosing for MRSA.", listOf(gina.text)).isEmpty())
    }

    /** The answer from the phone (16 Dec) that said the same three things twice, and made a definition out of passing mentions. */
    private val palsy = """**Cerebral palsy** is a condition characterized by slow, distal, writhing movements in some forms [1].
- **Cerebral palsy** is listed among various neurological conditions, including **Guillain-Barré Syndrome** and **Huntington’s chorea** [3].
- **Cerebral palsy** is also listed as a finding associated with **postnatal Zika infection** [2].
- In some forms of **cerebral palsy**, **slow, distal, writhing movements** are prominent [1].

- **Cerebral palsy** is a condition that can present with slow, distal, writhing movements in some forms [1].
- It is listed among various neurological conditions, alongside other issues like **Guillain-Barré Syndrome** and **Huntington’s chorea** [3].
- In the context of pediatric differential diagnoses for febrile convulsions, **cerebral palsy** is considered a possibility, particularly when an intercurrent infection is present [5]."""

    @Test fun repeatedPointsAreSaidOnce() {
        val t = AnswerKit.dropRepeats(palsy)
        check("four points left", t.lines().filter { it.isNotBlank() }.size == 4, t)
        check("writhing once", Regex("writhing").findAll(t).count() == 1, t)
        check("Huntington once", Regex("Huntington").findAll(t).count() == 1, t)
        check("the others stay", t.contains("Zika") && t.contains("febrile convulsions") && t.contains("[5]"), t)
        // things that look alike but aren't the same: nothing may go
        listOf(
            "- Amoxicillin is given at 40 mg/kg twice daily [1].\n- Amoxicillin is given at 80 mg/kg twice daily [1].",
            "- Amoxicillin is recommended for mild pneumonia in children [1].\n- Amoxicillin is not recommended for mild pneumonia in children [1].",
            "- High fever, low platelets and a rash suggest dengue [1].\n- Low fever, high platelets and a rash suggest dengue [1].",
            "**Children:**\n- Give paracetamol every 6 hours by mouth [1].\n**Adults:**\n- Give paracetamol every 6 hours by mouth for pain [1].",
            "### Mild\n- Give oral fluids and review after 2 days [1].\n### Severe\n- Give oral fluids and review after 2 days at the hospital [1].",
            "1. Check the vital signs every 15 minutes.\n2. Give a bolus of 20 mL/kg.\n3. Check the vital signs every 15 minutes.",
            "- Dengue causes fever, headache and joint pain [1].\n- Malaria causes fever, headache and chills [2].",
            "- Severe dengue needs admission and close monitoring [1].\n- Dengue needs admission and close monitoring in infants [2].",
            "| Drug | Dose |\n| A | 5 mg |\n| A | 5 mg |",
            "- Fluids:\n  - Give 5 mL/kg/hour for 2 hours [1].\n- Give 5 mL/kg/hour for 2 hours, then review [2].",
        ).forEach { s -> check("kept whole", AnswerKit.dropRepeats(s) == s, AnswerKit.dropRepeats(s)) }
        // the fuller of two bullets stays
        check("fuller one stays", AnswerKit.dropRepeats("Dengue is a viral infection [1].\n- It causes high fever and headache [1].\n- It causes high fever and headache with joint pain [1].") ==
            "Dengue is a viral infection [1].\n- It causes high fever and headache with joint pain [1].")
        check("a sentence inside a paragraph", AnswerKit.dropRepeats("Dengue is spread by Aedes mosquitoes [1]. It causes fever [2]. Dengue is spread by Aedes mosquitoes [1]. Rest helps most people.") ==
            "Dengue is spread by Aedes mosquitoes [1]. It causes fever [2]. Rest helps most people.",
            AnswerKit.dropRepeats("Dengue is spread by Aedes mosquitoes [1]. It causes fever [2]. Dengue is spread by Aedes mosquitoes [1]. Rest helps most people."))
    }

    @Test fun whatIsQuestionsNeedADefinition() {
        mapOf("what is cerebral palsy?" to "cerebral palsy", "What are antibodies" to "antibodies", "define photosynthesis" to "photosynthesis", "What's the meaning of estoppel?" to "estoppel", "what does osmosis mean?" to "osmosis",
            "What is the Krebs cycle?" to "Krebs cycle", "what is the normal sodium level" to null, "what is the treatment of dengue" to null, "dengue" to null, "what is the dose for a 20 kg child" to null)
            .forEach { (q, t) -> check(q, SearchKit.term(q) == t, SearchKit.term(q)) }
        val cp = "cerebral palsy"
        listOf("Cerebral palsy (CP) is a group of permanent disorders of movement and posture.", "Cerebral palsy refers to a nonprogressive motor disorder.", "CEREBRAL PALSY (CP)\nA nonprogressive disorder of movement.",
            "[Neurology › Cerebral palsy]\nCerebral palsy, a disorder of movement, follows early brain injury.", "This motor disorder is known as cerebral palsy.", "Cerebral palsy is defined as …", "Cerebral palsy: a disorder of posture").forEach { check(it, SearchKit.defines(cp, it)) }
        listOf("Athetosis (slow, distal, writhing movements) is prominent in some forms of cerebral palsy.", "Guillain-Barré syndrome, cerebral palsy, Huntington's chorea", "Cerebral palsy is common after kernicterus.", "Cerebral palsy\nPolio\nSpina bifida",
            "In cerebral palsy the child may have seizures.").forEach { check(it, !SearchKit.defines(cp, it)) }
        check("heading then A …", SearchKit.defines("Huntington's disease", "HUNTINGTON’S DISEASE (HD)\nA progressive, fatal, autosomal dominant disorder"))
        // in the search, the page that says what it is comes first
        val only = SearchKit.Cand(1, 1, 5, "Athetosis is prominent in some forms of cerebral palsy. ".repeat(3), "", 1.0); val says = SearchKit.Cand(2, 2, 9, "Cerebral palsy is a group of permanent disorders of movement and posture.", "", 0.9)
        check("definition first", SearchKit.rank(listOf(only, says), "what is cerebral palsy?", listOf("cerebral", "palsy")).first().first.key == 2L)
    }

    @Test fun definitionIsLookedFor() = runBlocking {
        val mention = listOf(Src("Manual", "p.", 1, "Athetosis (slow, distal, writhing movements) is prominent in some forms of cerebral palsy."), Src("Atlas", "p.", 2, "Postnatal Zika infection: cerebral palsy, microcephaly."))
        val real = Src("Nelson", "p.", 3, "Cerebral palsy is a group of permanent disorders of movement and posture.")
        suspend fun ask(more: List<Src>): Pair<V, List<String>> { val ps = ArrayList<String>(); val v = V()
            AnswerFlow({ p, _, _, _, on -> ps += p; on(if (p.contains("follow-up")) "" else "Cerebral palsy affects movement [1]."); false }, null, { more }).write(Ask("what is cerebral palsy?", "what is cerebral palsy?", null, null, "quick", "strict", false, 900, 900, 5400), mention, emptyList(), v)
            return v to ps }
        val (found, p1) = ask(listOf(real)); check("the page that says it is used first", found.used.first() === real && !found.text.contains("clearly say") && !p1.first().contains("No source says what"), found.text)
        val (none, p2) = ask(emptyList()); check("said plainly when no page does", none.text.startsWith("_The pages found mention cerebral palsy but don't clearly say what it is.") && p2.first().contains("No source says what cerebral palsy is"), none.text)
    }

    // the page behind the phone's answer of 17 Dec: a table on another disease, whose source line names an article on the one asked about
    private val credit = "[Chapter 637 – Movement Disorders › FINDINGS (BRAIN)]\n†Other than the classic HSP symptoms, including weakness of the legs.\nAD, dominant; +, occasional; ++, common; +++, characteristic.\n" +
        "From Reyes AB, Cruz C, et al. A practical approach for cerebral palsy in the clinic. Made Up J. 2014;16:821–844, Table 5, p. 832."
    private val cpPage = "[Chapter 638 – Encephalopathies › Cerebral palsy]\nChildren with cerebral palsy have delayed motor milestones, stiffness and a scissored gait. Other symptoms are feeding problems and seizures."

    @Test fun articleTitlesAreNotTheSubject() {
        check("the source line goes", !SearchKit.body(credit).contains("palsy") && SearchKit.body(credit).contains("classic HSP symptoms") && SearchKit.body(credit).contains("characteristic."), SearchKit.body(credit))
        listOf("From Day IV, give the drug by mouth.", "Data from the trial show that cerebral palsy is common.", "Source: the spring. Cerebral palsy care from birth.", cpPage, "Adapted from WHO guidance: cerebral palsy care.").forEach { check("kept: $it", SearchKit.body(it) == it, SearchKit.body(it)) }
        check("wrapped credit", SearchKit.body("Rows.\nAdapted with permission from Reyes AB: Care of children with\nCerebral Palsy. Made Up J. 2014;16:821.\nNext.").let { !it.contains("Palsy") && it.contains("Next.") })
        val q = "What are the common symptoms? what is cerebral palsy?"
        val r = SearchKit.rank(listOf(SearchKit.Cand(1, 1, 3730, credit.substringAfter("]\n"), "Chapter 637 – Movement Disorders", 1.0), SearchKit.Cand(2, 1, 3712, cpPage.substringAfter("]\n"), "Chapter 638 – Encephalopathies › Cerebral palsy", 0.6)), q, listOf("symptoms", "cerebral", "palsy"))
        check("the page about it first", r.first().first.key == 2L, r.map { it.second })
    }

    @Test fun followUpsKeepTheirSubject() {
        val first = "what is cerebral palsy?"; val sym = "What are the common symptoms?"
        check("search words", SearchKit.focus(sym, "$sym $first").let { it.contains("cerebral palsy") && it.contains("symptoms") && !it.contains("common") }, SearchKit.focus(sym, "$sym $first"))
        check("its own subject", SearchKit.focus("paracetamol dose", "paracetamol dose $first") == "paracetamol dose")
        check("one after another", AnswerKit.before("How is it treated?", listOf(first, sym)) == first, AnswerKit.before("How is it treated?", listOf(first, sym)))
        check("values still joined to the case", AnswerKit.before("the weight is 70kg", listOf("gfr of a 65 year old male", "creatinine is 105")) == "creatinine is 105, gfr of a 65 year old male")
        check("first question", AnswerKit.before(sym, emptyList()) == null)
        check("about", AnswerKit.about("$sym (follow-up to: $first)") == AnswerKit.topic(first) && AnswerKit.about("paracetamol dose (follow-up to: $first)") == AnswerKit.topic("paracetamol dose"), AnswerKit.about("$sym (follow-up to: $first)"))
    }

    @Test fun whichQuestionsGoOnFromTheLastOne() {
        listOf("What are the common symptoms?", "How is it treated?", "Does it cause liver damage?", "Who gets it?", "How do you confirm it?", "Can paracetamol make it worse?", "What is the prognosis?", "what is the dose in children", "treatment of severe cases?",
            "Is it safe in pregnancy?", "how long does it last", "what are the complications?", "dose for a 5-year-old", "What are the symptoms and treatment?", "Does aspirin help this condition?", "is the disease contagious", "any contraindications?")
            .forEach { check("goes on: $it", AnswerKit.open(it)) }
        listOf("What is TB?", "what is HIV", "What is ECG?", "what is T3", "What is complement?", "What is complex regional pain syndrome?", "What is dengue and how is it treated?", "How is dengue treated when it is severe?", "Does aspirin lose its effect?",
            "dose of amoxicillin for this patient", "treatment of TB in children", "What is the common cold?", "What is pregnancy?", "paracetamol 24 kg", "What is COVID-19?", "define shock", "dose of ORS").forEach { check("stands alone: $it", !AnswerKit.open(it)) }
        val first = "what is cerebral palsy?"
        listOf("What is TB?", "What is complement?", "paracetamol dose").forEach { check("not joined: $it", AnswerKit.before(it, listOf(first)) == null && AnswerKit.followUp(it, AnswerKit.before(it, listOf(first))) == it, AnswerKit.before(it, listOf(first))) }
        check("the newer subject", AnswerKit.before("How is it treated?", listOf(first, "What is TB?")) == "What is TB?", AnswerKit.before("How is it treated?", listOf(first, "What is TB?")))
        check("what about …", AnswerKit.before("What about severe cases?", listOf(first)) == first)
        check("the patient's values stay", AnswerKit.before("is it serious?", listOf("gfr of a 65 year old male", "creatinine is 105")) == "creatinine is 105, gfr of a 65 year old male", AnswerKit.before("is it serious?", listOf("gfr of a 65 year old male", "creatinine is 105")))
        check("a short name keeps its own subject in the prompt", !AnswerKit.prompt("What is TB?", listOf(Src("B", "p.", 1, "Tuberculosis (TB) is an infection.")), first, null, "quick", 900).contains("still about"))
        mapOf("What is the common cold?" to "common cold", "What is relative risk?" to "relative risk", "What is child abuse?" to "child abuse", "What is HIV?" to "HIV", "what are the stages" to null, "what are the risk factors" to null, "what are the side effects" to null, "What is the main cause?" to null)
            .forEach { (q, t) -> check(q, SearchKit.term(q) == t, SearchKit.term(q)) }
        check("said, not defined", !SearchKit.defines("dengue", "Dengue is often missed.") && !SearchKit.defines("dengue", "Dengue is uncommon here.") && SearchKit.defines("dengue", "Dengue is mosquito-borne viral disease."))
    }

    // the chat on the phone of 17 Dec: the app asked for the weight, then took the answer for a question on kidney problems
    private val ors = "how many ml of ORS should be given to children for acute gastroenteritis or Watery diarrhea?"
    private val orsPage = "[Acute gastroenteritis › Watery diarrhea]\n| Degree: Some dehydration | Rehydration: Children: ORS 75 mL/kg over 3-4 hr | Losses: under 2 years 50–100 mL ORS after each diarrheal stool; 2 years or older 100–200 mL |\n" +
        "| Degree: Severe dehydration | Rehydration: Children: Ringer lactate 20 mL/kg over 30 min, then ORS 100 mL/kg over 4 hr | Losses: as above, after each diarrheal stool |\nUrine output in a child with diarrhea on ORS should reach 1 mL/kg/hr."

    @Test fun thePatientsDetailsGoWithTheQuestion() = runBlocking {
        val me = "7 years old, 24kg, no kidney problems"
        listOf(me, "24 kg", "7yo 24kg male", "He is 7 years old and weighs 24 kg, kidneys are normal", "not pregnant or breastfeeding, 60 kg", "24kg, some dehydration", "8 months old, 8kg", "normal kidney function", "the weight is 70kg")
            .forEach { check("details: $it", AnswerKit.details(it) && AnswerKit.open(it) && AnswerKit.before(it, listOf(ors)) == ors && AnswerKit.followUp(it, ors) == "$it (follow-up to: $ors)", AnswerKit.before(it, listOf(ors))) }
        listOf("what is the dose for a 24 kg child?", "paracetamol 24 kg", "dengue in a 7 year old", "kidney disease treatment", "What is TB?", "ceftriaxone dose 20 kg").forEach { check("a question: $it", !AnswerKit.details(it)) }
        val more = "7 years old, 24kg, with vomiting and fever since yesterday"
        check("more than details: only when the app asked", AnswerKit.before(more, listOf(ors), wanted = true) == ors && AnswerKit.before(more, listOf(ors)) == null)
        check("the next question still has both", AnswerKit.before("How often?", listOf(ors, me)) == "$me, $ors", AnswerKit.before("How often?", listOf(ors, me)))
        check("the chat's case", AnswerKit.case(listOf(true to ors, false to "… _${AnswerKit.ASKED}, tell me the weight._", true to more)) == "$more (follow-up to: $ors)")
        // looked for: the question, not kidneys or kilograms
        val s = AnswerKit.search(me, ors, ors, few = false)
        check("search words", s.contains("ORS") && s.contains("7 years old") && !s.contains("kidney") && !s.contains("24"), s)
        check("focus", SearchKit.focus(me, s).contains("gastroenteritis"), SearchKit.focus(me, s))
        // the answer: the app's sum, the AI told whose question it is, and no second request for the weight
        val kidney = Src("Nelson", "p.", 9, "Causes of chronic kidney disease in children: dysplastic kidneys, cystinosis, Wilms tumor.")
        val page = Src("Nelson", "p.", 5, orsPage); var p1 = ""; val v = V()
        val q = AnswerKit.followUp(me, ors)
        AnswerFlow({ p, _, _, _, on -> if (p1.isEmpty()) p1 = p; on(if (p.contains("follow-up questions")) "" else "Give 1,800 mL of ORS over 3 to 4 hours for some dehydration [1]."); false })
            .write(Ask(q, q, ors, "…", "quick", "strict", false, 900, 900, 5400, calcOn = true, medical = true), listOf(page, kidney), emptyList(), v)
        check("sums for both degrees", v.text.contains("**1,800 mL over 3-4 hr**") && v.text.contains("**480 mL over 30 min**") && v.text.contains("Some dehydration") && v.text.contains("Severe dehydration"), v.text)
        check("not the urine line", !v.text.contains("24 mL per hr"), v.text)
        check("told to answer for this patient", p1.contains("Answer that question for this patient (${Calc.spaced(me)})") && p1.contains("24 kg"), p1.take(4000))
        check("kidney page left out", v.used.none { it.page == 9 }, v.used.map { it.page })
        check("nothing asked again", !v.text.contains(AnswerKit.ASKED), v.text)
    }

    @Test fun theCalculatorIsOffered() {
        val ask = AnswerKit.askBack(ors, listOf(orsPage, "Safe in pregnancy. Kidney problems: give less."), box = true)!!
        check("asks for what matters", ask.contains("fill in the calculator below") && ask.contains("the weight") && ask.contains("the age") && ask.contains("how dehydrated") && !ask.contains("pregnan"), ask)
        val p = CalcPick.forQuestion(ors, listOf(orsPage), true)!!
        check("one box: the weight", p.fromBooks && p.calc.fields.map { it.label } == listOf("Weight") && p.filled.isEmpty())
        val r = p.calc.run(mapOf("w" to "24"))
        check("from the book", r.size == 2 && r[0].result == "1,800 mL over 3-4 hr" && r[0].what.startsWith("Some dehydration") && r[0].note == "source 1", r)
        check("which degree said: only that one", CalcPick.forQuestion("ORS for a child with severe dehydration, how much?", listOf(orsPage), true)!!.calc.run(mapOf("w" to "24")).map { it.what }.all { it.startsWith("Severe") })
        check("nothing to multiply: no box", CalcPick.forQuestion("dose of vitamin A for a child", listOf("Vitamin A 200 000 units once."), true) == null && CalcPick.forQuestion("What is dengue?", listOf(orsPage), true) == null)
        check("medical tools off", CalcPick.forQuestion(ors, listOf(orsPage), false) == null && CalcPick.forQuestion("what is the gfr of this patient", emptyList(), false) == null)
        mapOf("How do I compute the eGFR of a 65 year old man?" to "eGFR and creatinine clearance", "egfr in children" to "eGFR in children (Schwartz)", "What is the Glasgow coma scale?" to "Glasgow Coma Scale", "sample size for a prevalence study" to "Sample size: one proportion",
            "sample size to compare two means" to "Sample size: compare two means", "What is qSOFA?" to "qSOFA", "what is the SOFA score" to "SOFA", "wells score for DVT" to "Wells (DVT)", "wells criteria for pulmonary embolism" to "Wells (PE)")
            .forEach { (q, n) -> check(q, CalcPick.forQuestion(q, emptyList(), true)?.calc?.name == n, CalcPick.forQuestion(q, emptyList(), true)?.calc?.name) }
        check("age filled in", CalcPick.forQuestion("eGFR of a 65 year old man", emptyList(), true)!!.filled.values.contains("65"))
        check("not for causes", CalcPick.forQuestion("causes of high anion gap acidosis", emptyList(), true) == null)
        CalcPick.NAMES.forEach { n -> check("exists: $n", Calc.CALCULATORS.any { it.name == n }) }
    }

    @Test fun sameAdviceUnderTwoHeadingsStays() {
        val two = "### Mild\n- Give oral rehydration solution after each stool [1].\n### Severe\n- Give oral rehydration solution after each stool [1]."
        check("kept under both", AnswerKit.unloop(two) == two && AnswerKit.tidy(two) == two, AnswerKit.tidy(two))
        val bullets = "- Mild dehydration\n  - Give oral rehydration solution after each stool [1].\n- Severe dehydration\n  - Give oral rehydration solution after each stool, at the hospital [1]."
        check("and under two bullets", AnswerKit.dropRepeats(bullets) == bullets, AnswerKit.dropRepeats(bullets))
        check("twice under one heading: once", AnswerKit.unloop("### Mild\n- Give oral rehydration solution after each stool [1].\n- Give oral rehydration solution after each stool [1].").lines().size == 2)
        check("stuck: once", AnswerKit.unloop(List(4) { "### Part $it\n- Give oral rehydration solution after each stool [1]." }.joinToString("\n")).split("oral rehydration").size == 2)
        val nested = "- Care at home\n  - Dengue is spread by Aedes mosquitoes [1].\n  - Dengue is spread by Aedes mosquitoes [1]. Rest helps most people."
        check("indent kept", AnswerKit.dropRepeats(nested).lines().last() == "  - Rest helps most people.", AnswerKit.dropRepeats(nested))
    }

    @Test fun pageOnAnotherDiseaseIsNotUsed() = runBlocking {
        val q = "What are the common symptoms? (follow-up to: what is cerebral palsy?)"
        val wrong = Src("Nelson", "p.", 3730, credit); val right = Src("Nelson", "p.", 3712, cpPage)
        suspend fun ask(first: List<Src>, reserve: List<Src>, more: List<Src>): Triple<V, String, String?> { var p1 = ""; var img: String? = null; val v = V().also { it.figure = 0 }
            AnswerFlow({ p, i, _, _, on -> if (p1.isEmpty()) { p1 = p; img = i }; on(if (p.contains("follow-up questions")) "" else "Stiffness and a scissored gait [1]."); false }, null, { more })
                .write(Ask(q, q, null, null, "quick", "strict", false, 900, 900, 5400, image = "page.png"), first, reserve, v)
            return Triple(v, p1, img) }
        for ((name, r) in listOf("from the reserve" to ask(listOf(wrong), listOf(right), emptyList()), "from one more search" to ask(listOf(wrong), emptyList(), listOf(right)), "already found" to ask(listOf(wrong, right), emptyList(), emptyList()))) {
            check("$name: only the page about it", r.first.used.map { it.page } == listOf(3712), r.first.used.map { it.page })
            check("$name: the other page's picture isn't read", r.third == null && r.first.figure == -1, r.third)
            check("$name: told what it is about", r.second.contains("still about: \"what is cerebral palsy?\""), r.second.take(3000))
        }
    }

    @Test fun chapterAsPrinted() {
        check("header", BookText.chapterLine("Chapter 638 ◆ Encephalopathies 3693") == (638 to "Encephalopathies") && BookText.chapterLine("3694 Chapter 12 Fever in Children") == (12 to "Fever in Children"), BookText.chapterLine("Chapter 638 ◆ Encephalopathies 3693"))
        check("not a header", BookText.chapterLine("Chapter 638 describes the encephalopathies.") == null && BookText.chapterLine("See Chapter 12 Pneumonia 345") == null)
        val c = BookText.Chapters(); val old = "Chapter 637 – Movement Disorders"; val new = "Chapter 638 – Encephalopathies"
        check("listed", c.title(3728, old, "Text") == old)
        check("printed wins", c.title(3730, old, "Chapter 638 ◆ Encephalopathies 3693\nTable") == new)
        check("the next page too", c.title(3731, old, "Text") == new)
        check("until the list moves on", c.title(3740, "Chapter 639 – Neurodegenerative Disorders", "Text") == "Chapter 639 – Neurodegenerative Disorders")
        val d = BookText.Chapters(); check("a contents page changes nothing", d.title(5, "Chapter 1 – Overview", "Chapter 2 Growth 30\nChapter 3 Food 41") == "Chapter 1 – Overview" && d.title(9, "Chapter 1 – Overview", "Chapter 90 Far Away 800") == "Chapter 1 – Overview")
    }
}
