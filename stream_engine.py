"""
stream_engine.py — محرك بث الرسائل الغنية (v4.0)
==================================================
التغييرات في v4.0 (مطابقة لتقرير المراجعة):
  ① _verify_user() صار يستدعي rich_text_engine.verify_admin_request():
     تحقق حقيقي من توقيع initData (HMAC) + حداثة auth_date + صلاحية إدارية
     فعلية عبر permissions_engine.is_admin_by_id. النسخة السابقة كانت تقرأ
     user.id من نص غير موقَّع، وتبحث عن m._admin_cache وهو غير موجود في
     Python1111 (خاصية الكاش موجودة في permissions_engine كدوال، لا كـ dict
     باسم _admin_cache على الوحدة)، فكانت النتيجة رفض كل غير المالك دوماً،
     ولو أُصلحت وحدها دون توقيع initData لصار أي شخص يعرف chat_id ومعرّف
     مشرف قادراً على تشغيل بث في مجموعته.
  ② الحد الأدنى لتأخير كل خطوة رُفع من 80ms إلى 300ms (والافتراضي من 150
     إلى 350ms) لتقليل احتمال الاصطدام بحد Flood control لتعديل الرسائل.
     التوقف عند Flood control كان ولا يزال يعتمد على retry_after (أنظر
     _classify_error/_edit_rich أدناه — لم تتغيّر هذه الآلية، فهي كانت سليمة).
  ③ reply_markup صار يُقرأ فعلياً من جسم الطلب ويُمرَّر لـ _stream_worker —
     كان مُعرَّفاً كمعامل اختياري في التوقيع لكن الـ route لم يكن يقرأه من
     body إطلاقاً، فكانت كل رسالة بث تُرسَل دون أزرار مهما فعل المستخدم.
  ④ preprocess_rich_html (المستوردة من rich_text_engine) تعقّم الآن أيضاً،
     لا تُحوّل الصيغ فقط — يُغلق نفس ثغرة XSS المخزّنة عبر مسار المعاينة
     المباشرة (البث لا يمر بـ sanitize_rich_html وقت الحفظ لأنه يستخدم
     مسودة لم تُحفظ بعد، لذا كان لا بد من إبقاء التعقيم هنا أيضاً).

قيد معروف لم يُحل في هذه النسخة (وثّقناه بدل إخفائه):
  حالة البث (_active_streams) ما زالت في ذاكرة العملية (dict + Thread)، لا
  في قاعدة بيانات. wsgi.py في هذا المشروع يستورد تطبيقاً واحداً بلا إعداد
  عدد عمليات صريح، أي على الأرجح عملية واحدة (نمط PythonAnywhere الشائع)،
  فهذا القيد غير فعّال حالياً على الأرجح — لكن إن انتقل النشر لاحقاً لعدة
  عمليات (gunicorn بعدة workers مثلاً)، يجب نقل هذه الحالة إلى SQLite قبل
  ذلك، وإلا فسيبدأ العميل أحياناً بطلب حالة بث من عملية لا تملك الـ Thread.
"""

import json
import logging
import re
import threading
import time
import uuid
from html.parser import HTMLParser
from typing import Optional

logger = logging.getLogger(__name__)

_active_streams: dict = {}
_streams_lock = threading.Lock()
_pause_events: dict = {}   # stream_id → threading.Event (مضبوط = غير متوقف، يُمسح = متوقف)

_STATUS_ONGOING = '\n<p><i>⏳ جاري البث...</i></p>'

# حدود التأخير — رُفع الحد الأدنى (كان 80ms) لتقليل الاصطدام بـ Flood control
_MIN_WORD_DELAY_MS   = 300
_MAX_WORD_DELAY_MS   = 800
_DEFAULT_WORD_DELAY  = 350
_MIN_SECTION_DELAY_MS = 400
_MAX_SECTION_DELAY_MS = 3000
_DEFAULT_SECTION_DELAY = 600


# ══════════════════════════════════════════════════════════════════════════════
#  §1  DOM Parser
# ══════════════════════════════════════════════════════════════════════════════

_BLOCK_TAGS = {
    'p', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6',
    'ul', 'ol', 'li', 'table', 'thead', 'tbody', 'tr', 'td', 'th',
    'blockquote', 'pre', 'details', 'summary', 'figure',
    'div', 'section', 'article', 'hr',
}

_INLINE_TAGS = {
    'a', 'b', 'strong', 'i', 'em', 'u', 's', 'strike', 'del',
    'mark', 'code', 'span', 'time', 'small', 'sub', 'sup',
    'tg-spoiler', 'tg-math',
}

_VOID_TAGS = {
    'br', 'hr', 'img', 'input', 'meta', 'link',
}


class _DOMNode:
    __slots__ = ('tag', 'attrs', 'children', 'text', 'tail', 'is_text')

    def __init__(self, tag='', attrs=None, is_text=False, text=''):
        self.tag      = tag
        self.attrs    = attrs or []
        self.children = []
        self.text     = text
        self.tail     = ''
        self.is_text  = is_text


