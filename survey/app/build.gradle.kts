import org.w3c.dom.Element
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    alias(libs.plugins.android.application)
}

fun git(vararg args: String): String? = runCatching {
    providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim().ifEmpty { null }
}.getOrNull()

// The commit count, so that a later build installs over an earlier one. CI has to check out the whole history.
val gitVersionCode = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1

// The tag survey-v0.1.1 gives 0.1.1, and a commit after it 0.1.1-3-g1a2b3c4.
val gitVersionName = git("describe", "--tags", "--match", "survey-v*", "--always", "--dirty")?.removePrefix("survey-v") ?: "unknown"

android {
    namespace = "com.chrisuthe.carsurvey"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.chrisuthe.carsurvey"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = gitVersionCode
        versionName = gitVersionName
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // No encrypted block that only someone else can read.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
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
    testImplementation(libs.junit)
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
    description = "Fails unless the merged release manifest has the launcher activity as its one exported component, no receiver, the one provider and only the allowed permissions."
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

        fun elements(tag: String) = doc.getElementsByTagName(tag).let { n ->
            (0 until n.length).map { n.item(it) as Element }
        }

        val exported = listOf("activity", "activity-alias", "service", "provider").flatMap(::elements)
            .filter { it.getAttributeNS(ns, "exported") == "true" }
        if (exported.size != 1) problems += "${exported.size} exported components; exactly 1 is allowed"
        for (e in exported) {
            val names = listOf("action", "category").flatMap { tag ->
                val n = e.getElementsByTagName(tag)
                (0 until n.length).map { (n.item(it) as Element).getAttributeNS(ns, "name") }
            }
            val launcher = listOf("android.intent.action.MAIN", "android.intent.category.LAUNCHER")
            if (e.tagName != "activity" || names != launcher) {
                problems += "exported ${e.tagName} ${e.getAttributeNS(ns, "name")} is not just the launcher activity"
            }
        }

        // It gives away single files, and only to whom the tester chose.
        fun Element.android(name: String) = getAttributeNS(ns, name)
        val providers = elements("provider").map { p ->
            listOf(p.android("name"), p.android("exported"), p.android("grantUriPermissions"), "${p.childNodes.length}")
        }
        val expected = listOf(listOf("com.chrisuthe.carsurvey.ExportProvider", "false", "true", "0"))
        if (providers != expected) problems += "providers are $providers; they must be $expected"

        for (tag in listOf("uses-permission", "uses-permission-sdk-23")) {
            for (e in elements(tag)) {
                val name = e.getAttributeNS(ns, "name")
                if (name !in allowedPermissions) problems += "$tag $name is not in the allowed list"
            }
        }

        if (problems.isNotEmpty()) throw GradleException("checkManifest failed:\n  " + problems.joinToString("\n  "))
    }
}

/** Kotlin source without its comments and without what is in its literals, but with the code in templates. */
fun code(file: File): String {
    val s = file.readText()
    val out = StringBuilder()
    var i = 0
    fun at(t: String) = s.startsWith(t, i)

    fun comment() {
        var depth = 0
        do {
            if (at("/*")) { depth++; i += 2 } else if (at("*/")) { depth--; i += 2 } else i++
        } while (depth > 0 && i < s.length)
        out.append(' ')
    }

    /** Up to the end, or in a template to the brace that closes it. */
    fun source(template: Boolean) {
        fun string(raw: Boolean) {
            val quotes = if (raw) "\"\"\"" else "\""
            i += quotes.length
            out.append('"')
            while (i < s.length) {
                if (!raw && s[i] == '\\') {
                    i += 2
                } else if (at("\${")) {
                    i += 2
                    out.append(" {")
                    source(template = true)
                    out.append("} ")
                } else if (at(quotes)) {
                    i += quotes.length
                    while (raw && at("\"")) i++ // The last three close it; any before belong to the text.
                    break
                } else {
                    i++
                }
            }
            out.append('"')
        }

        var depth = 0
        while (i < s.length) {
            if (at("//")) {
                while (i < s.length && s[i] != '\n') i++
            } else if (at("/*")) {
                comment()
            } else if (at("\"\"\"")) {
                string(raw = true)
            } else if (at("\"")) {
                string(raw = false)
            } else if (at("'")) {
                i++
                while (i < s.length && s[i] != '\'') i += if (s[i] == '\\') 2 else 1
                i++
                out.append("''")
            } else if (at("`")) {
                val end = s.indexOf('`', i + 1).let { if (it < 0) s.length - 1 else it }
                out.append(s, i, end + 1)
                i = end + 1
            } else {
                if (template && s[i] == '{') depth++
                if (template && s[i] == '}' && depth-- == 0) {
                    i++
                    return
                }
                out.append(s[i++])
            }
        }
    }
    source(template = false)
    return out.toString()
}

