plugins {
    id("com.android.application") version "9.5.3" apply false
    // Android's build plugin compiles Kotlin itself now; this line only picks the Kotlin version it uses
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
