// AGP 9.x يضمّن دعم Kotlin (built-in Kotlin) فلا يُطبَّق org.jetbrains.kotlin.android هنا ولا في app.
// تثبيت KGP 2.5.0 صراحةً يتم عبر classpath وفق دليل Android الرسمي للترحيل إلى AGP 9.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.4.1" apply false
}
