package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.ContradictionCategory
import com.verumomnis.forensic.model.ExtractedPerson
import com.verumomnis.forensic.model.PersonRole
import com.verumomnis.forensic.model.StatementType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A single extracted, normalised statement anchored to its source. */
data class Statement(
    val text: String,
    val normalized: String,
    val doc: EvidenceDocument,
    val page: Int,
    val line: Int,
    val statementType: StatementType,
    val date: LocalDate?,
    val subject: ContradictionCategory,
    /** -1 = denial/negation, +1 = assertion/action, 0 = neutral. */
    val polarity: Int
)

data class ExtractedEntities(
    val people: List<String>,
    val companies: List<String>,
    val dates: List<String>,
    val amounts: List<Double>
)

/**
 * EntityExtractor + statement extraction (build spec: EntityExtractor.kt and the
 * B1 statement pipeline). Deterministic, offline, text-based.
 */
object EntityExtractor {

    private val PERSON_FROM = rx("""(?im)^[ \t]*(?:from|respondent|witness|deponent|deponent's name|signed by|prepared by|name)[ \t]*[:\-][ \t]*((?:Mr|Ms|Mrs|Dr|Adv)\.?[ \t]+)?([A-Z][\p{L}.'’-]+(?:[ \t]+[A-Z][\p{L}.'’-]+){0,3})[ \t]*(?:<[^>\r\n]+>)?[.,;]?[ \t]*$""")
    private val PERSON_INLINE = rx("""(?im)^[ \t]*(?:I,[ \t]*)?((?:Mr|Ms|Mrs|Dr|Adv)\.?[ \t]+)?([A-Z][\p{L}.'’-]+(?:[ \t]+[A-Z][\p{L}.'’-]+){0,2})[ \t]+(?:denies|states|said|testified|signed|admitted|swore|witnessed|wrote|confirmed|alleges|replied|requested)\b""")
    private val PERSON_SIGNATURE = rx("""(?im)^[ \t]*(?:kind regards|regards|sincerely|yours sincerely|best regards|cheers)[ \t]*,?[ \t]*\r?\n[ \t\r\n]*((?:Mr|Ms|Mrs|Dr|Adv)\.?[ \t]+)?([A-Z][\p{L}.'’-]+(?:[ \t]+[A-Z][\p{L}.'’-]+){0,3})[ \t]*$""")
    private val COMPANY = rx(
        """\b([A-Z][A-Za-z&]+(?:\s+[A-Z][A-Za-z&]+)*\s+(?:\(Pty\)\s*Ltd|Ltd|LLC|FZ-LLC|Inc|CC|Holdings|Motors|Export|Petroleum|Fuels|Corporation|Corp|Company|Group|Foundation|University|Association|Trust|Bank|Government|Ministry|Department))\b""",
        RegexOption.IGNORE_CASE
    )
    private val AMOUNT = rx("""R\s?([\d][\d.,\s]*)(million|m|k)?\b""", RegexOption.IGNORE_CASE)
    private val DATE_PATTERNS = listOf(
        rx("""\b\d{4}-\d{2}-\d{2}\b"""),
        rx("""\b\d{1,2}\s+(?:January|February|March|April|May|June|July|August|September|October|November|December)\s+\d{4}\b"""),
        rx("""\b\d{1,2}/\d{1,2}/\d{2,4}\b""")
    )

