package com.chrisuthe.carsurvey.core

/**
 * What is found out about the unit, part by part. A part that fails says so with the class of what was thrown, and
 * nothing else of it: a message can hold anything.
 */
class DeviceParts private constructor(private val parts: LinkedHashMap<String, String>, private val failed: ArrayList<String>) {
    constructor() : this(LinkedHashMap(), ArrayList())

    /** One line for each part that failed. */
    val problems: List<String> get() = failed.toList()

    /** [read] gives something that [Json] can write. */
    fun part(name: String, read: () -> Any?) {
        parts[name] = try {
            Json.write(read())
        } catch (t: Throwable) {
            failed += "device: $name ${nameOf(t)}"
            Json.write(mapOf("error" to nameOf(t)))
        }
    }

    fun json(): String = parts.entries.joinToString(",", "{", "}") { Json.write(it.key) + ":" + it.value }

    /** A copy, for what is found out later. */
    fun copy() = DeviceParts(LinkedHashMap(parts), ArrayList(failed))
}

/** Masks what is read of the unit, and counts it. */
class Masks {
    var count = 0
        private set

    private val filter = PrivacyFilter()

    fun of(value: String?): String? = value?.let { v -> filter.propertyValue(v).also { if (it != v) count++ } }
}

/** One package of the unit's own software. [sha256] is null if it could not be made, and then there is an [error]. */
class VendorPackage(
    val name: String, private val version: String, private val code: Long, private val bytes: Long, private val sha256: String?,
    val error: String?, private val firstMs: Long, private val lastMs: Long,
) {
    /** Whether its version is. */
    val masked: Boolean get() = shown != version
    private val shown = PrivacyFilter().propertyValue(version)
    private val same: Boolean? get() = sha256?.let { VendorHashes.same(name, it) }

    /** For device.json. */
    fun facts(): Map<String, Any?> = linkedMapOf<String, Any?>("name" to name, "version" to shown, "code" to code, "bytes" to bytes).also { f ->
        if (sha256 != null) {
            f["sha256"] = sha256
            f["same"] = same
        } else {
            f["error"] = error
        }
        f["first"] = firstMs
        f["last"] = lastMs
    }

    /** For the report, if there is a hash to compare. */
    fun apk(): VendorApk? = sha256?.let { VendorApk(name, shown, it) }

    companion object {
        private val VENDOR = listOf("com.syu.", "com.fyt.")
        private val ADDABLE = setOf("com.syu.ms", "com.syu.canbus", "com.syu.air")

        /** Whether it is one of those whose names may be written. */
        fun isVendor(name: String): Boolean = VENDOR.any { name.startsWith(it) && name.length > it.length }

        /** Those whose own files the tester may add: never any but these three, and none that we have. */
        fun offered(all: List<VendorPackage>): List<VendorPackage> = all.filter { it.name in ADDABLE && it.same != true }
    }
}
