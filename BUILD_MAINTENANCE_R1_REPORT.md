# صيانة البناء — Gradle/AGP/Kotlin + رفع APK (r1)

## حالة التحقق (صريحة)
**لم أشغّل أي بناء ولا GitHub Actions**: بيئتي بلا Gradle/JDK/Android SDK/شبكة ولا وصول إلى مستودعك. لذلك كل ما يلي **غير مُنفَّذ**: `gradle --version`، البناء والاختبارات (لا عدد اختبارات حقيقي)، إنتاج APK، الرفع، ظهور Artifact، التنزيل، SHA-256. المعيار النهائي لا يُغلق إلا بتشغيل CI عندك. لا حزمة APK هنا.

## الإصدارات
| الأداة | قبل | بعد |
|---|---|---|
| Gradle | 8.9 | 9.8.1 (مثبّت في setup-gradle) |
| AGP | 8.5.2 | 9.4.1 |
| Kotlin (KGP) | 1.9.24 | 2.5.0 |
| JDK | 17 | 17 (بلا تغيير) |
| upload-artifact | `@v7` | `@v7.0.2` |
| Build Tools في CI | 35.0.0 | 36.0.0 |
compileSdk/targetSdk = 35 وminSdk = 29 بلا تغيير. لم تُحدَّث اعتماديات التطبيق.

## ما تحققتُ منه من مصادر رسمية وما لم أتحقق منه
- موثّق: AGP 9.4 يتطلب Gradle ≥ 9.6.0 وBuild Tools 36.0.0 وJDK 17 (ملاحظات إصدار AGP 9.4.0). 9.8.1 ≥ 9.6.0 ✔.
- موثّق: توثيق Gradle يذكر اختبار Gradle مع Kotlin حتى 2.5.0-Beta1 ومع AGP 9.0 حتى 9.5.0-alpha10 ⇒ مجموعتك (Gradle 9.8.1 + AGP 9.4.x + Kotlin 2.5) ضمن المدى المتوقع، لكنه لا يؤكد 2.5.0 النهائي حرفيًا.
- موثّق: AGP 9 يفعّل Kotlin المدمج؛ يجب إزالة `org.jetbrains.kotlin.android` ونقل `kotlinOptions` إلى `kotlin { compilerOptions }`؛ وتثبيت KGP يتم بـ`classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:VERSION")` في ملف البناء الأعلى.
- موثّق: `actions/upload-artifact` v7.0.2 موجود؛ وهو نفس الـcommit (`cf430e0…`) الذي حلّ إليه `@v7` في سجلك، فلا فرق سلوكي من التثبيت.
- **غير مؤكد من مصادري**: وجود AGP **9.4.1** وGradle **9.8.1** وKotlin **2.5.0** كإصدارات نهائية بأرقامها الدقيقة (وجدتُ 9.4.0 وتوثيقًا لـKotlin 2.5.x). أخذتُها من بطاقتك. إن لم يوجد أحدها يفشل CI عند الحل برسالة واضحة.
- **غير مؤكد**: هل KGP 2.5.0 المثبَّت عبر classpath يقبله AGP 9.4.1 دون تحذير؛ يظهر في أول تشغيل.

## الملفات المعدّلة (فقط)
- `build.gradle.kts`: إزالة `org.jetbrains.kotlin.android`، AGP → 9.4.1، إضافة `buildscript { classpath(kotlin-gradle-plugin:2.5.0) }` مع مستودعي google/mavenCentral.
- `app/build.gradle.kts`: إزالة `org.jetbrains.kotlin.android`؛ `kotlinOptions { jvmTarget = "17" }` → `kotlin { compilerOptions { jvmTarget = JVM_17 } }`. باقي الملف كما هو.
- `.github/workflows/build.yml`: Gradle 9.8.1؛ خطوة `gradle --version` تظهر في السجل؛ `build-tools;36.0.0` بدل 35.0.0 (مطلوب لـAGP 9.4)؛ تحقق APK أقوى؛ رفع بالمواصفات المطلوبة.
لم يُمسّ: `gradle.properties`، `settings.gradle.kts`، أي شيفرة تطبيق أو اختبار. لا Version Catalog ولا Wrapper في المشروع.

