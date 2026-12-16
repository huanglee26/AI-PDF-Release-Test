# AI-PDF

**An offline AI reader for your own books and documents.** Add your books from any folders (textbooks, guidelines, manuals, notes), then ask questions in plain English. Answers come only from your own files and show the page they came from. Everything runs on your own phone or PC, so no internet is needed after setup.

**Reads:** PDF (including scanned PDFs), EPUB, Word (.docx) and TXT
**Runs on:** Android phones and tablets, Windows PCs (including office laptops without a graphics card)

> Always check important facts, doses and numbers against the source page. The app shows you the page so you can.

---

## Download

Go to the **Releases** page (on the right side of this page, or under **Code → Releases**) and open the newest version.

- **Android:** download `AI-PDF-v….apk`
- **Windows:** download `AI-PDF-Windows.zip`

---

## Will it run on my device?

The app always works for **searching** your books. The **AI answers** need a model, a file you download once inside the app. Pick the model that fits your device.

### Windows PCs

| Model | Download | Memory (RAM) needed | Graphics card | Good for |
|---|---|---|---|---|
| **Gemma 4 E2B** | 2.6 GB | 8 GB or more | Not needed | Office laptops, older PCs. **Start here.** |
| **Gemma 4 E4B** | 3.7 GB | 12 GB (16 GB is better) | Not needed | Most home and work PCs. Better answers. |
| Gemma 4 12B | 7.7 GB | 16 GB | About 10 GB of graphics memory for full speed | Gaming PCs. Slow without a graphics card. |
| Gemma 4 26B A4B | 17 GB | 32 GB | 16–24 GB of graphics memory | Workstations |
| Gemma 4 31B | 19 GB | 32 GB (48 GB is better) | 24 GB of graphics memory | High-end workstations |

- Windows 10 or 11, 64-bit. You also need free disk space for the model (see "Download"), plus about 1 GB.
- **No graphics card?** That's fine for Gemma 4 E2B and E4B. They run on the processor. Tested on a 4-core PC without a graphics card: Gemma 4 E2B answered a short question in about 10 seconds.
- **Too little memory:** The app checks your PC and marks each model as *Fits this PC*, *Runs, but slowly* or *Not enough memory*. A PC with less than 8 GB of memory can still search your books, but can't run the AI.
- **Very old PCs** (roughly older than 2013) may not be able to run the AI at all. The app then says so plainly and keeps working as a search tool.

### Android phones and tablets

| Model | Download | Phone memory (RAM) | Good for |
|---|---|---|---|
| **Gemma 4 E2B** | 2.6 GB | 6 GB or more (8 GB is better) | Most phones. Faster. |
| **Gemma 4 E4B** | 3.7 GB | 8 GB or more (12 GB is better) | Newer phones. Better answers. |

- Android 8.0 or newer, on a 64-bit phone (almost every phone from 2017 onward).
- Phone memory is shown in your phone's **Settings → About phone**.

*The memory figures are guides. Memory is the main limit, and other open apps also use it.*

---

## How to use it (step by step)

### On an Android phone

**1. Install the app**
1. On your phone, open the newest release (see **Download**) and tap the `.apk` file to download it.
2. Open the downloaded file. If your phone asks to *allow apps from this source*, tap **Settings**, turn it on, then go back and tap **Install**.
3. Tap **Open**.

**2. Know where your books are**
- Your PDF, EPUB, Word or TXT files can stay where they are, in one folder or several.

