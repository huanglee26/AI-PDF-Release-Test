package com.makitian.aipdf

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Step-by-step guide in plain words, for people who don't use apps much. */
private val GUIDE = listOf(
    "Add your books" to listOf(
        "Your PDF, EPUB, Word or TXT files can stay where they are, in one place or several.",
        "Tap the ☰ menu (three lines, top left), then Add folder. Open a folder with books, tap Use this folder, then Allow. Repeat for each place.",
        "For single books, or books in Download (Android doesn't let apps open that whole folder), tap Add files and pick them.",
        "The app reads your books. Big books take a while; you can keep using your phone.",
        "A bar at the top of Ask and Library shows the progress, or why reading is paused. If it stopped, tap Continue."),
    "Books sorted by subject" to listOf(
        "After reading a book, the app works out its subject and shows it in a folder, like Medicine/Pediatrics. Files are never moved.",
        "Books already in a subfolder keep that folder. Settings → Sort books by subject can sort all books, or turn it off.",
        "Wrong folder, or \"General\" because the subject wasn't clear? Press and hold the book in the Library and type the folder you want."),
    "Download the AI (once)" to listOf(
        "In the ☰ menu, tap Settings at the bottom.",
        "Under AI model, tap Download next to Gemma 4 E2B (or E4B on a newer phone). Use Wi-Fi.",
        "No account is needed. Without it, the app still searches your books."),
    "Ask a question" to listOf(
        "Go to the Ask tab at the bottom.",
        "Type your question, or tap the 🎤 microphone and speak, then tap the send arrow.",
        "Numbers like [1] are sources. Tap Sources under the answer, then a source, to open that exact page."),
    "Choose how it answers" to listOf(
        "The button above the question box picks the style: Quick, Detailed, Study notes or Explain simply.",
        "The button at the top picks which books to search: all, the folders you tick (one or more), or Choose books…"),
    "Read a book" to listOf(
        "Open a book from the Library tab. The Read | Edit switch is at the top.",
        "Read: press and hold a word to select it, drag the round handles, then Copy, Highlight, Note, Ask AI or Find.",
        "Tap \"Table 5.1\", \"Fig. 2\" or a link to jump there. The Back button returns you.",
        "Zoom: pinch, or double-tap. One hand: double-tap, then slide your finger up or down.",
        "Edit: write and highlight with the pen tools at the bottom.",
        "The sliders button (View) has page color, page by page, two pages, full screen and keep the screen on."),
    "Study with quizzes and flashcards" to listOf(
        "In a book, tap ⋮ → Study this chapter, or open Contents and press and hold a chapter.",
        "Choose Quiz or Flashcards, the kind of question, the level and how many. The AI writes them from those pages only.",
        "Or type in Ask: \"quiz me on asthma\" or \"make 10 flashcards on heart failure\".",
        "Find them in Saved → Study. Flashcards come back when they're due, so you review what you're about to forget."),
    "Get better answers" to listOf(
        "Name the topic and who it's for: \"First-line treatment of human bite in adults\".",
        "One question at a time, and say what you want back: \"dose in mg/kg\", \"list the criteria\", \"compare in a table\".",
        "Use the book's words (\"STEMI\" finds more than \"heart attack\"), and pick the books with Choose books.",
        "Tap 💡 Tips above the question box for more."),
    "Calculators and algorithms" to listOf(
        "A question about a dose, a score or a sample size brings its calculator under the answer: fill it in right in the chat.",
        "Open the Calculators tab: BMI, eGFR, doses by weight, fluids, GCS, CURB-65 and more, with what the result means.",
        "Questions with values (\"maintenance fluid for 37 kg\") get the app's own sum at the top of the answer.",
        "Also: Winter's formula, delta ratio, FENa, FEUrea, osmolal gap, ideal body weight, ANC, reticulocyte index, LDL, pack-years, steroid equivalents, " +
            "qSOFA, Wells (PE and DVT), HAS-BLED, Alvarado, Bishop, child weight and tube size by age, Light's criteria, PHQ-9 and GAD-7.",
        "New: NEWS2, PERC, BISAP, HEART, ABCD², Glasgow-Blatchford, SAAG, due date and age of gestation, albumin-corrected anion gap, FIB-4 and APRI.",
        "For a research paper or thesis (group Research): sample size (one proportion, Slovin, one mean, two proportions, two means), odds ratio and relative risk, " +
            "diagnostic test accuracy, confidence intervals, t-test, correlation, Cronbach's alpha, Cohen's kappa and weighted mean. Also new: SOFA, and eGFR in children.",
        "When an answer is an algorithm, tap Steps under it to follow it one question at a time, with Yes and No.",
        "All of them are in the Calculators tab: search, tap ☆ to make a favourite, and the ones you used last come first.",
        "General ones for any course too: percent, unit converter, average and spread, weighted average (GWA), proportion, days between dates, interest.",
        "Not studying medicine? Settings → Medical tools off hides the medical calculators and dose sums. Settings → Calculators off hides the tab."),
    "Without an AI model" to listOf(
        "Search still works: results come grouped by book, with the best lines in bullets, doses in bold and tables as small tables.",
        "Narrow them with the chips: folder, book, type, or only matches from tables. Type in \"Search within results\" to find a word.",
        "Tap 🤖 For an online AI → Copy, and paste it into Claude, ChatGPT or Gemini: it answers from your own pages and cites them.",
        "The app learns your books' abbreviations (\"DHF\") and uses each book's own index to find the right pages."),
    "Pictures" to listOf(
        "Menu → Pictures shows every page picture the app made: figures and tables the AI read, pages shown in answers and results.",
        "Open one to go to its page, ⭐ Keep it (clearing won't remove it), add it to a notebook (as a link to the page) or share it.",
        "Settings → Pictures: a size limit (the oldest go first), clear page pictures or covers separately, and an optional Save to Gallery button.",
        "Search for a figure, diagram, algorithm or table: results show a picture of each book's best page. Share for an online AI sends page pictures too."),
    "Export, split and rename" to listOf(
        "In a book, tap ⋮ → Export: pages, a chapter, or the whole book split into equal parts (for example 100 pages each).",
        "The file name starts as a short title; tap ✨ Suggest for another. Rename a book itself by pressing and holding it in the Library.",
        "⋮ → Export text for an online AI saves the book's text as a small .md file, every page labelled, to upload instead of the PDF."),
    "Phone warm or slow?" to listOf(
        "Qwen gets doses right but needs a lot of memory. Settings → Qwen light mode (on by default) makes it lighter: one AI pass, fewer pages, shorter answers when the phone is warm.",
        "Settings → Free up memory lets go of the AI model; it loads again with your next question. Release the AI model when not in use does this by itself.",
        "Settings → Recent answers shows how long each answer took, with the model and the memory left."),
    "Keep and share" to listOf(
        "Tap the bookmark under an answer to keep it in the Saved tab.",
        "Always check important facts, doses and numbers on the source page. A ⚠️ means a number wasn't found on that page."),
    "Something wrong, or an idea?" to listOf(
        "In the ☰ menu, tap Send feedback. Tell what you did and what happened; a screenshot helps.",
        "New versions are offered automatically. You can also check in Settings, under Updates."),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpScreen(onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Scaffold(topBar = {
        TopAppBar(title = { Text("How to use AI-PDF") },
            navigationIcon = { IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            GUIDE.forEachIndexed { n, (title, steps) ->
                Row(verticalAlignment = Alignment.Top) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("${n + 1}", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        steps.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge) }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
