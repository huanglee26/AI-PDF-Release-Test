"""Lists every Regex("...") written in the app's Kotlin code into an Android test, which compiles each with Android's own engine."""
import re, sys, glob, os
out = sys.argv[1]
items = []
for f in sorted(glob.glob('app/src/main/java/com/makitian/aipdf/*.kt')):
    src = open(f, encoding='utf-8').read()
    for m in re.finditer(r'Regex\(\s*"((?:[^"\\]|\\.)*)"(\s*\+)?', src):
        lit, joined = m.group(1), m.group(2)
        if joined or re.search(r'(?<!\\)\$[{A-Za-z_]', lit): continue  # built from pieces: checked when its object starts
        line = src.count('\n', 0, m.start()) + 1
        items.append('        "%s:%d" to "%s",' % (os.path.basename(f), line, lit))
os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, 'w', encoding='utf-8') as w:
    w.write('package com.makitian.aipdf\n\n/** Written by .github/regex_literals.py: every pattern in the app\'s code. */\nobject RegexLiterals {\n    val ALL: List<Pair<String, String>> = listOf(\n')
    w.write('\n'.join(items) + '\n    )\n}\n')
print(len(items), 'patterns')
