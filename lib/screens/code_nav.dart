// Code navigation for the editor: what Android Studio / VS Code call outline, go to definition, find usages,
// search everywhere, rename, sticky scroll. Pure Dart (no Flutter), text based: it reads declarations with
// regular expressions and brace counting, so it is fast and works without a compiler, but it is not a
// full language server (it can't tell two different things with the same name apart).

import 'dart:convert';

/// One declaration found in a file.
class NavSym {
  final String name;
  final String kind; // class, interface, object, enum, fun, val, id
  final int line; // 0-based
  int endLine; // 0-based, the line of the closing brace (same as [line] when it has no block)
  final int depth; // how many declarations with a block it sits inside
  final String sig; // the declaration line, trimmed
  final String path;
  NavSym(this.name, this.kind, this.line, this.endLine, this.depth, this.sig, this.path);

  bool get container => const {'class', 'interface', 'object', 'enum', 'record', 'mixin', 'extension'}.contains(kind);
}

/// A place in a file: a usage, a definition, a search result.
class NavHit {
  final String path;
  final int line; // 1-based
  final String label;
  final String detail;
  final String kind;
  const NavHit(this.path, this.line, this.label, this.detail, this.kind);
}

const _codeExts = {'kt', 'kts', 'java', 'dart', 'js', 'mjs', 'ts', 'tsx', 'jsx', 'gradle', 'groovy', 'xml', 'html', 'htm', 'css', 'scss', 'json', 'yaml', 'yml', 'md', 'properties', 'txt'};
const _maxScan = 400000;
const _kwNot = {'if', 'for', 'while', 'switch', 'catch', 'return', 'new', 'else', 'try', 'throw', 'when', 'do', 'synchronized', 'super', 'this', 'assert', 'await', 'yield', 'case', 'in', 'is', 'as', 'with', 'where', 'import', 'package', 'typeof'};

String _navExt(String path) {
  final n = path.split('/').last;
  final i = n.lastIndexOf('.');
  return i < 0 ? '' : n.substring(i + 1).toLowerCase();
}

bool isNavText(String path, int length) => _codeExts.contains(_navExt(path)) && length <= 1500000;

// ------------------------------------------------------------------ reading the code without strings and comments

class _Lx {
  bool block = false, raw = false;
}

/// The line with strings, char literals and comments blanked out, so braces and keywords inside them don't count.
String _codeOnly(String l, _Lx s) {
  final b = StringBuffer();
  var i = 0;
  final n = l.length;
  while (i < n) {
    if (s.block) {
      final e = l.indexOf('*/', i);
      if (e < 0) return b.toString();
      s.block = false;
      i = e + 2;
      continue;
    }
    if (s.raw) {
      final e = l.indexOf('"""', i);
      if (e < 0) return b.toString();
      s.raw = false;
      i = e + 3;
      continue;
    }
    final c = l[i];
    if (c == '/' && i + 1 < n && l[i + 1] == '/') break;
    if (c == '/' && i + 1 < n && l[i + 1] == '*') {
      s.block = true;
      i += 2;
      continue;
    }
    if (c == '"' && l.startsWith('"""', i)) {
      s.raw = true;
      i += 3;
      continue;
    }
    if (c == '"' || c == "'" || c == '`') {
      var j = i + 1;
      while (j < n && l[j] != c) {
        if (l[j] == '\\') j++;
        j++;
      }
      i = j + 1;
      b.write(' ');
      continue;
    }
    b.write(c);
    i++;
  }
  return b.toString();
}

// ------------------------------------------------------------------ declarations

const _ktMods = r'(?:(?:public|private|protected|internal|open|abstract|final|sealed|data|enum|annotation|inner|override|suspend|inline|noinline|crossinline|operator|infix|lateinit|const|tailrec|external|expect|actual|value)\s+)*';
const _jMods = r'(?:(?:public|private|protected|static|final|abstract|synchronized|native|default|strictfp|sealed|transient|volatile)\s+)*';
const _annot = r'(?:@\w+(?:\([^)]*\))?\s+)*';

