# المرحلة 8.2 — الدفعة A2: إدارة المفاتيح وتغليف VMK والتحقق بالرقم السري وAndroid Keystore (CHECKPOINT1)

## حالة التحقق (صريحة)
- **لم أترجم ولم أشغّل شيئًا** (لا Kotlin/Gradle/JDK/SDK/محاكي في بيئتي). كل الشيفرة والاختبارات (JVM وInstrumentation) والتعديلات على `build.gradle.kts` و`build.yml` **غير مُترجَمة وغير مُشغَّلة**. لا APK. نتائج JVM وInstrumentation على API 29 وAPI 30 وSHA-256 للـAPK: **غير معروفة** حتى يشغّلها CI عندك. راجعتُ توازن الأقواس وأسماء الواجهات يدويًا فقط.
- الأساس: الأرشيف `arabic-keyboard1-main (16)`. تحققتُ من وجود ملفات A1 (`EncryptedBlockFormat` و`EncryptedBlockWriter` و`EncryptedBlockByteSource` و`KeyWrapper`/`AesGcmKeyWrapper`) وأن Workflow يثبّت Gradle 9.9.3 بفحص صارم. **لا يمكنني التحقق من نجاح CI السابق لـA1** (لا سجل). لم أعدّل أي ملف من A1 ولا أي ملف تطبيق قائم.

## 1. بنية VMK والغلافين
- **VMK:** 32 بايتًا من `SecureRandom`، يُنشأ مرة واحدة في `VaultCore.setup`، لا يُشتق من الرقم، لا يُكتب على القرص مكشوفًا، ولا في SQLite/SharedPreferences/Bundle.
- **غلاف PIN:** `magic(8) | version u16 | type=1 | vaultId(16) | kdfVersion u16 | iterations u32 | salt(16) | iv(12) || VMK مشفرًا(32) || وسم(16)` = 109 بايتًا.
- **غلاف الجهاز:** `magic | version | type=2 | vaultId(16) | iv(12) || VMK مشفرًا || وسم` = 87 بايتًا (بلا معاملات KDF).
- **AAD** = كل الترويسة (الإصدار والنوع ومعرّف الخزنة ومعاملات KDF والملح). تعديل أي بايت فيها يفشل المصادقة أو التحليل.
- **سجل الخزنة** `VaultRecord`: الغلافان في ملف واحد (212 بايتًا) يُستبدل بكتابة ذرية (مؤقت + fsync + `ATOMIC_MOVE`)، فيُستبدل غلاف الرقم دون المساس بغلاف الجهاز. موقع الملف في التطبيق لم يُربط بعد (B/C).
- **`VaultSession`:** تملك VMK في الذاكرة فقط (ليست Singleton)، تُغلق صراحةً (مسح بأفضل جهد)، وكل عملية بعد الإغلاق تُرفض بـ`SESSION_CLOSED`. تقدّم `keyWrapper()` متوافقًا مع واجهة A1 (`KeyWrapper`)، ويفشل بعد الإغلاق (لا يُستخدم مفتاح مصفَّر).
- حالات الخزنة: `UNINITIALIZED / LOCKED / UNLOCKED / PEPPER_MISSING / DEVICE_KEY_MISSING / DEVICE_KEY_INVALIDATED / ENVELOPE_CORRUPT / AUTH_REQUIRED`، وأخطاء مميزة (`VaultError`) تفصل: رقم خاطئ، قفل مؤقت، مصادقة مطلوبة/ملغاة/فاشلة، مفتاح مبطل/مفقود، Pepper مفقود، غلاف تالف، إصدار غير مدعوم... **لا يتحول فشل فك التشفير إلى إنشاء خزنة جديدة**: `setup` يرفض (`ALREADY_INITIALIZED`) إن وُجد أي سجل حتى التالف.

