// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    idea
}

// Keep the IDE from indexing Cargo's build output (it grows to several GB).
idea {
    module {
        excludeDirs.add(file("rust/target"))
    }
}
