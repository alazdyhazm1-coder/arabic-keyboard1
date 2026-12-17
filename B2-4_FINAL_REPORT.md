# B2-4 — التقرير النهائي للقبول

**الحالة: مقبول ومغلق ضمن النطاق المحدد.**

## المستودع والمرجع
- Repository: `alazdyhazm1-coder/arabic-keyboard1`
- Branch: `phase8_3-b2-4-drafts-session`
- Baseline: `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`
- W3 code/test commit validated by CI: `b2ee710f142b850270fbe4ca43ac777b14f276ce`
- Permanent APK: `arabic-smart-keyboard-signed-apk-27-1`
- Package: `com.arabicsmart.keyboard`
- Version: `0.1.258` / `100258`
- Permanent signing certificate SHA-256: `5284b49d28dd510904cd19c4740c721009a7054d99923e6cbd777c9cc4e5fffb`
- The project owner confirmed successful update installation.

## نتائج CI المنسوبة إلى Commit الصحيح
Actions run [49910085612](https://github.com/alazdyhazm1-coder/arabic-keyboard1/actions/runs/49910085612), run number 27, was successful on `b2ee710f142b850270fbe4ca43ac777b14f276ce`.

| مجموعة الاختبارات | النتيجة |
|---|---:|
| JVM | 1193/1193 |
| Instrumentation API 29 | 93/93 |
| Instrumentation API 30 | 93/93 |
| التوقيع الدائم والتحقق من الشهادة وبيانات APK ورفع Artifact | PASS |

الاختبار `resetPinDuringEncryptedCoordinatorAutosaveKeepsSessionAndLatestGeneration` موجود وناجح في تقريري API 29 وAPI 30.

## نتائج الهاتف W4
جميع الحالات أدناه حسب تأكيد صاحب المشروع بتاريخ 2026-12-17:

| الاختبار | الحالة | الملاحظة |
|---|---|---|
| W4.1 استمرارية المسودات المشفّرة | PASS | قبول صاحب المشروع |
| W4.2 فرض إيقاف Android وإعادة التشغيل | PASS | بعد Force stop ظهرت الخزنة مقفلة؛ وبعد المصادقة استُعيد آخر تعديل للمقطع نفسه |
| W4.3 القفل الطبيعي واستعادة المحررات | PASS | قبول صاحب المشروع |
| W4.4 إعادة تعيين PIN | PASS | قبول صاحب المشروع |
| W4.5 ترحيل BIN/TMP | PASS | قبول صاحب المشروع؛ أكد بقاء المقاطع القديمة ظاهرة كما كانت |
| W4.6 الأداء وحدود ClipLimits | PASS | قبول صاحب المشروع |

**ملاحظة الواجهة:** لا يوجد زر قفل مخصص داخل قسم الحافظة، وفق إفادة صاحب المشروع. سُجلت هذه الملاحظة دون إضافة زر أو تغيير موضعه أو تصميمه. لا تغيّر حالة نجاح اختبارات W4 التي أكدها صاحب المشروع.

**قيد القياس:** لم تتضمن إفادة W4.6 قيمًا رقمية لأزمنة الحفظ والاستعادة أو استهلاك الذاكرة أو المساحة الحرة؛ لذلك PASS هنا قبول وظيفي مُعلن من صاحب المشروع، وليس تقرير benchmark رقميًا.

## المراجعة النهائية للفروق
مقارنة الشجرة الكاملة بنقطة الأساس أظهرت 30 مسارًا متغيرًا، دون حذف ملفات. التصنيف:

- **15 ملفًا** لمنطق التطبيق: المنسق، السجلات والمخزن المشفّر، تكامل المحرر، إدارة القفل والجلسة، وحاوية Application.
- **ملف Manifest واحد** و**ملف app/build.gradle.kts واحد**.
- **7 ملفات اختبارات**: اختبارا Android instrumentation وخمسة اختبارات JVM.
- **4 ملفات بنية تحتية/CI**: Gradle root/settings، وworkflow، وUTP diagnostics init script.
- **ملفا وثائق**: ANDROID_SIGNING_SETUP.md وB2-4_PROGRESS.md.

### نتائج الفحص الأمني والبنيوي
- تعديل Manifest الوحيد هو تسجيل `.ArabicSmartKeyboardApplication`. لم تضاف أو تتغير صلاحيات، ولم يتغير applicationId.
- `ClipLimits.kt` لم يتغير: 300 مقطع، 10,000 سطر، 1,000,000 نقطة Unicode لكل مقطع، و100 MiB إجماليًا.
- لم تتغير خوارزمية AES-GCM أو صيغة EncryptedBlockFormat أو EncryptedBlockWriter أو تطبيق KeyWrapper. المخزن المشفّر الجديد يعيد استخدام صيغة A1 وAES-GCM، ويضيف نطاق تغليف للمسودات بالمعرّف `ASKDRAFT-KEY-V1`.
- لم يُضف منفّذ خلفي موازٍ؛ استُخدم منفّذ `clip-io` الموجود.
- لا يُحذف مصدر BIN/TMP قبل كتابة النسخة المشفّرة وقراءتها والتحقق منها.
- تغييرات المستودعات وملفات CI/UTP مصنفة كبنية تحتية، وليست تعديلات على منطق التطبيق.
- إعدادات التوقيع تستعمل الشهادة الدائمة المعتمدة نفسها؛ لم يُنشأ مفتاح بديل.

## القيود والاختبارات غير المقاسة
- نتائج الهاتف W4 مقبولة بتأكيد صاحب المشروع، لكن طراز الجهاز وإصدار Android/API لم يردا في ملخص النتائج.
- W4.6 لا يتضمن قياسات رقمية منشورة.
- ملاحظة غياب زر القفل المخصص باقية دون تغيير واجهة.
- لم تُعَد اختبارات CI بعد تحديثات التوثيق؛ لم يتغير كود التطبيق أو الاختبارات بعد Commit الاختبار `b2ee710...`.

## حالة الفروع
- `main` بقي عند `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`.
- لم يُنشأ فرع بديل، ولم يحدث دمج، ولم يبدأ B2-5.

**الخلاصة:** W1 وW2 وW3 وW4 مقبولة؛ B2-4 مغلقة ضمن النطاق المتفق عليه. ملف ZIP النهائي يحتوي فقط الملفات الثلاثين الجديدة أو المعدّلة قياسًا إلى نقطة الأساس، دون .git أو ملفات بناء أو APK أو مفاتيح توقيع أو سجلات Actions أو التقرير النهائي المستقل.


## Final patch archive
- File: `B2-4_FINAL_PATCH.zip`
- Contents: exactly 30 added/modified repository paths compared with baseline `110e757ff0a8e0fb3ac54696807be2eb17ac5c8b`; no deleted paths.
- SHA-256: `8fef908fdd6dda8449b93cca57e0070d3848383943c534242c6c6ecff3e4eda1`
- Archive size: 467527 bytes.
- The report and archive itself are outside the archive.