final _rKt = RegExp('^\\s*$_annot$_ktMods(class|interface|object|fun|val|var|typealias)\\s+(?:<[^>]*>\\s*)?(?:[\\w<>?,.]+\\.)?(\\w+)');
final _rKtCompanion = RegExp(r'^\s*(?:private\s+)?companion\s+object\b(?:\s+(\w+))?');
final _rJType = RegExp('^\\s*$_annot$_jMods(class|interface|enum|record|@interface)\\s+(\\w+)');
final _rJMethod = RegExp('^\\s*$_annot$_jMods(?:<[^>]+>\\s+)?([\\w<>\\[\\],.?]+(?:\\s*<[^>]*>)?)\\s+(\\w+)\\s*\\(');
final _rJCtor = RegExp('^\\s*$_annot$_jMods(\\w+)\\s*\\(');
final _rJField = RegExp('^\\s*$_annot(?:(?:public|private|protected|static|final|volatile|transient)\\s+)+([\\w<>\\[\\],.?]+)\\s+(\\w+)\\s*(?:=|;)');
final _rDType = RegExp(r'^\s*(?:(?:abstract|base|final|sealed|interface|mixin)\s+)*(class|mixin|enum|extension(?:\s+type)?)\s+(\w+)');
final _rDFun = RegExp('^\\s*$_annot(?:(?:static|external)\\s+)*([\\w<>?,\\[\\]. ]+?)\\s+(?:get\\s+|set\\s+)?(\\w+)\\s*(?:<[^>]*>)?\\(');
final _rDField = RegExp('^\\s*(?:(?:static|late|final|const|var)\\s+)+(?:[\\w<>?,\\[\\]]+\\s+)?(\\w+)\\s*(?:=|;)');
final _rJsFun = RegExp(r'^\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?function\*?\s+(\w+)');
final _rJsClass = RegExp(r'^\s*(?:export\s+)?(?:default\s+)?(?:abstract\s+)?(class|interface|enum)\s+(\w+)');
final _rJsArrow = RegExp(r'^\s*(?:export\s+)?(?:const|let|var)\s+(\w+)\s*(?::[^=]+)?=\s*(?:async\s*)?(?:function\b|\([^)]*\)\s*(?::\s*[\w<>\[\]|]+\s*)?=>|\w+\s*=>)');
final _rJsMethod = RegExp(r'^\s*(?:static\s+)?(?:async\s+)?(?:get\s+|set\s+)?(\w+)\s*\([^)]*\)\s*(?::\s*[\w<>\[\]|]+\s*)?\{');
final _rXmlId = RegExp(r'@\+id/(\w+)');

