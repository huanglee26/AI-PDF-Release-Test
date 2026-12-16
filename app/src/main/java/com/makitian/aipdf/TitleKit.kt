package com.makitian.aipdf

/**
 * Short book titles from long file names ("[Robbins Pathology] Vinay Kumar, … - Robbins & Cotran Pathologic Basis of Disease
 * (2020, Elsevier) - libgen.li" → "Robbins & Cotran Pathologic Basis of Disease"), and splitting a book into equal parts.
 * Shared by the phone and PC apps.
 */
object TitleKit {
    private val JUNK = Regex("(?i)\\b(?:libgen(?:\\.[a-z]+)?|lib\\.gen|z-?lib(?:rary)?(?:\\.[a-z]+)?|b-ok\\.[a-z]+|dokumen\\.pub|epdf\\.pub|vdoc\\.pub|pdfcoffee(?:\\.com)?|" +
        "pdfdrive(?:\\.com)?|ebook3000|ebooksclub|www\\.[a-z0-9.-]+|true pdf|retail|ocr(?:ed)?|scan(?:ned)?|compressed|watermarked)\\b")
    private val FUNCTION = setOf("of", "and", "the", "in", "for", "to", "with", "on", "a", "an", "de", "der", "y", "et", "at", "by", "from", "into")
    private val WORD = Regex("[\\p{L}\\p{N}'’]+")

    /** A short title for a book: from the title stored in the file when it's a real one, else from the file name. */
    fun suggest(fileName: String, meta: String? = null): String {
        val fromName = clean(fileName)
        val m = meta?.let { clean(it) }?.takeIf { goodMeta(it, fromName) }
        return shorten(m ?: fromName).ifBlank { fileName.substringBeforeLast('.').trim() }
    }

    private fun goodMeta(m: String, fromName: String): Boolean {
        if (m.length !in 4..150 || m.none { it.isLetter() }) return false
        if (Regex("(?i)untitled|microsoft|\\.(?:docx?|pdf|indd|qxd|tex|dvi)\\b|^(?:title|book|cover|document|print|pdf)$|^[a-z0-9_-]+$").containsMatchIn(m)) return false
        val nameWords = WORD.findAll(fromName.lowercase()).map { it.value }.filter { it.length >= 4 }.toSet()
        // a stored title that has nothing in common with the file name is often the wrong one (a chapter, a template)
        return nameWords.size < 2 || WORD.findAll(m.lowercase()).any { it.value in nameWords }
    }

    /** The file name without tags, site names, ids, page ranges, year/publisher, and author lists. */
    fun clean(raw: String): String {
        var s = raw.trim().replace(Regex("(?i)\\.(pdf|epub|docx?|txt)$"), "").replace(Regex("\\s*\\(\\d{1,2}\\)$"), "")
        // a name with no spaces uses - or _ between words
        if (!s.contains(' ')) s = s.replace('_', ' ').replace(Regex("(?<=[\\p{L}\\p{N}])-(?=[\\p{L}\\p{N}])"), " ")
        s = s.replace('_', ' ')
            .replace(Regex("^\\d{5,}\\s*[-_ ]\\s*"), "")                       // 549966496-Textbook…
            .replace(Regex("\\[[^\\]]*\\]|\\{[^}]*\\}"), " ")                       // [Robbins Pathology]
            .replace(Regex("\\(([^()]*)\\)")) { m ->                             // (2020, Elsevier), (z-lib.org); keep (Vol. 1)
                val inside = m.groupValues[1]
                if (Regex("\\b(?:1[89]|20)\\d\\d\\b").containsMatchIn(inside) || JUNK.containsMatchIn(inside) || inside.isBlank()) " " else m.value
            }
            .replace(Regex("(?i)\\s*\\bp(?:p|ages?)?\\.?\\s*\\d+\\s*[-–]\\s*\\d+\\s*$"), "")   // p631-730
            .replace(Regex("\\s*\\(\\d{1,2}\\)\\s*$"), "")                       // "(1)" from a second download
            .replace(JUNK, " ")
            .replace(Regex("\\s+"), " ").trim()
        // "Authors - Title" (or "Title - Author"): keep the parts that read like a title
        val parts = s.split(Regex("\\s+[-–—]\\s+|\\s+[-–—]$|^[-–—]\\s+")).map { it.trim(' ', ',', ';', '.', '-') }.filter { it.isNotBlank() }
        val keep = parts.filterNot(::authors).ifEmpty { parts }
        return keep.joinToString(" - ").replace(Regex("\\s+"), " ").trim(' ', ',', ';', '-', '–', '.')
    }

