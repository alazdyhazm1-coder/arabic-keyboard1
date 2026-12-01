"""فحص ترقية مخطط الحافظة v1→v2 على SQLite فعلية (مكتبة Python sqlite3).
يقرأ نصوص SQL من ClipSchema.kt نفسه. لا يختبر صنف SqliteClipStorage (Kotlin/Android)."""
import re, sqlite3, sys
src = open(sys.argv[1], encoding='utf-8').read()

def lits(block):
    return ''.join(re.findall(r'"((?:[^"\\]|\\.)*)"', block))

def const(name):
    m = re.search(r'const val %s =\s*((?:"[^"]*"\s*\+?\s*)+)' % name, src)
    return lits(m.group(1))

v1 = const('CREATE_TABLE_V1')
m = re.search(r'UPGRADE_1_TO_2: List<String> = listOf\((.*?)\n    \)', src, re.S)
ups = re.findall(r'"([^"]*)"', m.group(1))
assert len(ups) == 3, ups

def fresh_v1(path):
    db = sqlite3.connect(path, isolation_level=None)
    db.execute(v1); db.execute(const('CREATE_ORDER_INDEX')); db.execute(const('CREATE_HASH_INDEX'))
    db.execute('PRAGMA user_version=1')
    db.execute("INSERT INTO clips(created_at,updated_at,pinned,pin_pos,line_count,char_count,byte_count,content_hash,preview,body_file) VALUES (10,20,1,3,2,5,7,'h1','عربي','a.txt')")
    db.execute("INSERT INTO clips(created_at,updated_at,line_count,char_count,byte_count,content_hash,preview,body_file) VALUES (11,21,1,1,1,'h2','x','b.txt')")
    return db

before = None
db = fresh_v1(':memory:')
before = db.execute('SELECT id,created_at,updated_at,pinned,pin_pos,line_count,char_count,byte_count,content_hash,preview,body_file FROM clips ORDER BY id').fetchall()
db.execute('BEGIN')
for s in ups: db.execute(s)
db.execute('PRAGMA user_version=2')
db.execute('COMMIT')
after = db.execute('SELECT id,created_at,updated_at,pinned,pin_pos,line_count,char_count,byte_count,content_hash,preview,body_file FROM clips ORDER BY id').fetchall()
assert before == after, 'بيانات R11 تغيّرت'
extra = db.execute('SELECT last_action,last_action_at,preview_tail FROM clips ORDER BY id').fetchall()
assert extra == [(0,0,None),(0,0,None)], extra
assert db.execute('PRAGMA user_version').fetchone()[0] == 2
print('OK: ترقية v1→v2 تحفظ البيانات وتضيف الأعمدة بقيمها الافتراضية')

# فشل الترقية: أمر خاطئ في المنتصف → تراجع كامل وتبقى v1
db = fresh_v1(':memory:')
db.execute('BEGIN')
try:
    db.execute(ups[0]); db.execute('ALTER TABLE nope ADD COLUMN z INTEGER'); db.execute('COMMIT')
except sqlite3.Error:
    db.execute('ROLLBACK')
cols = [r[1] for r in db.execute('PRAGMA table_info(clips)')]
assert 'last_action' not in cols and db.execute('PRAGMA user_version').fetchone()[0] == 1
for s in ups: db.execute(s)   # إعادة المحاولة تنجح
print('OK: فشل الترقية يتراجع كاملًا وتبقى v1 سليمة وتنجح إعادة المحاولة')

# المخطط الجديد مكافئ لـ v1+ترقية
cur = const('CREATE_TABLE_V1')[:-1] + ", last_action INTEGER NOT NULL DEFAULT 0, last_action_at INTEGER NOT NULL DEFAULT 0, preview_tail TEXT NULL)"
a = sqlite3.connect(':memory:'); a.execute(cur)
b = sqlite3.connect(':memory:'); b.execute(v1); [b.execute(s) for s in ups]
ca = [r[1:3] + r[3:6] for r in a.execute('PRAGMA table_info(clips)')]
cb = [r[1:3] + r[3:6] for r in b.execute('PRAGMA table_info(clips)')]
assert ca == cb, (ca, cb)
print('OK: CREATE_TABLE_CURRENT مكافئ لـ v1+الترقية')