/// Every declaration in [text] (a source file), in order, with where its block ends.
List<NavSym> scanSymbols(String path, String text) {
  if (text.length > _maxScan) return const [];
  final ext = _navExt(path);
  final lang = switch (ext) {
    'kt' || 'kts' => 'kt',
    'java' => 'java',
    'dart' => 'dart',
    'js' || 'mjs' || 'ts' || 'tsx' || 'jsx' => 'js',
    'xml' => 'xml',
    _ => '',
  };
  if (lang.isEmpty) return const [];
  final lines = text.split('\n');
  final out = <NavSym>[];
  if (lang == 'xml') {
    for (var i = 0; i < lines.length; i++) {
      final m = _rXmlId.firstMatch(lines[i]);
      if (m != null) out.add(NavSym(m.group(1)!, 'id', i, i, 0, lines[i].trim(), path));
    }
    return out;
  }
  final st = _Lx();
  final stack = <NavSym?>[]; // one entry per open brace: the declaration it belongs to, or null
  NavSym? pending;
  var ttl = 0;
  NavSym? innermost() {
    for (var k = stack.length - 1; k >= 0; k--) {
      if (stack[k] != null) return stack[k];
    }
    return null;
  }

  for (var i = 0; i < lines.length; i++) {
    final raw = lines[i];
    final code = _codeOnly(raw, st);
    if (code.trim().isNotEmpty) {
      final enc = innermost();
      final inFun = enc != null && !enc.container;
      final depth = stack.where((e) => e != null).length;
      NavSym? found;
      void add(String name, String kind) {
        if (name.isEmpty || _kwNot.contains(name)) return;
        found = NavSym(name, kind, i, i, depth, raw.trim(), path);
      }

      switch (lang) {
        case 'kt':
          final c = _rKtCompanion.firstMatch(code);
          if (c != null) {
            add(c.group(1) ?? 'Companion', 'object');
          } else {
            final m = _rKt.firstMatch(code);
            if (m != null) {
              final k = m.group(1)!;
              if (!(inFun && (k == 'val' || k == 'var' || k == 'fun'))) add(m.group(2)!, k == 'typealias' ? 'class' : k);
            }
          }
        case 'java':
          final t = _rJType.firstMatch(code);
          if (t != null) {
            add(t.group(2)!, t.group(1)! == 'record' ? 'class' : t.group(1)!.replaceAll('@', ''));
          } else if (!inFun && !code.trimRight().endsWith(';')) {
            final m = _rJMethod.firstMatch(code);
            if (m != null && !_kwNot.contains(m.group(1)!)) {
              add(m.group(2)!, 'fun');
            } else if (enc != null && enc.container) {
              final c = _rJCtor.firstMatch(code);
              if (c != null && c.group(1) == enc.name) add(c.group(1)!, 'fun');
            }
          } else if (!inFun && enc != null && enc.container) {
            final f = _rJField.firstMatch(code);
            if (f != null) add(f.group(2)!, 'val');
          }
        case 'dart':
          final t = _rDType.firstMatch(code);
          if (t != null) {
            add(t.group(2)!, t.group(1)!.startsWith('extension') ? 'extension' : (t.group(1)! == 'mixin' ? 'mixin' : t.group(1)!));
          } else if (!inFun) {
            final tr = code.trimRight();
            final m = _rDFun.firstMatch(code);
            if (m != null && !_kwNot.contains(m.group(1)!.trim()) && !tr.endsWith(';') || (m != null && enc != null && enc.container && tr.endsWith(';') && tr.contains(')') && !tr.contains('='))) {
              if (m != null && !_kwNot.contains(m.group(1)!.trim())) add(m.group(2)!, 'fun');
            } else if (enc != null && enc.container) {
              final f = _rDField.firstMatch(code);
              if (f != null) add(f.group(1)!, 'val');
            }
          }
        case 'js':
          final f = _rJsFun.firstMatch(code);
          final c = _rJsClass.firstMatch(code);
          final a = _rJsArrow.firstMatch(code);
          if (c != null) {
            add(c.group(2)!, c.group(1)!);
          } else if (f != null) {
            if (!inFun) add(f.group(1)!, 'fun');
          } else if (a != null) {
            if (!inFun) add(a.group(1)!, 'fun');
          } else if (enc != null && enc.container) {
            final m = _rJsMethod.firstMatch(code);
            if (m != null) add(m.group(1)!, 'fun');
          }
      }
      if (found != null) {
        out.add(found!);
        pending = found;
        ttl = 5;
      }
    }
    for (var k = 0; k < code.length; k++) {
      final ch = code.codeUnitAt(k);
      if (ch == 123) {
        // {
        stack.add(pending);
        pending = null;
      } else if (ch == 125) {
        // }
        if (stack.isNotEmpty) {
          final s = stack.removeLast();
          if (s != null) s.endLine = i;
        }
      }
    }
    if (pending != null) {
      ttl--;
      final t = code.trimRight();
      if (ttl <= 0 || (t.endsWith(';') && !t.contains('{'))) pending = null;
    }
  }
  return out;
}

