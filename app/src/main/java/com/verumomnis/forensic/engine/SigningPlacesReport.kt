package com.verumomnis.forensic.engine

/** Section 02D: what the pictures of the pages show where something is to be signed, witnessed or dated by hand. */
internal object SigningPlacesReport {
    private const val MOST_DATES = 60

    private enum class Found { MARKED, EMPTY, OPEN }

    private fun found(one: SigningReading) = when {
        one.ink != null && one.seen != null && one.ink != one.seen -> Found.OPEN
        else -> (one.ink ?: one.seen)?.let { if (it) Found.MARKED else Found.EMPTY } ?: Found.OPEN
    }

    fun blocks(signing: SigningReadings): List<V527Block> = buildList {
        val places = signing.places
        add(V527Block.Heading("02D", "Signing Places: What the Pictures of the Pages Show"))
        if (places.isNotEmpty()) add(V527Block.Paragraph(
            "${places.size} place(s) for a signature, a witness or a date were found on ${places.map { it.page }.distinct().size} page(s). At each the engine measured the picture of the page for marks that are not print. " +
                (if (signing.aiPlaces > 0) "The AI on this phone then looked at ${signing.aiPlaces} of them by itself. Where the two do not agree, the place is listed as open. " else "") +
                "A place is listed only where its label could be read. A mark can be a signature, initials or a stamp. Whose it is and whether it is genuine is for a handwriting examiner, from the original paper."
        ))
        val (dates, others) = places.partition { it.kind == SigningKind.DATE }
        val lines = mutableListOf<String>()
        others.groupBy { it.kind to it.label.lowercase().filter(Char::isLetterOrDigit) }.values.forEach { same ->
            val by = same.groupBy(::found)
            fun pages(found: Found) = V527ReportComposer.pageList(by[found].orEmpty().map { it.page })
            lines += "\"${same.first().label}\": " + listOfNotNull(
                (if (same.first().kind == SigningKind.WITNESSES) "at least one line marked by hand or stamp on " else "marked by hand or stamp on ").plus(pages(Found.MARKED)).takeIf { Found.MARKED in by },
                "empty on ${pages(Found.EMPTY)}".takeIf { Found.EMPTY in by },
                "open, look at the page: ${pages(Found.OPEN)}".takeIf { Found.OPEN in by }
            ).joinToString("; ")
        }
        lines += dates.take(MOST_DATES).map { one ->
            "\"${one.label}\" (PDF page: ${one.page}): " + when (found(one)) {
                Found.EMPTY -> "the space for the day and month is empty"
                Found.OPEN -> "open, look at the page"
                Found.MARKED -> "the space for the day and month is filled in" +
                    (if (one.date.isNotEmpty()) ". The AI read the handwriting as ${one.date}. That is a reading, not a quotation, and the day is the part it gets wrong most: compare it with the page" else "")
            }
        }
        if (dates.size > MOST_DATES) lines += "${dates.size - MOST_DATES} further date line(s) stand on ${V527ReportComposer.pageList(dates.drop(MOST_DATES).map { it.page })}"
        if (lines.isNotEmpty()) add(V527Block.Bullets(lines, verbatim = true))
        if (signing.noneFound.isNotEmpty()) add(V527Block.Paragraph("On these pages too a label for a signature or a witness was read, but its place in the picture could not be made out. It can be hidden under the signature itself, so look at the page: ${V527ReportComposer.pageList(signing.noneFound)}."))
        if (signing.notLookedAt.isNotEmpty()) add(V527Block.Paragraph("Signing is spoken of on these pages too, but their pictures were not looked at: ${V527ReportComposer.pageList(signing.notLookedAt)}."))
    }
}