class _DOMParser(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=False)
        self.root   = _DOMNode(tag='__root__')
        self._stack = [self.root]

    def handle_starttag(self, tag, attrs):
        node = _DOMNode(tag=tag, attrs=attrs)
        self._stack[-1].children.append(node)
        if tag not in _VOID_TAGS:
            self._stack.append(node)

    def handle_endtag(self, tag):
        for i in range(len(self._stack) - 1, 0, -1):
            if self._stack[i].tag == tag:
                self._stack = self._stack[:i]
                return

    def handle_data(self, data):
        current = self._stack[-1]
        if current.children:
            current.children[-1].tail += data
        else:
            current.text += data

    def handle_entityref(self, name):
        self.handle_data(f'&{name};')

    def handle_charref(self, name):
        self.handle_data(f'&#{name};')


def _attrs_str(attrs: list) -> str:
    parts = []
    for name, val in attrs:
        if val is None:
            parts.append(name)
        else:
            parts.append(f'{name}="{val.replace(chr(34), "&quot;")}"')
    return (' ' + ' '.join(parts)) if parts else ''


def _serialize_node(node: _DOMNode) -> str:
    if node.tag == '__root__':
        result = node.text
        for child in node.children:
            result += _serialize_node(child)
            result += child.tail
        return result
    if node.tag in _VOID_TAGS:
        return f'<{node.tag}{_attrs_str(node.attrs)}>'
    inner = node.text
    for child in node.children:
        inner += _serialize_node(child)
        inner += child.tail
    return f'<{node.tag}{_attrs_str(node.attrs)}>{inner}</{node.tag}>'


def _get_top_level_nodes(root: _DOMNode) -> list:
    nodes = []
    if root.text.strip():
        nodes.append(('text', root.text))
    for child in root.children:
        nodes.append(('node', child))
        if child.tail and child.tail.strip():
            nodes.append(('text', child.tail))
    return nodes


# ══════════════════════════════════════════════════════════════════════════════
#  §2  Progressive HTML — بث كلمة-كلمة مع حفاظ على الوسوم
# ══════════════════════════════════════════════════════════════════════════════

def _progressive_html(html: str, n_words: int) -> str:
    """
    يُعيد HTML يُظهر أول n_words كلمة من html مع إغلاق كل الوسوم تلقائياً.
    """
    open_tags = []
    words_seen = 0
    result = []
    i = 0

    while i < len(html):
        if words_seen >= n_words:
            break

        if html[i] == '<':
            end = html.find('>', i)
            if end == -1:
                break
            tag_str = html[i:end + 1]
            i = end + 1

            m = re.match(r'<(/?)([\w-]+)', tag_str)
            if not m:
                result.append(tag_str)
                continue

            is_closing = bool(m.group(1))
            tag_name = m.group(2).lower()

            if is_closing:
                result.append(tag_str)
                if open_tags and open_tags[-1] == tag_name:
                    open_tags.pop()
            elif tag_name in _VOID_TAGS:
                result.append(tag_str)
            else:
                result.append(tag_str)
                open_tags.append(tag_name)
        else:
            end = html.find('<', i)
            if end == -1:
                end = len(html)
            text = html[i:end]
            i = end

            if not text:
                continue

            words_in_text = re.findall(r'\S+', text)
            if not words_in_text:
                result.append(text)
                continue

            remaining = n_words - words_seen

            if len(words_in_text) <= remaining:
                result.append(text)
                words_seen += len(words_in_text)
            else:
                matches = list(re.finditer(r'\S+', text))
                cut = matches[remaining - 1].end()
                result.append(text[:cut])
                words_seen = n_words

    for tag in reversed(open_tags):
        result.append(f'</{tag}>')

    return ''.join(result)


def _count_words_in_html(html: str) -> int:
    """يعدّ الكلمات في محتوى HTML بدون الوسوم."""
    plain = re.sub(r'<[^>]+>', '', html)
    return len(plain.split())


def _strip_media_for_progress(html: str) -> str:
    """يحذف كتل الملفات من تحديثات البث النصية؛ تُرفق مرة واحدة في النسخة النهائية."""
    html = re.sub(r'<img\b[^>]*>', '', html, flags=re.I)
    html = re.sub(
        r'<(?:video|audio|tg-document)\b[^>]*>.*?</(?:video|audio|tg-document)\s*>',
        '', html, flags=re.I | re.S,
    )
    html = re.sub(r'<figure>\s*</figure>', '', html, flags=re.I)
    return html


def _section_word_chunks(section_html: str, words_per_step: int = 3) -> list:
    """يُعيد قائمة HTML جزئي لقسم واحد، يزيد بـ words_per_step كلمة في كل خطوة."""
    total = _count_words_in_html(section_html)
    if total == 0:
        return [section_html]

    chunks = []
    step = words_per_step
    w = step
    while w < total:
        chunks.append(_progressive_html(section_html, w))
        w += step

    chunks.append(section_html)

    deduped = []
    prev = None
    for c in chunks:
        if c != prev:
            deduped.append(c)
            prev = c

    return deduped if deduped else [section_html]


# ══════════════════════════════════════════════════════════════════════════════
#  §3  Section Splitter — تقسيم HTML إلى أقسام علوية
# ══════════════════════════════════════════════════════════════════════════════