/// The declarations whose block holds [line] (0-based), outermost first.
List<NavSym> enclosingChain(List<NavSym> syms, int line) {
  final out = <NavSym>[];
  for (final s in syms) {
    if (s.line <= line && s.endLine >= line && s.endLine > s.line) out.add(s);
  }
  return out;
}

// ------------------------------------------------------------------ words

bool _isWord(int c) => (c >= 48 && c <= 57) || (c >= 65 && c <= 90) || (c >= 97 && c <= 122) || c == 95 || c == 36;

/// The start and end of the identifier at [off] (or touching it on the left), or null.
(int, int)? wordRangeAt(String t, int off) {
  if (t.isEmpty) return null;
  var a = off.clamp(0, t.length).toInt();
  if (a >= t.length || !_isWord(t.codeUnitAt(a))) {
    if (a > 0 && _isWord(t.codeUnitAt(a - 1))) {
      a--;
    } else {
      return null;
    }
  }
  var s = a, e = a;
  while (s > 0 && _isWord(t.codeUnitAt(s - 1))) {
    s--;
  }
  while (e < t.length && _isWord(t.codeUnitAt(e))) {
    e++;
  }
  if (s == e) return null;
  return (s, e);
}

RegExp _wordRe(String w) => RegExp(r'(?<![\w$])' + RegExp.escape(w) + r'(?![\w$])');

// ------------------------------------------------------------------ the project

class _Entry {
  final List<int> bytes;
  String? text;
  List<NavSym>? syms;
  _Entry(this.bytes);
}

final _cache = <String, _Entry>{};

_Entry? _entry(String path, List<int> bytes) {
  if (!isNavText(path, bytes.length)) return null;
  var e = _cache[path];
  if (e == null || !identical(e.bytes, bytes)) {
    e = _Entry(bytes);
    _cache[path] = e;
  }
  return e;
}

String? navText(String path, List<int> bytes) {
  final e = _entry(path, bytes);
  if (e == null) return null;
  return e.text ??= utf8.decode(bytes, allowMalformed: true);
}

List<NavSym> navSymbols(String path, List<int> bytes) {
  final e = _entry(path, bytes);
  if (e == null) return const [];
  final t = navText(path, bytes);
  if (t == null) return const [];
  return e.syms ??= scanSymbols(path, t);
}

/// Where [name] is declared in the project. [here] (the open file) is listed first.
List<NavSym> findDefinitions(Map<String, List<int>> files, String name, {String? here}) {
  final out = <NavSym>[];
  for (final k in files.keys) {
    final b = files[k]!;
    if (!isNavText(k, b.length)) continue;
    for (final s in navSymbols(k, b)) {
      if (s.name == name && s.kind != 'id') out.add(s);
    }
  }
  out.sort((a, b) {
    final ah = a.path == here ? 0 : 1, bh = b.path == here ? 0 : 1;
    if (ah != bh) return ah - bh;
    final ac = a.container ? 0 : 1, bc = b.container ? 0 : 1;
    if (ac != bc) return ac - bc;
    return a.path.compareTo(b.path);
  });
  return out;
}

/// Every line of the project that uses [word] as a whole word (up to [max]).
List<NavHit> findUsages(Map<String, List<int>> files, String word, {int max = 400}) {
  final out = <NavHit>[];
  final re = _wordRe(word);
  final keys = files.keys.where((k) => isNavText(k, files[k]!.length)).toList()..sort();
  for (final k in keys) {
    final t = navText(k, files[k]!);
    if (t == null || !t.contains(word)) continue;
    final lines = t.split('\n');
    for (var i = 0; i < lines.length; i++) {
      if (lines[i].contains(word) && re.hasMatch(lines[i])) {
        final p = lines[i].trim();
        out.add(NavHit(k, i + 1, p.length > 140 ? '${p.substring(0, 140)}\u2026' : p, '$k:${i + 1}', 'usage'));
        if (out.length >= max) return out;
      }
    }
  }
  return out;
}

