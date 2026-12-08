# AI-PDF roadmap

Each step is built, tested on a real phone and PC, and released before the next one starts.

## v1.1 — Reader upgrade
- **Read | Edit** switch in the reader
- Select text on PDF pages: Copy, Highlight, Note, Ask AI, Find in book
- Tap links, and references like "Table 765.3" or "Fig. 2", to jump there, with a Back button
- View menu: page by page, two pages side by side, first page alone, full screen, keep the screen on
- One-hand zoom: double-tap, double-tap and slide, one-finger move when zoomed
- Fewer wrong numbers while the AI writes, and numbers checked against the book as it writes
- Newer build tools, screen libraries and AI engine (LiteRT-LM 0.20)
- Windows: works on PCs without a graphics card, shows which models fit the PC, and says so plainly when a model can't run
- Step-by-step guide and per-model requirements in the README

## v1.2 — Study
- **Quiz** (multiple choice, true/false, case-based; basic, medium or board-exam level) and **Flashcards** made by the AI from a chapter, a page range or a topic
- Only questions and cards whose answer is found on their page are kept; each links to its page
- Score, retry wrong ones; flashcards with spaced review (Again / Hard / Good / Easy)
- Edit, delete, add your own; export for Anki or as a printable PDF
- 💡 Tips for better questions, clearer-question suggestions, better answer formats, and a second careful look before saying "not found"

## v1.3 — Word and EPUB layout, Windows catches up (released as part of v1.4)
- Word and EPUB books show as written: headings, bold and colour, bullet and numbered lists, tables and pictures (click or tap a picture to enlarge)
- Windows now has what the phone has: chat history, saved answers, quizzes and flashcards, highlights and notes, pen and highlighter on PDF pages, bookmarks, contents with your own chapters, choosing books, comparing books, AI freedom, the number checks, and saving a PDF copy with your notes
- Calculations: give a weight or age and the AI applies the book's formula and shows its working step by step; the app redoes every sum itself and corrects a wrong one, and warns if an answer isn't about the value you gave
- The phone and the PC now share the same code for answers, quizzes and Word/EPUB layout, so they stay alike

## v1.2.3 — Fixes
- Windows: when the AI can't look at a figure on this PC, it answers from the text instead of showing an error; errors are kept in errors.log for reporting
- Android: closing the app from Recent apps is no longer reported as a crash

## v1.2.2 — Quiz maker fix
- Quizzes and flashcards are made reliably from books whose PDF text has joined letters (ﬁ, ﬂ) or words split across lines
- The app reads the AI's questions even when it writes them in a slightly different layout
- Case-based questions and true/false statements are no longer thrown out for an invented age or a deliberately changed number

## v1.2.1 — Steadier PDFs
- Big books no longer run the app out of memory: contents, chapter titles, selected text, search highlights and "save a copy with my notes" all use PDFium, the engine built into the app
- PDFBox stays only as a backup for smaller books
- The PDFium version is fixed, so an outside update can't change the app unexpectedly
- Fixes: Back from a quiz's source page returns to the quiz; Contents button in portrait; "Case-based" label

## v1.4 — Pen toolbar, search by meaning on Windows, longer quizzes
Includes everything in v1.3.

A new toolbar on PDF pages, the same on the phone and the PC. Tap a tool to use it; tap it again for its options.

| Button | What's inside |
|---|---|
| **Pen** | Colour, three thicknesses; hold still at the end of a line to make it straight |
| **Highlighter** | Colour, three thicknesses, freehand or level lines |
| **Highlight text** | Drag over text to highlight it and keep its words, with a note |
| **Eraser** | Rub over a mark to remove it; clear this page |
| **Shapes** | Line, arrow, rectangle, circle, diamond, in any colour |
| **Select** | Draw around marks, then drag them to move them |
| **Mask** | Cover text to test yourself; tap a cover to show what's under it; show all / hide all |
| **Sticky note** | Tap the page to put a note there; it's saved into "a copy with my notes" as a PDF comment |
| **Undo / Redo** | |

