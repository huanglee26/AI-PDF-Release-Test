package com.makitian.aipdf

// Shared by the phone and PC apps (the same file is in both, only the package line differs). Pure Kotlin.

/**
 * An algorithm in an answer, as steps to follow: the numbered steps the AI writes for a flowchart or approach
 * ("1. Is the child younger than 3 months?  If yes → admit and give antibiotics.  If no → go to step 2.").
 */
object FlowKit {
    /** Where a branch leads: another step, or an end point ([text]). */
    class Go(val step: Int?, val text: String)
    class Step(val n: Int, val text: String, val yes: Go?, val no: Go?)

    private val STEP = Regex("^\\s*(?:\\*\\*)?(?:step\\s*)?(\\d{1,2})[.):]\\s*(?:\\*\\*)?\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val BRANCH = Regex("^\\s*[-*•]?\\s*(?:\\*\\*)?\\s*(?:if\\s+(?:the answer is\\s+)?)?(yes|no)\\b\\s*(?:\\*\\*)?\\s*(?:→|->|=>|:|,|—|–|-)\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val INLINE = Regex("\\bif (yes|no)\\b\\s*(?:→|->|=>|:|,|—|–)\\s*(.+?)(?=\\s*\\bif (?:yes|no)\\b|$)", RegexOption.IGNORE_CASE)
    private val CITE = Regex("\\s*\\[\\d+(?:\\s*,\\s*\\d+)*\\]")

    private fun go(t0: String): Go {
        val t = t0.replace(CITE, "").trim().trimEnd('.', ';', ',').trim()
        val step = Regex("(?i)\\b(?:go (?:on )?to|continue (?:to|with)|proceed to|see)?\\s*step\\s*(\\d{1,2})\\b").find(t)?.groupValues?.get(1)?.toIntOrNull()
        return Go(step, t.replaceFirstChar { it.uppercase() })
    }

    /** The steps of the answer's algorithm (empty if it has fewer than 3 numbered steps). */
    fun parse(answer: String): List<Step> {
        class B(val n: Int, var text: String, var yes: Go? = null, var no: Go? = null)
        val out = ArrayList<B>()
        for (raw in answer.lines()) {
            val l = raw.trimEnd()
            if (l.isBlank() || l.trimStart().startsWith("#") || l.trimStart().startsWith("_")) continue
            val br = BRANCH.find(l)
            if (br != null && out.isNotEmpty()) {
                val g = go(br.groupValues[2])
                if (br.groupValues[1].equals("yes", true)) out.last().yes = g else out.last().no = g
                continue
            }
            val st = STEP.find(l)
            if (st != null && (out.isEmpty() || st.groupValues[1].toInt() > out.last().n)) {
                var text = st.groupValues[2]
                val inl = INLINE.findAll(text).toList()
                val b = B(st.groupValues[1].toInt(), "")
                inl.forEach { m -> val g = go(m.groupValues[2]); if (m.groupValues[1].equals("yes", true)) b.yes = g else b.no = g }
                if (inl.isNotEmpty()) text = text.substring(0, inl.first().range.first)
                b.text = text.replace(CITE, "").replace("**", "").trim().trimEnd(',', ';').trim()
                out += b
                continue
            }
            // a detail under the last step (a bullet or a line that goes on)
            if (out.isNotEmpty() && raw.startsWith(" ") || (out.isNotEmpty() && l.trimStart().let { it.startsWith("- ") || it.startsWith("* ") || it.startsWith("• ") }))
                out.last().text += "\n" + l.trim().trimStart('-', '*', '•').trim().replace(CITE, "")
        }
        if (out.size < 3) return emptyList()
        return out.map { Step(it.n, it.text, it.yes, it.no) }
    }

    /** Worth following step by step: 3 or more steps and at least one Yes/No branch. */
    fun isAlgorithm(steps: List<Step>) = steps.size >= 3 && steps.any { it.yes != null || it.no != null }
}