/// The score of [q] as a fuzzy match for [s] (0 = none): prefix beats substring beats letters in order.
double _fz(String q, String s) {
  if (q.isEmpty) return 0;
  final a = q.toLowerCase(), b = s.toLowerCase();
  if (b == a) return 100;
  if (b.startsWith(a)) return 80 - (b.length - a.length) * .1;
  final at = b.indexOf(a);
  if (at >= 0) return 60 - at * .2;
  // camel-case initials: "mac" matches MainActivityClass
  final ini = StringBuffer();
  for (var i = 0; i < s.length; i++) {
    final c = s.codeUnitAt(i);
    if (i == 0 || (c >= 65 && c <= 90) || s[i - 1] == '_' || s[i - 1] == '/' || s[i - 1] == '.') ini.write(s[i].toLowerCase());
  }
  if (ini.toString().startsWith(a)) return 45;
  var j = 0;
  for (var i = 0; i < b.length && j < a.length; i++) {
    if (b[i] == a[j]) j++;
  }
  return j == a.length ? 20 : 0;
}

/// "Search everywhere": project files and declarations that match [q], best first.
List<NavHit> searchEverywhere(Map<String, List<int>> files, String q, {int max = 60}) {
  q = q.trim();
  if (q.isEmpty) return const [];
  final scored = <(double, NavHit)>[];
  for (final k in files.keys) {
    final name = k.split('/').last;
    final s = _fz(q, name);
    if (s > 0) scored.add((s + 5, NavHit(k, 1, name, k, 'file')));
  }
  if (q.length >= 2) {
    for (final k in files.keys) {
      final b = files[k]!;
      if (!isNavText(k, b.length)) continue;
      for (final s in navSymbols(k, b)) {
        final sc = _fz(q, s.name);
        if (sc > 0) scored.add((sc, NavHit(k, s.line + 1, s.name, '${s.sig.length > 60 ? s.sig.substring(0, 60) : s.sig}   $k:${s.line + 1}', s.kind)));
      }
    }
  }
  scored.sort((a, b) => b.$1.compareTo(a.$1));
  return [for (final x in scored.take(max)) x.$2];
}

// ------------------------------------------------------------------ Android resources

/// Where an Android resource such as R.id.go, R.layout.main, @string/app_name is defined: (file, 1-based line).
(String, int)? resourceTarget(Map<String, List<int>> files, String type, String name) {
  type = type.trim();
  const fileTypes = {'layout', 'drawable', 'mipmap', 'menu', 'xml', 'anim', 'raw', 'font', 'navigation', 'animator', 'color'};
  if (fileTypes.contains(type)) {
    final re = RegExp(r'(?:^|/)res/' + RegExp.escape(type) + r'[^/]*/' + RegExp.escape(name) + r'\.\w+$');
    for (final k in files.keys) {
      if (re.hasMatch(k)) return (k, 1);
    }
  }
  final tag = switch (type) { 'string' => 'string', 'color' => 'color', 'dimen' => 'dimen', 'style' => 'style', 'bool' => 'bool', 'integer' => 'integer', 'array' => 'string-array|integer-array|array', 'plurals' => 'plurals', 'attr' => 'attr', _ => '' };
  if (type == 'id') {
    final re = RegExp(r'@\+id/' + RegExp.escape(name) + r'(?![\w])');
    for (final k in files.keys) {
      if (!k.endsWith('.xml')) continue;
      final t = navText(k, files[k]!);
      if (t == null) continue;
      final m = re.firstMatch(t);
      if (m != null) return (k, '\n'.allMatches(t.substring(0, m.start)).length + 1);
    }
    return null;
  }
  if (tag.isNotEmpty) {
    final re = RegExp('<(?:$tag)\\s[^>]*name\\s*=\\s*["\']${RegExp.escape(name)}["\']');
    for (final k in files.keys) {
      if (!k.endsWith('.xml') || !k.contains('/values')) continue;
      final t = navText(k, files[k]!);
      if (t == null) continue;
      final m = re.firstMatch(t);
      if (m != null) return (k, '\n'.allMatches(t.substring(0, m.start)).length + 1);
    }
  }
  return null;
}

