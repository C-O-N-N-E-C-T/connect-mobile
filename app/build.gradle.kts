import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    // OSP-85: Room derleyicisi KSP ile çalışır; Room eklentisi şema JSON'unu dışa aktarır.
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

// local.properties is git-ignored (the repo is PUBLIC). CI has no local.properties (OSP-94), so each
// key falls back to an environment variable of the same name. Missing keys default to "" so the app
// still builds and shows "not configured" instead of failing.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

/** Lookup order: local.properties (developer machine) -> environment variable (CI) -> "". */
fun configValue(key: String): String {
    val fromFile = localProps.getProperty(key, "").trim()
    if (fromFile.isNotEmpty()) return fromFile
    return providers.environmentVariable(key).orNull?.trim().orEmpty()
}

fun javaString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.connect.mobile"
    compileSdk = 37
    // OSP-75: build-tools sürümü sabitlenir (ortam kurulumuyla aynı: 37.0.0).
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.connect.mobile"
        minSdk = 26
        targetSdk = 37
        // OSP-94: versionName follows the git tag (vMAJOR.MINOR.PATCH);
        // versionCode = MAJOR * 10000 + MINOR * 100 + PATCH, so it always increases.
        versionCode = 400
        versionName = "0.4.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "SUPABASE_URL", javaString(configValue("SUPABASE_URL")))
        buildConfigField("String", "SUPABASE_ANON_KEY", javaString(configValue("SUPABASE_ANON_KEY")))
        buildConfigField("String", "API_BASE_URL", javaString(configValue("API_BASE_URL")))
    }

    buildTypes {
        debug {
            // Debug only: fake OSP-60 backend (default on). Set CONNECT_FAKE_BACKEND=false (local.properties
            // or environment variable) to use API_BASE_URL. Anything other than true/false fails the build.
            val fakeRaw = configValue("CONNECT_FAKE_BACKEND").ifEmpty { "true" }
            val useFake = fakeRaw.lowercase().toBooleanStrictOrNull()
                ?: throw GradleException("CONNECT_FAKE_BACKEND must be true or false, was \"$fakeRaw\"")
            buildConfigField("boolean", "USE_FAKE_BACKEND", useFake.toString())
        }
        release {
            // Release never uses the fake (the class is not even in the release source set).
            buildConfigField("boolean", "USE_FAKE_BACKEND", "false")
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = false
    }
}

kotlin {
    jvmToolchain(21)
}

// OSP-85: Room şeması (exportSchema = true) her sürüm için app/schemas/ altına yazılır ve repoya girer;
// ileride migration yazılırken eski şema buradan okunur ve migration testleri buna dayanır.
room {
    schemaDirectory("$projectDir/schemas")
}

// OSP-84 (K6): ortak SOS test vektörleri repo kökündeki protocol/test-vectors.json'dadır (app dışında;
// backend de aynı dosyayı okur). Mutlak yol sistem özelliğiyle verilir ki test çalışma dizininden bağımsız
// olsun; dosya girdi olarak bildirilir ki değiştiğinde testler önbellekten gelmeyip yeniden koşsun.
val sosTestVectors = rootProject.file("protocol/test-vectors.json")
// OSP-100: relay vektör dosyası (protocol/relay-test-vectors.json) aynı desenle verilir; değişince testler yeniden koşsun.
val relayTestVectors = rootProject.file("protocol/relay-test-vectors.json")
tasks.withType<Test>().configureEach {
    inputs.file(sosTestVectors).withPropertyName("sosTestVectors").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("connect.sosTestVectors", sosTestVectors.absolutePath)
    inputs.file(relayTestVectors).withPropertyName("relayTestVectors").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("connect.relayTestVectors", relayTestVectors.absolutePath)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // OSP-75: ProcessLifecycleOwner ile ön/arka plan takibi (auto-refresh denetimi).
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)

    implementation(platform(libs.supabase.bom))
    implementation(libs.supabase.auth)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.serialization.json)
    // OSP-75: Keystore ana anahtarı ile AEAD (şifreli oturum deposu + DB anahtarı sarma).
    implementation(libs.tink.android)
    // OSP-73: kayıp telefon koruması (BiometricPrompt) ve onun istediği FragmentActivity.
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    // OSP-85: şifreli yerel DB (Room + SQLCipher) ve 30 gün temizliği için günlük periyodik iş.
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    implementation(libs.androidx.work.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)

    androidTestImplementation(libs.androidx.test.ext.junit)
    // OSP-84 (K7): Compose UI testleri için altyapı (#6, #7, #8); sürümler Compose BOM'dan.
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    // ui-test-manifest, test Activity'sini debug manifestine ekler; release'e girmez.
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    // OSP-106 (T-7.7): Room MigrationTestHelper (ConnectDatabaseMigrationTest).
    androidTestImplementation(libs.androidx.room.testing)
    // OSP-85: SQLCipher artık `implementation`; androidTest onu oradan alır, ayrıca eklenmez.
}