val checkSendSite by tasks.registering {
    group = "verification"
    description = "Fails unless one function of SyuBus writes commands, nothing else transacts, the engine is asked for a press and for an undo in one place each, and the release APK has no FakeBus."
    val sources = listOf("main", "debug", "release").map { layout.projectDirectory.dir("src/$it") }
    val apk = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
    dependsOn("assembleRelease")
    inputs.files(sources)
    inputs.file(apk)
    doLast {
        val problems = mutableListOf<String>()
        val files = sources.flatMap { it.asFile.walk().filter { f -> f.isFile && f.extension in setOf("kt", "java") } }
        val (bus, others) = files.partition { it.name == "SyuBus.kt" && "main" in it.relativeTo(projectDir).path }
        for (f in others) {
            val text = code(f)
            if (Regex("""\btransact\b""").containsMatchIn(text)) problems += "${f.name} calls transact; only SyuBus may"
            if ("TXN_CMD" in text) problems += "${f.name} uses TXN_CMD; only SyuBus may"
        }

        val text = bus.singleOrNull()?.let(::code).orEmpty()
        val declared = Regex("""\bconst val TXN_CMD\b""").findAll(text).count()
        if (declared != 1) problems += "TXN_CMD is declared $declared times in SyuBus; it must be once"
        val functions = Regex("""\bfun (?:<[^>]*> )?(\w+)\(""").findAll(text).toList()
        val users = Regex("""\bTXN_CMD\b""").findAll(text).map { it.range.first }
            .filterNot { text.substring(0, it).endsWith("const val ") }
            .map { at -> functions.lastOrNull { it.range.first < at }?.groupValues?.get(1) ?: "no function" }.toList()
        if (users != listOf("send")) problems += "TXN_CMD is used in $users; it must be once, in send"
        // Every call names its transaction, and each is made in one place: no other number can be a command.
        val calls = Regex("""\btransact\b(?:\((\w+),)?""").findAll(text).map { it.groupValues[1] }.toList().sorted()
        val expected = listOf("TXN_CMD", "TXN_GET_MODULE", "TXN_REGISTER", "TXN_UNREGISTER")
        if (calls != expected) problems += "SyuBus calls transact with $calls; it must be $expected"

        // The engine presses something in two calls, and each is made in one place, through a button that only a finger
        // can use. This guards against a mistake, not against somebody who wants to get around it. The bus knows none of
        // those who have the engine; what it calls undo and send itself is in these files.
        for (f in files.filter { it.parentFile.name == "bus" }) for (name in listOf("Engine", "Recorder", "Session")) {
            if (Regex("""\b$name\b""").containsMatchIn(code(f))) problems += "${f.name} knows $name"
        }
        fun uses(pattern: String) = files.flatMap { f -> Regex(pattern).findAll(code(f)).map { f.name } }.sorted()
        fun only(what: String, pattern: String, vararg expected: String) {
            val found = uses(pattern)
            if (found != expected.toList()) problems += "$what is used in $found; it must be ${expected.toList()}"
        }
        fun called(name: String) = """\b$name`?\s*\(|::\s*`?$name\b"""
        only("Engine.touch", called("touch"), "Session.kt")
        only("Engine.undo", called("undo"), "Registrar.kt", "Registrar.kt", "Session.kt", "SyuBus.kt")
        only("Engine.onGps", called("onGps"), "Session.kt")
        // The one in Words is a step's, and nothing that runs.
        only("a button's action", """\.\s*action\b""", "PageView.kt", "PageView.kt", "Words.kt")
        for (name in listOf("sendPress", "sendUndo")) only(name, """\b$name\b""", "Flow.kt", "Session.kt", "TouchFlow.kt")
        only("TouchFlow.send", called("send"), "FakeBus.kt", "SyuBus.kt", "TouchFlow.kt", "TouchScreens.kt")
        only("TouchFlow.takeBack", called("takeBack"), "TouchFlow.kt", "TouchScreens.kt")
        for (name in listOf("send", "takeBack")) {
            only("the button for $name", """finger\("", "", \S+\) \{ tests\.$name\(\) \}""", "TouchScreens.kt")
        }

        var hasBus = false
        ZipFile(apk.get().asFile).use { zip ->
            for (entry in zip.entries().asSequence().filter { it.name.endsWith(".dex") }) {
                val bytes = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.ISO_8859_1)
                if ("FakeBus" in bytes) problems += "the release APK's ${entry.name} contains FakeBus"
                if ("Lcom/chrisuthe/carsurvey/bus/SyuBus;" in bytes) hasBus = true
            }
        }
        if (!hasBus) problems += "SyuBus is not in the release APK: this check reads the wrong thing"

        if (problems.isNotEmpty()) throw GradleException("checkSendSite failed:\n  " + problems.joinToString("\n  "))
    }
}

val checkInternal by tasks.registering {
    group = "verification"
    description = "Fails unless only core can make a GatedCommand or a GateResult.Allowed."
    val core = rootProject.layout.projectDirectory.dir("core/src/main/kotlin/com/chrisuthe/carsurvey/core")
    val classes = mapOf("GatedCommand.kt" to "GatedCommand", "SendGate.kt" to "Allowed")
    inputs.files(classes.keys.map { core.file(it) })
    doLast {
        val problems = mutableListOf<String>()
        for ((name, declared) in classes) {
            val text = code(core.file(name).asFile)
            val declarations = Regex("""\bclass\s+`?$declared\b""").findAll(text).count()
            val constructors = Regex("""\bconstructor\b""").findAll(text).count()
            val head = Regex("""\b(?:(?:public|internal|final)\s+)*class\s+$declared\s+internal\s+constructor\s*\(""").find(text)
            // A modifier or an annotation that the pattern did not take would stand between these and the class.
            val before = head?.let { text.substring(0, it.range.first).trimEnd() }.orEmpty()
            val starts = before.isEmpty() || before.last() in "{}" ||
                Regex("""\s*(package|import)\s+[\w.]+""").matches(before.lines().last())
            if (declarations != 1 || constructors != 1 || head == null || !starts) {
                problems += "$name: class $declared must be declared once, plainly, with one constructor, which is internal"
            }
        }
        if (problems.isNotEmpty()) throw GradleException("checkInternal failed:\n  " + problems.joinToString("\n  "))
    }
}

tasks.named("check") { dependsOn(checkManifest, checkSendSite, checkInternal) }