    // Age, ID, address, victim-profile patterns.
    private val AGE_PATTERN = rx("""\b([A-Z][a-z]+\s+[A-Z][a-z]+).*?\((\d{1,3})\s*(?:Years|Yrs|Year|Y)\b""", RegexOption.IGNORE_CASE)
    private val AGE_INLINE = rx("""\b(\d{1,3})\s*(?:years|yrs|year)\s*old\b""", RegexOption.IGNORE_CASE)
    private val SA_ID_PATTERN = rx("""\b(\d{13})\b""")
    private val ADDRESS_PATTERN = rx(
        """(?m)^[ \t]*(?:Address:[ \t]*)?((?:\d+[ \t]+)[A-Za-z0-9 \t,.'-]{1,100}\b(?:Street|St|Road|Rd|Avenue|Ave|Drive|Dr|Lane|Ln|Way|Close|Crescent|Loop|Boulevard|Blvd|Highway|Hwy)\b[ \t]*(?:\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val VICTIM_PROFILE = rx(
        """\b([A-Z][a-z]+\s+[A-Z][a-z]+)\s*[-–]\s*([^,(\n]{3,60})\s*\((\d{1,3})\s*(?:Years|Yrs|Year|Y)\)""",
        RegexOption.IGNORE_CASE
    )

    fun extractEntities(documents: List<EvidenceDocument>): ExtractedEntities {
        val text = documents.joinToString("\n") { it.text }
        val people = LinkedHashSet<String>()
        PERSON_FROM.findAll(text).mapNotNull { personName(it) }.forEach(people::add)
        PERSON_INLINE.findAll(text).mapNotNull { personName(it) }.forEach(people::add)
        PERSON_SIGNATURE.findAll(text).mapNotNull { personName(it) }.forEach(people::add)
        val companies = COMPANY.findAll(text).map { it.value.trim() }.toCollection(LinkedHashSet())
        val dates = DATE_PATTERNS.flatMap { p -> p.findAll(text).map { it.value } }.toCollection(LinkedHashSet())
        val amounts = AMOUNT.findAll(text).mapNotNull { m ->
            val base = m.groupValues[1].replace(rx("[,\\s]"), "").toDoubleOrNull() ?: return@mapNotNull null
            val multiplier = when (m.groupValues[2].lowercase()) {
                "million", "m" -> 1_000_000
                "k" -> 1_000
                else -> 1
            }
            base * multiplier
        }.filter { it > 0 }.toList()
        return ExtractedEntities(people.toList(), companies.toList(), dates.toList(), amounts)
    }

    /** Extract structured person records including age, ID number, role and address hints. */
    fun extractPersons(documents: List<EvidenceDocument>): List<ExtractedPerson> {
        val persons = LinkedHashMap<String, ExtractedPerson>()
        documents.forEach { doc ->
            // Victim profiles: "Name -- Site (X Years)"
            VICTIM_PROFILE.findAll(doc.text).forEach profile@{ m ->
                val name = m.groupValues[1].trim()
                if (!isLikelyPersonName(name)) return@profile
                val context = m.groupValues[2].trim()
                val age = m.groupValues[3].toIntOrNull()
                persons[name] = (persons[name] ?: ExtractedPerson(name = name)).copy(
                    age = age,
                    role = PersonRole.VICTIM,
                    context = context
                )
            }

            // Age inline: "Name ... (X Years)" not caught above
            AGE_PATTERN.findAll(doc.text).forEach agePattern@{ m ->
                val name = m.groupValues[1].trim()
                if (!isLikelyPersonName(name)) return@agePattern
                val age = m.groupValues[2].toIntOrNull()
                if (!persons.containsKey(name)) {
                    persons[name] = ExtractedPerson(name = name, age = age)
                } else {
                    persons[name] = persons[name]!!.copy(age = persons[name]!!.age ?: age)
                }
            }

            // Inline "X years old"
            AGE_INLINE.findAll(doc.text).forEach { m ->
                val age = m.groupValues[1].toIntOrNull()
                // Try to attach to the nearest preceding person name in the same doc.
                val preceding = nearestPrecedingPerson(doc.text, m.range.first)
                if (preceding != null) {
                    persons[preceding] = (persons[preceding] ?: ExtractedPerson(name = preceding)).copy(age = age)
                }
            }

            // South African ID numbers — attach to the nearest preceding person.
            SA_ID_PATTERN.findAll(doc.text).filter { isValidSaId(it.groupValues[1]) }.forEach { m ->
                val id = m.groupValues[1]
                val preceding = nearestPrecedingPerson(doc.text, m.range.first)
                if (preceding != null) {
                    persons[preceding] = (persons[preceding] ?: ExtractedPerson(name = preceding)).copy(idNumber = id)
                }
            }

            // Addresses — attach to the nearest preceding person.
            ADDRESS_PATTERN.findAll(doc.text).forEach { m ->
                val address = m.groupValues[1].trim()
                val preceding = nearestPrecedingPerson(doc.text, m.range.first)
                if (preceding != null) {
                    persons[preceding] = (persons[preceding] ?: ExtractedPerson(name = preceding)).copy(address = address)
                }
            }

            // Named respondents / deponents from headers
            PERSON_FROM.findAll(doc.text).forEach personHeader@{ m ->
                val name = personName(m) ?: return@personHeader
                val role = inferRoleFromHeader(m.value)
                val existing = persons[name]
                persons[name] = (existing ?: ExtractedPerson(name = name)).copy(
                    role = if (existing?.role == null || existing.role == PersonRole.UNKNOWN) role else existing.role,
                    context = (existing?.context.orEmpty().ifBlank { "Explicit source attribution" })
                )
            }
            PERSON_INLINE.findAll(doc.text).forEach inlinePerson@{ m ->
                val name = personName(m) ?: return@inlinePerson
                persons.putIfAbsent(
                    name,
                    ExtractedPerson(name = name, context = "Named as the subject of a source statement")
                )
            }
            PERSON_SIGNATURE.findAll(doc.text).forEach signaturePerson@{ m ->
                val name = personName(m) ?: return@signaturePerson
                persons.putIfAbsent(name, ExtractedPerson(
                    name = name, context = "Named in a closing signature; statement attribution still requires local context"
                ))
            }
        }
        // Merge an unambiguous first-name alias for discovery only. It never
        // makes a mere mention into an attribution or resolves ambiguous names.
        val fullNames = persons.values.filter { ' ' in it.name }
        return persons.values.filter { person ->
            ' ' in person.name || fullNames.count {
                it.name.substringBefore(' ').equals(person.name, true)
            } != 1
        }
    }

    private fun nearestPrecedingPerson(text: String, position: Int): String? {
        val before = text.substring(maxOf(0, position - 1000), position).lines().takeLast(8).joinToString("\n")
        PERSON_INLINE.findAll(before).lastOrNull()?.let { return personName(it) }
        PERSON_FROM.findAll(before).lastOrNull()?.let { return personName(it) }
        return null
    }

    private fun personName(match: MatchResult): String? {
        val name = (match.groupValues.getOrNull(1).orEmpty() + " " +
            match.groupValues.getOrNull(2).orEmpty()).trim()
        if (name.isBlank()) return null
        val lower = name.lowercase(Locale.ROOT)
        if (lower in setOf("allfuels", "court", "constitutional court", "southbridge legal", "the respondent")) return null
        if (!isLikelyPersonName(name, allowSingle = true)) return null
        return name.replace(rx("^(Mr|Ms|Mrs|Dr|Adv)\\.?\\s+", RegexOption.IGNORE_CASE), "").trim()
    }

    private fun isLikelyPersonName(rawName: String, allowSingle: Boolean = false): Boolean {
        val name = rawName.replace(rx("^(Mr|Ms|Mrs|Dr|Adv)\\.?\\s+", RegexOption.IGNORE_CASE), "").trim()
        if ((!allowSingle && name.split(rx("\\s+")).size < 2) || COMPANY.containsMatchIn(name)) return false
        // The surrounding patterns are case-insensitive for labels/verbs; their
        // [A-Z] groups therefore also matched ordinary prose ("have your").
        val parts = name.split(rx("\\s+"))
        val particles = setOf("van", "von", "de", "der", "den", "du", "la", "le")
        if (parts.count { it.firstOrNull()?.isUpperCase() == true } < if (allowSingle && parts.size == 1) 1 else 2) return false
        if (parts.size == 1 && (name.all { !it.isLetter() || it.isUpperCase() } || name.length < 3)) return false
        if (parts.any { it.lowercase(Locale.ROOT) !in particles && it.firstOrNull()?.isUpperCase() != true }) return false
        val blockedWords = setOf(
            "court", "company", "limited", "ltd", "llc", "inc", "legal", "department",
            "ministry", "report", "analysis", "statement", "affidavit", "invoice",
            "dear", "to", "from", "the", "witness", "respondent", "claimant",
            "have", "your", "even", "accounting", "firm", "has", "government", "rakez",
            "this", "that", "they", "their", "there", "please", "kind", "regards",
            "hello", "dear", "best", "client", "customer", "general", "manager",
            "signature", "email", "nationality", "address", "greensky", "ornamentals"
        )
        return name.split(rx("\\s+")).none { it.trim('.', ',').lowercase(Locale.ROOT) in blockedWords }
    }

    private fun inferRoleFromHeader(header: String): PersonRole = when {
        header.contains("witness", ignoreCase = true) -> PersonRole.WITNESS
        header.contains("respondent", ignoreCase = true) -> PersonRole.RESPONDENT
        header.contains("deponent", ignoreCase = true) -> PersonRole.WITNESS
        else -> PersonRole.UNKNOWN
    }

    /** Luhn check for a 13-digit South African ID. */
    private fun isValidSaId(id: String): Boolean {
        if (id.length != 13 || !id.all { it.isDigit() }) return false
        val digits = id.map { it.digitToInt() }
        val check = digits.last()
        val payload = digits.dropLast(1)
        var sum = 0
        payload.reversed().forEachIndexed { index, d ->
            val v = d * (if (index % 2 == 0) 2 else 1)
            sum += if (v > 9) v - 9 else v
        }
        val expected = (10 - (sum % 10)) % 10
        return expected == check
    }

    fun authorOf(doc: EvidenceDocument): String? = PERSON_FROM.find(doc.text)?.let(::personName)

    /**
     * Resolve only a local explicit attribution, not the first sender anywhere
     * in a consolidated dossier. A name in the quoted text alone is insufficient.
     */
    fun authorOfClaim(doc: EvidenceDocument, quote: String, page: Int, line: Int): String? {
        PERSON_INLINE.find(quote)?.let { personName(it)?.let { name -> return name } }
        val source = if (page > 0) {
            doc.extractionCoverage?.pages?.firstOrNull { it.page == page }?.extractedText ?: return null
        } else doc.text
        val lines = source.lines()
        val quoteIndex = SourceStatements.spans(source).firstOrNull {
            (line <= 0 || it.line == line) && it.text.contains(quote)
        }?.let { it.line - 1 } ?: lines.indices.singleOrNull { quote in lines[it] }
            ?: (line - 1).takeIf { it in lines.indices && startsAt(lines, it, quote) } ?: return null
        // Bounded local context; never inherit an author across the whole PDF.
        for (localLine in lines.subList(maxOf(0, quoteIndex - 8), quoteIndex + 1).asReversed()) {
            if (rx("""(?i)^\s*(?:On\b.*\bwrote:|[- ]*original message[- ]*)""").containsMatchIn(localLine)) return null
            // "Name:" and "Respondent:" identify a person, not the speaker of
            // surrounding prose. A nearby From/signed/deponent header is required.
            if (rx("""(?i)^\s*(?:from|signed by|prepared by|deponent|deponent's name)\s*[:\-]""").containsMatchIn(localLine)) {
                PERSON_FROM.matchEntire(localLine)?.let(::personName)?.let { return it }
            }
        }
        // A letter can continue onto a page without repeating its From header.
        // A nearby closing signature before any new/forwarded message is explicit
        // source context; never carry that author into the quoted message below it.
        val following = lines.subList(quoteIndex, minOf(lines.size, quoteIndex + 26))
            .takeWhile { !rx("""(?i)^\s*(?:On\b.*\bwrote:|from\s*:|[- ]*original message[- ]*)""").containsMatchIn(it) }
            // A time alone on its line or a greeting begins another message, and its signature is not this one's.
            .takeWhile { !rx("""(?i)^\s*(?:(?:hi|hello|dear)\b.{0,40}|(?:edited\s+)?\d{1,2}[:.]\d{2}\W*)$""").containsMatchIn(it) }
            .joinToString("\n")
        PERSON_SIGNATURE.find(following)?.let(::personName)?.let { return it }
        return null
    }

