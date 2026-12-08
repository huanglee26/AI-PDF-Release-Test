package com.makitian.aipdf

/**
 * A small made-up medical library and 30 questions with the pages that answer them, for the search check.
 * It has the traps real books have: contents, index and reference pages full of the same words, the same topic in two
 * books, and questions asked in other words ("heart attack" for myocardial infarction).
 */
object SampleLibrary {
    data class Page(val chapter: String, val section: String, val text: String)
    data class Book(val name: String, val pages: List<Page>)

    val BOOKS = listOf(
        Book("Pediatric Handbook", listOf(
            Page("Contents", "", "Contents. Fever in children .......... 2. Dehydration and fluids .......... 3. Dengue in children .......... 4. " +
                "Pneumonia .......... 5. Asthma .......... 6. Febrile seizures .......... 7. Index .......... 8."),
            Page("Fever", "Assessment", "Fever in children. Fever is a temperature of 38.0 C or higher. In infants younger than 3 months, any fever needs a full " +
                "assessment because serious bacterial infection is more common. Look for a focus in the ears, throat, chest, urine and skin. " +
                "Paracetamol may be given for comfort, not to prevent seizures. Sponging with cold water is not recommended because it causes shivering " +
                "and makes the child more uncomfortable. Encourage oral fluids and light clothing."),
            Page("Dehydration and fluids", "Maintenance fluids", "Maintenance fluids. Daily maintenance fluid follows the Holliday-Segar method: 100 mL/kg for " +
                "the first 10 kg, 50 mL/kg for the next 10 kg, and 20 mL/kg for each kilogram above 20 kg. The hourly rate uses the 4-2-1 rule: 4 mL/kg/h " +
                "for the first 10 kg, 2 mL/kg/h for the next 10 kg and 1 mL/kg/h after that. Assess dehydration by the child's mental state, sunken eyes, " +
                "thirst and a slow skin pinch. Severe dehydration needs 20 mL/kg of isotonic fluid as a bolus, repeated if signs of shock persist."),
            Page("Dengue in children", "When to admit", "Dengue in children. Most children with dengue recover at home with oral fluids and rest. Admit a child " +
                "with warning signs: abdominal pain, persistent vomiting, bleeding from the gums, lethargy, or a rising hematocrit with falling platelets. " +
                "Avoid ibuprofen and aspirin. The phases of the illness are described in the Infectious Diseases book."),
            Page("Pneumonia", "Treatment", "Community-acquired pneumonia. Fast breathing and chest indrawing are the key signs. For a child who can take oral " +
                "medicine, oral amoxicillin is the first-line treatment. Severe pneumonia with hypoxia needs admission, oxygen and intravenous ampicillin " +
                "with gentamicin. Review the child after 48 hours and change the antibiotic if there is no improvement."),
            Page("Asthma", "Acute attack", "Acute asthma. Give inhaled salbutamol by spacer, up to 10 puffs every 20 minutes in the first hour. Add oral " +
                "prednisolone 1 to 2 mg/kg once daily for 3 days. Signs of a life-threatening attack are a silent chest, cyanosis, exhaustion and " +
                "confusion; these children need oxygen and urgent senior review."),
            Page("Febrile seizures", "Management", "Febrile seizures. A simple febrile seizure is generalized, lasts less than 15 minutes and does not recur " +
                "within 24 hours. Place the child on the side and time the seizure. If it lasts more than 5 minutes, give buccal midazolam or rectal " +
                "diazepam. Reassure the parents that simple febrile seizures do not cause brain damage or epilepsy."),
            Page("Index", "", "Index. Amoxicillin, 5. Asthma, 6. Dehydration, 3. Dengue, 4. Diazepam, 7. Fever, 2, 7. Fluids, maintenance, 3. " +
                "Holliday-Segar, 3. Midazolam, 7. Paracetamol, 2. Pneumonia, 5. Prednisolone, 6. Salbutamol, 6. Seizure, febrile, 7. Warning signs, 4."),
        )),
        Book("Adult Medicine Notes", listOf(
            Page("Contents", "", "Contents. Myocardial infarction .......... 2. Heart failure .......... 3. Hypertension .......... 4. " +
                "Diabetes .......... 5. Sepsis .......... 6. References .......... 7."),
            Page("Acute coronary syndrome", "Myocardial infarction", "Myocardial infarction. Typical chest pain is heavy, lasts more than 20 minutes and may " +
                "spread to the left arm or jaw. Give aspirin 300 mg chewed as soon as possible unless the patient is allergic. Record a 12-lead ECG within " +
                "10 minutes. ST elevation needs reperfusion: primary PCI within 120 minutes, or fibrinolysis when PCI is not available."),
            Page("Heart failure", "Management", "Heart failure. Breathlessness, ankle swelling and a raised jugular venous pressure suggest heart failure. " +
                "Loop diuretics such as furosemide relieve congestion. Long-term treatment that improves survival includes an ACE inhibitor, a beta " +
                "blocker, a mineralocorticoid antagonist and an SGLT2 inhibitor."),
            Page("Hypertension", "Diagnosis and treatment", "Hypertension. Confirm a clinic reading of 140/90 mmHg or more with home or ambulatory " +
                "monitoring. First-line drugs are an ACE inhibitor or ARB, a calcium channel blocker, or a thiazide-like diuretic. Lifestyle advice " +
                "includes less salt, weight loss, less alcohol and regular exercise."),
            Page("Diabetes", "Diagnosis", "Type 2 diabetes. The diagnosis is made with a fasting plasma glucose of 7.0 mmol/L or more, an HbA1c of 6.5% or " +
                "more, or a random glucose of 11.1 mmol/L with symptoms. Metformin is the usual first drug. Check the feet, eyes and kidneys every year."),
            Page("Sepsis", "Initial care", "Sepsis. Suspect sepsis in a patient with infection and new organ dysfunction, such as confusion, low blood " +
                "pressure or fast breathing. Within the first hour take blood cultures, measure lactate, give broad-spectrum antibiotics and give " +
                "30 mL/kg of crystalloid for hypotension or a high lactate."),
            Page("References", "", "References. 1. Smith J, et al. Chest pain pathways. J Emerg Med. 2019;12:101-9. doi:10.1000/jem.2019.1 " +
                "2. Cruz A, et al. Heart failure therapy and survival. Eur Heart J. 2021;42:3599-726. 3. Reyes M, et al. Sepsis bundles and fluids in " +
                "practice. Crit Care. 2020;24:55. 4. Lim K, et al. Hypertension targets and first-line drugs. Lancet. 2018;391:201-12. PMID 29000000. " +
                "5. Tan P, et al. Myocardial infarction care: aspirin and reperfusion. N Engl J Med. 2022;386:1-10. 6. Uy R, et al. HbA1c for diabetes " +
                "diagnosis. Diabetes Care. 2017;40:1-8."),
        )),
        Book("Pharmacology Pocket", listOf(
            Page("Analgesics", "Paracetamol", "Paracetamol (acetaminophen). The oral dose for children is 15 mg/kg every 4 to 6 hours, with no more than 4 " +
                "doses in 24 hours. The adult dose is 500 mg to 1 g every 4 to 6 hours, up to 4 g a day. Overdose damages the liver and is treated with " +
                "acetylcysteine."),
            Page("Antibiotics", "Amoxicillin", "Amoxicillin. For pneumonia in children the oral dose is 40 to 45 mg/kg twice daily for 5 days. For adults the " +
                "usual dose is 500 mg three times daily. A rash is common in patients with glandular fever who take amoxicillin."),
            Page("Respiratory drugs", "Salbutamol", "Salbutamol. A short-acting beta-2 agonist that relaxes the airways within minutes. Inhaled 100 microgram " +
                "puffs by spacer, or nebulised 2.5 to 5 mg. Side effects are tremor, a fast heart rate and low potassium."),
            Page("Cardiovascular drugs", "Aspirin", "Aspirin. An antiplatelet drug used after a heart attack and to prevent stroke. Do not give aspirin to " +
                "children under 16 because of the risk of Reye syndrome, a rare illness that harms the liver and brain. Stomach bleeding is the main risk."),
            Page("Cardiovascular drugs", "Furosemide", "Furosemide. A loop diuretic that removes fluid quickly in pulmonary oedema. Watch potassium, sodium " +
                "and kidney function. Large intravenous doses given fast can cause deafness."),
            Page("Diabetes drugs", "Metformin", "Metformin. The first choice for type 2 diabetes. Start with a low dose taken with food to reduce stomach " +
                "upset. Stop it when kidney function is badly reduced, during a severe illness with dehydration, or before contrast dye."),
            Page("Index", "", "Index. Acetylcysteine, 1. Amoxicillin, 2. Aspirin, 4. Diuretics, 5. Furosemide, 5. Metformin, 6. Paracetamol, 1. " +
                "Pneumonia, 2. Reye syndrome, 4. Salbutamol, 3. Side effects, 3, 4, 5. Stroke, 4. Dose, children, 1, 2."),
        )),
        Book("Infectious Diseases", listOf(
            Page("Dengue", "Phases of illness", "Dengue fever has three phases. The febrile phase lasts 2 to 7 days with high fever, headache and body " +
                "pains. The critical phase comes as the fever falls, around days 3 to 7, when plasma leakage can lead to shock. The recovery phase " +
                "follows, when the leaked fluid returns to the circulation."),
            Page("Dengue", "Warning signs and fluids", "Warning signs of severe dengue: abdominal pain or tenderness, persistent vomiting, fluid " +
                "accumulation, mucosal bleeding, lethargy or restlessness, liver enlargement, and a rise in hematocrit with a rapid fall in platelets. " +
                "Patients with warning signs need intravenous isotonic fluid starting at 5 to 7 mL/kg/h, adjusted to the clinical response."),
            Page("Tuberculosis", "Diagnosis", "Tuberculosis. Suspect TB in a cough lasting more than two weeks with fever, night sweats or weight loss. " +
                "Send sputum for a rapid molecular test such as Xpert MTB/RIF, which also detects rifampicin resistance. A chest X-ray supports the " +
                "diagnosis."),
            Page("Tuberculosis", "Treatment", "Drug-susceptible TB is treated for 6 months: 2 months of isoniazid, rifampicin, pyrazinamide and " +
                "ethambutol, then 4 months of isoniazid and rifampicin. Give pyridoxine to prevent nerve damage from isoniazid."),
            Page("Tuberculosis", "MDR-TB and household contacts", "Multidrug-resistant TB is resistant to at least isoniazid and rifampicin. Household " +
                "contacts of a person with MDR-TB should be screened for symptoms and with a chest X-ray. Children under five who live with the " +
                "patient are at the highest risk of active disease."),
            Page("Malaria", "Diagnosis and treatment", "Malaria. Fever after travel to an endemic area is malaria until proven otherwise. Confirm it " +
                "with a blood smear or a rapid test. Uncomplicated falciparum malaria is treated with an artemisinin combination; severe malaria " +
                "needs intravenous artesunate."),
            Page("References", "", "References. 1. Garcia L, et al. Dengue warning signs and fluids. Lancet Infect Dis. 2020;20:1-9. doi:10.1000/lid.20 " +
                "2. Ong T, et al. Tuberculosis treatment for 6 months. Clin Infect Dis. 2019;68:10-8. 3. Santos B, et al. MDR-TB in household contacts. " +
                "Int J Tuberc Lung Dis. 2021;25:400-7. PMID 31000000. 4. Lee H, et al. Severe malaria and artesunate. Malar J. 2018;17:22."),
        )),
        Book("Nursing Procedures", listOf(
            Page("Assessment", "Vital signs", "Taking vital signs. Count the respiratory rate for a full minute without telling the patient. Normal adult " +
                "values: pulse 60 to 100 per minute, respiratory rate 12 to 20 per minute, temperature 36.5 to 37.5 C."),
            Page("Procedures", "Peripheral IV cannula", "Inserting a peripheral IV cannula. Explain the procedure, clean your hands and wear gloves. Apply a " +
                "tourniquet, choose a straight vein on the forearm and clean the skin with chlorhexidine. Insert the cannula at 15 to 30 degrees, watch " +
                "for flashback, advance the plastic sheath and remove the needle."),
            Page("Procedures", "Oxygen therapy", "Oxygen therapy. Aim for an oxygen saturation of 94 to 98 percent in most patients and 88 to 92 percent in " +
                "those at risk of carbon dioxide retention, such as COPD. A nasal cannula gives 1 to 4 L/min; a non-rebreather mask with a reservoir " +
                "gives 15 L/min."),
            Page("Procedures", "Wound care", "Wound dressing. Clean from the cleanest area outward with normal saline. Keep the wound moist but not wet. " +
                "Signs of infection are spreading redness, warmth, pus, increasing pain and fever."),
            Page("Procedures", "Blood transfusion", "Blood transfusion. Two staff check the patient's identity and the blood unit at the bedside. Take " +
                "baseline vital signs, then again 15 minutes after starting. Stop the transfusion at once if fever, rash, breathlessness or back pain " +
                "appear, keep the line open with saline and call the doctor."),
        )),
    )

