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

    @Test fun slippedDigitsAreRepaired() {
        // what Gemma wrote for a stroke table (book: 24-48 hours, until 24 hours, Clopidogrel 75 mg, SBP >220)
        val src = "Aspirin within 24-48 hours after stroke onset is recommended (but generally delayed until 24 hours later from those given IV alteplase). " +
            "Anti platelet ° Clopidogrel 75 mg OD therapy ° Cilostazol 100 mg BID 0 Triflusal 300 mg BID. If Severe HPN (SBP >220 or DBP >120 mmHg), then. " +
            "Dual antiplatelet therapy within 24 hours and continued up to 21 days"
        val ans = "- Aspirin within 248 to 488 hours after stroke onset (but generally delayed until 2488 hours later from those given IV alteplase) [1].\n" +
            "- Acceptable options: Clopidogrel 750 mg OD [1].\n- If Severe HPN (SBP >2220 or DBP >120 mmHg), give labetalol [1].\n" +
            "- Aspirin 3250 mg daily [1].\n- Continue up to 210 days [1]."
        val g = AnswerKit.guard(ans, listOf(src), "stroke management")
        check("range fixed", g.contains("within 24 to 48 hours") && g.contains("until 24 hours"), g)
        check("dose fixed", g.contains("Clopidogrel 75 mg OD"), g)
        check("BP fixed", g.contains("SBP >220 or"), g)
        check("days fixed", g.contains("up to 21 days"), g)
        check("a number with no match on the page stays marked", g.contains("3250⚠️"), g)
        check("note says how many", g.contains("Corrected 6 numbers the AI mistyped"), g)
        // live view: fixed on screen line by line
        val live = AnswerKit.LiveFix(listOf(src)).apply("- Clopidogrel 750 mg OD [1].\n")
        check("live fix", live.contains("Clopidogrel 75 mg"), live)
        // never: a different number with other words around it, or a short number
        check("other context kept", AnswerKit.repairNumber("750", "- Paracetamol 750 mg [1].", src) == null)
        check("unclear match kept", AnswerKit.repairNumber("2410", "- within 2410 hours [1]", "within 24 hours, within 21 hours, within 10 hours") == null)
        val ok = AnswerKit.guard("- Clopidogrel 75 mg OD [1].", listOf(src))
        check("a right answer is unchanged", ok == "- Clopidogrel 75 mg OD [1].", ok)
    }

    @Test fun bookTextIsMadeReadableForTheAi() {
        val r = AnswerKit.readable("Aspirin within 24-48 hours after onset. Anti platelet ° Clopidogrel 75 mg OD therapy ° Cilostazol 100 mg BID 0 Triflusal 300 mg BID\n" +
            "Fever 38 °C or 38° C. pH 7.35–7.45, IL-6 and CD4-8, year 1990-2000, 2026-12-19, ratio 1:2, BP 140/90.")
        check("range written out", r.contains("within 24 to 48 hours") && r.contains("pH 7.35 to 7.45"), r)
        check("bullets become lines", r.contains("\n- Clopidogrel 75 mg OD therapy") && r.contains("\n- Cilostazol 100 mg BID") && r.contains("\n- Triflusal 300 mg BID"), r)
        check("degrees kept", r.contains("38 °C") && r.contains("38° C"), r)
        check("names, years, dates and ratios kept", r.contains("IL-6") && r.contains("CD4-8") && r.contains("1990-2000") && r.contains("2026-12-19") && r.contains("1:2") && r.contains("140/90"), r)
        val row = AnswerKit.readable("| Treatment: Anti platelet therapy | Give: ° Clopidogrel 75 mg OD ° Cilostazol 100 mg BID 0 Triflusal 300 mg BID |")
        check("bullets in a table row", row == "| Treatment: Anti platelet therapy | Give: Clopidogrel 75 mg OD; Cilostazol 100 mg BID; Triflusal 300 mg BID |", row)
        check("no bullets: a lone 0 stays", AnswerKit.readable("Grade 0 Stage I") == "Grade 0 Stage I")
        // the numbers the AI sees are the same numbers
        val nums = { t: String -> Regex("\\d+(?:\\.\\d+)?").findAll(t).map { it.value }.toList() }
        val page = "Aspirin within 24-48 hours ° Clopidogrel 75 mg OD ° Cilostazol 100 mg BID 0 Triflusal 300 mg BID, pH 7.35–7.45"
        check("numbers unchanged (but a bullet 0)", nums(AnswerKit.readable(page)) == nums(page).filterIndexed { k, n -> !(n == "0" && k == 4) }, AnswerKit.readable(page))
        // a guideline table: short labels on the left, long text on the right, a label that wraps, bullets that wrap
        val gs = ArrayList<PdfTables.Glyph>()
        fun put(t: String, x: Float, y: Float) { t.forEachIndexed { i, ch -> if (ch != ' ') gs += PdfTables.Glyph(ch, x + i * 5f, y, x + i * 5f + 4.5f, y + 9f) } }
        val lines = listOf(
            Triple(0f, "Treatment", "Recommendation"),
            Triple(12f, "Aspirin", "Aspirin within 24-48 hours after stroke onset is recommended"),
            Triple(24f, "", "(but delayed until 24 hours after IV alteplase)"),
            Triple(36f, "Anti platelet", "° Clopidogrel 75 mg OD"),
            Triple(48f, "therapy", "° Cilostazol 100 mg BID"),
            Triple(60f, "", "0 Triflusal 300 mg BID"),
            Triple(72f, "Severe HPN", "If SBP >220 or DBP >120 mmHg, then lower the BP by 15%"),
            Triple(84f, "", "within the first 24 hours"))
        lines.forEach { (y, a, b) -> if (a.isNotEmpty()) put(a, 0f, y); put(b, 200f, y) }
        val flat = "Stroke care\n" + lines.joinToString("\n") { (_, a, b) -> listOf(a, b).filter { it.isNotEmpty() }.joinToString(" ") } + "\nNext section"
        val rebuilt = PdfTables.rebuild(flat, gs)
        check("long table rebuilt", rebuilt != null, flat)
        val ai = AnswerKit.readable(rebuilt!!)
        check("wrapped label and bullets in one row", ai.contains("| Treatment: Anti platelet therapy | Recommendation: Clopidogrel 75 mg OD; Cilostazol 100 mg BID; Triflusal 300 mg BID |"), ai)
        check("wrapped text stays in its row", ai.contains("| Treatment: Severe HPN | Recommendation: If SBP >220 or DBP >120 mmHg, then lower the BP by 15% within the first 24 hours |"), ai)
        check("a row keeps its ranges as written", ai.contains("Aspirin within 24-48 hours after stroke onset is recommended (but delayed until 24 hours after IV alteplase)"), ai)
        check("a row's range label kept", AnswerKit.readable("| Weight (kg): 10-20 kg | Hourly: 40 mL |") == "| Weight (kg): 10-20 kg | Hourly: 40 mL |")
        check("text around kept", ai.startsWith("Stroke care\n") && ai.endsWith("\nNext section"), ai)
    }

    @Test fun bookWordsCopiesTheBooksLines() = runBlocking {
        val stroke = Src("IM Platinum", "p.", 617, "Acute ischemic stroke. Aspirin within 24-48 hours after stroke onset is recommended " +
            "(but generally delayed until 24 hours later from those given IV alteplase). Anti platelet ° Clopidogrel 75 mg OD therapy ° Cilostazol 100 mg BID " +
            "0 Triflusal 300 mg BID. Dual antiplatelet therapy within 24 hours and continued up to 21 days.", ref = "s")
        val other = Src("Peds", "p.", 12, "Fever in children. Paracetamol 15 mg/kg every 6 hours.", ref = "p")
        val q = "When should aspirin be given in ischemic stroke and what antiplatelet doses are used?"
        check("a number question", AnswerKit.numberQuestion(q) && !AnswerKit.numberQuestion("dose for a 20 kg child") && !AnswerKit.numberQuestion("What is leprosy?"))
        val lines = AnswerKit.bookLines(q, listOf(stroke, other), 900)
        check("lines are cleaned", lines.any { it.second.contains("within 24 to 48 hours") } && lines.any { it.second.startsWith("- Clopidogrel 75 mg OD") }, lines)
        val prompts = ArrayList<String>()
        val pick = { k: String -> "S" + (lines.indexOfFirst { it.second.contains(k) } + 1) }
        val v = V()
        AnswerFlow({ p, _, t, _, on -> prompts += p
            on(when {
                p.startsWith("Pick the lines") -> "SUMMARY: Aspirin is given within 248 to 488 hours; Clopidogral 750 mg OD is an option.\nPICK: ${pick("Clopidogrel")}, ${pick("Aspirin within")}, ${pick("Cilostazol")}"
                p.contains("follow-up") -> ""
                else -> "should not be used"
            }); false
        }).write(Ask(q, q, null, null, "detailed", "strict", false, 900, 900, 5400), listOf(stroke, other), emptyList(), v)
        check("no AI-written body", prompts.none { it.contains("should not be used") } && !v.text.contains("should not be used"), v.text)
        check("book lines word for word, in the book's order", v.text.contains("**From your books, word for word:**\n- Aspirin within 24 to 48 hours after stroke onset is recommended (but generally delayed until 24 hours later from those given IV alteplase). [1]\n- Clopidogrel 75 mg OD therapy [1]\n- Cilostazol 100 mg BID [1]"), v.text)
        check("summary fixed to the page", v.text.startsWith("Aspirin is given within 24 to 48 hours; Clopidogrel 75 mg OD is an option [1]."), v.text)
        check("no double-check rewrite", prompts.none { it.startsWith("You are checking a DRAFT") })
        // the AI doesn't pick in the asked form: answered as usual
        val v2 = V()
        AnswerFlow({ p, _, _, _, on -> on(if (p.startsWith("Pick the lines")) "I think aspirin." else if (p.contains("follow-up")) "" else "Aspirin within 24 to 48 hours [1]."); false })
            .write(Ask(q, q, null, null, "quick", "strict", false, 900, 900, 5400), listOf(stroke), emptyList(), v2)
        check("fallback to a written answer", v2.text.startsWith("Aspirin within 24 to 48 hours [1]") && !v2.text.contains("word for word"), v2.text)
        // Settings → Book words off
        val ps3 = ArrayList<String>()
        AnswerFlow({ p, _, _, _, on -> ps3 += p; on(if (p.contains("follow-up")) "" else "Aspirin within 24 to 48 hours [1]."); false })
            .write(Ask(q, q, null, null, "quick", "strict", false, 900, 900, 5400, bookWords = false), listOf(stroke), emptyList(), V())
        check("off: no picking", ps3.none { it.startsWith("Pick the lines") })
        check("the page reaches the AI cleaned", ps3.any { it.contains("within 24 to 48 hours") && it.contains("- Clopidogrel 75 mg OD") })
    }

    @Test fun aCitationOpensTheBooksSentence() {
        val line = "Give aspirin within 24 to 48 hours [1]. Clopidogrel 75 mg once daily is an option [2], or cilostazol [2]."
        check("part for [1]", AnswerKit.citedPart(line, 1) == "Give aspirin within 24 to 48 hours", AnswerKit.citedPart(line, 1))
        check("part for [2]", AnswerKit.citedPart(line, 2) == "Clopidogrel 75 mg once daily is an option", AnswerKit.citedPart(line, 2))
        check("part in a bullet", AnswerKit.citedPart("- **Dose:** Clopidogrel 75 mg OD [1, 2]", 2) == "Dose: Clopidogrel 75 mg OD", AnswerKit.citedPart("- **Dose:** Clopidogrel 75 mg OD [1, 2]", 2))
        val page = "[Stroke › Treatment] Acute ischemic stroke. Aspirin within 24-48 hours after stroke onset is recommended. " +
            "Anti platelet ° Clopidogrel 75 mg OD therapy ° Cilostazol 100 mg BID\n| Drug: Triflusal | Dose: 300 mg BID |"
        check("sentence for aspirin", AnswerKit.bookSentence("Give aspirin within 24 to 48 hours", page) == "Aspirin within 24 to 48 hours after stroke onset is recommended.", AnswerKit.bookSentence("Give aspirin within 24 to 48 hours", page))
        check("list item for clopidogrel", AnswerKit.bookSentence("Clopidogrel 75 mg once daily is an option", page) == "- Clopidogrel 75 mg OD therapy", AnswerKit.bookSentence("Clopidogrel 75 mg once daily is an option", page))
        check("table row as a line", AnswerKit.bookSentence("Triflusal 300 mg twice daily", page) == "Drug: Triflusal · Dose: 300 mg BID", AnswerKit.bookSentence("Triflusal 300 mg twice daily", page))
        check("nothing alike: none", AnswerKit.bookSentence("Paracetamol for fever", page) == null)
        check("terms to mark", AnswerKit.markTerms("Clopidogrel 75 mg OD therapy").containsAll(listOf("clopidogrel", "75")))
    }

    @Test fun misspeltTermsAreRespelled() {
        check("word list loads", (AnswerKit.english?.size ?: 0) > 50000)
        val src = "Aspirin within 24-48 hours after stroke onset (delayed until 24 hours in those given IV alteplase). Clopidogrel 75 mg OD, " +
            "Cilostazol 100 mg BID. Methylprednisolone for the chance of relapse. Hemorrhagic transformation."
        val ans = "- Clopidogral 750 mg OD or Cilostzaol 100 mg BID [1].\n- Hold aspirin for 24 hours after altepase [1].\n" +
            "- Hemorrhagic transformation may change the plan [1].\n- Labetalol or nicardipine if BP is high; prednisone is not used [1]."
        val g = AnswerKit.guard(ans, listOf(src), "management of ischemik stroke")
        check("drug names respelled", g.contains("Clopidogrel 75 mg OD or Cilostazol 100 mg BID") && g.contains("after alteplase"), g)
        check("a real word is never changed", g.contains("may change the plan"), g)
        check("names not on the page stay", g.contains("Labetalol or nicardipine") && g.contains("prednisone"), g)
        check("note counts both", g.contains("Corrected 1 number and 3 words the AI mistyped"), g)
        check("a word the question uses is kept", AnswerKit.guard("- ischemik stroke [1].", listOf("ischemic stroke"), "ischemik stroke").contains("ischemik"))
        check("two letters off is left alone", AnswerKit.respell("prednisone", mapOf("prednisolone" to "prednisolone")) == null)
        check("unclear: two page words fit", AnswerKit.respell("Cefazolin", mapOf("cefazolim" to "cefazolim", "cefazolix" to "cefazolix")) == null)
        check("English endings", AnswerKit.isEnglish("stopped") && AnswerKit.isEnglish("recommended") && AnswerKit.isEnglish("treatments") && !AnswerKit.isEnglish("clopidogral"))
    }

    @Test fun sixMoreCalculators() {
        fun run(name: String, v: Map<String, String>) = Calc.shown(Calc.CALCULATORS.first { it.name == name }.run(v))
        fun has(r: String, vararg s: String) = check(s.first(), s.all { r.contains(it) }, r)
        has(run("Burns: rule of nines", (0..7).associate { "b$it" to if (it == 0 || it == 3) "Yes" else "No" }), "**27%**", "IV fluids")
        has(run("Corrected phenytoin", mapOf("l" to "8", "a" to "2", "k" to "No")), "**16 mg/L**", "usual range")
        has(run("Corrected phenytoin", mapOf("l" to "8", "a" to "2", "k" to "Yes")), "**26.7 mg/L**", "toxicity")
        has(run("Glucose infusion rate", mapOf("d" to "10", "r" to "5", "w" to "3")), "**2.8 mg/kg/min**", "low")
        has(run("Packed red cells to give", mapOf("w" to "10", "hb" to "7", "t" to "10")), "**120 mL**", "12 mL/kg", "estimate")
        has(run("RCRI (surgery heart risk)", (0..5).associate { "r$it" to if (it < 2) "Yes" else "No" }), "= **2**", "class III")
        has(run("Speed, distance and time", mapOf("m" to "Speed from distance and time", "x" to "120", "y" to "2")), "**60 per unit of time**")
        has(run("Speed, distance and time", mapOf("m" to "Time from distance and speed", "x" to "150", "y" to "60")), "**2.5**")
        check("every calculator has a group", Calc.CALCULATORS.none { Calc.group(it) == "Other" }, Calc.CALCULATORS.filter { Calc.group(it) == "Other" }.map { it.name }.toString())
        check("every calculator waits for its values", Calc.CALCULATORS.all { c -> runCatching { c.run(emptyMap()) }.getOrNull()?.isEmpty() == true })
    }

    @Test fun eightMoreCalculators() {
        fun run(name: String, v: Map<String, String>) = Calc.shown(Calc.CALCULATORS.first { it.name == name }.run(v))
        fun has(r: String, vararg s: String) = check(s.first(), s.all { r.contains(it) }, r)
        has(run("Shock index", mapOf("hr" to "120", "bp" to "100")), "= **1.2**", "shock")
        has(run("IV drip rate", mapOf("v" to "1000", "h" to "8", "d" to "20")), "**125 mL/hr**", "**42 gtt/min**")
        has(run("Infusion rate (mcg/kg/min)", mapOf("d" to "5", "w" to "70", "mg" to "400", "ml" to "250")), "**1,600 mcg/mL**", "**13.13 mL/hr**")
        has(run("Mentzer index", mapOf("mcv" to "65", "rbc" to "6")), "**10.8**", "thalassaemia")
        has(run("PaO₂/FiO₂ ratio", mapOf("p" to "90", "f" to "60")), "= **150**", "moderate")
        has(run("Maddrey DF", mapOf("pt" to "20", "c" to "12", "b" to "5", "bu" to "mg/dL")), "**41.8**", "severe")
        has(run("ROSIER (stroke)", (0..6).associate { "r$it" to if (it in setOf(2, 3, 5)) "Yes" else "No" }), "= **3**", "stroke likely")
        has(run("Exam score needed", mapOf("c" to "80", "w" to "40", "t" to "85")), "**92.5%**")
        has(run("Exam score needed", mapOf("c" to "60", "w" to "20", "t" to "90")), "can't be reached")
        check("every calculator has a group", Calc.CALCULATORS.none { Calc.group(it) == "Other" }, Calc.CALCULATORS.filter { Calc.group(it) == "Other" }.map { it.name }.toString())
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
        check("general set", Calc.CALCULATORS.count { !Calc.isMedical(it) } == 9)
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
}
