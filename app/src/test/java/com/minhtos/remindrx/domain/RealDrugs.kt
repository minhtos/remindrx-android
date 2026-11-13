package com.minhtos.remindrx.domain

import java.io.File

/** The real bundled asset, loaded once for all tests that need it (gradle runs unit tests with the module dir as cwd). */
object RealDrugs {
    val db: DrugDatabase by lazy { DrugDatabase.parse(File("src/main/assets/drugs.json").readText()) }
    val matcher: DrugMatcher by lazy { DrugMatcher(db) }
}
