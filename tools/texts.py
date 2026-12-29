#!/usr/bin/env python3
"""texts.py: are the app's texts (app/src/main/res/values*/strings.xml) in order in every language? How to translate: docs/translating.md

  python3 tools/texts.py       checks all languages and says how much of each is translated
  python3 tools/texts.py ja    names the texts that Japanese does not have yet

A text that a language does not have is no fault: the app shows the English one."""
import glob, os, re, sys, xml.etree.ElementTree as ET
os.chdir(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
RES = 'app/src/main/res/'; faults = []
def wrong(file, name, what): faults.append(f'{file}: {name}: {what}')

def read(file):
    """name -> {'' or the quantity of a plural: text}, and the names that are not to be translated"""
    texts, fixed = {}, set()
    try: root = ET.parse(file).getroot()
    except ET.ParseError as e: wrong(file, f'line {e.position[0]}', f'this is no valid XML ({e}). Is a tag not closed, or an & not written as &amp;?'); return None, fixed
    for x in root:
        name = x.get('name', '?')
        if name in texts: wrong(file, name, 'is there twice')
        if x.tag == 'string': texts[name] = {'': ''.join(x.itertext())}
        elif x.tag == 'plurals': texts[name] = {i.get('quantity'): ''.join(i.itertext()) for i in x}
        else: wrong(file, name, f'<{x.tag}> does not belong here')
        if len(x) and x.tag == 'string': wrong(file, name, 'has a tag inside; write < as &lt;')
        if x.get('translatable') == 'false': fixed.add(name)
    return texts, fixed

VALUE = re.compile(r'%(\d+)\$s')
def values(text): return set(VALUE.findall(text))
def look(file, name, text, english, one):
    """one text by itself, and against the values its English one has"""
    if not text.strip(): wrong(file, name, 'is empty; leave the line out if there is no translation yet')
    if re.search(r"(?<!\\)(?:\\\\)*'", text) and not (text[0] == text[-1] == '"' and len(text) > 1): wrong(file, name, "write ' as \\'")
    inside = text[1:-1] if len(text) > 1 and text[0] == text[-1] == '"' else text
    if re.search(r'(?<!\\)(?:\\\\)*"', inside): wrong(file, name, 'write " as \\"')
    if inside == text and text != text.strip(): wrong(file, name, 'begins or ends with a space')
    if '\n' in text: wrong(file, name, 'goes over several lines; write a line break as \\n')
    if re.search(r'\\(?![nt\'"\\@?]|u[0-9a-fA-F]{4})', text): wrong(file, name, 'has a \\ that means nothing')
    have, want = values(text), values(english)
    for v in sorted(have - want): wrong(file, name, f'%{v}$s is not in the English text')
    for v in sorted(want - have):
        if not (one and v == '1'): wrong(file, name, f'%{v}$s is missing') # "one file" may do without the number
    if want and '%' in VALUE.sub('', text).replace('%%', ''): wrong(file, name, 'has a % that is no value like %1$s; write a percent sign as %%')

def language(file, english, fixed):
    texts, _ = read(file)
    if texts is None: return None
    for name, forms in texts.items():
        if name not in english: wrong(file, name, 'is not in values/strings.xml'); continue
        if name in fixed: wrong(file, name, 'is a name and not to be translated'); continue
        want = english[name]
        if ('' in want) != ('' in forms): wrong(file, name, 'has to be <plurals>' if '' in forms else 'has to be <string>'); continue
        if '' not in forms:
            if 'other' not in forms: wrong(file, name, 'has no quantity="other"')
            for q in set(forms) - {'zero', 'one', 'two', 'few', 'many', 'other'}: wrong(file, name, f'quantity="{q}" does not exist')
        for q, text in forms.items(): look(file, name, text, want.get('', want.get('other', '')), q in ('zero', 'one', 'two'))
    return texts

base = RES + 'values/strings.xml'; english, fixed = read(base)
if english is None: sys.exit('\n'.join(faults))
for name, forms in english.items():
    if '' not in forms and set(forms) != {'one', 'other'}: wrong(base, name, 'needs quantity="one" and quantity="other"')
    for q, text in forms.items(): look(base, name, text, forms.get('', forms.get('other', '')), q == 'one')

# every text is used, and every one that the list of licences names is there
code = ''.join(open(f, encoding='utf-8').read() for r in ('java', 'kotlin') for f in glob.glob(f'app/src/main/{r}/**/*.*', recursive=True))
listed = set(re.findall(r'@(\w+)', ''.join(l for l in open('app/src/main/assets/licenses/list.txt', encoding='utf-8') if not l.startswith('#'))))
used = set(re.findall(r'R\.(?:string|plurals)\.(\w+)', code)) | listed | set(re.findall(r'@string/(\w+)', open('app/src/main/AndroidManifest.xml', encoding='utf-8').read()))
for name in sorted(set(english) - used): wrong(base, name, 'is not used anywhere')
for name in sorted(listed - set(english)): wrong('app/src/main/assets/licenses/list.txt', '@' + name, 'is not in values/strings.xml')

ask = sys.argv[1] if len(sys.argv) > 1 else None; all_ = set(english) - fixed; found = False
for file in sorted(glob.glob(RES + 'values-*/strings.xml')):
    code_ = os.path.basename(os.path.dirname(file))[len('values-'):]
    if not re.fullmatch(r'[a-z]{2,3}(-r[A-Z]{2})?|b\+[a-z]{2,3}(\+[A-Za-z0-9]+)*', code_): wrong(file, 'folder', 'no language Android knows; examples: values-ko, values-pt-rBR')
    texts = language(file, english, fixed)
    if texts is None: continue
    rest = [n for n in english if n in all_ and n not in texts]
    if ask is None: print(f'{code_}: {len(all_) - len(rest)} of {len(all_)}')
    elif ask == code_:
        found = True
        for n in rest: print(f'{n}: {english[n].get("", english[n].get("other"))}')
        print(f'{len(rest)} missing')
if ask and not found: sys.exit(f'there is no {RES}values-{ask}/strings.xml')
if faults: print('\n'.join(faults)); sys.exit(1)
