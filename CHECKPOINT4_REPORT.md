# المرحلة 8.1 — CHECKPOINT4 (تراكمية، نقطة مراجعة؛ ليست اكتمال المرحلة)

## الحالة: لم يُشغَّل الأمر الكامل في بيئتي
`gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug` **لم أستطع تشغيله** (لا Gradle ولا Kotlin ولا Android SDK ولا شبكة).
شرط «نجاح الأمر الكاملي» الذي طلبتموه لم يتحقق من جهتي؛ الحزمة مجهزة لتشغيل CI. **لا أعلن نجاحًا.**

سجل CI السابق (CHECKPOINT3): ترجمة التطبيق نجحت، ترجمة الاختبارات نجحت، `assembleDebug` نجحت، 714 اختبارًا اكتمل، 1 فشل، 713 ناجحًا.
الفاشل: `ClipEditRepositoryTest.editingToTheItemsOwnTextChangesNothingAndDeletesNothing` (السطر 505).
نتائج CP4 على CI: **لم تُعرف بعد.**

## السبب والقرار (معتمد من صاحب المراجعة)
تسجيل EDIT كان يُنفَّذ بعد كل `Updated`، بما فيها «النص نفسه» (selfSame) فيتغير `last_action`/`last_action_at` وينكسر اختبار R11.
القرار: **لا يُسجَّل EDIT إلا عند تعديل فعلي في المحتوى.**

## التغيير (ملفان فقط عن CP3)
1. `app/src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipRepository.kt`
   - حُذف المغلّف الذي كان يسجل بعد اكتمال `updateText` بحسب نوع النتيجة (معالجة لاحقة شكلية).
   - تسجيل EDIT صار عند نقطتي التعديل الفعلي نفسيهما داخل المنطق:
     - بعد نجاح `updateContent` وحذف الجسم القديم (`Updated` الفعلي) → EDIT على المقطع نفسه.
     - بعد نجاح الدمج في `mergeInto` → EDIT على المقطع الناجي.
   - مسار `selfSame` يعود قبل الكتابة بلا تسجيل ولا تغيير `updated_at` ولا ملفات.
   - `NotFound` و`Rejected` و`Failed` لا تسجل (كما كان).
2. `app/src/test/java/com/arabicsmart/keyboard/ClipActionRecordingTest.kt` — ثلاثة اختبارات جديدة:
   - `selfSameSaveRecordsNoEditAndChangesNothing`: الصف مطابق تمامًا، لا إجراء، `updated_at` والأجسام وأكبر ختم وسطر الحداثة بلا تغيير.
   - `selfSameSaveKeepsAnExistingActionStampUntouched`: ختم سابق (COPY) يبقى كما هو.
   - `realChangeAfterSelfSameStillRecordsEdit`: بعد selfSame يبقى التعديل الفعلي يسجل EDIT.
   لم يُعدَّل `ClipEditRepositoryTest` ولا أي اختبار قائم ولم يُضعَّف.
   الاختبارات القائمة `updatedRecordsEditOnSameClip` و`mergedIntoRecordsEditOnSurvivor` وغيرها بلا تغيير.

## الملفات المحذوفة
لا توجد ملفات محذوفة مقارنة بـR11.

## المحتوى
الحزمة تراكمية: 30 ملفًا جديدًا/معدّلًا مقارنة بـR11 (نفس المجموعة) + هذا التقرير + `tools/verify_schema_sqlite.py`.
تغييرات CP2/CP3 كما في تقاريرهما (حداثة الاستخدام، SQLite v2، ذيل المعاينة، إزالة paused وترحيلها، إزالة movePinned، تسجيل COPY/PASTE/SHARE/EDIT، حذف touch من Duplicate، إصلاحا ترجمة الاختبارات).
المتبقي من 8.1: معاينة 27+3+27، اللوحة وصفحة المعلومات، الحذف الذري وreconcile، NEW_CLIP، التمرير.