def build_section_list(html: str) -> list:
    """
    يُقسّم HTML إلى أقسام علوية (كل block element = قسم).
    Fallback: إذا فشل التحليل، يُعيد قائمة من قسم واحد.
    """
    if not html or not html.strip():
        return [html]

    try:
        parser = _DOMParser()
        parser.feed(html)
        root = parser.root

        top_nodes = _get_top_level_nodes(root)
        if not top_nodes:
            return [html.strip()]

        sections = []
        for kind, item in top_nodes:
            if kind == 'text':
                text = item.strip()
                if text:
                    sections.append(item)
            elif kind == 'node':
                node_html = _serialize_node(item)
                if node_html.strip():
                    sections.append(node_html)

        return sections if sections else [html.strip()]

    except Exception as e:
        logger.error(f'[stream_engine] build_section_list failed: {e}', exc_info=True)
        return [html.strip()]


# ══════════════════════════════════════════════════════════════════════════════
#  §4  دوال HTTP المباشرة لـ Bot API
# ══════════════════════════════════════════════════════════════════════════════

_rich_edit_disabled: bool = False
_rich_send_disabled: bool = False


def _post_sync(url: str, payload: dict) -> dict:
    try:
        import requests
        resp = requests.post(url, json=payload, timeout=15)
        return resp.json()
    except Exception as e:
        logger.error(f'[stream_engine] HTTP error: {e}')
        return {'ok': False, 'description': str(e)}


def _classify_error(desc: str) -> str:
    d = desc.lower()
    if 'not modified' in d:
        return 'ok'
    if any(x in d for x in ('method not found', 'no such method', 'endpoint', 'not found', '404')):
        return 'capability'
    if 'retry after' in d or 'too many requests' in d or 'flood' in d:
        return 'flood'
    if any(x in d for x in ('bad request', 'invalid', 'wrong', 'unsupported', 'not allowed',
                              'textdraft_peer_invalid', 'message_too_long', 'chat not found',
                              'bot was kicked', 'forbidden')):
        return 'fallback'
    if any(x in d for x in ('timed out', 'network', 'connect', 'timeout', 'server', 'unavailable')):
        return 'transient'
    return 'permanent'


def _extract_retry_after(desc: str) -> float:
    import re as _re
    m = _re.search(r'retry after (\d+)', desc.lower())
    return float(m.group(1)) if m else 1.0


# [NEW v4.1] محاولات محدودة بسقف زمني — للتعديل النهائي فقط (تثبيت الرسالة
# الكاملة). خطوات البث الوسيطة (كلمة-كلمة) تبقى على سلوكها القديم: تخطَّ
# وأكمل، فشل خطوة واحدة غير خطير. لكن فشل التثبيت النهائي هو ما يبقى ظاهراً
# للمستخدم للأبد، فيستحق انتظاراً حقيقياً — محدوداً لا لا نهائياً.
_FINAL_EDIT_MAX_RETRIES = 3     # محاولات، لا حلقة مفتوحة
_FINAL_EDIT_MAX_WAIT_S  = 20.0  # سقف الانتظار لكل محاولة — تجاوزه يعني توقّفاً فورياً لا انتظاراً أطول


def _edit_rich_final(
    token: str, chat_id: int, message_id: int, html: str,
    media: Optional[list] = None,
) -> dict:
    """
    مثل _edit_rich لكن بمحاولات محدودة (≤ _FINAL_EDIT_MAX_RETRIES) وانتظار
    retry_after الحقيقي حتى سقف _FINAL_EDIT_MAX_WAIT_S — لا نتجاوز الانتظار
    كما في _edit_rich (وهو آمن لخطوات البث الوسيطة، لا للتثبيت النهائي).
    إن طلب تيليجرام انتظاراً أطول من السقف، نتوقف عن المحاولة فوراً (حظر
    فعلي واضح — إعادة المحاولة السريعة تزيده سوءاً) بدل الانتظار الطويل.
    """
    global _rich_edit_disabled

    if _rich_edit_disabled:
        if media:
            return {'ok': False, 'description': 'Rich edit is unavailable; preserving media requires a new rich message'}
        return _edit_plain(token, chat_id, message_id, html)

    rich_payload = {'html': html, 'is_rtl': True}
    if media:
        rich_payload['media'] = media
    payload = {
        'chat_id':      chat_id,
        'message_id':   message_id,
        'rich_message': rich_payload,
    }

    for attempt in range(1, _FINAL_EDIT_MAX_RETRIES + 1):
        resp = _post_sync(f'https://api.telegram.org/bot{token}/editMessageText', payload)
        desc = resp.get('description', '')

        if resp.get('ok'):
            return resp

        err_class = _classify_error(desc)

        if err_class == 'ok':
            return {'ok': True, 'description': desc}

        if err_class == 'capability':
            if media:
                return resp  # لا نُسقط الوسائط بتحويلها إلى نص عادي
            _rich_edit_disabled = True
            logger.warning(f'[stream_engine] editMessageText+rich_message غير مدعوم: {desc} — Rich معطّل')
            return _edit_plain(token, chat_id, message_id, html)

        if err_class == 'fallback':
            if media:
                return resp  # سيحاول العامل إرسال رسالة غنية جديدة مع الملفات
            logger.debug(f'[stream_engine] rich edit fallback: {desc}')
            return _edit_plain(token, chat_id, message_id, html)

        if err_class == 'flood':
            wait = _extract_retry_after(desc)
            if wait > _FINAL_EDIT_MAX_WAIT_S:
                logger.error(
                    f'[stream_engine] Flood control بسقف تجاوَز {_FINAL_EDIT_MAX_WAIT_S:.0f}ث '
                    f'({wait:.0f}ث) — توقّف فوري بلا انتظار طويل ولا مزيد من المحاولات'
                )
                return resp  # لا مزيد من المحاولات — توقّف نظيف
            logger.warning(
                f'[stream_engine] Flood control (محاولة {attempt}/{_FINAL_EDIT_MAX_RETRIES}) '
                f'— انتظار {wait:.1f}ث فعلياً'
            )
            time.sleep(wait)
            continue  # أعد المحاولة (ضمن سقف _FINAL_EDIT_MAX_RETRIES)

        if err_class == 'transient':
            logger.debug(f'[stream_engine] transient error (محاولة {attempt}): {desc}')
            time.sleep(0.5)
            continue

        logger.warning(f'[stream_engine] _edit_rich_final: خطأ غير معروف: {desc}')
        return resp

    return resp  # استُنفدت المحاولات


