package com.chrisuthe.carsurvey.core

/** SHA-256 of the vendor software we hold, pulled from our truck. */
object VendorHashes {
    private val OURS = mapOf(
        "com.syu.ms" to "2171900b8fe50b4ce2598e06813d4b15c0f25fc24d9dc1770615fb4e1484d8f1",
        "com.syu.canbus" to "f4effc8672a23f18653c5167c27228ed693cf677aea2702c05f9eeccd7e87b63",
    )

    /** True when [sha256] is ours, false when it differs, null when we hold no copy of [pkg] (com.syu.air included). */
    fun same(pkg: String, sha256: String): Boolean? =
        OURS[pkg]?.equals(sha256.trim(), ignoreCase = true)
}
