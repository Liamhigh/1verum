package com.verumomnis.forensic.chat

import com.verumomnis.forensic.core.ConstitutionalPrompt
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.research.OnDeviceTextCompleter
import java.io.File

data class VaultHistoryRecord(
    val documentName: String,
    val sealId: String,
    val sha512: String,
    val text: String,
    val pageTexts: List<String> = emptyList(),
    val knownPersons: List<String> = emptyList(),
    val emailMeta: String? = null
)

data class VaultHistoryAnchor(
    val documentName: String,
    val sealId: String,
    val pageNumber: Int,
    val person: String,
    val emailMeta: String? = null,
    val excerpt: String,
    val relevanceNote: String
)

enum class SuggestedActionType {
    SEAL_FILE,
    RUN_FORENSIC_ANALYSIS,
    DRAFT_SEALED_REPLY,
    CHECK_CITATIONS
}

data class SuggestedNextAction(
    val type: SuggestedActionType,
    val label: String,
    val subtitle: String,
    val recommended: Boolean = false
)

sealed class SealedItemStatus {
    data object Unsealed : SealedItemStatus()
    data object Sealing : SealedItemStatus()

    /**
     * Forensic analysis ran on this item. The analysis sealed the evidence set under [sealId],
     * but the item has not been sealed on its own with "Seal this file/email".
     */
    data class Analysed(val sealId: String) : SealedItemStatus()
    data class Sealed(
        val sealId: String,
        val sealedPdfFile: File,
        val otsStatus: OtsStatus,
        val otsMessage: String
    ) : SealedItemStatus()
}

data class IncomingEvidenceReview(
    val item: ParsedIncomingItem,
    val whatItSays: String,
    val vaultMatches: List<VaultHistoryAnchor>,
    val proactiveGuidance: String,
    val suggestedActions: List<SuggestedNextAction>,
    val sealedStatus: SealedItemStatus = SealedItemStatus.Unsealed,
    val statusNotice: String = ""
)

/**
 * On-device paralegal advisor (AI and Forensic Engine Standard v2.0, seal VO-98209308AC65).
 *
 * Reviews any incoming email or uploaded file against the user's sealed vault history,
 * explains what it says, anchors every cross-reference to a named document, page number,
 * and person, and proposes one-tap next steps. Nothing executes automatically.
 */
object IncomingEvidenceAdvisor {

    private val STOP_WORDS = setOf(
        "the", "and", "for", "that", "this", "with", "from", "have", "were", "been",
        "your", "will", "would", "could", "should", "about", "there", "their", "which",
        "into", "also", "more", "than", "then", "them", "they", "what", "when", "where",
        "please", "dear", "regards", "kind", "sincerely", "email", "attached", "letter",
        "subject", "date", "sent", "copy", "page", "document", "matter", "client"
    )

    private val PERSON_NAME_REGEX = Regex(
        "\\b(?:Mr\\.?|Mrs\\.?|Ms\\.?|Dr\\.?|Adv\\.?|Prof\\.?|Judge|Justice)?\\s*([A-Z][a-z]{2,}\\s+[A-Z][a-z]{2,}(?:\\s+[A-Z][a-z]{2,})?)\\b"
    )

    private val NON_PERSON_PHRASES = setOf(
        "South Africa", "High Court", "Constitutional Court", "Supreme Court", "Magistrates Court",
        "Verum Omnis", "Cape Town", "Johannesburg", "KwaZulu Natal", "United Kingdom",
        "United States", "European Union", "Competition Commission", "Legal Practice",
        "Without Prejudice", "Dear Sir", "Dear Madam", "Kind Regards", "Yours Faithfully",
        "Yours Sincerely", "Email Address", "Bank Account", "Case Number"
    )

    private val BANNED_VERDICT_PATTERNS = listOf(
        Regex("\\b(guilty|fraudster|criminal|perjury|forgery|lied|liar|corrupt|intentionally deceived|verdict:)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(confidence\\s*[:=]\\s*(high|medium|low|\\d+%?)|score\\s*[:=]\\s*\\d+)", RegexOption.IGNORE_CASE)
    )

    private val CITATION_HINT_REGEX = Regex(
        "\\b(\\d{4}\\s*\\(\\d+\\)\\s*SA\\s*\\d+|\\[\\d{4}\\]\\s*(?:ZACC|ZASCA|ZAGPJHC|UKSC|EWCA)\\s*\\d+|Act\\s+\\d+\\s+of\\s+\\d{4}|section\\s+\\d+)",
        RegexOption.IGNORE_CASE
    )

    fun review(
        item: ParsedIncomingItem,
        vaultHistory: List<VaultHistoryRecord>,
        completer: OnDeviceTextCompleter? = null
    ): IncomingEvidenceReview {
        val matches = findVaultMatches(item, vaultHistory)
        val whatItSays = summariseItem(item, completer)
        val guidance = buildProactiveGuidance(item, matches)
        val actions = buildSuggestedActions(item, matches)

        return IncomingEvidenceReview(
            item = item,
            whatItSays = whatItSays,
            vaultMatches = matches,
            proactiveGuidance = guidance,
            suggestedActions = actions
        )
    }

