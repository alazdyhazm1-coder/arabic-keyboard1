# المرحلة 8.1 — CHECKPOINT2 (نقطة مراجعة فقط، ليست تسليمًا نهائيًا)

## حالة التحقق (صريحة)
- **لم يُشغَّل أي بناء ولا أي اختبار Gradle.** بيئة التنفيذ بلا Gradle ولا Kotlin ولا Android SDK ولا شبكة (JDK 21 فقط).
  كل كود Kotlin وكل اختبار هنا **غير مُترجَم وغير مُشغَّل**. قد توجد أخطاء ترجمة.
- لم يُتحقق من Commit خط الأساس (الأرشيف بلا بيانات Git). المصدر المرفق يضم نحو 200 ملف لا 46 كما تذكر المواصفة.
- الفحص الفعلي الوحيد: `tools/verify_schema_sqlite.py` على SQLite حقيقية (Python sqlite3) لأوامر ترقية المخطط v1→v2
  المقروءة من `ClipSchema.kt`: بيانات R11 تبقى، الأعمدة الجديدة بقيمها الافتراضية، فشل الترقية يتراجع كاملًا وتنجح إعادة المحاولة،
  والمخطط الجديد مكافئ لـv1+الترقية. **لا يختبر صنف `SqliteClipStorage` ولا Android.** (الأمر: `python3 tools/verify_schema_sqlite.py app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipSchema.kt`)
- اختبارات الهاتف وGitHub Actions وAPK: لم تُنفَّذ.

## الملفات المحذوفة
لا ملفات محذوفة. (حُذفت دوال واختبارات داخل ملفات قائمة؛ انظر البند «إزالات».)

## الملفات الجديدة
- `clip/ClipSchema.kt` — نصوص SQL: مخطط v1 الحرفي، أوامر الترقية 1→2، مخطط الإنشاء الحالي.
- `clip/ClipPreview.kt` — ذيل المعاينة (آخر 64 مجموعة محارف)، قراءة نطاقية لنافذة 1KB تتوسع حتى 64KB.
- `ClipRecencyOrderingTest.kt`, `ClipActionRecordingTest.kt`, `ClipPreviewTailTest.kt`.
- `tools/verify_schema_sqlite.py`.

## الملفات المعدّلة (مختصر)
- **ClipModels**: حقول `lastAction`, `lastActionAt`, `previewTail` (بقيم افتراضية)، `ClipAction`، `ClipSnapshot.recentId`.
- **SqliteClipStorage / ClipStorage**: ترقية v1→v2 داخل معاملة؛ `recordAction`, `maxActionAt`, `setPreviewTails`, `deleteMany`.
- **ClipOrdering**: مقارنات المثبتة (آخر إجراء ثم pin_pos ثم id) وغير المثبتة (آخر إجراء ثم updated_at ثم id)، `recentId`, `display`, `nextActionStamp`.
- **ClipRepository**: `recordAction` (ختم رتيب، معاملة واحدة)، `saveCaptured` (COPY)، `saveFromEditor` (EDIT)،
  `updateText` يسجل EDIT بعد Updated/MergedInto فقط، `backfillPreviewTails` (20 صفًا/معاملة)، `snapshot` بترتيب العرض.
  **حُذف `storage.touch` من مسار Duplicate** في `save()` (بطلب المراجعة): `updated_at` لا يتغير عند التكرار.
- **ClipManager**: ملء ذيل المعاينة بعد reconcile في الخيط نفسه + إشعار واحد؛ `recordAction(id, action)`.
- **ClipCapture**: يستدعي `saveCaptured`.
- **ClipPaster / ArabicImeService**: `onCompleted` يُستدعى عند COMPLETED فقط → تسجيل PASTE. SHARE بعد نجاح `startActivity`.
- **ClipViewerPanel**: COPY بعد نجاح `setPrimaryClip`.
- **إزالة paused**: ClipSettings (ترحيل تلقائي متكرر بأمان: paused=1 ⇒ enabled=0؛ ثم حذف المفتاح)، CaptureSettings/CaptureFlow/CaptureGate/ClipPolicy، SettingsActivity، رسالة القائمة الفارغة.
- **ClipboardPanel**: حذف أزرار الإيقاف المؤقت وتفعيل/إيقاف الالتقاط وبطاقة الإفصاح المحلية وزرّي «المثبت: أعلى/أسفل».
- **اختبارات معدّلة**: CaptureFlowTest, CaptureGateTest, ClipPolicyTest, ClipSettingsTest (+4 اختبارات ترحيل), ClipLiveRefreshTest,
  ClipRepositoryTest, ClipEditRepositoryTest (محاكيات التخزين + اختبارات Duplicate/COPY), ClipOrderingTest.

## إزالات
- `ClipRepository.movePinned` و`ClipOrdering.movePinned` بعد التحقق: المستهلك الوحيد كان `ClipboardPanel.moveSelected`.
- اختباراتها: واحد في ClipRepositoryTest واثنان في ClipOrderingTest (لإزالة الوظيفة نفسها).
- `paused` وما يتبعه (انظر أعلاه).

## قرارات وملاحظات للمراجعة
1. Duplicate لا يلمس `updated_at` بعد الآن (تنفيذ ملاحظة المراجع)؛ الحداثة من `last_action_at` فقط.
2. `preview_tail`: `NULL` = لم يُملأ، `""` = لا ذيل مطلوب أو تعذر الاستخراج (لا إعادة محاولة). حد التغطية المحافظ: `charCount ≤ 200` دون علامات اقتطاع.
3. اختبار `ClipPaster`/PASTE وSHARE وCOPY على مستوى Android غير مغطى بوحدات؛ يحتاج اختبار هاتف.
4. أخطر نقاط الترجمة المحتملة: ملفات الاختبار الجديدة (واجهات `ClipByteSource`, `ClipBodies` في المحاكيات المعاد كتابتها) والتعديلات على `ClipboardPanel`.
5. اختبارات الأعلام/ZWJ في `ClipPreviewTailTest` تعتمد على سلوك `UnicodeText` وقد تحتاج ضبطًا بعد أول تشغيل.

## المتبقي (غير منفّذ)
معاينة 27+3+27 وكثافة الصفوف؛ إعادة تشكيل ClipboardPanel والشريط السفلي وصفحة معلومات الحافظة؛ الحذف الجماعي الذري وتوسيع reconcile؛
NEW_CLIP في ClipEditActivity؛ تشخيص التمرير على الهاتف؛ Gradle وGitHub Actions وAPK.
