package com.verumomnis.forensic.core

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.ConstitutionSnapshot

/** Byte-pinned repository Constitution used by the Fifth Edition AI extraction path. */
object ConstitutionV8 {
    const val VERSION = "8.0"
    const val SHA512 = "1170e37a9bd30530658774f6e4150ad4cff0d3146fca3cc89341c9a6d5d41880de053d1db2dfffd1d9da370ca34eeeee8a58f910436e52232b133db5daa05f9e"

    fun fromBytes(bytes: ByteArray): ConstitutionSnapshot {
        require(Sha512.hash(bytes) == SHA512) { "CONSTITUTION_V8_HASH_MISMATCH" }
        return ConstitutionSnapshot(VERSION, String(bytes, Charsets.UTF_8), SHA512)
    }
}
