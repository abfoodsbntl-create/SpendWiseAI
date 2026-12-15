import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// A Supabase publishable (formerly anon) key is intended for client apps. Never put a
// service-role key in the APK; all data access is constrained by database RLS policies.
fun String.asBuildConfigLiteral() = "\"${replace("\\", "\\\\").replace("\"", "\\\"")}\""

val supabaseUrl = localProperties.getProperty("supabase.url", System.getenv("SUPABASE_URL") ?: "")
val supabasePublishableKey = localProperties.getProperty(
    "supabase.publishableKey",
    System.getenv("SUPABASE_PUBLISHABLE_KEY") ?: ""
)
val authRedirectHost = localProperties.getProperty(
    "supabase.authRedirectHost",
    System.getenv("SUPABASE_AUTH_REDIRECT_HOST") ?: ""
).trim()

android {
    namespace = "com.spendwise.ai"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.spendwise.ai"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "SUPABASE_URL", supabaseUrl.asBuildConfigLiteral())
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", supabasePublishableKey.asBuildConfigLiteral())
        buildConfigField("String", "AUTH_REDIRECT_HOST", authRedirectHost.asBuildConfigLiteral())
        manifestPlaceholders["authRedirectHost"] = authRedirectHost.ifBlank { "auth.invalid" }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(platform("io.github.jan-tennert.supabase:bom:3.5.0"))
    implementation("io.github.jan-tennert.supabase:auth-kt")
    implementation("io.github.jan-tennert.supabase:postgrest-kt")
    implementation("io.github.jan-tennert.supabase:storage-kt")

    implementation("io.ktor:ktor-client-android:3.0.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