    private fun startsAt(lines: List<String>, index: Int, quote: String): Boolean =
        lines.subList(index, minOf(lines.size, index + 20)).joinToString(" ").replace(rx("\\s+"), " ")
            .contains(quote.replace(rx("\\s+"), " ").trim())

    /** Split each document into sentence-level statements with metadata. */
    fun statements(documents: List<EvidenceDocument>): List<Statement> {
        val out = mutableListOf<Statement>()
        documents.forEach { doc ->
            sourceLines(doc).forEach sourceLine@{ (page, lineIdx, rawLine) ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@sourceLine
                splitSentences(line).forEach sentence@{ sentence ->
                    val s = sentence.trim()
                    if (s.length < 4 || !EvidenceTextQuality.isUsableClaim(s)) return@sentence
                    val subject = SubjectClassifier.subjectOf(s)
                    out += Statement(
                        text = s,
                        normalized = normalise(s),
                        doc = doc,
                        line = lineIdx,
                        page = page,
                        statementType = statementType(s),
                        date = extractDate(s),
                        subject = subject,
                        polarity = SubjectClassifier.polarity(subject, s)
                    )
                }
            }
        }
        return out
    }

    private fun sourceLines(doc: EvidenceDocument): List<Triple<Int, Int, String>> {
        val extractedPages = doc.extractionCoverage?.pages.orEmpty()
            .mapNotNull { p -> p.extractedText?.let { Triple(p.page, it, p.status) } }
        if (extractedPages.isNotEmpty()) {
            return extractedPages.flatMap { (page, text, _) ->
                SourceStatements.spans(text).map { span -> Triple(page, span.line, span.text) }
            }
        }
        // A flattened PDF has no trustworthy page boundary. Keep line citations,
        // but represent the page as unknown rather than manufacturing page 1.
        return SourceStatements.spans(doc.text).map { span -> Triple(0, span.line, span.text) }
    }