    private fun p(q: String, vararg a: Pair<String, Int>) = SearchKit.Probe(q, a.toList())

    val PROBES = listOf(
        p("What is the dose of paracetamol for children?", "Pharmacology Pocket" to 1),
        p("maintenance fluids for a 25 kg child", "Pediatric Handbook" to 3),
        p("warning signs of severe dengue", "Infectious Diseases" to 2, "Pediatric Handbook" to 4),
        p("first drug to give for a heart attack", "Adult Medicine Notes" to 2, "Pharmacology Pocket" to 4),
        p("treatment of pneumonia in children", "Pediatric Handbook" to 5, "Pharmacology Pocket" to 2),
        p("how long is TB treatment", "Infectious Diseases" to 4),
        p("test for rifampicin resistance", "Infectious Diseases" to 3),
        p("which household contacts of MDR-TB patients are at highest risk", "Infectious Diseases" to 5),
        p("phases of dengue", "Infectious Diseases" to 1),
        p("febrile seizure lasting more than 5 minutes what to give", "Pediatric Handbook" to 7),
        p("prednisolone dose in acute asthma", "Pediatric Handbook" to 6),
        p("salbutamol side effects", "Pharmacology Pocket" to 3),
        p("normal respiratory rate in adults", "Nursing Procedures" to 1),
        p("angle for inserting an IV cannula", "Nursing Procedures" to 2),
        p("target oxygen saturation in COPD", "Nursing Procedures" to 3),
        p("signs of wound infection", "Nursing Procedures" to 4),
        p("what to do if fever appears during a blood transfusion", "Nursing Procedures" to 5),
        p("HbA1c level for diagnosing diabetes", "Adult Medicine Notes" to 5),
        p("first-line drugs for high blood pressure", "Adult Medicine Notes" to 4),
        p("fluid bolus in sepsis", "Adult Medicine Notes" to 6),
        p("why should children not take aspirin", "Pharmacology Pocket" to 4),
        p("drugs that improve survival in heart failure", "Adult Medicine Notes" to 3),
        p("side effects of furosemide", "Pharmacology Pocket" to 5),
        p("when to stop metformin", "Pharmacology Pocket" to 6),
        p("treatment of severe malaria", "Infectious Diseases" to 6),
        p("IV fluid rate for dengue with warning signs", "Infectious Diseases" to 2),
        p("can I sponge a child with fever", "Pediatric Handbook" to 2),
        p("amoxicillin dose for adults", "Pharmacology Pocket" to 2),
        p("how do you assess dehydration in a child", "Pediatric Handbook" to 3),
        p("lung infection antibiotic for kids who can swallow tablets", "Pediatric Handbook" to 5, "Pharmacology Pocket" to 2),
    )

    /** The section title of a page, as the app makes it from a book's contents. */
    fun label(pg: Page) = listOf(pg.chapter, pg.section).filter { it.isNotBlank() }.joinToString(" › ")
}