def _send_initial(token: str, chat_id: int) -> dict:
    """يُرسل رسالة تمهيدية لفتح فقاعة البث."""
    global _rich_send_disabled
    payload = {
        'chat_id': chat_id,
        'rich_message': {'html': '<p>✨ جاري التحضير...</p>', 'is_rtl': True},
    }
    resp = _post_sync(f'https://api.telegram.org/bot{token}/sendRichMessage', payload)
    if not resp.get('ok'):
        err_class = _classify_error(resp.get('description', ''))
        if err_class == 'capability':
            _rich_send_disabled = True
            logger.warning('[stream_engine] sendRichMessage غير مدعوم — Rich معطّل للجلسة')
    return resp


def _edit_rich(token: str, chat_id: int, message_id: int, html: str) -> dict:
    """يُعدّل رسالة غنية باستخدام editMessageText + rich_message (Bot API 10.1)."""
    global _rich_edit_disabled

    if _rich_edit_disabled:
        return _edit_plain(token, chat_id, message_id, html)

    payload = {
        'chat_id':      chat_id,
        'message_id':   message_id,
        'rich_message': {'html': html, 'is_rtl': True},
    }
    resp = _post_sync(f'https://api.telegram.org/bot{token}/editMessageText', payload)
    desc = resp.get('description', '')

    if resp.get('ok'):
        return resp

    err_class = _classify_error(desc)

    if err_class == 'ok':
        return {'ok': True, 'description': desc}

    if err_class == 'capability':
        _rich_edit_disabled = True
        logger.warning(f'[stream_engine] editMessageText+rich_message غير مدعوم: {desc} — Rich معطّل')
        return _edit_plain(token, chat_id, message_id, html)

    if err_class == 'fallback':
        logger.debug(f'[stream_engine] rich edit fallback: {desc}')
        return _edit_plain(token, chat_id, message_id, html)

    if err_class == 'flood':
        wait = _extract_retry_after(desc)
        logger.warning(f'[stream_engine] Flood control — انتظار {wait:.1f}ث')
        if wait <= 5.0:
            time.sleep(wait)
            resp2 = _post_sync(f'https://api.telegram.org/bot{token}/editMessageText', payload)
            if resp2.get('ok') or 'not modified' in resp2.get('description', '').lower():
                return resp2
        return {'ok': False, 'description': desc, '_skipped': True}

    if err_class == 'transient':
        logger.debug(f'[stream_engine] transient error: {desc} — retry')
        time.sleep(0.5)
        resp2 = _post_sync(f'https://api.telegram.org/bot{token}/editMessageText', payload)
        return resp2

    logger.warning(f'[stream_engine] _edit_rich: خطأ غير معروف: {desc}')
    return resp


def _edit_plain(token: str, chat_id: int, message_id: int, html: str) -> dict:
    """Fallback: يُعدّل الرسالة بنص عادي مع parse_mode=HTML."""
    plain = re.sub(r'<(?!/?(?:b|strong|i|em|u|s|strike|a|code|pre|tg-spoiler)\b)[^>]+>', '', html)
    return _post_sync(f'https://api.telegram.org/bot{token}/editMessageText', {
        'chat_id':    chat_id,
        'message_id': message_id,
        'text':       plain,
        'parse_mode': 'HTML',
    })