**3. Add them to the app**
1. In AI-PDF, tap the **☰ menu** (three lines, top left).
2. Tap **Add folder**, open a folder with books, and tap **Use this folder**, then **Allow**. Repeat for each place.
3. For single books, or books in **Download** (Android doesn't let apps open that whole folder), tap **Add files** and pick them.
4. The app sorts books by subject, for example *Medicine › Pediatrics*. Your files are never moved. To change a book's folder, press and hold it in the **Library**. **Settings → Sort books by subject** changes how this works.
5. The app starts reading your books. Big books can take a while. You can keep using your phone, and the progress shows in your notifications.

**4. Download the AI (once)**
1. In the **☰ menu**, tap **Settings** (at the bottom).
2. Under **AI model**, tap **Download** next to **Gemma 4 E2B** (or E4B on a newer phone). Use Wi-Fi, since it's a big file.
3. When it finishes, the AI is ready. No account or sign-in is needed.

**5. Ask a question**
1. Go to the **Ask** tab (bottom left).
2. Type your question, or tap the 🎤 microphone and speak. Then tap the **send** arrow.
3. The answer shows numbers like **[1]**. Each number is a source. Tap **Sources** under the answer, then tap one to open that exact page.

**New to the app?** In the **☰ menu**, tap **How to use** for these same steps inside the app.

**Helpful options**
- **Answer style** (button above the question box): *Quick*, *Detailed*, *Study notes* or *Explain simply*.
- **Which books** (button at the top of the Ask screen): *All books*, the folders you tick (one or more), or **Choose books…** to search only the books you pick.
- **Saved** tab: tap the bookmark under an answer to keep it.

### Reading a book

Open a book from the **Library** tab. At the top there's a **Read | Edit** switch.

**Read** (for reading and copying)
- **Select text:** press and hold a word until it's marked, then drag the round handles to select more. A bar appears with **Copy**, **Highlight**, **Note**, **Ask AI** and **Find**.
- **Jump to a table or figure:** tap words like *"Table 765.3"* or *"Fig. 2"* in the text, or a link in the book. A **Back** button takes you back.
- **Zoom:** pinch with two fingers, or **double-tap** to zoom in and out. With one hand, double-tap and then slide your finger up or down. When zoomed in, slide with one finger to move around.

**Edit** (for writing on the page)
- The pen toolbar has **Pen**, **Highlighter**, **Highlight text**, **Eraser**, **Shapes**, **Select** (draw around marks, then drag them), **Mask** (cover text to test yourself; tap a cover to show it) and **Sticky note**. Tap a tool to use it; tap it again for its colour, thickness and other options.
- Hold the pen still at the end of a line to make it straight.
- The S Pen draws; your finger scrolls. Highlight text, Select, Mask and Sticky note also work with a finger. Turn on **Draw with finger** in the **⋮** menu to draw with your finger instead.
- The gear on the toolbar moves it to the top, bottom, left or right, makes it float (drag it by its handle), chooses which tools show, or folds it to one button.
- Tap the pen twice for pressure and **Saved pens**. Hold the pen still at the end of a drawing to snap it into a line, circle, rectangle, triangle or diamond.
- **Select:** draw around marks, then drag them, drag the corner to resize, or use **Copy** and **Delete** above the page.

### Notebooks

- **Saved → Notebooks → New:** a notebook for a topic, with lined, grid or blank pages. **Type** to write with the keyboard, **Draw** to write with the S Pen.
- **Add to note** under an AI answer, or **Notebook** after selecting text in a book, adds the passage with a link like "Nelson p. 4502". Tap the link at the bottom of the page to jump back.
- In a book, **⋮ → Open a notebook beside the book** (under the book when the phone is upright). Drag the bar between them to resize, or use full screen.
- The PDF button saves the notebook as a PDF.

**View** (the sliders button at the top)
- Page color: Day, Gray paper or Night.
- **Page by page:** swipe sideways like a book, instead of scrolling down.
- **Two pages side by side**, when the phone is turned sideways or on a tablet.
- **Full screen** and **Keep the screen on**.

### Study with quizzes and flashcards (Android)

- **From a chapter:** open a book, tap **⋮ → Study this chapter**, or open **Contents** (the list button) and **press and hold** a chapter.
- Choose **Quiz** or **Flashcards**, the kind of question (multiple choice, true/false, cases), the level and how many. The AI writes them **from those pages only** and keeps only what it can check against them. Each one links to its page.
- **From a topic:** type in Ask, for example *"quiz me on asthma"* or *"make 10 flashcards on heart failure"*, or pick **Quiz** or **Flashcards** as the answer style.
- Find them under **Saved → Study**. Flashcards use spaced review: tap **Again**, **Hard**, **Good** or **Easy**, and each card comes back just before you'd forget it.
- Edit or delete any question or card, add your own, and export a deck **for Anki** or **as a PDF** to print.

### Tips for better answers

- **Name the topic and who it's for:** "First-line treatment of human bite in adults", not "bite treatment".
- **One question at a time**, and say what you want back: "dose in mg/kg", "list the criteria", "compare A and B in a table".
- **Use the book's words:** "STEMI" or "acute coronary syndrome" finds more than "heart attack".
- **Pick the books** with **Choose books** to answer from one trusted guideline.
- **Pick the style:** Quick for one fact, Detailed to understand, Quiz or Flashcards to study.
- **Doses and fluids:** give the weight ("maintenance fluid for a 36 kg child", "paracetamol dose for a 20 kg child"). The app works out the sum itself and shows it at the top as **Calculated by the app**, with the source it used; the AI explains below it. If the AI's own total differs, the answer says so. Always check against your book.
- **Research formulas** (Calculators tab → Research): sample size, odds ratio and relative risk, diagnostic test accuracy, confidence intervals, t-test, correlation, Cronbach's alpha, Cohen's kappa and the Likert weighted mean. They stay when Medical tools is off.
- The app shows these under **💡 Tips** above the question box. It also offers clearer versions of one-word questions (you can turn that off in Settings).

### On a Windows PC

**1. Install**
1. Download `AI-PDF-Windows.zip` from the newest release.
2. Right-click the file and choose **Extract All…**, then click **Extract**.
3. Open the new **AI-PDF** folder and double-click **AI-PDF.exe**.
   If Windows shows *"Windows protected your PC"*, click **More info**, then **Run anyway**. This appears because the app is new and not from the Microsoft Store.
4. Tip: right-click **AI-PDF.exe** and choose **Send to → Desktop (create shortcut)** so it's easy to find next time.

**2. Add your book folders**
1. Click **Settings** (the gear on the left).
2. Click **Add folder** and pick a folder with your books. You can also paste the folder's location into the box and click **Add**. Repeat for each place.
3. Wait while it reads your books. **Stop** pauses reading, and **Sync** continues later.

**3. Download the AI (once)**
1. Still in **Settings**, look under **AI model**. Each model says whether it **Fits this PC**.
2. Click **Download** on a model that fits. **Gemma 4 E2B** is the safest choice for office laptops.
3. When it says **Now using: …**, the AI is ready.

**4. Ask**
- Click **Ask** on the left, type your question, and press **Enter**. Click a source to open the page.
- **Search by meaning** (Settings, on by default) also finds passages written in other words. It downloads a small model once (about 23 MB).

**5. Mark up a PDF**
- Open a PDF and click **Mark up**. The same pen toolbar as on the phone appears; click a tool, and click it again for its options.
- Click a cover (Mask) to show or hide what's under it. **Save a copy with my notes** puts your marks and sticky notes into a new PDF.

---

## If something goes wrong

| Problem | What to do |
|---|---|
| A book can't be found by search | Open it, tap **⋮ → Read this book again**. Scanned books take longer. |
| "Not enough memory" on Windows | Use **Gemma 4 E2B**, or keep using search without the AI. |
| The AI won't load on Windows | In Settings, turn off **Use graphics card**, then try again. |
| Answers are slow | Choose the *Quick* answer style, or the E2B model. |
| A number is marked with ⚠️ | That number wasn't found on the cited page. Open the page and check it. |
| The app closed unexpectedly | Open it again. It offers to share a report, which helps fix the problem. |

---

## Feedback

Found a problem, or have an idea? In the app, tap **☰ menu → Send feedback** (on Windows: **Settings → Send feedback**), or use [this form](https://docs.google.com/forms/d/e/1FAIpQLSdJnarJwqMfAKc4zhHpwU4zHAise159c4BLt56oqfTD4KiBWw/viewform).

## What's coming

See [ROADMAP.md](ROADMAP.md).

Made by **MakiTiAn**.