    private fun splitSentences(line: String): List<String> =
        line.split(rx("(?<=[.!?;])\\s+")).filter { it.isNotBlank() }

    fun normalise(text: String): String =
        text.lowercase(Locale.ROOT)
            .replace(rx("[\"'`]"), "")
            .replace(rx("\\b(the|a|an|is|was|were|are|been|be|to|of|for|that|this|with|and)\\b"), " ")
            .replace(rx("\\s+"), " ")
            .trim()

    private fun statementType(text: String): StatementType {
        val t = text.lowercase(Locale.ROOT)
        return when {
            rx("sworn|affidavit|under oath|para\\s*\\d|cct\\d|deposed").containsMatchIn(t) -> StatementType.SWORN_STATEMENT
            rx("i admit|we admit|acknowledg|conced").containsMatchIn(t) -> StatementType.ADMISSION
            rx("demand|must pay|pay r|invoice|fee of|owe").containsMatchIn(t) -> StatementType.DEMAND
            rx("will |promise|undertake|agree to").containsMatchIn(t) -> StatementType.PROMISE
            rx("or else|regret|threat").containsMatchIn(t) -> StatementType.THREAT
            rx("never |no |not |denies|denied|deny").containsMatchIn(t) -> StatementType.DENIAL
            extractDate(text) != null || rx("email|whatsapp|message|dated").containsMatchIn(t) -> StatementType.CONTEMPORANEOUS
            else -> StatementType.CLAIM
        }
    }

    private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)

    fun extractDate(text: String): LocalDate? {
        rx("""\b(\d{4}-\d{2}-\d{2})\b""").find(text)?.let {
            return runCatching { LocalDate.parse(it.groupValues[1]) }.getOrNull()
        }
        rx("""\b(\d{1,2}\s+(?:January|February|March|April|May|June|July|August|September|October|November|December)\s+\d{4})\b""")
            .find(text)?.let {
                return runCatching { LocalDate.parse(it.groupValues[1], DAY_MONTH) }.getOrNull()
            }
        return null
    }
}