def _send_final_rich(
    token: str,
    chat_id: int,
    message_id: int,
    html: str,
    reply_markup: Optional[dict] = None,
    media: Optional[list] = None,
) -> dict:
    """
    يُثبّت الرسالة النهائية بتعديلها في مكانها (edit-in-place) أولاً.
    [FIX v4.1] يستخدم الآن _edit_rich_final (محاولات محدودة + انتظار حقيقي
    لـretry_after ضمن سقف) بدل _edit_rich التي كانت تتجاوز الانتظار الطويل
    فوراً بلا إعادة محاولة — ما كان يجعل فشل التثبيت النهائي شبه مؤكَّد بعد
    أي اصطدام بـFlood Control متأخر في البث.
    """
    resp = _edit_rich_final(token, chat_id, message_id, html, media=media)
    if resp.get('ok'):
        if reply_markup:
            _post_sync(f'https://api.telegram.org/bot{token}/editMessageReplyMarkup', {
                'chat_id':      chat_id,
                'message_id':   message_id,
                'reply_markup': reply_markup,
            })
        return resp

    desc = resp.get('description', '')
    if 'not modified' in desc.lower():
        return {'ok': True, 'description': desc}
    if media:
        # لا نستخدم editMessageText العادي؛ لأنه سيفقد مرفقات الرسالة الغنية.
        return resp

    logger.warning(f'[stream_engine] _send_final_rich rich edit فشل ({desc}) — plain edit')
    plain = re.sub(r'<(?!/?(?:b|strong|i|em|u|s|strike|a|code|pre|tg-spoiler)\b)[^>]+>', '', html)
    fb_payload: dict = {
        'chat_id':    chat_id,
        'message_id': message_id,
        'text':       plain,
        'parse_mode': 'HTML',
    }
    if reply_markup:
        fb_payload['reply_markup'] = reply_markup
    return _post_sync(f'https://api.telegram.org/bot{token}/editMessageText', fb_payload)


def _send_new_message_fallback(
    token: str,
    chat_id: int,
    html: str,
    reply_markup: Optional[dict] = None,
    media: Optional[list] = None,
) -> dict:
    """
    [NEW v4.1] يُستدعى فقط إذا فشل تثبيت الرسالة النهائية كلياً (بعد كل
    محاولات _send_final_rich) — بدل ترك المستخدم يرى "⏳ جاري البث..."
    مجمّدة للأبد، نرسل المحتوى الكامل كرسالة جديدة منفصلة. تبقى الرسالة
    القديمة الناقصة في المحادثة (لا نحذفها؛ حذفها فعل إضافي قد يفشل بنفس
    سبب فشل التعديل، ويُفضَّل عدم إخفاء ما حدث).
    """
    rich_payload = {'html': html, 'is_rtl': True}
    if media:
        rich_payload['media'] = media
    payload: dict = {
        'chat_id':      chat_id,
        'rich_message': rich_payload,
    }
    if reply_markup:
        payload['reply_markup'] = reply_markup
    resp = _post_sync(f'https://api.telegram.org/bot{token}/sendRichMessage', payload)
    if not resp.get('ok') and media:
        return resp  # منع إرسال نسخة نصية توهم بنجاح رسالة فقدت وسائطها
    if not resp.get('ok'):
        plain = re.sub(r'<(?!/?(?:b|strong|i|em|u|s|strike|a|code|pre|tg-spoiler)\b)[^>]+>', '', html)
        fb: dict = {'chat_id': chat_id, 'text': plain, 'parse_mode': 'HTML'}
        if reply_markup:
            fb['reply_markup'] = reply_markup
        resp = _post_sync(f'https://api.telegram.org/bot{token}/sendMessage', fb)
    return resp


# ══════════════════════════════════════════════════════════════════════════════
#  §5  Worker — البث الكلمة-بالكلمة مع قسماً-بقسم
# ══════════════════════════════════════════════════════════════════════════════

