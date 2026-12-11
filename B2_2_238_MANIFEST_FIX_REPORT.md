# تقرير إصلاح إخفاقات JVM 238 — عدد Activities في Manifest

## مصدر التشخيص

فُحص الأرشيف المرفق `jvm-test-reports-238.zip` مباشرةً. يحتوي على 91 ملف XML لنتائج الاختبارات وملخص Gradle.

النتيجة الإجمالية: 1,144 اختبارًا، 1,142 ناجحًا، وإخفاقان، دون أخطاء أو اختبارات متخطاة.

الإخفاقان:

1. `ShareConfigTest.onlyTheEditActivityWasAdded` — يتوقع 4 عناصر `<activity>` ووجد 5.
2. `ViewerOverlayConfigTest.noPermissionOrActivityWasAddedForTheOverlay` — يتوقع 4 عناصر `<activity>` ووجد 5.

كلا الاختبارين يقيسان العدد نفسه في `app/src/main/AndroidManifest.xml`؛ لذلك فهما عرضان لسبب واحد، وليس عيبين مستقلين.

## السبب الجذري

المصدر المرجعي `arabic-keyboard1-main (23).zip` يضم أربع Activities المعتمدة: `SettingsActivity` و`ClipEditActivity` و`ThemeSettingsActivity` و`ProtectionActivity`.

التعديل السابق لواجهة PIN أضاف Activity خامسة باسم `DeviceAuthActivity` لمصادقة قفل الجهاز. هذا التكرار غير مطلوب لأن مسار المصادقة صُمم ليستضيفه `ProtectionActivity` الموجودة. إبقاء Activity الخامسة يخرق اختباري البنية اللذين يمنعان إضافة Activity أخرى.

## التعديل

- استُعيد `app/src/main/AndroidManifest.xml` إلى صيغة المصدر (23) ذات الأنشطة الأربع، مع الإبقاء على `ProtectionActivity` و`ClipEditActivity` و`ThemeSettingsActivity` و`SettingsActivity` وعلى FileProvider الحالي.
- لم تُخفّض توقعات الاختبارات من 4 إلى 5، ولم تُعطل أي assertions.
- لم تُمس ملفات الخزنة أو التشفير أو خدمة IME أو توجيه الحافظة في هذه الدفعة.

## الملفات داخل الحزمة

- معدّل: `app/src/main/AndroidManifest.xml` — إزالة تسجيل Activity الخامسة غير المطلوبة.
- هذا التقرير يوضح السبب والفحوص.

## الفحوص المنفذة على محتوى الملف النهائي

- تحليل XML: ناجح.
- عدد عناصر Activity عبر XML: 4.
- عدد مطابقات التعبير نفسه الذي تستخدمه الاختبارات (`Regex("<activity")`): 4.
- أسماء Activities الأربعة تطابق الأسماء التي يسردها تعليق اختبار `ShareConfigTest`.
- `ProtectionActivity` موجودة، و`DeviceAuthActivity` غير مسجلة.
- FileProvider واحد كما تتطلب اختبارات المشاركة.
- لا تصريح INTERNET أو صلاحيات تخزين خارجي.
- مقارنة بايتية: ملف Manifest في الحزمة يطابق ملف Manifest الأصلي في أرشيف المشروع (23) تمامًا.
- اختبار سلامة ZIP وCRC: ناجح.

## ما لم يُنفذ

لم يُشغّل Gradle أو `:app:testDebugUnitTest` أو بناء APK في هذه البيئة. الفحوص المحلية المذكورة أعلاه تتحقق مباشرةً من شروط الاختبارين الفاشلين على ملف Manifest الذي سُلّم، لكنها لا تستبدل تشغيل CI كاملًا.

## حدود الإصلاح

هذه حزمة إصلاح للإخفاقين المحددين في التقرير 238 فقط. لا تعلن نجاح CI كاملًا ولا تغيّر منطق المصادقة؛ يجب تأكيد البناء وتشغيل JVM وInstrumentation في CI التالي قبل اعتماد المرحلة.