## 2. KDF الفعلي
`raw = PBKDF2-HMAC-SHA256(pin, salt16, 600,000 تكرار، 256 بت)` ثم `wrapKey = HMAC-SHA256(Pepper في Keystore, raw)`. الرقم `CharArray` (6 أرقام) بلا تحويل إلى String، و`PBEKeySpec.clearPassword()` في `finally`، ويُمسح الناتج الوسيط. مصفوفة الرقم المعطاة تُمسح في كل مسارات `VaultCore`. الإصدار والتكرارات والملح داخل الغلاف وموثَّقة. قيود الرفض: إصدار KDF ≠ 1 ⇒ `UNSUPPORTED_VERSION`؛ تكرارات خارج [100,000 ؛ 20,000,000] ⇒ `INVALID_PARAMS` (حد أدنى لرفض خفض مفتعل/تالف، وهو قراري التنفيذي؛ لا يعني خفض القيمة المعتمدة). **لم أقِس الزمن على POCO X2** (لا جهاز). الاشتقاق ثقيل عمدًا ويجب استدعاؤه من منفّذ خلفي (موثَّق في `VaultCore`؛ لا واجهة في A2).

## 3. مفاتيح Keystore
| Alias | النوع والوظيفة |
|---|---|
| `askb_vault_pepper_v1` | HMAC-SHA256، غير قابل للتصدير، بلا مصادقة مستخدم: Pepper لاشتقاق الرقم |
| `askb_vault_device_v1` | AES-256-GCM، مشروط بمصادقة المستخدم (صلاحية 30 ث): غلاف الجهاز لاستعادة VMK فقط |
| `askb_vault_attempts_v1` | HMAC-SHA256 مستقل: توثيق سجل المحاولات الخاطئة |
لا يُنشأ أي مفتاح بديلًا بصمت: `create()` يرفض إن وُجد، و`setup` وحدها (عند غياب السجل) و`resetPin` (استعادة صريحة بعد نجاح مصادقة الجهاز) تُنشئان Pepper ومفتاح التوثيق.

## 4. مسار API 29
`setUserAuthenticationRequired(true)` + `setUserAuthenticationValidityDurationSeconds(30)` (استدعاء مهمل معزول في `applyAuthenticationValidity`). رفض إنشاء المفتاح بلا قفل شاشة آمن ⇒ `NO_SECURE_LOCK_SCREEN`. `DeviceAuth.isDeviceSecure` و`confirmCredentialIntent` (KeyguardManager) جاهزتان. **استدعاء نافذة المصادقة نفسها غير منفّذ** (يحتاج Activity وجهازًا؛ الدفعة C).

## 5. مسار API 30+
`setUserAuthenticationParameters(30, AUTH_DEVICE_CREDENTIAL | AUTH_BIOMETRIC_STRONG)`، بلا `CryptoObject` (الاستعمال ضمن مدة الصلاحية بعد مصادقة النظام). استدعاء `BiometricPrompt` الأصلي مؤجل للدفعة C. لم أضف `androidx.biometric`.

## 6. تغيير الرقم وإعادة تعيينه (دون إعادة تشفير أي محتوى)
- **تغيير مع القديم:** فتح بالقديم (يُحسب كمحاولة) ← ملح جديد وغلاف جديد ← التحقق من فتحه ومطابقة VMK ← استبدال غلاف الرقم فقط ذريًا، وغلاف الجهاز يبقى كما هو بايتًا ببايت. فشل الكتابة يترك القديم صالحًا.
- **إعادة التعيين بالجهاز:** فك VMK بغلاف الجهاز (فشل ⇒ لا تغيير إطلاقًا) ← إعادة إنشاء Pepper/مفتاح التوثيق إن فُقدا ← غلاف جديد + تحقق ← استبدال ذري + تصفير العداد. VMK لا يتغير.
- إن فُقد Pepper: `PEPPER_MISSING` (لا يُحسب رقمًا خاطئًا ولا إخفاقًا) ويبقى مسار الجهاز.

