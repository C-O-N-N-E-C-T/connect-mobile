// Kotlin comes only from these Gradle plugins (version catalog); never install Kotlin/Gradle system-wide.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    // OSP-84 (K7): eklenti sürümleri burada çözülür; app modülüne OSP-85 (Room + SQLCipher) ile uygulanır.
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.androidx.room) apply false
}