/// The resource named around [off] in the line: ("id", "go") for R.id.go or @+id/go, else null.
(String, String)? resourceAt(String t, int off) {
  final ls = off == 0 ? 0 : t.lastIndexOf('\n', off - 1) + 1;
  var le = t.indexOf('\n', off);
  if (le < 0) le = t.length;
  final line = t.substring(ls, le);
  final at = off - ls;
  for (final m in RegExp(r'\bR\.(\w+)\.(\w+)').allMatches(line)) {
    if (at >= m.start && at <= m.end) return (m.group(1)!, m.group(2)!);
  }
  for (final m in RegExp(r'@\+?(\w+)/(\w+)').allMatches(line)) {
    if (at >= m.start && at <= m.end) return (m.group(1)!, m.group(2)!);
  }
  return null;
}

// ------------------------------------------------------------------ rename

/// How many whole-word uses of [from] there are in [t].
int countWord(String t, String from) => t.contains(from) ? _wordRe(from).allMatches(t).length : 0;

/// [t] with every whole-word [from] changed to [to].
String renameWord(String t, String from, String to) => t.contains(from) ? t.replaceAll(_wordRe(from), to) : t;

/// A valid identifier in most languages.
bool isIdentifier(String s) => RegExp(r'^[A-Za-z_$][A-Za-z0-9_$]*$').hasMatch(s);

// ------------------------------------------------------------------ expand selection

/// The next bigger piece of code around [a, b]: word, inside the brackets, the brackets, the lines, everything.
(int, int) expandSelection(String t, int a, int b) {
  if (a > b) {
    final x = a;
    a = b;
    b = x;
  }
  final cands = <(int, int)>[];
  final w = wordRangeAt(t, a);
  if (w != null) cands.add(w);
  // enclosing bracket pairs, from the inside out
  var from = a;
  for (var level = 0; level < 24; level++) {
    var depth = 0;
    int? open;
    final stop = from - 30000 > 0 ? from - 30000 : 0;
    for (var i = from - 1; i >= stop; i--) {
      final c = t[i];
      if (c == ')' || c == ']' || c == '}') {
        depth++;
      } else if (c == '(' || c == '[' || c == '{') {
        if (depth == 0) {
          open = i;
          break;
        }
        depth--;
      }
    }
    if (open == null) break;
    const pairs = {'(': ')', '[': ']', '{': '}'};
    final want = pairs[t[open]]!;
    var d = 0;
    int? close;
    final end = open + 30000 < t.length ? open + 30000 : t.length;
    for (var i = open; i < end; i++) {
      final c = t[i];
      if (c == t[open]) {
        d++;
      } else if (c == want) {
        d--;
        if (d == 0) {
          close = i;
          break;
        }
      }
    }
    if (close == null) {
      from = open;
      continue;
    }
    cands.add((open + 1, close));
    cands.add((open, close + 1));
    from = open;
  }
  // whole lines
  final ls = a == 0 ? 0 : t.lastIndexOf('\n', a - 1) + 1;
  var le = t.indexOf('\n', b);
  if (le < 0) le = t.length;
  cands.add((ls, le));
  cands.add((0, t.length));
  for (final c in cands) {
    if (c.$1 <= a && c.$2 >= b && (c.$1 < a || c.$2 > b)) return c;
  }
  return (0, t.length);
}

// ------------------------------------------------------------------ matching brackets

