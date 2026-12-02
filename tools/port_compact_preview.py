"""محاكاة بايثون لمنطق CompactPreview (cutHead/cutTail/compact) لكشف أخطاء الفهرسة فقط.
لا تُغني عن اختبارات Kotlin؛ العناقيد هنا = محارف بايثون (بلا تعقيد Unicode)."""
MAX, MIN, SLACK = 27, 8, 5
isspace = lambda c: c.isspace()
def cut_head(head, k):
    end = min(k, len(head))
    if end < len(head) and not isspace(head[end]) and not isspace(head[end-1]):
        probe = end
        while probe > 0 and end - probe <= SLACK and not isspace(head[probe-1]): probe -= 1
        if probe > 0 and end - probe <= SLACK and isspace(head[probe-1]): end = probe - 1
    return ''.join(head[:max(end,1)]).rstrip()
def cut_tail(tail, k):
    start = max(len(tail)-k, 0)
    if start > 0 and not isspace(tail[start-1]) and not isspace(tail[start]):
        probe = start
        while probe < len(tail) and probe - start <= SLACK and not isspace(tail[probe]): probe += 1
        if probe < len(tail)-1 and probe - start <= SLACK and isspace(tail[probe]): start = probe + 1
    return ''.join(tail[min(start, len(tail)-1):]).lstrip()
def compact(head, tail, fits, max_side=MAX):
    k = min(MAX, max_side, len(head), len(tail))
    while k >= MIN:
        c = cut_head(head,k) + "..." + cut_tail(tail,k)
        if fits(c): return c
        k -= 1
    return None
# 1) كتلتان طويلتان
t = "a"*100 + "b"*100
r = compact(list(t[:200]), list(t[-64:]), lambda s: True)
assert r == "a"*27 + "..." + "b"*27, r
# 2) كلمات: لا يتجاوز 57 ولا يقطع في منتصف كلمة قريبة
t = ' '.join(f"word{i}" for i in range(1,301))
r = compact(list(t[:200]), list(t[-64:]), lambda s: True)
assert len(r) <= 57, (len(r), r)
print(repr(r))
# 3) عرض ضيق: كل طرف متساوٍ تقريبًا
t = "a"*100 + "b"*100
r = compact(list(t[:200]), list(t[-64:]), lambda s: len(s) <= 30)
l, rr = r.split("..."); assert len(l) == len(rr) and len(r) <= 30, r
# 4) أصغر من 8+3+8 → None
assert compact(list("a"*100), list("b"*64), lambda s: len(s) <= 18) is None
# 5) تغطية كاملة بلا تداخل
t = ''.join(chr(97 + i % 26) for i in range(120)); allc = list(t)
r = compact(allc, allc, lambda s: True, (len(allc)-1)//2)
l, rr = r.split("..."); assert l == t[:27] and rr == t[-27:], r
# 6) قطع عند حد كلمة
t = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigma tau upsilon phi chi psi omega"
r = compact(list(t[:200]), list(t[-64:]), lambda s: True)
l = r.split("...")[0]; assert t.startswith(l) and t[len(l)] == ' ', (l,)
print("OK: منطق التركيب متسق")