def _stream_worker(
    stream_id: str,
    token: str,
    chat_id: int,
    html: str,
    word_delay_ms: int  = _DEFAULT_WORD_DELAY,
    section_delay_ms: int = _DEFAULT_SECTION_DELAY,
    words_per_step: int = 3,
    reply_markup: Optional[dict] = None,
    media: Optional[list] = None,
):
    """Worker يعمل في Thread منفصل — التسلسل والتوثيق كما في النسخة السابقة."""
    from rich_text_engine import preprocess_rich_html

    def _update(**kw):
        with _streams_lock:
            if stream_id in _active_streams:
                _active_streams[stream_id].update(kw)

    def _is_cancelled() -> bool:
        with _streams_lock:
            s = _active_streams.get(stream_id, {})
            return s.get('cancelled', False) or s.get('status') == 'cancelled'

    def _cleanup_on_cancel(msg_id: Optional[int]):
        if msg_id:
            try:
                _post_sync(f'https://api.telegram.org/bot{token}/deleteMessage',
                           {'chat_id': chat_id, 'message_id': msg_id})
            except Exception:
                pass
        _update(status='cancelled')

    def _wait_if_paused():
        ev = _pause_events.get(stream_id)
        if ev is None:
            return
        if not ev.is_set():
            with _streams_lock:
                if stream_id in _active_streams:
                    _active_streams[stream_id]['status'] = 'paused'
            ev.wait()
            if _is_cancelled():
                return
            with _streams_lock:
                if stream_id in _active_streams:
                    _active_streams[stream_id]['status'] = 'streaming'

    try:
        processed_html = preprocess_rich_html(html)
        progress_html  = _strip_media_for_progress(processed_html)
        sections       = build_section_list(progress_html)

        if not sections:
            _update(status='error', error='محتوى فارغ بعد المعالجة')
            return

        total_steps = sum(
            len(_section_word_chunks(s, words_per_step))
            for s in sections
        )

        logger.info(
            f'[stream] بدأ: id={stream_id} chat={chat_id} '
            f'sections={len(sections)} steps≈{total_steps} '
            f'word_delay={word_delay_ms}ms section_delay={section_delay_ms}ms'
        )

        init_resp = _send_initial(token, chat_id)
        if not init_resp.get('ok'):
            err = init_resp.get('description', 'فشل الإرسال الأولي')
            logger.error(f'[stream] {stream_id}: {err}')
            _update(status='error', error=err)
            return

        message_id = (init_resp.get('result') or {}).get('message_id')
        if not message_id:
            _update(status='error', error='لم يُعَد message_id')
            return

        _update(status='streaming', message_id=message_id,
                total=total_steps, done=0)

        pause_ev = threading.Event()
        pause_ev.set()
        _pause_events[stream_id] = pause_ev

        word_delay    = word_delay_ms / 1000.0
        section_delay = section_delay_ms / 1000.0
        global_step   = 0
        accumulated   = ''

        for sec_idx, section in enumerate(sections):
            _wait_if_paused()
            if _is_cancelled():
                _cleanup_on_cancel(message_id)
                return

            is_last_section = (sec_idx == len(sections) - 1)
            word_chunks = _section_word_chunks(section, words_per_step)
            prefix = accumulated

            for chunk_idx, partial in enumerate(word_chunks):
                _wait_if_paused()
                if _is_cancelled():
                    _cleanup_on_cancel(message_id)
                    return

                is_last_chunk = (chunk_idx == len(word_chunks) - 1)

                if is_last_section and is_last_chunk:
                    pass
                else:
                    display_html = prefix + ('\n' if prefix else '') + partial + _STATUS_ONGOING
                    resp = _edit_rich(token, chat_id, message_id, display_html)
                    if not resp.get('ok') and 'MESSAGE_NOT_MODIFIED' not in resp.get('description', ''):
                        logger.warning(
                            f'[stream] {stream_id}: s{sec_idx} w{chunk_idx} '
                            f'فشل: {resp.get("description")}'
                        )

                global_step += 1
                _update(done=global_step)

                if not (is_last_section and is_last_chunk):
                    time.sleep(word_delay)

            accumulated += ('\n' if accumulated else '') + section

            if not is_last_section and not _is_cancelled():
                time.sleep(section_delay)

        if _is_cancelled():
            _cleanup_on_cancel(message_id)
            return

        # RichMessage.media لا يُثبَّت بصورة موثوقة عبر editMessageText.
        # عند وجود وسائط، أرسل الرسالة النهائية كرسالة Rich جديدة باستخدام
        # sendRichMessage (وهو نفس المسار الذي ينجح في الإرسال المجدول)، ثم
        # احذف فقاعة البث المؤقتة. أبقِ مسار edit-in-place للنصوص بلا وسائط.
        if media:
            final_resp = _send_new_message_fallback(
                token, chat_id, processed_html,
                reply_markup=reply_markup, media=media,
            )
            if final_resp.get('ok'):
                final_message_id = (final_resp.get('result') or {}).get('message_id')
                try:
                    delete_resp = _post_sync(
                        f'https://api.telegram.org/bot{token}/deleteMessage',
                        {'chat_id': chat_id, 'message_id': message_id},
                    )
                    if not delete_resp.get('ok'):
                        logger.warning(
                            f'[stream] {stream_id}: أُرسلت الرسالة الغنية مع الوسائط '
                            f'لكن تعذّر حذف رسالة التقدم: {delete_resp.get("description")}'
                        )
                except Exception as delete_error:
                    logger.warning(
                        f'[stream] {stream_id}: أُرسلت الرسالة الغنية مع الوسائط '
                        f'لكن حدث خطأ أثناء حذف رسالة التقدم: {delete_error}'
                    )
                _update(
                    status='done', final_message_id=final_message_id,
                    progress_message_id=message_id, media_sent=True,
                )
                logger.info(
                    f'[stream] {stream_id}: اكتمل إرسال الرسالة الغنية مع الوسائط '
                    f'mid={final_message_id}'
                )
                return

            err = final_resp.get('description', 'فشل إرسال الرسالة الغنية مع الوسائط')
            logger.error(f'[stream] {stream_id}: فشل إرسال الرسالة النهائية مع الوسائط — {err}')
            _update(
                status='error', error=err, final_message_id=message_id,
                media_sent=False,
            )
            return

        final_resp = _send_final_rich(
            token, chat_id, message_id, processed_html,
            reply_markup=reply_markup,
        )

        if final_resp.get('ok') or 'not modified' in final_resp.get('description', '').lower():
            _update(status='done', final_message_id=message_id)
            logger.info(f'[stream] {stream_id}: اكتمل — steps={global_step} mid={message_id}')
        else:
            # [FIX v4.1] كانت هذه الحالة تُبلَّغ للواجهة كـ'done' أيضاً (مع
            # حقل warning فقط) — فتُعرَض "اكتمل البث" رغم أن الرسالة بقيت
            # مجمّدة عند "⏳ جاري البث..." لأن التعديل الأخير فشل فعلياً.
            # الآن: حالة 'error' واضحة، ومحاولة إنقاذ عبر رسالة جديدة كاملة
            # بدل ترك المستخدم برسالة ناقصة للأبد بلا أي إشارة لما حدث.
            err = final_resp.get('description', 'فشل التثبيت النهائي')
            logger.error(f'[stream] {stream_id}: فشل التثبيت النهائي — {err}')

            fallback_resp = _send_new_message_fallback(
                token, chat_id, processed_html, reply_markup=reply_markup, media=media,
            )
            if fallback_resp.get('ok'):
                fb_mid = (fallback_resp.get('result') or {}).get('message_id')
                logger.info(f'[stream] {stream_id}: أُنقِذ برسالة جديدة mid={fb_mid}')
                _update(
                    status='error', error=err,
                    final_message_id=message_id, fallback_message_id=fb_mid,
                    fallback_sent=True,
                )
            else:
                logger.error(
                    f'[stream] {stream_id}: فشلت حتى رسالة الإنقاذ — '
                    f'{fallback_resp.get("description")}'
                )
                _update(
                    status='error', error=err,
                    final_message_id=message_id, fallback_sent=False,
                )

    except Exception as e:
        logger.error(f'[stream_engine] worker {stream_id} exception: {e}', exc_info=True)
        _update(status='error', error=str(e))
    finally:
        _pause_events.pop(stream_id, None)


