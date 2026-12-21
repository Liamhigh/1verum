package com.verumomnis.forensic.core

import android.content.Context
import com.verumomnis.forensic.engine.ai.ConstitutionSnapshot

/** Loads the generated asset copied byte-for-byte from the repository's CONSTITUTION-v8.md. */
object AndroidConstitutionV8 {
    fun load(context: Context): ConstitutionSnapshot = context.assets.open("constitution-v8.md").use {
        ConstitutionV8.fromBytes(it.readBytes())
    }
}
