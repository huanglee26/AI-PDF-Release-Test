"""Finds regex patterns in Kotlin sources that Android (ICU) refuses but the JVM accepts: a lone } or a { that is not a count."""
import re,sys,glob
def unkt(s):
    out=[];i=0
    while i<len(s):
        c=s[i]
        if c=='\\' and i+1<len(s):
            n=s[i+1]; out.append({'n':'\n','t':'\t','\\':'\\','"':'"','$':'$',"'":"'"}.get(n,'\\'+n)); i+=2
        else: out.append(c); i+=1
    return ''.join(out)
def check(p):
    i=0;cls=0
    while i<len(p):
        c=p[i]
        if c=='\\':
            if p[i+1:i+3] in ('p{','P{'): i=p.index('}',i)+1; continue
            i+=2; continue
        if cls:
            if c=='[': cls+=1
            elif c==']': cls-=1
            i+=1; continue
        if c=='[':
            cls=1; i+=1
            if i<len(p) and p[i]=='^': i+=1
            if i<len(p) and p[i]==']': i+=1  # literal ] first
            continue
        if c=='}': return 'unescaped } at %d'%i
        if c=='{':
            m=re.match(r'\{\d+(,\d*)?\}',p[i:])
            if not m: return 'bad { at %d'%i
            i+=m.end(); continue
        i+=1
    return None
bad=0
for f in sys.argv[1:]:
    src=open(f).read()
    for m in re.finditer(r'Regex\(\s*"((?:[^"\\]|\\.)*)"',src):
        pat=unkt(m.group(1))
        if '${' in m.group(1): pat=re.sub(r'\$\{[^}]*\}|\$\w+','X',pat)
        e=check(pat)
        if e: bad+=1; print(f, src[:m.start()].count('\n')+1, e, pat[:80])
print('bad',bad)
sys.exit(1 if bad else 0)
