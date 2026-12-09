# المرحلة 8.2 — B2-1: إصلاح الاختبار البنيوي (FIX1)

**الحالة:** الإصلاح مكتوب ومُراجَع، **غير مُشغَّل في بيئتي** (لا Kotlin/Gradle/Android SDK ولا شبكة). تشغيل اختبارات الوحدة وAPI 29/30 وassembleDebug يتم على CI بعد رفع هذه الحزمة؛ لا أدّعي نتيجة لها.

## 1. تشخيص السجل (logs_130353788436، SHA-256 `ff29feb3…d3`، APP_VERSION_CODE 100224)

| الوظيفة | النتيجة في تلك الجولة |
|---|---|
| الترجمة | نجحت (لا أخطاء ترجمة في B2-1) |
| اختبارات الوحدة | 1091 اختبارًا، **1 فاشل** فقط: `ProtectionStructureTest.clipManagerAndTheLegacyRepositoryAreNotWiredToTheVault` عند السطر 75 |
| Instrumentation API 30 | 53 اختبارًا، 53 نجح، 0 فشل، **0 skipped** |
| Instrumentation API 29 | 53 اختبارًا، 53 نجح، 0 فشل، **0 skipped** |
| assembleDebug | نُفِّذت مهامّ `packageDebug`/`assembleDebug` في السجل، لكن خطوة رفع الـAPK لم تُنفَّذ بسبب فشل الاختبار، فلا دليل في السجل على وجود APK مُنتَج |

(53 = 39 اختبارًا سابقًا + 14 اختبار VaultManager الجديدة؛ لم يُتخطَّ أي اختبار يعتمد على قفل الشاشة.)

## 2. السبب

الفحص كان يبحث عن النص `ClipManager` في **الملف الخام**، فاصطاد شرح KDoc في `VaultManager.kt` («لا علاقة له بـClipManager»). لا اعتماد برمجي فعلي. والأمر نفسه كان سيُسقط السطر 78 تاليًا لأن `ProtectionActivity.kt` تذكر `ClipManager` في KDoc أيضًا، فعالجتُ الفحصين معًا. (توجد كذلك إشارة `ClipAccessAuthority` في KDoc الخاص بـ`addLockListener`، وتغطيها المعالجة نفسها.)

## 3. الإصلاح (ملف اختبار واحد فقط)

`app/src/test/java/com/arabicsmart/keyboard/ProtectionStructureTest.kt`:

1. دالة مساعدة `codeOnly()` تزيل التعليقات فقط: السطرية، والكتلية **المتداخلة** (كما تفعل Kotlin)، وشروح KDoc. وتُبقي **كل ما عداها**: الشيفرة، وأيضًا محتوى النصوص العادية والخام والأحرف، فلا تبتلع `//` داخل نص ما بعدها (مثل `"http://…"`)، ويظل أي import أو استدعاء أو اسم داخل نص مكشوفًا.
2. الاختبار الأصلي **باقٍ بالاسم وبكل شروطه** (نفس الشروط ونفس استدعاءات `assertFalse` السبعة، بلا حذف أي واحد)، لكن على الكود بعد إزالة التعليقات: ملفات `clip/` الخمسة لا تذكر `VaultManager`/`VaultSession`، و`VaultManager`/`ProtectionActivity` لا تذكران `ClipManager`/`SecureClipRepository`/`ClipAccessAuthority` في الكود.
3. اختباران جديدان يمنعان أن يتحول الإصلاح إلى إضعاف صامت:
   - `commentStrippingDropsCommentedMentionsButKeepsEveryRealReference`: مصدر تجريبي فيه KDoc وتعليق سطري وكتلة متداخلة وتعليق ذيلي **ومعها** import واستدعاءان حقيقيان ونص يحوي `//`؛ يتأكد أن المذكور في التعليقات يُحذف وأن الاعتماد الحقيقي يبقى مكشوفًا (عدد `ClipManager` = 1، وهو الـimport).
   - `commentStrippingDoesNotBlankTheRealSources`: يتأكد أن الإزالة لا تُفرغ الملفين الفعليين (يبقى `class VaultManager` و`VaultCore(` و`executor.execute` و`class ProtectionActivity` و`VaultManager.get(this)`)، وإلا نجح فحص الاستقلال دون معنى.

**لم يُمسّ:** `VaultManager` و`VaultCore` و`VaultSession` وأي منطق تشفير أو مصادقة، ولا أي اختبار آخر ولا أي شرط أمني (اختبارات `ProtectionStructureTest` الأخرى كما هي حرفيًا)، ولا Gradle/المانيفست/التوقيع/`applicationId`. ملفات `clip/` الأخرى (ومنها `SecureClipRepository` و`ClipAccessAuthority` من B1 اللتان تستعملان `VaultSession` عمدًا) خارج نطاق هذا الاختبار كما كانتا.

## 4. ما تحققتُ منه وما لم أتحقق منه

- **تحققتُ يدويًا (محاكاة الخوارزمية نفسها بـPython على الملفات الحقيقية، وهي ليست تشغيلًا لـKotlin):** بعد إزالة التعليقات لا يبقى `ClipManager` ولا `SecureClipRepository` ولا `ClipAccessAuthority` في `VaultManager.kt` ولا `ProtectionActivity.kt`، وتبقى الكلمات الحارسة المذكورة أعلاه؛ والمصدر التجريبي يعطي النتائج المتوقعة للاختبارين الجديدين. وتوازن الأقواس سليم، وهذا الملف هو الوحيد المختلف عن حزمة B2-1 المُسلَّمة بايتًا ببايت.
- **لم أُشغِّل:** اختبارات الوحدة، API 29، API 30، assembleDebug، ولم أفحص APK. المطلوب منك: رفع الحزمة وتشغيل Actions، والنتيجة المتوقعة: 1093 اختبارًا (1091 + 2 جديدة)، كلها ناجحة، وInstrumentation 53/53 دون تغيير لأن الإصلاح اختبار JVM فقط، وAPK يُنتَج ويُرفَع. إن اختلفت النتيجة فأرسل السجل.

## 5. الرفع

الحزمة تحوي ملفين فقط بمساراتهما من جذر المستودع: الاختبار المُصلَح وهذا التقرير. فُكّها فوق فرع B2-1 (لا `main`). لا انتقال إلى B2-2.
