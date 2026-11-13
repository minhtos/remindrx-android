package com.minhtos.remindrx.domain

import org.junit.Assert

/** kotlin.test-style (condition, message) assertions over JUnit 4, for the tests that want a failure message last. */
fun assertTrue(condition: Boolean, message: String? = null) = Assert.assertTrue(message, condition)

fun assertFalse(condition: Boolean, message: String? = null) = Assert.assertFalse(message, condition)

fun assertEquals(expected: Any?, actual: Any?, message: String? = null) = Assert.assertEquals(message, expected, actual)

fun assertNull(actual: Any?, message: String? = null) = Assert.assertNull(message, actual)

fun assertNotNull(actual: Any?, message: String? = null) = Assert.assertNotNull(message, actual)