# ══════════════════════════════════════════════════════════════════════════════
#  §6  Flask Routes
# ══════════════════════════════════════════════════════════════════════════════

def register_stream_routes(flask_app):
    from config import TOKEN

    @flask_app.route('/webapp/richtext/stream', methods=['POST'])
    def richtext_stream():
        from flask import request, jsonify
        try:
            body             = request.get_json(force=True) or {}
            chat_id          = int(body.get('chat_id', 0))
            rich_html        = (body.get('rich_html') or '').strip()
            init_data        = body.get('_tg_init_data', '') or request.headers.get('X-Tg-Init-Data', '')
            word_delay_ms    = int(body.get('word_delay_ms', _DEFAULT_WORD_DELAY))
            section_delay_ms = int(body.get('section_delay_ms', _DEFAULT_SECTION_DELAY))
            words_per_step   = int(body.get('words_per_step', 3))
            reply_markup     = body.get('reply_markup') or None   # [FIX] كان يُتجاهَل دوماً

            word_delay_ms    = max(_MIN_WORD_DELAY_MS,    min(_MAX_WORD_DELAY_MS,    word_delay_ms))
            section_delay_ms = max(_MIN_SECTION_DELAY_MS, min(_MAX_SECTION_DELAY_MS, section_delay_ms))
            words_per_step   = max(1, min(10, words_per_step))

            if not chat_id or not rich_html:
                return jsonify({'ok': False, 'error': 'معاملات ناقصة'})

            user_id = _verify_user(init_data, chat_id)
            if not user_id:
                return jsonify({'ok': False, 'error': 'غير مصرح'}), 403

            try:
                from rich_text_engine import sanitize_rich_html, collect_rich_media
                rich_html = sanitize_rich_html(rich_html, mode='store')
                media = collect_rich_media(rich_html)
                if len(media) > 50:
                    return jsonify({'ok': False, 'error': 'الحد الأقصى 50 وسيطاً في الرسالة'}), 400
            except Exception:
                return jsonify({'ok': False, 'error': 'النص كبير جداً أو غير صالح'}), 400

            with _streams_lock:
                for sid, s in _active_streams.items():
                    if s.get('chat_id') == chat_id and s.get('status') in ('streaming', 'pending', 'paused'):
                        return jsonify({'ok': False, 'error': 'يوجد بث نشط بالفعل'})

            stream_id = str(uuid.uuid4())[:8]
            with _streams_lock:
                _active_streams[stream_id] = {
                    'status':     'pending',
                    'chat_id':    chat_id,
                    'user_id':    user_id,
                    'html_len':   len(rich_html),
                    'started_at': time.time(),
                    'cancelled':  False,
                }

            t = threading.Thread(
                target=_stream_worker,
                args=(stream_id, TOKEN, chat_id, rich_html),
                kwargs={
                    'word_delay_ms':    word_delay_ms,
                    'section_delay_ms': section_delay_ms,
                    'words_per_step':   words_per_step,
                    'reply_markup':     reply_markup,
                    'media':            media,
                },
                daemon=True,
                name=f'stream-{stream_id}',
            )
            t.start()

            logger.info(
                f'[stream] بدأ: id={stream_id} chat={chat_id} user={user_id} '
                f'word_delay={word_delay_ms}ms section_delay={section_delay_ms}ms '
                f'words_per_step={words_per_step}'
            )

            return jsonify({
                'ok': True, 'stream_id': stream_id,
                'message': 'بدأ البث — يظهر في المجموعة كلمة كلمة',
            })

        except Exception as e:
            logger.error(f'[richtext_stream] {e}', exc_info=True)
            return jsonify({'ok': False, 'error': str(e)})

    @flask_app.route('/webapp/richtext/stream/status', methods=['GET'])
    def richtext_stream_status():
        from flask import request, jsonify
        stream_id = request.args.get('id', '')
        with _streams_lock:
            stream = dict(_active_streams.get(stream_id) or {})
        if not stream:
            return jsonify({'ok': False, 'error': 'stream غير موجود'})
        stream.pop('html', None)
        return jsonify({'ok': True, **stream})

    @flask_app.route('/webapp/richtext/stream/cancel', methods=['POST'])
    def richtext_stream_cancel():
        from flask import request, jsonify
        body      = request.get_json(force=True) or {}
        stream_id = body.get('stream_id', '')
        chat_id   = int(body.get('chat_id', 0) or 0)
        init_data = body.get('_tg_init_data', '') or request.headers.get('X-Tg-Init-Data', '')
        with _streams_lock:
            s = _active_streams.get(stream_id)
            if not s:
                return jsonify({'ok': False, 'error': 'stream غير موجود'})
            owner_chat = s.get('chat_id')
        if not _verify_user(init_data, chat_id or owner_chat):
            return jsonify({'ok': False, 'error': 'غير مصرح'}), 403
        with _streams_lock:
            if stream_id in _active_streams:
                _active_streams[stream_id]['cancelled'] = True
                _active_streams[stream_id]['status']    = 'cancelled'
                ev = _pause_events.get(stream_id)
                if ev is not None:
                    ev.set()
                return jsonify({'ok': True, 'message': 'تم طلب الإلغاء'})
        return jsonify({'ok': False, 'error': 'stream غير موجود'})

    @flask_app.route('/webapp/richtext/stream/pause', methods=['POST'])
    def richtext_stream_pause():
        from flask import request, jsonify
        body      = request.get_json(force=True) or {}
        stream_id = body.get('stream_id', '')
        chat_id   = int(body.get('chat_id', 0) or 0)
        init_data = body.get('_tg_init_data', '') or request.headers.get('X-Tg-Init-Data', '')
        with _streams_lock:
            s = _active_streams.get(stream_id)
            if not s:
                return jsonify({'ok': False, 'error': 'stream غير موجود'})
            owner_chat = s.get('chat_id')
            if s.get('status') not in ('streaming',):
                return jsonify({'ok': False, 'error': 'البث ليس قيد التشغيل حالياً'})
        # [FIX] كان هذا المسار بلا أي تحقق — أي شخص يعرف stream_id يوقف بث
        # مجموعة لا يملك صلاحية إدارتها.
        if not _verify_user(init_data, chat_id or owner_chat):
            return jsonify({'ok': False, 'error': 'غير مصرح'}), 403
        ev = _pause_events.get(stream_id)
        if ev is None:
            return jsonify({'ok': False, 'error': 'تعذّر إيجاد جلسة البث'})
        ev.clear()
        logger.info(f'[stream] {stream_id}: طُلب الإيقاف المؤقت')
        return jsonify({'ok': True, 'message': 'تم إيقاف البث مؤقتاً'})

    @flask_app.route('/webapp/richtext/stream/resume', methods=['POST'])
    def richtext_stream_resume():
        from flask import request, jsonify
        body      = request.get_json(force=True) or {}
        stream_id = body.get('stream_id', '')
        chat_id   = int(body.get('chat_id', 0) or 0)
        init_data = body.get('_tg_init_data', '') or request.headers.get('X-Tg-Init-Data', '')
        with _streams_lock:
            s = _active_streams.get(stream_id)
            if not s:
                return jsonify({'ok': False, 'error': 'stream غير موجود'})
            owner_chat = s.get('chat_id')
        # [FIX] نفس نقص التحقق الموجود في /pause — أُضيف هنا أيضاً.
        if not _verify_user(init_data, chat_id or owner_chat):
            return jsonify({'ok': False, 'error': 'غير مصرح'}), 403
        ev = _pause_events.get(stream_id)
        if ev is None:
            return jsonify({'ok': False, 'error': 'تعذّر إيجاد جلسة البث'})
        ev.set()
        logger.info(f'[stream] {stream_id}: طُلب الاستئناف')
        return jsonify({'ok': True, 'message': 'تم استئناف البث'})

    logger.info('[stream_engine] تم تسجيل مسارات البث (v4.0)')