    /** "Vinay Kumar, Abul Abbas, Jon Aster" or "John E. Hall": names, not a title. */
    private fun authors(p: String): Boolean {
        val w = p.split(Regex("[\\s,&]+")).filter { it.isNotBlank() }
        if (w.isEmpty() || w.size > 14 || p.any(Char::isDigit)) return false
        if (w.any { it.lowercase().trim('.', ',') in FUNCTION || it.lowercase() in setOf("textbook", "handbook", "manual", "guide", "principles", "essentials") }) return false
        if (!w.all { it.first().isUpperCase() }) return false
        return p.contains(',') || w.size <= 4 && w.any { Regex("^\\p{Lu}\\.$").matches(it) || it.length >= 2 } && w.size >= 2
    }

    /** At most about 80 characters: a long subtitle after ":" goes first, then whole words at the end. */
    private fun shorten(t: String, max: Int = 80): String {
        var s = t.trim()
        if (s.length > 60 && s.contains(':')) s = s.substringBefore(':').trim()
        if (s.length > max) s = s.take(max).substringBeforeLast(' ').trim(' ', ',', ';', '-', '–', ':')
        return s
    }

    /** A name a file can have on any system. */
    fun safeFile(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), " ").replace(Regex("\\s+"), " ").trim().take(120).ifBlank { "Book" }

    /** Pages 1…[count] in parts of [per] pages: 1–100, 101–200, … */
    fun parts(count: Int, per: Int): List<IntRange> =
        if (count <= 0 || per <= 0) emptyList() else (1..count step per).map { a -> a..minOf(a + per - 1, count) }

    fun partName(title: String, r: IntRange) = safeFile("$title p${r.first}-${r.last}")

    /** For the AI, when one is loaded: the title from the file name and the first pages. */
    fun aiPrompt(fileName: String, firstPages: String) =
        "Below are a book's file name and the text of its first pages. Reply with the book's title only, with the edition if it is shown " +
            "(for example: Nelson Textbook of Pediatrics, 21st edition). No authors, publisher or year. At most 12 words, one line.\n\n" +
            "File name: $fileName\n\nFirst pages:\n${firstPages.take(1500)}"

    fun parseAi(out: String): String? = out.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }
        ?.replace(Regex("(?i)^(?:the )?(?:book(?:'s)? )?title\\s*(?:is)?\\s*[:\\-]\\s*"), "")
        ?.trim('*', '"', '“', '”', '\'', '`', '.', ' ')
        ?.takeIf { it.length in 3..120 && it.any(Char::isLetter) && !it.contains("I can", true) && !it.contains("sorry", true) }
}

/**
 * A book's indexed text as one Markdown file for an online AI (Claude, ChatGPT, Gemini…): every page labelled with the book and
 * page so the AI can cite it, section names kept, table rows as "a | b | c". Far smaller than the PDF. Pictures are not included.
 */
object AiText {
    /** One page: number, section name (or null), text, and the number printed on the page (0: not known). */
    class Page(val n: Int, val section: String?, val text: String, val printed: Int = 0)

    /** A book's pages cleaned for the export; [refs]: keep the reference lists. */
    fun ready(pages: List<Page>, offset: Int, refs: Boolean = true): List<Page> =
        BookText.tidy(pages, offset).let { if (refs) it else BookText.withoutReferences(it) }.filter { it.text.isNotBlank() }

    /** Roughly how many tokens (word pieces) an AI counts for this text. */
    fun tokens(text: String) = (text.length / 4.0).toInt()
    fun tokens(pages: List<Page>) = pages.sumOf { it.text.length + 40 } / 4

    fun file(title: String, unit: String, pages: List<Page>, part: String? = null): String = buildString {
        append("# ").append(title).append(part?.let { " ($it)" } ?: "").append("\n\n")
        append("_Text of this book as read by AI-PDF, for reading by an AI. Each page starts with \"## $title, $unit N\": ")
        append("cite those pages. Pictures and figures are not included; tables are written row by row with \" | \" between columns.")
        if (pages.any { it.printed > 0 && it.printed != it.n }) append(" The first number is the one printed in the book; the PDF page is in brackets.")
        append("_\n")
        var last: String? = null
        for (p in pages) {
            val body = p.text.trim()
            if (body.isEmpty()) continue
            append("\n## ").append(title).append(", ").append(unit).append(' ').append(if (p.printed > 0 && p.printed != p.n) "${p.printed} (PDF ${p.n})" else "${p.n}")
            if (p.section != null && p.section != last) append(" · ").append(p.section)
            last = p.section ?: last
            append("\n\n").append(body.replace(Regex("\n{3,}"), "\n\n")).append('\n')
        }
    }

