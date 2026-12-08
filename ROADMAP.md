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

## v1.3 — Word and EPUB layout, Windows catches up (this release)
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

## v1.4 — Pen toolbar
A clean toolbar with similar tools grouped. Tap a tool to use it; tap it again for its options.

| Button | What's inside |
|---|---|
| **Pen** | Pen or fine pen, color, thickness, pressure (stylus), straight lines on hold, up to 3 saved presets |
| **Highlighter** | Freehand or text (snaps to the lines of text), color, thickness |
| **Eraser** | Whole stroke or part of a stroke, clear page |
| **Shapes** | Line, arrow, rectangle, circle, diamond, plus draw roughly and it snaps to the shape |
| **Select** | Lasso (move, resize, copy, delete handwriting) or text box (copy, ask AI, add to note) |
| **Undo / Redo** | Tap to undo, hold to redo |
| *More ⋯* | **Mask** (cover text, tap to reveal; show all / hide all), **Text and sticky notes**, toolbar settings |

Toolbar settings:
- Place it at the top, bottom, left or right, or floating anywhere
- Choose which tools show and in what order
- Collapse it to one pen button, or hide it

## v1.5 — Notebooks
- Separate notebooks for each topic, each with pages. Paper can be lined, grid or blank.
- Typing and handwriting on the same page
- Opens under the book, or beside it in landscape; drag to resize, or switch to full screen
- One notebook can link to many books: **Add to note** from an AI answer or a highlight brings in the source, like "Nelson p. 4502". Tap it to jump back to that page.
- Export a notebook as a PDF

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
Caught up in v1.3. From now on, each new feature comes to both. Not on Windows: reading the meaning of words (the phone's extra word-matching search) and the stylus-only drawing mode.