Toolbar settings: put it at the top, bottom, left or right; choose which tools show and in what order; fold it to the current tool.

Also in v1.4:
- Windows: **Search by meaning** finds passages that say the same thing in other words (a small model, downloaded once, about 23 MB)
- Quizzes and flashcards: choose up to 50, 100 or 200 per set in Settings, with a warning that big sets take long
- The app opens smoothly: it reads the library only when books changed, reads at low priority, and loads the AI a moment later; "Getting ready…" no longer stays on screen

## v1.4.1 — Fixes
- The S Pen no longer slides a zoomed page while you write
- Calculations: a list's "- " isn't read as a minus, notes aren't doubled, working steps are flagged but never changed, the question's values are spelled out for the AI
- Pages of doses are no longer mistaken for an index and pushed down the results

## v1.5.1 — Calculations you can trust (this release; includes v1.5)
- Tables in Word and EPUB books are read row by row with their column names ("| Weight (kg): >20 kg | Daily: 1500 mL + 20 mL/kg/day … |"), so a row's numbers stay together. Word and EPUB books are read again once after updating.
- A table is never cut in half when a page is shortened for the AI
- Numbers that aren't in the book are marked ⚠️ but never changed
- "36kg" is read as "36 kg"
- **Work out doses and fluids in the app** (Settings, on): for a question with a weight, the app does the sum itself (maintenance fluids by Holliday–Segar and 4-2-1, and mg/kg or mL/kg amounts from your book's table or text) and shows it above the AI's answer; if the AI's own total differs, the answer says so
- Calculation check (20 questions, real AI, twice each): right answers went from 28 of 40 to 36 of 40 with the AI alone, and 40 of 40 with the app's sums

## v1.5 — Notebooks, sharper source picking, pen extras
**Notebooks**
- A notebook for each topic, with pages; paper can be lined, grid or blank (Saved → Notebooks)
- Typing and drawing on the same page (Type | Draw)
- Opens beside the book (under it on a phone held upright); drag the bar to resize, or switch to full screen
- **Add to note** from an AI answer, selected text or a highlight brings in the source, like "Nelson p. 4502"; tap it to jump back to that page
- Save a notebook as a PDF

**Finding the right page**
- **Sharper source picking:** a second small model (about 23 MB, downloaded once) reads your question with each of the best passages and picks those that really answer it
- Section titles count ("Dengue › Treatment" beats a page that only mentions dengue)
- Index, contents and reference pages are pushed down
- The kind of question counts: a dose question prefers pages with doses, a treatment question the management section
- When one book clearly answers, the answer keeps to it
- The AI gets the part of each page around your question's words, so it answers faster and gets confused less
- Faster: fewer database trips, and a question asked again comes from memory
- **Search check** (Settings): your own questions with the page that answers them, to see how often the app finds it. On the built-in test library (30 questions) the right page is now in the top 3 for 30 of 30

**Pen**
- Pressure: the S Pen line gets thicker the harder you press (can be turned off)
- Saved pens: keep up to 3 colour and thickness combinations
- Hold still at the end of a drawing and it snaps into a straight line, circle, rectangle, triangle or diamond
- Select: drag the frame's corner to resize; Copy and Delete above the page
- Floating toolbar: drag it anywhere on the page

## v1.6 — Algorithm maker
- Flowchart shapes: start/end, step, decision diamond and note, with arrows labelled Yes and No
- Drag to move, tap to edit, **Tidy** to arrange everything neatly
- **AI draft:** turn a passage, an AI answer or your outline into a flowchart, then edit it
- **AI check:** compares each step with your books and shows its source, or flags it if no book supports it
- Rough hand-drawn boxes and arrows snap into neat shapes
- Export as an image or PDF, or put it into a notebook page

## v1.7 — AI on your notes
- Ask questions that use your notebooks plus your books
- Make a quiz or flashcards from a notebook

## Windows catch-up
Caught up in v1.3. From now on, each new feature comes to both. Not on Windows: the stylus-only drawing mode (a mouse always draws while marking).