    /** "about 85,000 tokens" in words people can use. */
    fun size(tokens: Int) = when {
        tokens < 1000 -> "under 1,000 tokens"
        else -> "about " + String.format(java.util.Locale.US, "%,d", (tokens + 500) / 1000 * 1000) + " tokens"
    }

    /** Splits a section label ("[Dengue › Treatment] text…") off the start of a page's text. */
    fun splitLabel(t: String): Pair<String?, String> {
        val m = Regex("^\\[([^\\]]{1,200})\\]\\s*").find(t) ?: return null to t
        return m.groupValues[1].trim() to t.substring(m.range.last + 1)
    }
}

/**
 * Works out a book's subject from its name and the text already read ("Medicine/Pediatrics"), without an AI model or internet,
 * so books from any place on the device can be shown in folders. Unclear books aren't guessed. Files are never moved.
 * Shared by the phone and PC apps.
 */
object SubjectKit {
    /** The folder of books that lie loose (not in a subfolder) and whose subject isn't clear. */
    const val LOOSE = "General"

    /** "folder: words in a title | words in the text". A word also matches its longer forms (pediatric, pediatrics); "=" means exactly this word. */
    private const val TABLE = """
Medicine/Pediatrics: pediatric, paediatric, neonat, child health, newborn | child, children, infant, newborn, neonat, adolescen, pediatric, paediatric, breastfe, immuniz, growth chart, developmental milestone, toddler, preterm, congenital, parents
Medicine/Internal Medicine: internal medicine, adult medicine, clinical medicine, medicine notes | heart failure, diabetes mellitus, type 2 diabetes, hypertension, cirrhosis, pneumonia, myocardial infarction, chronic kidney disease, copd, lupus, anemia, differential diagnosis, laboratory findings, sepsis, hba1c, rheumatoid, cushing
Medicine/Surgery: surgery, surgical, operative | surgery, surgical, incision, laparoscop, laparotomy, anastomos, resection, suture, postoperative, preoperative, hernia, appendic, wound, surgeon, abscess, drain, ligat
Medicine/Obstetrics and Gynecology: obstetric, gynecolog, gynaecolog, ob gyn, obgyn, midwif, maternal | pregnan, labor, delivery, fetal, fetus, uterine, uterus, cervix, cervical, postpartum, preeclampsia, placenta, cesarean, trimester, gestation, gynecolog, ovarian, menstrua, contracepti, vaginal
Medicine/Family and Community Medicine: family medicine, family practice, primary care, community medicine, public health, population health, preventive medicine, epidemiology, community health | primary care, family physician, public health, community health, screening, health promotion, epidemiolog, prevalence, incidence, vaccination, health care system, social determinants, prevention, outbreak, population health, health equity, biopsychosocial
Medicine/Psychiatry: psychiatr, dsm 5, dsm iv | psychiatr, schizophren, bipolar, major depressive, antipsychotic, antidepressant, delusion, hallucination, ssri, lithium, mental status examination, suicid, psychosis, dsm, anxiety disorder, mania
Medicine/Neurology: neurolog, neuroanatomy, neuroscience, stroke | neurolog, stroke, seizure, epilep, parkinson, multiple sclerosis, neuropathy, cranial nerve, cerebral, cortex, headache, migraine, brainstem, spinal cord, dementia, reflexes, cerebellar
Medicine/Cardiology: cardiolog, electrocardiogra, =ecg, =ekg, heart disease, cardiovascular | ecg, electrocardiogra, qrs, st segment, arrhythmia, atrial fibrillation, ventricular tachycardia, coronary, echocardiogra, murmur, myocardial, angina, ejection fraction, av block, mitral, aortic, p wave
Medicine/Infectious Diseases: infectious disease, tropical medicine, tuberculosis, antimicrobial, antibiotic guide, =hiv | infection, tuberculosis, hiv, malaria, dengue, antibiotic, antimicrobial, resistance, isoniazid, rifampicin, rifampin, sepsis, leptospirosis, typhoid, hepatitis, antiviral, incubation period, contacts
Medicine/Emergency and Critical Care: emergency medicine, critical care, intensive care, =icu, trauma, life support, =acls, =atls, toxicology | emergency department, resuscitat, trauma, airway, intubat, shock, cardiac arrest, mechanical ventilation, icu, vasopressor, triage, poison, overdose, glasgow coma, defibrillat, cpr, peep
Medicine/Radiology: radiolog, radiograph, ultrasound, ultrasonograph, =ct, =mri, medical imaging | radiograph, ct scan, mri, ultrasound, opacity, contrast, imaging, hyperintens, attenuation, radiolog, echogenic, lucen, axial, coronal, sagittal, t2 weighted
Medicine/Anesthesiology: anesthes, anaesthes | anesthes, anaesthes, propofol, sevoflurane, epidural, spinal block, neuromuscular block, laryngoscop, intubat, ketamine, succinylcholine, asa physical status, mac, nerve block, opioid
Medicine/Orthopedics: orthopedic, orthopaedic, fracture, musculoskeletal | fracture, orthoped, orthopaed, dislocation, femur, femoral, tibia, humerus, radius, fixation, cast, ligament, tendon, joint, arthroplasty, bone, meniscus
Medicine/Eye, Ear, Nose and Throat: ophthalmolog, otolaryngolog, otorhinolaryngolog, =ent, eye disease | retina, cornea, intraocular, glaucoma, cataract, visual acuity, conjunctiv, tympanic, otitis, hearing loss, sinusitis, nasal, larynx, tonsil, optic disc, vertigo
Medicine/Dermatology: dermatolog, skin disease | dermat, skin, papule, plaque, psoriasis, eczema, acne, vesicle, pruritus, melanoma, erythema, topical, epidermis, lesions, macule, scaling
Medicine/Oncology: oncolog, cancer, hematology | cancer, chemotherapy, tumor, tumour, metasta, carcinoma, radiotherapy, radiation therapy, lymphoma, leukemia, staging, malignan, survival, biopsy, oncolog
Medicine/Pathology: pathology, pathologic, histopathology | patholog, morphology, necrosis, neoplas, granuloma, inflammation, microscopic, histolog, lesion, fibrosis, infiltrat, carcinoma, pathogenesis, hyperplasia, dysplasia, infarct, amyloid
Medicine/Pharmacology: pharmacolog, pharmacy, pharmaceutic, drug handbook, drug guide, drugs, formulary | drug, pharmacokinetic, half life, adverse effect, side effect, contraindication, receptor, agonist, antagonist, inhibitor, mechanism of action, dosage, dose, bioavailability, toxicity, oral, indications, beta blocker
Medicine/Anatomy: anatomy, anatomical, histology, embryology | anatom, muscle, artery, nerve, vein, anterior, posterior, lateral, medial, ligament, bone, epithelium, superior, inferior, connective tissue, joint, cavity
Medicine/Physiology: physiology, physiological, anatomy and physiology, anatomy physiology | physiolog, muscle, blood, hormone, membrane, nervous system, neuron, cardiac output, kidney, secretion, blood pressure, skeletal, gland, homeostasis, stimul, reabsor, action potential, tissue
Medicine/Biochemistry: biochem, molecular biology, medical genetics | enzyme, substrate, glycolysis, amino acid, nad, atp, coenzyme, mitochondri, glucose, fatty acid, synthesis, phosphorylat, metabolism, dna, mrna, transcription, peptide
Medicine/Microbiology: microbiolog, bacteriology, virology, parasitology, mycology, immunology | bacteri, microorganism, microbial, virus, viral, gram negative, gram positive, pathogen, culture, fungi, fungal, parasit, antibod, antigen, toxin, colonies, staphylococc, agar
Medicine/Nursing: nursing, nurse, =nclex, patient care | nurse, nursing, nursing diagnosis, nursing intervention, care plan, client, patient teaching, patient safety, vital signs, catheter, bedside, sterile, hand hygiene, dressing, documentation, assess the
Medicine/Dentistry: dentist, dental, orthodont, oral surgery, endodont, periodont | dental, tooth, teeth, caries, gingiv, periodont, enamel, dentin, pulp, occlusion, molar, root canal, crown, mandib, plaque
Medicine/Laboratory Medicine: medical technology, clinical chemistry, hematology, medical laboratory, phlebotomy, blood bank, immunohematology, urinalysis, clinical laboratory | specimen, reagent, laboratory, analyzer, quality control, anticoagulant, plasma, serum, centrifug, absorbance, spectrophoto, blood smear, crossmatch, edta, reference range, calibrat, hemoglobin
Medicine/Nutrition: nutrition, dietetic, =diet | nutrient, nutrition, diet, dietary, vitamin, calorie, protein, carbohydrate, fats, fiber, food, minerals, iron, obesity, malnutrition, intake, meal
Science/Biology: biology, zoology, botany, ecology, genetics, evolution | species, organism, evolution, plant, animal, ecosystem, cell, gene, chromosome, dna, population, photosynthesis, natural selection, habitat, phylogen, leaves, predator
Science/Chemistry: chemistry, chemical | chemical, molecule, reaction, atom, ion, electron, bond, mole, acid, equilibrium, solution, oxidation, compound, alkene, carbon, aqueous, catalyst, orbital
Science/Physics: physics, mechanics, thermodynamics, electromagnet, quantum | velocity, acceleration, force, momentum, kinetic energy, magnetic field, electric field, newton, wavelength, voltage, friction, oscillat, wave, gravitational, joule, physics, torque, charge
Science/Astronomy and Earth Science: astronom, geology, earth science, meteorology, oceanography, geography | planet, star, galax, orbit, telescope, solar system, sun, light years, earth, moon, universe, geolog, rock, volcan, plate tectonic, sediment, atmosphere
Mathematics: mathematic, algebra, calculus, geometry, trigonometry, arithmetic, differential equation, =math | equation, solve, function, graph, derivative, integral, polynomial, theorem, fraction, exponent, slope, denominator, simplify, vector, matrix, variable, triangle, multiply
Statistics: statistic, biostatistic, probability | probability, sample, mean, standard deviation, hypothesis, confidence interval, p value, null hypothesis, random variable, normal distribution, variance, regression, median, data, histogram, binomial
Computer Science: programming, python, javascript, computer, software, algorithm, database, machine learning, data structures, networking, cybersecurity | code, program, software, computer, variable, string, algorithm, data, file, user, database, python, array, object, server, compile, input, loop, spreadsheet, click
Engineering: engineering, structural design, circuits, manufacturing, surveying, hydraulics | design, engineer, load, material, beam, manufactur, circuit, steel, stress, machine, concrete, voltage, control system, fabricat, tensile, process, 3d print
Law: =law, =laws, legal, jurisprudence, criminal procedure, constitutional, civil code, intellectual property, contracts, obligations, torts, bar exam | court, plaintiff, defendant, statute, shall, supreme court, contract, liability, law, petitioner, respondent, jurisdiction, legal, infringement, patent, copyright, republic act, article, civil code
Business/Accounting and Finance: accounting, auditing, accountancy, finance, financial, taxation, bookkeeping | asset, revenue, balance sheet, cash flow, expense, account, inventory, depreciation, income statement, debit, credit, financial statement, equity, investment, bond, interest rate, stock, net income
Business/Economics: economic, macroeconomic, microeconomic, econometric | demand, supply, price, market, inflation, gdp, economist, economic, equilibrium, monopoly, unemployment, trade, tax, consumer, elasticity, federal reserve, marginal, fiscal policy
Business/Management and Marketing: principles of management, business management, marketing, entrepreneur, business, human resource, leadership, organizational behavior | manager, customer, company, organization, marketing, business, employee, strategy, brand, entrepreneur, leadership, product, market research, competitive, team, startup, stakeholder, sales
Social Sciences/Psychology: psycholog, counseling, counselling, human behavior | psycholog, behavior, participants, memory, cognitive, personality, emotion, conditioning, perception, learning, freud, anxiety, motivation, mental, brain, researchers, attachment
Social Sciences/Sociology and Anthropology: sociolog, anthropolog, social work, culture and society | society, social, culture, cultural, sociolog, anthropolog, ethnograph, gender, race, inequality, kinship, norms, ethnic, indigenous, family, deviance, social class
Social Sciences/Politics and Government: political science, politics, government, public administration, international relations | government, political, congress, president, election, vote, voters, policy, democracy, party, constitution, federal, rights, citizens, legislat, senate, sovereign
History: history, historical, civilization | century, war, empire, king, colon, army, revolution, trade, slave, soldiers, british, treaty, independence, emperor, dynasty, conquest, slavery, troops
Humanities/Philosophy and Religion: philosoph, ethics, logic, theolog, religion, bible, theology | philosoph, moral, ethic, argument, plato, aristotle, kant, knowledge, virtue, truth, belief, metaphysic, god, reason, theology, scripture, epistemolog, utilitarian
Humanities/Language and Literature: literature, writing, grammar, composition, rhetoric, english, linguistic, language, poetry, novel, communication | writing, write, writer, reader, essay, paragraph, sentence, rhetorical, literary, language, poem, thesis, draft, grammar, author, genre, narrative, audience, word choice
Education: education, teaching, pedagogy, curriculum, college success, study skills, lesson plan, classroom | student, teacher, classroom, learning, curriculum, school, college, assessment, instruction, teaching, course, study, academic, campus, learner, exam
Research Methods: research method, research methodology, research design, thesis writing | research design, questionnaire, respondents, qualitative, quantitative, sampling, literature review, research question, data collection, variables, informed consent, interview, validity, reliability, methodology, study design
"""
    private class Subject(val folder: String, val title: List<String>, val text: List<String>)
    private val SUBJECTS: List<Subject> by lazy {
        fun words(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { if (it.startsWith("=")) " " + it.drop(1) + " " else " $it" }
        TABLE.lines().filter { it.isNotBlank() }.map { l -> val (f, r) = l.split(": ", limit = 2); val (a, b) = r.split(" | "); Subject(f, words(a), words(b)) }
    }
    val FOLDERS: List<String> get() = SUBJECTS.map { it.folder }

    private val OTHER = Regex("[^\\p{L}\\p{N}]+")
    private fun norm(t: String) = " " + t.lowercase().replace(OTHER, " ").trim() + " "

    /** The subject folder, its group when two subjects of one group are close ("Medicine"), or "" when it isn't clear. */
    fun guess(name: String, passages: List<String>): String {
        val ps = passages.filter { it.length > 40 }.map(::norm); val n = ps.size
        val nm = norm(name); val front = ps.take(3).joinToString(" ")
        val ranked = SUBJECTS.map { s ->
            // how often the subject's own words come up (the 8 most used; one word alone can't decide)
            val body = if (n == 0) 0.0 else s.text.map { w -> minOf(ps.count { w in it }.toDouble() / maxOf(n, 6), 0.3) / 0.3 }.sortedDescending().take(8).sum() / 8
            val hit = s.title.filter { it in nm }.maxOfOrNull { it.trim().length }
            s.folder to body + (if (hit != null) 0.5 + 0.02 * hit else if (s.title.any { it in front }) 0.12 else 0.0)
        }.sortedByDescending { it.second }
        val (best, next) = ranked
        if (best.second < 0.25) return ""
        // a short file needs a clearer lead than a whole book
        if (best.second >= next.second * (if (n >= 40) 1.15 else 1.25)) return best.first
        val group = best.first.substringBefore('/')
        return if ('/' in best.first && next.first.startsWith("$group/")) group else ""
    }

    /** The folder a book is shown in: yours if you chose one, else its own folder or its subject ([mode]: "off", "loose" or "all"). */
    fun shownIn(folder: String, subject: String?, yours: String?, mode: String): String = when {
        !yours.isNullOrBlank() -> yours
        subject.isNullOrBlank() || mode == "off" -> folder
        mode == "all" || folder == LOOSE -> subject
        else -> folder
    }

    /** " Medicine / Pedia " → "Medicine/Pedia" (null: nothing typed). */
    fun tidy(s: String): String? = s.split('/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/").ifEmpty { null }

    // ---------------- the folder filter: a tree you tick ----------------

    /** Every folder and the folders above it, in order: "Medicine", "Medicine/Pediatrics", "Law". */
    fun tree(folders: List<String>): List<String> = folders.flatMap { f -> val p = f.split('/'); (1..p.size).map { p.take(it).joinToString("/") } }
        .distinct().sortedBy { it.lowercase().replace('/', '\u0001') }
    /** The folders with books in [f]: itself and everything under it. */
    fun under(folders: Collection<String>, f: String): Set<String> = folders.filter { it == f || it.startsWith("$f/") }.toSet()
    /** Ticking a folder ticks everything in it; ticking it again clears it. */
    fun toggle(folders: Collection<String>, ticked: Set<String>, f: String): Set<String> { val u = under(folders, f); return if (ticked.containsAll(u)) ticked - u else ticked + u }
    /** What the filter button says: one folder's name, or how many are ticked (null: all books). */
    fun label(folders: List<String>, ticked: Set<String>): String? = if (ticked.isEmpty()) null else
        tree(folders).firstOrNull { under(folders, it) == ticked }?.substringAfterLast('/') ?: "${ticked.size} folders"
}

/**
 * Cleans a book's text as PDFs give it: dotted lines in contents lists, words cut at a line end ("can-cer"), page headers,
 * citation numbers on lines of their own. Used for the search index and for "Export text for an online AI". Shared by both apps.
 */
object BookText {
    private val LEADERS = Regex("\\uFFFD{3,}|(?:[.·] ?){6,}")
    /** "Introduction ........ 171" (often unreadable dots) → "Introduction … 171". */
    private fun leaders(t: String) = t.replace(LEADERS, " … ")
    /**
     * For the search index: only the unreadable ones, and not as dots. (Rows of dots are how a contents page is recognised and
     * moved down the results; a chapter's first page, with a small contents list above its introduction, must not be.)
     */
    fun dots(t: String) = if ('\uFFFD' in t) t.replace(UNREADABLE, " – ") else t
    private val UNREADABLE = Regex("\\uFFFD{3,}")

    /** Every word with its hyphens ("long-term"), as start and end. A plain loop: every word of every book goes through here, and a pattern is many times slower on a phone. */
    private inline fun eachWord(t: String, f: (Int, Int) -> Unit) {
        var i = 0; val n = t.length
        while (i < n) {
            if (!t[i].isLetter()) { i++; continue }
            var j = i + 1
            while (j < n && (t[j].isLetter() || t[j] == '-' && j + 1 < n && t[j + 1].isLetter())) j++
            f(i, j); i = j
        }
    }

    /** The words of one book, counted whole and with a hyphen, to tell "can-cer" (cut) from "long-term" (meant). */
    class Words {
        private val whole = HashMap<String, Int>()
        private val cut = HashMap<String, Int>()
        fun add(text: String) = eachWord(text) { a, b ->
            val w = text.substring(a, b).lowercase()
            when (w.count { it == '-' }) { 0 -> whole[w] = (whole[w] ?: 0) + 1; 1 -> cut[w] = (cut[w] ?: 0) + 1 }
        }
        /** Joins a cut word only when the book itself writes it as one word clearly more often. */
        fun mend(text: String): String {
            if ('-' !in text) return text
            val sb = StringBuilder(text.length)
            var done = 0
            eachWord(text) { a, b ->
                val h = text.indexOf('-', a)
                if (h in a until b && isCut(text.substring(a, b))) { sb.append(text, done, h); done = h + 1 }
            }
            return if (done == 0) text else sb.append(text, done, text.length).toString()
        }
        private fun isCut(w: String): Boolean {
            val p = w.lowercase().split('-')
            if (p.size != 2 || p[0].length < 2 || p[1].length < 2 || w.substringAfter('-').any { it.isUpperCase() }) return false
            val one = whole[p[0] + p[1]] ?: 0; val two = cut[w.lowercase()] ?: 0
            // a half that is no word of its own ("liative") needs less proof than two real words ("non-cancer")
            val half = (whole[p[0]] ?: 0) <= 2 || (whole[p[1]] ?: 0) <= 2
            return if (half) one > two else one >= 4 && one >= 3 * two
        }
    }

    private fun letters(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private val CITATION = Regex("\\s*\\d{1,3}(?:[,–-]\\d{1,3}){0,8}\\s*")

    /**
     * Pages ready to read: cut words joined, dotted lines shortened, page headers taken out and used as chapter names.
     * [offset]: PDF page minus the printed page number (0: not known), so both numbers can be cited.
     */
    fun tidy(pages: List<AiText.Page>, offset: Int): List<AiText.Page> {
        val words = Words()
        val plain = pages.map { leaders(it.text) }; plain.forEach(words::add)
        val text = LinkedHashMap<Int, String>(); pages.forEachIndexed { i, p -> text[p.n] = words.mend(plain[i]).trim() }
        // a page's header has its printed number: "782 Title of the book" on the left, "Name of the chapter 783" on the right
        val names = HashMap<Int, String>()
        if (offset != 0) {
            val left = HashMap<String, Int>()
            text.forEach { (p, t) -> val n = "${p - offset} "; val first = t.substringBefore('\n'); if (p > offset && first.startsWith(n)) first.substring(n.length).trim().let { left[it] = (left[it] ?: 0) + 1 } }
            val titles = left.filter { it.value >= 3 && it.key.length in 4..110 }.keys
            for ((p, t) in text.toList()) {
                if (p <= offset) continue
                val n = p - offset
                val right = Regex("^([^\\n]{3,110}?) $n(?=\\s|$)").find(t)
                if (right != null) { names[p] = right.groupValues[1].trim(); text[p] = t.substring(right.range.last + 1).trimStart(); continue }
                titles.firstOrNull { t.startsWith("$n $it") }?.let { text[p] = t.substring("$n $it".length).trimStart() }
            }
        }
        val chapters: Map<Int, String> = if (names.size * 5 < pages.size) emptyMap() else chapterOf(text, names)
        return pages.map { p ->
            val lines = ArrayList<String>()
            for (l in text.getValue(p.n).lines())
                if (CITATION.matches(l) && lines.isNotEmpty() && lines.last().length > 40) lines[lines.lastIndex] = lines.last().trimEnd() + " [" + l.trim() + "]" else lines += l
            AiText.Page(p.n, if (chapters.isEmpty()) section(p.section) else chapters[p.n], lines.joinToString("\n"), if (offset != 0 && p.n > offset) p.n - offset else 0)
        }
    }

    /** Every page's chapter: from the headers, and for pages without one, from where the next chapter opens with its title. */
    private fun chapterOf(text: Map<Int, String>, names: Map<Int, String>): Map<Int, String> {
        val out = HashMap(names); val all = text.keys.sorted(); val known = names.keys.sorted()
        for (i in 0..known.size) {
            val a = known.getOrNull(i - 1); val b = known.getOrNull(i)
            val gap = all.filter { (a == null || it > a) && (b == null || it < b) }
            val before = a?.let { names[it] }; val after = b?.let { names[it] }
            if (before != null && before == after) { gap.forEach { out[it] = before }; continue }
            val opens = after?.let { n -> gap.firstOrNull { p -> letters(text.getValue(p).take(500)).contains(letters(n).take(24)) } }
            for (p in gap) if (after != null && opens != null && p >= opens) out[p] = after else if (before != null && (opens != null || b == null)) out[p] = before
        }
        return out
    }

    private val NO_SECTION = Regex("(?i)(?:front |back )?cover|title page|half title|copyright(?: page)?")
    private val REFERENCE_LINE = Regex("^\\d{1,3}[.)]\\s+\\p{Lu}[\\p{L}'’-]+ \\p{Lu}{1,3}[,.]")
    /** A numbered entry of a reference list ("13. Kuulasma A, Wahlberg KE…"), not a heading. */
    fun isReference(line: String) = REFERENCE_LINE.containsMatchIn(line.trim())
    private fun section(s: String?): String? = s?.split(" › ")?.filterNot { NO_SECTION.matches(it.trim()) || isReference(it) }?.joinToString(" › ")?.ifBlank { null }

    // ---------------- which chapter a page is in ----------------
    private val CHAPTER_LINE = Regex("^(?:(\\d{1,5})\\s+)?(?:Chapter|CHAPTER)\\s+(\\d{1,4})\\s*(?:[^\\p{L}\\d\\s.,]|[a-z](?=\\s))?\\s*(\\p{Lu}[^\\n]{2,90}?)(?:\\s+(\\d{1,5}))?$")
    private val CHAPTER_NUMBER = Regex("(?i)(?:\\bchapter\\s+|^)(\\d{1,4})\\b")
    /** A running header that names the chapter ("Chapter 638 ◆ Encephalopathies 3693"): its number and title. It must have a page number. */
    fun chapterLine(line: String): Pair<Int, String>? = if ("hapter" !in line && "HAPTER" !in line) null else
        CHAPTER_LINE.find(line.trim())?.groupValues?.takeIf { it[1].isNotEmpty() || it[4].isNotEmpty() }?.let { it[2].toInt() to it[3].trim() }

    /**
     * The chapter of each page, asked for in order. Some books' contents lists point to the wrong page, so a page that prints a
     * chapter just after the listed one is believed, and the pages after it until the list catches up.
     */
    class Chapters {
        private var own: Pair<Int, String>? = null; private var seen = 0
        fun title(page: Int, listed: String?, text: String): String? {
            text.lineSequence().mapNotNull(::chapterLine).distinctBy { it.first }.toList().singleOrNull()?.let { own = it; seen = page }
            val o = own ?: return listed
            val n = listed?.let { CHAPTER_NUMBER.find(it.trim())?.groupValues?.get(1)?.toIntOrNull() } ?: return listed
            return if (o.first in n + 1..n + 3 && page - seen in 0..40) "Chapter ${o.first} – ${o.second}" else listed
        }
    }
    /** A passage's section title with the right chapter: "[Chapter 637 – Movement Disorders › Diagnosis]" → "[Chapter 638 – … › Diagnosis]". */
    fun listed(label: String): String? = label.split(" › ").firstOrNull { it.trim().startsWith("chapter ", true) && CHAPTER_NUMBER.containsMatchIn(it.trim()) }

    // ---------------- leaving out the reference lists ----------------
    private val REF = Regex("(?:19|20)\\d\\d\\s*[;:]\\s*\\d|\\bet al\\b|\\bdoi\\b|J [A-Z][a-z]+|(?:19|20)\\d\\d\\)?\\.")
    private val REF_HEAD = Regex("(?i)(?:^|\\n)\\s*references(?:\\s+references)?\\s+1\\s*[.)]?\\s+(?=\\p{L})")
    private val CAPTION = Regex("(?:^|\\n)(?=\\s*(?:TABLE|Table|FIGURE|Figure|BOX|Box)\\s+\\d+)")
    private fun refs(t: String) = REF.findAll(t).count() * 1000 >= 2.5 * t.length.coerceAtLeast(1)

    /** The pages without their lists of references. A table or figure printed among the references stays. */
    fun withoutReferences(pages: List<AiText.Page>): List<AiText.Page> {
        var inside = false; var chapter: String? = null
        return pages.map { p ->
            val t = p.text
            fun kept(s: String) = AiText.Page(p.n, p.section, s, p.printed)
            if (inside && p.section == chapter && refs(t)) return@map kept(CAPTION.find(t)?.let { t.substring(it.range.last + 1) } ?: "")
            inside = false
            val m = REF_HEAD.find(t) ?: return@map p
            if (!refs(t.substring(m.range.first))) return@map p
            inside = true; chapter = p.section
            val table = CAPTION.find(t, m.range.last + 1)
            kept(t.substring(0, m.range.first) + (table?.let { "\n" + t.substring(it.range.last + 1) } ?: ""))
        }
    }
}