/// The index of the bracket that closes the one at [open], skipping quoted text, or null.
int? closeOf(String t, int open) {
  if (open < 0 || open >= t.length) return null;
  const pairs = {'(': ')', '[': ']', '{': '}'};
  final want = pairs[t[open]];
  if (want == null) return null;
  var d = 0;
  final end = open + 40000 < t.length ? open + 40000 : t.length;
  for (var i = open; i < end; i++) {
    final c = t[i];
    if (c == '"' || c == "'") {
      var j = i + 1;
      while (j < end && t[j] != c && t[j] != '\n') {
        if (t[j] == '\\') j++;
        j++;
      }
      i = j;
      continue;
    }
    if (c == t[open]) {
      d++;
    } else if (c == want) {
      d--;
      if (d == 0) return i;
    }
  }
  return null;
}

/// The widget expression that starts on the line of [off] (Dart): its start and end, or null.
(int, int)? widgetAt(String t, int off) {
  final ls = off == 0 ? 0 : t.lastIndexOf('\n', off - 1) + 1;
  var le = t.indexOf('\n', off);
  if (le < 0) le = t.length;
  final m = RegExp(r'^(\s*(?:\w+:\s*)?)((?:const\s+|new\s+)?[A-Z]\w*(?:\.\w+)?)\(').firstMatch(t.substring(ls, le));
  if (m == null) return null;
  final start = ls + m.group(1)!.length;
  final open = ls + m.end - 1;
  final close = closeOf(t, open);
  if (close == null) return null;
  return (start, close + 1);
}

// ------------------------------------------------------------------ Gradle variants

/// The names directly inside the block that starts after [header] (such as `productFlavors`) in [text].
List<String> _blockNames(String text, String header) {
  final m = RegExp('(?:^|\\n)\\s*' + header + r'\s*\{').firstMatch(text);
  if (m == null) return const [];
  final open = text.indexOf('{', m.start);
  final close = closeOf(text, open);
  if (close == null) return const [];
  final out = <String>[];
  var depth = 0;
  for (final l in text.substring(open + 1, close).split('\n')) {
    final code = l.split('//').first;
    if (depth == 0) {
      final n = RegExp(r'''^\s*(?:(?:create|register|maybeCreate|getByName)\s*\(\s*)?["']?([A-Za-z_]\w*)["']?\s*\)?\s*\{''').firstMatch(code);
      if (n != null && !const {'dimension', 'signingConfig'}.contains(n.group(1))) out.add(n.group(1)!);
    }
    for (var i = 0; i < code.length; i++) {
      if (code[i] == '{') depth++;
      if (code[i] == '}') depth--;
    }
  }
  return out;
}

String _cap(String s) => s.isEmpty ? s : s[0].toUpperCase() + s.substring(1);

/// The Gradle tasks that build an installable app for this project: assembleDebug, assembleRelease, and one per
/// flavor + build type (assembleFreeDebug ...). Read from build.gradle(.kts) by text, so tricky scripts may be missed.
List<(String, String)> gradleVariants(Map<String, List<int>> files) {
  var flavors = <String>[];
  var types = <String>[];
  for (final k in files.keys) {
    final n = k.split('/').last;
    if (n != 'build.gradle' && n != 'build.gradle.kts') continue;
    final t = navText(k, files[k]!);
    if (t == null || !(t.contains('com.android.application') || t.contains('android.application'))) continue;
    flavors = _blockNames(t, 'productFlavors');
    types = _blockNames(t, 'buildTypes');
    break;
  }
  if (!types.contains('debug')) types.insert(0, 'debug');
  if (!types.contains('release')) types.add('release');
  final out = <(String, String)>[];
  if (flavors.isEmpty) {
    for (final b in types) {
      out.add(('assemble${_cap(b)}', b));
    }
  } else {
    for (final f in flavors) {
      for (final b in types) {
        out.add(('assemble${_cap(f)}${_cap(b)}', '$f · $b'));
      }
    }
  }
  return out;
}