    internal fun findVaultMatches(
        item: ParsedIncomingItem,
        vaultHistory: List<VaultHistoryRecord>,
        maxMatches: Int = 5
    ): List<VaultHistoryAnchor> {
        if (vaultHistory.isEmpty()) return emptyList()
        val incomingText = buildString {
            appendLine(item.sender)
            appendLine(item.recipient)
            appendLine(item.subject)
            appendLine(item.bodyText)
        }
        val incomingTokens = extractKeywords(incomingText)
        val incomingPersons = extractPersonNames(incomingText)
        if (incomingTokens.isEmpty() && incomingPersons.isEmpty()) return emptyList()

        val scored = mutableListOf<Pair<Int, VaultHistoryAnchor>>()
        for (record in vaultHistory) {
            val pages = if (record.pageTexts.isNotEmpty()) {
                record.pageTexts
            } else {
                splitIntoPages(record.text)
            }
            for ((idx, pageText) in pages.withIndex()) {
                if (pageText.isBlank()) continue
                val pageTokens = extractKeywords(pageText)
                val sharedKeywords = incomingTokens.intersect(pageTokens)
                val pagePersons = (record.knownPersons + extractPersonNames(pageText)).distinct()
                val sharedPersons = incomingPersons.filter { p ->
                    pagePersons.any { it.equals(p, ignoreCase = true) } || pageText.contains(p, ignoreCase = true)
                }
                val score = sharedKeywords.size + sharedPersons.size * 3
                if (score < 2 && sharedPersons.isEmpty()) continue

                val anchorPerson = sharedPersons.firstOrNull()
                    ?: pagePersons.firstOrNull()
                    ?: "Not named in excerpt"
                val excerpt = pickBestExcerpt(pageText, sharedKeywords + sharedPersons.map { it.lowercase() })
                val note = buildString {
                    append("Consistent with vault record ")
                    append(record.documentName)
                    append(" (p. ")
                    append(idx + 1)
                    if (record.sealId.isNotBlank()) {
                        append(", seal ")
                        append(record.sealId)
                    }
                    append(")")
                    if (sharedPersons.isNotEmpty()) {
                        append(" — references ")
                        append(sharedPersons.take(2).joinToString(", "))
                    } else if (sharedKeywords.isNotEmpty()) {
                        append(" — overlapping terms: ")
                        append(sharedKeywords.take(3).joinToString(", "))
                    }
                    append(".")
                }
                scored += score to VaultHistoryAnchor(
                    documentName = record.documentName,
                    sealId = record.sealId,
                    pageNumber = idx + 1,
                    person = anchorPerson,
                    emailMeta = record.emailMeta,
                    excerpt = excerpt,
                    relevanceNote = note
                )
            }
        }

        return scored
            .sortedByDescending { it.first }
            .distinctBy { it.second.documentName + "#p" + it.second.pageNumber }
            .take(maxMatches)
            .map { it.second }
    }

    private fun summariseItem(item: ParsedIncomingItem, completer: OnDeviceTextCompleter?): String {
        val deterministic = buildDeterministicSummary(item)
        if (completer == null) return deterministic

        val prompt = buildString {
            appendLine(ConstitutionalPrompt.communicatorStandard())
            appendLine("TASK: As a neutral paralegal (Standard v2.0), summarise this incoming " + item.kind.name.lowercase() + " in 2-3 concise sentences.")
            appendLine("RULES: State only what the text says, as fact, never softened to might, possibly, appears to or suggests; label only an inference [I]. No accusations, no verdicts, no intent claims. Reserve any verdict on named persons for the court.")
            if (item.kind == IncomingItemKind.EMAIL) {
                appendLine(item.emailHeaderSummary())
            } else {
                appendLine("File: " + item.fileName + " (" + item.mimeType + ", " + item.pageCount + " page(s))")
            }
            appendLine("Content excerpt:")
            appendLine(item.bodyText.take(1500))
        }
        val llm = runCatching { completer.complete(prompt, 160).trim() }.getOrDefault("")
        return if (llm.length in 30..900 && !containsBannedLanguage(llm)) {
            llm
        } else {
            deterministic
        }
    }

    private fun buildDeterministicSummary(item: ParsedIncomingItem): String {
        val sentences = item.bodyText
            .replace(Regex("\\s+"), " ")
            .split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.length >= 20 }