## تعديل سير العمل
- **التحقق**: يطبع كل ملفات APK، ويفشل إن لم يوجد **ملف واحد بالضبط** في `app/build/outputs/apk/debug`، أو كان فارغًا (`-s`)؛ ثم يطبع الحجم وSHA-256 ويكتبهما في Step Summary.
- **الرفع**: `actions/upload-artifact@v7.0.2`، `name: arabic-smart-keyboard-debug-apk`، `path: app/build/outputs/apk/debug/*.apk`، `if-no-files-found: error`، `retention-days: 14`. بلا `continue-on-error` ولا `if: always()`؛ يعمل فقط بعد نجاح الخطوات السابقة. المسار الفعلي تأكد من سجلك السابق: `app/build/outputs/apk/debug/app-debug.apk` (5.7M).
- الصلاحيات والأسرار لم تتغير (`contents: read` يكفي للرفع).

## بشأن «Artifacts: -» — ما يقوله سجلك فعلًا
سجل التشغيل الذي أرسلتَه (Run 47072792974) يُظهر أن الرفع **نجح**: `Artifact arabic-keyboard-debug-apk successfully finalized`، Artifact ID `15702064654`، الحجم 2,135,770 بايت (ZIP مضغوط من APK حجمه 5.7M)، مع رابط تنزيل. أي أن الملف لم يكن مفقودًا ولا المسار خاطئًا في ذلك التشغيل. **لا أستطيع إثبات سبب ما رأيتَه في صفحة Summary** من السجل؛ المرشّحات: صفحة قُرئت قبل اكتمال الفهرسة، أو عرض الجوال، أو تشغيل آخر، أو ملاحظة عن ملخص Gradle (جدول Job Summary الذي ينتجه setup-gradle لا يسرد Artifacts أصلًا). لذلك التعديلات أعلاه **تقوّي** التحقق والرفع لكنها لا تعالج عطلًا مثبتًا. عند أول تشغيل جديد افحص قسم Artifacts في أسفل صفحة التشغيل نفسها (Run page لا صفحة Job)، وأرسل لقطة إن بقيت «-».

## اقتراح غير مطبَّق (قرارك)
الـArtifact يُنزَّل ZIP؛ على الهاتف يلزم فك الضغط. `upload-artifact@v7.0.2` يدعم `archive: false` لرفع الملف كما هو (APK مباشرة) لكنه يتجاهل `name` ويسمّي الأثر باسم الملف (`app-debug.apk`) ويشترط ملفًا واحدًا. لم أطبقه لأن بطاقتك حدّدت `with:` صراحةً.

## ما لم يُنفَّذ / مخاطر
- كل خطوات الاختبار 1–7 في بطاقتك وقسم 7 (التنزيل وSHA-256): تنتظر تشغيل CI. سجّل منه عدد الاختبارات الحقيقي وSHA-256 (يظهر في Step Summary).
- مخاطر ترقية محتملة (لم أستطع فحصها): تحذيرات/أخطاء DSL الجديدة في AGP 9، اعتماد `androidx.core:core:1.13.1` مع compileSdk 35 (بقي كما هو)، ونقل Kotlin 1.9→2.5 قد يكشف أخطاء ترجمة في الشيفرة أو الاختبارات. لم أعدّل شيفرة لتفادي ذلك؛ إن ظهر خطأ أرسل السجل وأعالجه ضمن r2 بأضيق تعديل.
- `gradle.properties` فيه مسافة بادئة في أول سطر (` android.useAndroidX=true`)؛ Java Properties تتجاهلها فتركته.