## 7. سياسة المحاولات
4 إخفاقات بلا تأخير، ثم 30/60/120/240/480 ث، والعاشرة فما بعدها 900 ث. السجل (إخفاقات + وقت السماح) في ملف موثَّق بـHMAC من Keystore فلا يُصفَّر بإعادة التشغيل. يُسجَّل الإخفاق **قبل** التحقق (يُصفَّر عند النجاح، ويُعاد الوضع السابق عند أي خطأ غير WRONG_PIN فلا يُحسب فقد المفتاح/تلف الغلاف إخفاقًا). سجل تالف/معدَّل/موقَّع بمفتاح آخر ⇒ أقصى تأخير (لا تصفير). لا حذف بيانات مهما كثرت المحاولات، ولا مسار تجاوز؛ مصادقة الجهاز غير متأثرة بالتأخير. **حدود لا تُدَّعى:** حذف ملف السجل كاملًا يبدو سجلًا جديدًا، واستبدالُه بسجل أقدم موقَّع صالح تقنيًا، وتقديم ساعة الجهاز يقصّر التأخير، وجهاز مخترق/Root لا تمنعه هذه السياسة. فقد مفتاح التوثيق يعطّل مسار الرقم (`KEY_MISSING`) ويبقى مسار الجهاز (وإعادة التعيين تعيد إنشاءه).

## 8. الملفات
**جديدة** (`app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/`): `VaultErrors.kt` و`EnvelopeCipher.kt` و`VaultEnvelope.kt` و`PinKdf.kt` و`VaultSession.kt` و`VaultStore.kt` و`PinAttemptGuard.kt` و`VaultCore.kt` و`KeystoreKeys.kt` و`DeviceAuth.kt`. **اختبارات JVM جديدة** (`app/src/test/java/com/arabicsmart/keyboard/`): `VaultTestSupport.kt` و`PinKdfTest.kt` و`VaultEnvelopeTest.kt` و`VaultCoreTest.kt` و`PinAttemptGuardTest.kt` و`VaultSessionStoreTest.kt`. **Instrumentation جديد:** `app/src/androidTest/java/com/arabicsmart/keyboard/vault/KeystoreVaultInstrumentedTest.kt`.
**معدّلة:** `app/build.gradle.kts` (`testInstrumentationRunner` + `androidTestImplementation` لـ`androidx.test:runner:1.7.0` و`androidx.test.ext:junit:1.3.0` حسب D5؛ لم تُضف Espresso/UiAutomator/core)، و`.github/workflows/build.yml` (وظيفة جديدة `instrumented` فقط؛ وظيفة `build` كما هي).
`ShareConfigTest` يعدّ `implementation(` بحرف صغير فلا يتأثر بـ`androidTestImplementation(`؛ لم يُعدَّل. لم أعدّل أي اختبار قائم.

## 9. اختبارات JVM (83، غير مُشغَّلة)
`PinKdfTest` (12) و`VaultEnvelopeTest` (13) و`VaultCoreTest` (32) و`PinAttemptGuardTest` (14) و`VaultSessionStoreTest` (12). تغطي بنود البطاقة 1–17: الاشتقاق بالمواصفات، اختلاف الملح/الرقم/Pepper/التكرارات، فتح بالرقم الصحيح ورفض الخاطئ، تغيير الرقم دون تغيير VMK وفشل القديم ونجاح الجديد، إعادة التعيين بالجهاز، تلف الغلافين وتعديل AAD وإصدار KDF غير مدعوم وتكرارات غير صالحة، إغلاق الجلسة ورفض استعمالها، استمرار قفل المحاولات عبر إعادة إنشاء المخزن (ملفات حقيقية)، تصفير القفل بعد نجاح، والتدرج الكامل للتأخير، والتكامل مع صيغة A1 عبر جلستين، وفحوص نصية (لا سجلات/SharedPreferences/Recovery Key/SQLite/INTERNET). بدائل JCE لا تثبت سلوك Keystore.