        return buildString {
            if (item.kind == IncomingItemKind.EMAIL) {
                append("Incoming email")
                if (item.sender.isNotBlank()) append(" from " + item.sender)
                if (item.recipient.isNotBlank()) append(" to " + item.recipient)
                if (item.date.isNotBlank()) append(" dated " + item.date)
                if (item.subject.isNotBlank()) append(" regarding \"" + item.subject + "\"")
                append(". ")
                if (item.attachments.isNotEmpty()) {
                    append("Lists " + item.attachments.size + " attachment(s): " + item.attachments.joinToString(", ") + ". ")
                }
            } else {
                append("Uploaded file \"" + item.fileName + "\" (" + item.pageCount + " page(s)). ")
            }
            if (sentences.isNotEmpty()) {
                append("Key text: \"" + sentences.take(2).joinToString(" ").take(320) + "\"")
            } else if (item.bodyText.isNotBlank()) {
                append("Key text: \"" + item.bodyText.take(280).trim() + "\"")
            } else {
                append("No plain text was extracted from this file; sealing preserves the raw bytes as received.")
            }
        }.trim()
    }

    private fun buildProactiveGuidance(
        item: ParsedIncomingItem,
        matches: List<VaultHistoryAnchor>
    ): String {
        val hasCitations = CITATION_HINT_REGEX.containsMatchIn(item.bodyText)
        return buildString {
            if (item.kind == IncomingItemKind.EMAIL) {
                append("This incoming email ")
                if (matches.isNotEmpty()) {
                    val top = matches.first()
                    append("relates to " + matches.size + " sealed record(s) in your vault (starting with " + top.documentName + ", p. " + top.pageNumber + ", person: " + top.person + "). ")
                } else {
                    append("does not yet match an existing record in your vault. ")
                }
                append("I suggest you seal this email into your vault as evidence, run a forensic analysis on it, and — when you are ready — ask me to propose a Verum Omnis PDF reply for your review.")
            } else {
                append("This uploaded file ")
                if (matches.isNotEmpty()) {
                    val top = matches.first()
                    append("matches " + matches.size + " existing vault record(s) (starting with " + top.documentName + ", p. " + top.pageNumber + ", person: " + top.person + "). ")
                } else {
                    append("is new evidence not yet linked to your vault history. ")
                }
                append("I suggest you seal this file and run a forensic analysis on it.")
            }
            if (hasCitations) {
                append(" Legal citations were also detected — you can check them against free official databases.")
            }
            append(" Tap any step below to run it; nothing runs automatically. The verdict on any named person is reserved for the court.")
        }
    }

    private fun buildSuggestedActions(
        item: ParsedIncomingItem,
        matches: List<VaultHistoryAnchor>
    ): List<SuggestedNextAction> {
        val hasCitations = CITATION_HINT_REGEX.containsMatchIn(item.bodyText)
        val isEmail = item.kind == IncomingItemKind.EMAIL
        return listOf(
            SuggestedNextAction(
                type = SuggestedActionType.SEAL_FILE,
                label = if (isEmail) "Seal this email" else "Seal this file",
                subtitle = "Anchor into your vault with VO-SEAL2 + OpenTimestamps",
                recommended = true
            ),
            SuggestedNextAction(
                type = SuggestedActionType.RUN_FORENSIC_ANALYSIS,
                label = "Run forensic analysis",
                subtitle = if (matches.isNotEmpty()) "Cross-check against " + matches.size + " vault record(s)" else "Scan for contradictions, timeline & actors",
                recommended = true
            ),
            SuggestedNextAction(
                type = SuggestedActionType.DRAFT_SEALED_REPLY,
                label = "Propose a reply",
                subtitle = "Preview a proposed reply on screen; revise in chat, then approve and seal",
                recommended = isEmail
            ),
            SuggestedNextAction(
                type = SuggestedActionType.CHECK_CITATIONS,
                label = "Check citations",
                subtitle = if (hasCitations) "Legal citations detected — verify against official databases" else "Check any case or statute references online",
                recommended = hasCitations
            )
        )
    }

    internal fun containsBannedLanguage(text: String): Boolean =
        BANNED_VERDICT_PATTERNS.any { it.containsMatchIn(text) }

    internal fun extractPersonNames(text: String): List<String> =
        PERSON_NAME_REGEX.findAll(text)
            .map { it.groupValues[1].trim() }
            .filter { candidate ->
                candidate.length in 5..50 &&
                    NON_PERSON_PHRASES.none { it.equals(candidate, ignoreCase = true) }
            }
            .distinct()
            .take(12)
            .toList()

    private fun extractKeywords(text: String): Set<String> =
        text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 4 && it !in STOP_WORDS && !it.all(Char::isDigit) }
            .toSet()

    private fun splitIntoPages(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val byFormFeed = text.split("\u000C").filter { it.isNotBlank() }
        if (byFormFeed.size > 1) return byFormFeed
        val byMarker = text.split(Regex("(?i)(?:^|\n)---\\s*page\\s+\\d+\\s*---")).filter { it.isNotBlank() }
        if (byMarker.size > 1) return byMarker
        return listOf(text)
    }

    private fun pickBestExcerpt(pageText: String, terms: Set<String>): String {
        val sentences = pageText
            .replace(Regex("\\s+"), " ")
            .split(Regex("(?<=[.!?])\\s+"))
            .map { it.trim() }
            .filter { it.length >= 15 }
        val best = sentences.maxByOrNull { s ->
            val lower = s.lowercase()
            terms.count { lower.contains(it) }
        }
        return (best ?: pageText.replace(Regex("\\s+"), " ").trim()).take(220)
    }
}
