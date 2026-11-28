import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.chrisuthe.carsurvey"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.chrisuthe.carsurvey"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
}

// The permissions the spec allows, and nothing else.
val allowedPermissions = setOf(
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.PACKAGE_USAGE_STATS",
    "android.permission.QUERY_ALL_PACKAGES",
)

val checkManifest by tasks.registering {
    group = "verification"
    description = "Fails unless the merged release manifest has one exported component, no receiver and only the allowed permissions."
    val manifest = layout.buildDirectory.file("intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml")
    dependsOn("processReleaseManifest")
    inputs.file(manifest)
    doLast {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest.get().asFile)
        val ns = "http://schemas.android.com/apk/res/android"
        val problems = mutableListOf<String>()

        val receivers = doc.getElementsByTagName("receiver").length
        if (receivers != 0) problems += "$receivers <receiver> element(s); none are allowed"

        var exported = 0
        for (tag in listOf("activity", "activity-alias", "service", "provider")) {
            val nodes = doc.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                if ((nodes.item(i) as org.w3c.dom.Element).getAttributeNS(ns, "exported") == "true") exported++
            }
        }
        if (exported != 1) problems += "$exported exported components; exactly 1 is allowed"

        val perms = doc.getElementsByTagName("uses-permission")
        for (i in 0 until perms.length) {
            val name = (perms.item(i) as org.w3c.dom.Element).getAttributeNS(ns, "name")
            if (name !in allowedPermissions) problems += "permission $name is not in the allowed list"
        }

        if (problems.isNotEmpty()) throw GradleException("checkManifest failed:\n  " + problems.joinToString("\n  "))
    }
}

tasks.named("check") { dependsOn(checkManifest) }