# ══════════════════════════════════════════════════════════════════════════════
#  §7  دوال مساعدة
# ══════════════════════════════════════════════════════════════════════════════

def _verify_user(init_data: str, chat_id: int) -> Optional[int]:
    """
    [FIX] يُفوَّض بالكامل إلى rich_text_engine.verify_admin_request:
    توقيع initData (HMAC) + حداثة auth_date + is_admin_by_id الحقيقية.
    النسخة السابقة لم تتحقق من أي توقيع، وكانت تقرأ user.id من JSON غير
    موثوق داخل initData، ثم تبحث عن m._admin_cache وهو غير موجود على
    الإطلاق في Python1111 (الكاش الفعلي دوال في permissions_engine)،
    فكانت النتيجة رفض كل مشرف حقيقي والسماح لأي شخص يزوّر user.id
    بمعرّف المالك بتشغيل بث في أي مجموعة.
    """
    try:
        from rich_text_engine import verify_admin_request
        return verify_admin_request(init_data, chat_id)
    except Exception as e:
        logger.warning(f'[stream_engine] _verify_user: {e}')
        return None


def cleanup_old_streams(max_age_seconds: int = 3600):
    now = time.time()
    with _streams_lock:
        to_delete = [
            sid for sid, s in _active_streams.items()
            if now - s.get('started_at', now) > max_age_seconds
        ]
        for sid in to_delete:
            del _active_streams[sid]
    if to_delete:
        logger.info(f'[stream_engine] حُذف {len(to_delete)} stream قديم')

