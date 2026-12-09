# المرحلة 8.2 — B2-1 FIX2: غلاف الجهاز قبل اشتقاق الرقم في `VaultCore.setup()`

**الحالة:** التعديلات مكتوبة ومُراجَعة يدويًا، **غير مُشغَّلة**. بيئتي بلا Gradle ولا Android SDK ولا شبكة، فلم أشغّل اختبارات JVM ولا API 29 ولا API 30 ولا `assembleDebug`. **لا أُعلن نجاح أي منها**؛ النتائج في §5 خانات فارغة تنتظر جولة CI. ولم أطّلع على سجل الجولة التي فشل فيها `KeystoreVaultInstrumentedTest`؛ التشخيص (§2) أتحقق منه من المصدر فقط، لا من السجل.

## 1. الملفات (4 + هذا التقرير)

| الملف | التغيير |
|---|---|
| `app/src/main/java/com/arabicsmart/keyboard/keyboard/vault/VaultCore.kt` | إعادة ترتيب عمليات `setup()` فقط |
| `app/src/test/java/com/arabicsmart/keyboard/VaultCoreTest.kt` | 4 اختبارات JVM جديدة + 3 imports؛ لا اختبار قائم عُدِّل |
| `app/src/androidTest/java/com/arabicsmart/keyboard/vault/KeystoreVaultInstrumentedTest.kt` | اختبار واحد: `validity = 1`→`10`، `Thread.sleep(2_500)`→`11_500` (السطران 458 و469) |
| `app/src/androidTest/java/com/arabicsmart/keyboard/vault/VaultManagerInstrumentedTest.kt` | اختبار واحد: `anExpiredAuthenticationWindow…` بالتعديل نفسه (السطران 366 و377) |

لم يُمسّ: `KeystoreKeys.kt` (aliases وإعدادات Keystore والمدة الافتراضية 30 ثانية و`mapKeystoreException`)، `PinKdf` (600,000 في الإنتاج)، `VaultSession`، `VaultManager`، أي ملف حافظة (`ClipManager`/`SecureClipRepository`)، `build.gradle.kts`، التوقيع، `applicationId`، Workflow. ولم أبدأ B2-2.

## 2. التشخيص (مُتحقَّق منه على المصدر)

الترتيب السابق في `setup()`: `buildPinEnvelope` (PBKDF2 + Pepper) ← بناء `deviceBlob` ← `verifyPinEnvelope` (PBKDF2 ثانية) ← `verifyDeviceEnvelope`. فيمر اشتقاقان للرقم بين ختم غلاف الجهاز وفتحه للتحقق. مع نافذة مصادقة ثانية واحدة (اختبار) قد تنتهي النافذة قبل `verifyDeviceEnvelope`، فيفشل `KeystoreEnvelopeCipher.open` بـ`AUTH_REQUIRED` داخل `setup()` بدل ظهوره عند `resetPin` كما يقصد الاختبار. وفي الإنتاج (30 ثانية) يضيّق الترتيب القديم هامش الأمان على الأجهزة البطيئة.

## 3. التعديل في `VaultCore.setup()`

الترتيب الجديد بعد توليد VMK وVault ID:

1. `deviceBlob = VaultEnvelope.build(TYPE_DEVICE, …, deviceCipher, vmk)`
2. `verifyDeviceEnvelope(deviceBlob, deviceCipher, vmk)` مباشرةً
3. `pinBlob = buildPinEnvelope(vaultId, vmk, pin)`
4. `verifyPinEnvelope(pinBlob, pin, vmk)`
5. بعد نجاح التحققين فقط: `write(VaultRecord(pinBlob, deviceBlob))` ثم `guard.recordSuccess()`