## 10. Instrumentation (22 اختبارًا، غير مُشغَّلة؛ API 29 وAPI 30 منفصلان في CI)
Pepper الحقيقي (إنشاء، إعادة تحميل KeyStore، HMAC، عدم التصدير، لا استبدال صامت، فقد المفتاح) والخزنة مع Pepper/توثيق حقيقيين (رقم خاطئ لا يحذف/يعيد توليد مفاتيح، قفل يستمر عبر إعادة الإنشاء). مفتاح الجهاز (يحتاج قفل شاشة يهيّئه الاختبار عبر `locksettings` برقم اختباري يُمسح): رفض الإنشاء بلا قفل، ربط بالمصادقة وعدم التصدير، لا استبدال صامت، انتهاء النافذة، فشل التحقق الخاطئ، فقد المفتاح، إزالة القفل (إبطال أو حذف). **مخاطرة معروفة:** الحالات التي تحتاج «نجاح مصادقة النظام» (تغليف/فك VMK بالمفتاح، نافذة 30 ث، نافذة 3 ث، إعادة التعيين بالجهاز الحقيقي) تعتمد على أن `locksettings verify` يمنح Keystore رمز مصادقة على صورة المحاكي؛ إن لم يحدث تُتخطى بـAssume وتظهر **skipped** في ملخص CI (مع العدد) وتُعدّ **غير متحققة**، ولا أستطيع تأكيد ذلك دون تشغيل. لا اختبار بواجهة مصادقة مرئية ولا BiometricPrompt.

## 11. البناء وAPK
غير منفَّذ (انظر أعلاه). سير العمل الجديد: وظيفة `instrumented` بمصفوفة API 29 و30 (`fail-fast: false`)، Gradle 9.9.3 بالفحص الصارم نفسه، JDK 17، تفعيل KVM، `reactivecircus/android-emulator-runner@v2.31.0` (أُثبت وجود هذا الإصدار من مصدر عام؛ لم أتحقق أنه الأحدث)، `target: default`، `arch: x86_64`، الأمر `gradle --no-daemon :app:connectedDebugAndroidTest`، خطوة ملخص تطبع (وتكتب في Step Summary) الاختبارات/الإخفاقات/الأخطاء/**المتخطاة** لكل API وتفشل إن لم تنتج ملفات نتائج، ورفع تقارير الفشل `instrumentation-reports-api-<N>`. صور المحاكي `default` x86_64 لـAPI 29/30 افتراضي لم أتحقق من توافقها مع أوامر `locksettings`.

## 12. SHA-256
للحزمة: في رسالة التسليم. لـAPK: غير متاح (لم يُبنَ).

## 13. تحذيرات وحالات لم تُختبر
- الترجمة: احتمال أخطاء ترجمة في كل الملفات الجديدة، لا سيما `KeystoreKeys.kt` وملف androidTest (واجهات Android) وAGP 9 مع `androidTest`.
- لم أضبط `setInvalidatedByBiometricEnrollment`؛ سلوك إبطال مفتاح الجهاز عند تسجيل بصمة جديدة غير مُتحقَّق منه (قد يُبطل مفتاحًا مشروطًا ويُفقد مسار الاستعادة؛ قرار أمني/توافر يحتاج رأيك قبل C).
- `KeyInfo.userAuthenticationValidityDurationSeconds` على API 30+ مع `setUserAuthenticationParameters`: افترضتُ أنه يعيد 30؛ غير مؤكد.
- ما لم يُنفَّذ (حسب البطاقة): واجهات PIN/القفل/الإعدادات، استدعاء نافذة المصادقة (API 29 تأكيد بيانات الاعتماد، API 30 BiometricPrompt)، إعادة إنشاء غلاف الجهاز بعد إبطال مفتاحه مع معرفة الرقم (يأتي مع C)، ربط الخزنة بـ`ClipManager` وموقع ملف `vault.bin`، SQLite/المخطط 3/التشفير في المستودع/الترحيل/المسودات/المشاركة/`reconcile()`.
- مسح الذاكرة بأفضل جهد فقط (JVM/GC قد تترك نسخًا).
- الاختبارات اليدوية على POCO X2 (قياس زمن PBKDF2 600,000، مصادقة حقيقية، إبطال بإزالة القفل): غير منفَّذة.
