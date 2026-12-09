package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs). Pure Kotlin.

/**
 * An algorithm in an answer, as steps to follow. Steps can be numbered ("1.", "Step 2:") or named the way the book's
 * flowchart names its boxes ("Box A:"), as list items or not. A step's Yes and No go on the same line ("If yes, admit.
 * If no → go to step 2.") or on lines under it ("- No: go to Box B.").
 */
object FlowKit {
    /** Where a branch leads: another step (its [label], such as "2" or "B"), or an end point ([text]). */
    class Go(val label: String?, val text: String)
    /** A step: its [label] as the answer names it ("1", "A"), its [kind] ("Step", "Box"), the question or action, and its branches. */
    class Step(val label: String, val kind: String, val text: String, val yes: Go?, val no: Go?)

    private val STEP = Regex("^\\s*(?:[-*•]\\s*)?(?:\\*\\*)?\\s*(?:(step|box|node|decision)\\s+([A-Z]|\\d{1,2})\\b|(\\d{1,2})[.)])\\s*(?:\\*\\*)?\\s*[:.)\\-–]?\\s*(?:\\*\\*)?\\s*(.+)$",
        RegexOption.IGNORE_CASE)
    private val BRANCH = Regex("^\\s*[-*•]?\\s*(?:\\*\\*)?\\s*(?:if\\s+(?:the answer is\\s+)?)?(yes|no)\\b\\s*(?:\\*\\*)?\\s*(?:→|->|=>|:|,|—|–|-)\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val INLINE = Regex("\\bif (yes|no)\\b\\s*(?:→|->|=>|:|,|—|–)\\s*(.+?)(?=\\s*\\bif (?:yes|no)\\b|$)", RegexOption.IGNORE_CASE)
    private val CITE = Regex("\\s*\\[\\d+(?:\\s*,\\s*\\d+)*\\]")
    private val TARGET = Regex("(?i)\\b(?:go (?:on )?to|continue (?:to|with)|proceed to|move to|see)\\s+(?:the\\s+)?(?:step|box|node)\\s+([A-Z]|\\d{1,2})\\b|^\\s*(?:step|box)\\s+([A-Z]|\\d{1,2})\\b")

    private fun go(t0: String): Go {
        val t = t0.replace(CITE, "").replace("**", "").trim().trimEnd('.', ';', ',').trim()
        val m = TARGET.find(t)
        return Go(m?.let { (it.groupValues[1].ifEmpty { it.groupValues[2] }).uppercase() }, t.replaceFirstChar { it.uppercase() })
    }

    /** The steps of the answer's algorithm (empty if it has fewer than 3). A step named twice (a summary after the steps) is kept once. */
    fun parse(answer: String): List<Step> {
        class B(val label: String, val kind: String, var text: String, var yes: Go? = null, var no: Go? = null)
        val out = ArrayList<B>()
        var last: B? = null
        for (raw in answer.lines()) {
            val l = raw.trimEnd()
            if (l.isBlank() || l.trimStart().startsWith("#") || l.trimStart().startsWith("_")) { if (l.trimStart().startsWith("#")) last = null; continue }
            val br = BRANCH.find(l)
            if (br != null && last != null) {
                val g = go(br.groupValues[2])
                if (br.groupValues[1].equals("yes", true)) { if (last.yes == null) last.yes = g } else if (last.no == null) last.no = g
                continue
            }
            val st = STEP.find(l)
            if (st != null) {
                val label = (st.groupValues[2].ifEmpty { st.groupValues[3] }).uppercase()
                val kind = st.groupValues[1].ifEmpty { "Step" }.lowercase().replaceFirstChar { it.uppercase() }
                // a step already seen (the answer goes over the boxes again): not a new step
                if (out.any { it.label == label }) { last = null; continue }
                var text = st.groupValues[4]
                val b = B(label, kind, "")
                val inl = INLINE.findAll(text).toList()
                inl.forEach { m -> val g = go(m.groupValues[2]); if (m.groupValues[1].equals("yes", true)) b.yes = g else b.no = g }
                if (inl.isNotEmpty()) text = text.substring(0, inl.first().range.first)
                b.text = text.replace(CITE, "").replace("**", "").trim().trimEnd(',', ';').trim()
                out += b; last = b
                continue
            }
            // a detail under the last step
            val t = l.trimStart()
            if (last != null && (raw.startsWith("  ") || t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ")))
                last.text += "\n" + t.trimStart('-', '*', '•').trim().replace(CITE, "")
            else last = null
        }
        if (out.size < 3) return emptyList()
        return out.map { Step(it.label, it.kind, it.text, it.yes, it.no) }
    }

    /** Worth following step by step: 3 or more steps and at least one Yes/No branch. */
    fun isAlgorithm(steps: List<Step>) = steps.size >= 3 && steps.any { it.yes != null || it.no != null }
}
