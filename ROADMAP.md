# AI-PDF roadmap

Each step is built, tested on a real phone and PC, and released before the next one starts.

## v1.1 — Reader upgrade (this release)
- **Read | Edit** switch in the reader
- Select text on PDF pages: Copy, Highlight, Note, Ask AI, Find in book
- Tap links, and references like "Table 765.3" or "Fig. 2", to jump there, with a Back button
- View menu: page by page, two pages side by side, first page alone, full screen, keep the screen on
- One-hand zoom: double-tap, double-tap and slide, one-finger move when zoomed
- Fewer wrong numbers while the AI writes, and numbers checked against the book as it writes
- Newer build tools, screen libraries and AI engine (LiteRT-LM 0.20)
- Windows: works on PCs without a graphics card, shows which models fit the PC, and says so plainly when a model can't run
- Step-by-step guide and per-model requirements in the README

## v1.2 — Pen toolbar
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

## v1.3 — Notebooks
- Separate notebooks for each topic, each with pages. Paper can be lined, grid or blank.
- Typing and handwriting on the same page
- Opens under the book, or beside it in landscape; drag to resize, or switch to full screen
- One notebook can link to many books: **Add to note** from an AI answer or a highlight brings in the source, like "Nelson p. 4502". Tap it to jump back to that page.
- Export a notebook as a PDF

## v1.4 — Algorithm maker
- Flowchart shapes: start/end, step, decision diamond and note, with arrows labelled Yes and No
- Drag to move, tap to edit, **Tidy** to arrange everything neatly
- **AI draft:** turn a passage, an AI answer or your outline into a flowchart, then edit it
- **AI check:** compares each step with your books and shows its source, or flags it if no book supports it
- Rough hand-drawn boxes and arrows snap into neat shapes
- Export as an image or PDF, or put it into a notebook page

## v1.5 — AI on your notes
- Ask questions that use your notebooks plus your books
- Make a quiz from a notebook

## Windows catch-up
After each Android step is stable, the Windows app gets the same features. The Windows app already lags Android on these: choosing books, the number checks, AI freedom, text selection.
