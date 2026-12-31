package com.verumomnis.forensic.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * One compiled copy of each fixed search pattern. Building a pattern is cheap on a desktop and
 * expensive on a phone: a 354-page file built the same few hundred patterns two million times.
 * Only for patterns written in the code or taken from its own word lists, never from evidence,
 * so the store cannot grow with the document.
 */
private val compiled = ConcurrentHashMap<String, Regex>()
private val compiledIgnoreCase = ConcurrentHashMap<String, Regex>()

internal fun rx(pattern: String): Regex =
    compiled[pattern] ?: Regex(pattern).also { compiled[pattern] = it }

internal fun rx(pattern: String, option: RegexOption): Regex {
    if (option != RegexOption.IGNORE_CASE) return Regex(pattern, option)
    return compiledIgnoreCase[pattern] ?: Regex(pattern, option).also { compiledIgnoreCase[pattern] = it }
}