محفوظ كما هو: كل التحققات التشفيرية (مطابقة VMK للغلافين)، مسح VMK في `finally` الداخلي ومسح PIN في `finally` الخارجي في كل المسارات، رفض وجود سجل (`ALREADY_INITIALIZED`)، أنواع الأخطاء. لم يُحذف تحقق ولم يُستبدل بفحص شكلي. ما يسبق عمليات الجهاز في `setup()` (التحقق من الرقم، فحص السجل، إنشاء Pepper ومفتاح المحاولات إن غابا) بقي كما هو بحسب نطاق الطلب؛ وهو يشمل توليد مفتاحين في Keystore قبل أول عملية جهاز، ولم أقِس زمنه.

## 4. الاختبارات

**Instrumentation (تعديل مدة فقط، والشروط كلها قائمة):** الاختبارات ما زالت تثبت فشل `resetPin` بعد انتهاء المصادقة، و`AUTH_REQUIRED` لا `WRONG_PIN`، وبقاء `vault.bin` بايتًا ببايت، وبقاء الرقم الأصلي قادرًا على الفتح. الاختبار الثاني (`VaultManagerInstrumentedTest`) يثبت أيضًا أن الحالة تبقى `LOCKED`. لم يُغيَّر أي اختبار آخر بمدة قصيرة (سطور 329 و341 و383 وغيرها). كلفة التعديل: نحو 9 ثوانٍ إضافية لكل من الاختبارين.

**JVM الجديدة في `VaultCoreTest`** (بدائل تسجّل الأحداث: Pepper وغلاف جهاز ومخزن؛ كل اشتقاق للرقم ينتهي باستدعاء `pepper.hmac` ولا استدعاءات أخرى داخله، فحدوث عمليتي الجهاز قبل أول `pepper.hmac` = قبل أي اشتقاق):

1. `setupSealsAndVerifiesTheDeviceEnvelopeBeforeAnyPinDerivationAndWritesLast`: التسلسل المتوقع بالضبط: `device.seal, device.open, pepper.hmac, pepper.hmac, store.write`؛ ويؤكد مسح الرقم.
2. `aDeviceFailureDuringSetupHappensBeforeAnyPinDerivationAndWritesNothing`: فشل الختم ⇒ `[device.seal]` فقط؛ فشل الفتح ⇒ `[device.seal, device.open]` بلا أي اشتقاق ولا كتابة.
3. `aDeviceEnvelopeThatDoesNotOpenTheSameVmkIsRejectedBeforeAnyPinDerivation`: ناتج فتح مُفسَد ⇒ `CRYPTO_FAILURE` قبل أي اشتقاق، بلا كتابة (يثبت بقاء المطابقة الفعلية).
4. `thePinEnvelopeIsStillVerifiedBeforeTheRecordIsWritten`: Pepper يُفسِد الاشتقاق الثاني ⇒ `CRYPTO_FAILURE` ولا `store.write` ولا سجل.

الاختبارات القائمة التي تمسّ `setup()` (مثل `setupFailingOnTheDeviceSideLeavesNoVaultBehind`) لا تعتمد على الترتيب القديم بحسب قراءتي لها.

## 5. نتائج التشغيل (لم تُشغَّل — تُملأ من CI)

| البند | النتيجة |
|---|---|
| اختبارات JVM | لم تُشغَّل. المتوقع نظريًا: 1093 (حصيلة FIX1) + 4 = **1097** |
| Instrumentation API 29 | لم تُشغَّل. المتوقع: 53 دون تغيير العدد |
| Instrumentation API 30 | لم تُشغَّل. المتوقع: 53 دون تغيير العدد |
| `assembleDebug` / APK | لم يُشغَّل |

## 6. ملاحظات

- نافذة الـ30 ثانية في الإنتاج لم تتغير، لكن الإعداد صار يستعملها أقل: بعد نجاح المصادقة يقع الختم والفتح فورًا قبل أي PBKDF2. هذا يخفف تحفظ B2-1 (§4 بند 2) دون أن يلغي الحاجة لقياس زمن الإعداد على الهاتف.
- `resetPin` لم يُعدَّل (يفتح غلاف الجهاز أولًا أصلًا).

## 7. الرفع

فُكّ الحزمة فوق فرع B2-1 (بعد FIX1)، وليس `main`. SHA-256 للحزمة في رسالة التسليم.
