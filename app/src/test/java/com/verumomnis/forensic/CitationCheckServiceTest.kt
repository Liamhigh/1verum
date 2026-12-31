package com.verumomnis.forensic

import com.verumomnis.forensic.core.ConstitutionalPrompt
import com.verumomnis.forensic.model.CitationCheckStatus
import com.verumomnis.forensic.model.CitationKind
import com.verumomnis.forensic.model.GpsRecord
import com.verumomnis.forensic.ojrs.CitationCheckService
import com.verumomnis.forensic.ojrs.CitationHttpClient
import com.verumomnis.forensic.ojrs.CitationHttpResponse
import com.verumomnis.forensic.ojrs.LegalCitationExtractor
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CitationCheckServiceTest {

    private val fixedNow = Instant.parse("2026-12-31T05:00:00Z")

    @Test
    fun extractsGlobalCitationsAcrossSaUkUsEuUae() {
        val sample = """
            South African authorities: Fraai Uitzicht [2020] ZASCA 60 para 16,
            Zuma [2021] ZACC 28 paras 68 and 82, Molaudzi v S [2015] ZACC 20,
            Toto v Special Investigating Unit 2001 (1) SA 673 (E),
            Petroleum Products Act 120 of 1977, s.12B.
            United Kingdom authorities: Cavendish [2015] UKSC 67 [15], Equality Act 2010.
            United States authorities: Brown v Board of Education 347 U.S. 483, 18 U.S.C. § 1621.
            European Union authorities: Regulation (EU) 2016/679, Directive 2011/7/EU, Case C-311/18.
            UAE authorities: UAE Federal Decree-Law No. 31 of 2021, DIFC Law No. 6 of 2004, [2020] DIFC CA 001.
        """.trimIndent()

        val extracted = LegalCitationExtractor.extractFromText(sample, sourceDocument = "bundle.pdf", sourcePage = 12)
        val byNorm = extracted.associateBy { it.normalizedCitation }

        assertTrue("[2020] ZASCA 60" in byNorm)
        assertEquals("ZA", byNorm["[2020] ZASCA 60"]?.jurisdiction)
        assertEquals("para 16", byNorm["[2020] ZASCA 60"]?.pinpoint)

        assertTrue("[2021] ZACC 28" in byNorm)
        assertTrue("[2015] ZACC 20" in byNorm)
        assertTrue("2001 (1) SA 673 (E)" in byNorm)
        assertEquals("Eastern Cape Division (High Court)", byNorm["2001 (1) SA 673 (E)"]?.expectedCourtName)
        assertTrue("Petroleum Products Act 120 of 1977" in byNorm)

        assertTrue("[2015] UKSC 67" in byNorm)
        assertEquals("UK", byNorm["[2015] UKSC 67"]?.jurisdiction)
        assertTrue("Equality Act 2010" in byNorm)

        assertTrue("347 U.S. 483" in byNorm)
        assertEquals("US", byNorm["347 U.S. 483"]?.jurisdiction)
        assertTrue("18 U.S.C. § 1621" in byNorm)

        assertTrue("Regulation (EU) 2016/679" in byNorm)
        assertTrue("Directive 2011/7/EU" in byNorm)
        assertTrue("Case C-311/18" in byNorm)

        assertTrue("UAE Federal Decree-Law No. 31 of 2021" in byNorm)
        assertTrue("DIFC Law No. 6 of 2004" in byNorm)
        assertTrue("[2020] DIFC CA 001" in byNorm)
    }

    @Test
    fun resolvesStartingJurisdictionFromGpsAndCrossBorderEngagedJurisdictions() {
        val margateGps = GpsRecord(latitude = -30.8636, longitude = 30.3703, timestamp = "2026-12-31T05:00:00Z")
        val (start, source) = LegalCitationExtractor.resolveStartingJurisdiction(margateGps, null)
        assertEquals("ZA", start)
        assertTrue(source.contains("GPS"))

        val crossBorderText = "Cited Petroleum Products Act 120 of 1977 and UAE Federal Law No. 5 of 1985."
        val cites = LegalCitationExtractor.extractFromText(crossBorderText, defaultJurisdiction = start)
        val engaged = LegalCitationExtractor.engagedJurisdictions(start, cites)
        assertEquals(listOf("ZA", "UAE"), engaged)
    }

    @Test
    fun privacyBoundaryOnlyCitationStringLeavesDevice() = runTest {
        val seenUrls = mutableListOf<String>()
        val fakeClient = CitationHttpClient { url ->
            seenUrls += url
            CitationHttpResponse(404, "", url)
        }
        val service = CitationCheckService(http = fakeClient, nowProvider = { fixedNow })
        val secretDocText = "CONFIDENTIAL CLIENT: Jane SecretPerson ID 9001015009087 Seal VO-PRIVATE999 cites [2020] ZASCA 60."
        val cites = LegalCitationExtractor.extractFromText(secretDocText, sourceDocument = "JaneSecretAffidavit.pdf", sourcePage = 4)

        service.checkAll(cites, gps = GpsRecord(-30.86, 30.37, timestamp = "2026-12-31T05:00:00Z"))

        assertTrue(seenUrls.isNotEmpty())
        seenUrls.forEach { url ->
            assertFalse("Private name leaked in URL: $url", url.contains("Jane", ignoreCase = true))
            assertFalse("ID number leaked in URL: $url", url.contains("9001015009087"))
            assertFalse("File name leaked in URL: $url", url.contains("Affidavit", ignoreCase = true))
            assertFalse("Seal ID leaked in URL: $url", url.contains("VO-PRIVATE999"))
        }
    }

    @Test
    fun detectsCourtLabelMismatchLikeCct1920Example() = runTest {
        val fakeClient = CitationHttpClient { url ->
            CitationHttpResponse(200, """{"count":0,"results_html":""}""", url)
        }
        val service = CitationCheckService(http = fakeClient, nowProvider = { fixedNow })
        val passage = """
            These clauses sit alongside Supreme Court of Appeal authority:
            Toto v Special Investigating Unit 2001 (1) SA 673 (E) and
            Ulde v Minister of Home Affairs 2008 (6) SA 483 (W).
        """.trimIndent()

        val cites = LegalCitationExtractor.extractFromText(passage, sourceDocument = "VO-17F479FC6679.pdf", sourcePage = 12)
        val report = service.checkAll(cites, gps = GpsRecord(-30.86, 30.37, timestamp = "2026-12-31T05:00:00Z"))

        assertEquals(2, report.results.size)
        report.results.forEach { r ->
            assertEquals(CitationCheckStatus.MISMATCH, r.status)
            assertTrue(r.note.contains("Court label mismatch"))
            assertTrue(r.note.contains("sealed record is unchanged", ignoreCase = true))
        }
        assertTrue(report.results[0].officialCourt.contains("Eastern Cape"))
        assertTrue(report.results[1].officialCourt.contains("Witwatersrand"))
    }

    @Test
    fun verifiesRecordedFixturesAcrossJurisdictions() = runTest {
        val fakeClient = CitationHttpClient { url ->
            when {
                url.contains("collections.concourt.org.za") -> CitationHttpResponse(
                    200,
                    """{"_embedded":{"searchResult":{"_embedded":{"objects":[{"_embedded":{"indexableObject":{"uuid":"b99805db-3292-4995-81f0-75ee0f9c58d9","name":"Jacob Gedleyihlekisa Zuma v Secretary of the Judicial Commission","metadata":{"dc.identifier.citation":[{"value":"[2021] ZACC 28"}],"dc.date.issued":[{"value":"2021-09-17"}]}}}}]}}}}""",
                    url
                )
                url.contains("lawlibrary.org.za") -> CitationHttpResponse(
                    200,
                    """{"count":1,"results_html":"<li class=\"mb-4 hit best-match\"><a href=\"/akn/za/judgment/zasca/2020/60/eng@2020-06-05\">Fraai Uitzicht 1798 Farm (Pty) Ltd v McCullough [2020] ZASCA 60</a><span class=\"me-3\">5 June 2020</span><span class=\"me-3\">Supreme Court of Appeal of South Africa</span></li>"}""",
                    url
                )
                url.contains("caselaw.nationalarchives.gov.uk/uksc/2015/67") -> CitationHttpResponse(
                    200,
                    "<html><head><title>Cavendish Square Holding BV v Talal El Makdessi - Find Case Law - The National Archives</title></head><body><p>[15] Penalty clause rule.</p></body></html>",
                    url
                )
                url.contains("law.cornell.edu/supremecourt/text/347/483") -> CitationHttpResponse(
                    200,
                    "<html><head><title>Brown v. Board of Education, 347 U.S. 483 | U.S. Law | LII</title></head><body></body></html>",
                    url
                )
                url.contains("eur-lex.europa.eu/eli/reg/2016/679/oj") -> CitationHttpResponse(
                    200,
                    "<html><head><title>Regulation - 2016/679 - EN - gdpr - EUR-Lex</title></head><body></body></html>",
                    url
                )
                else -> CitationHttpResponse(404, "", url)
            }
        }

        val service = CitationCheckService(http = fakeClient, nowProvider = { fixedNow })
        val text = "[2021] ZACC 28; [2020] ZASCA 60; [2015] UKSC 67 [15]; 347 U.S. 483; Regulation (EU) 2016/679; UAE Federal Decree-Law No. 31 of 2021"
        val cites = LegalCitationExtractor.extractFromText(text)
        val report = service.checkAll(cites, gps = GpsRecord(-30.86, 30.37, timestamp = "2026-12-31T05:00:00Z"))

        val byCit = report.results.associateBy { it.citation }
        assertEquals(CitationCheckStatus.VERIFIED, byCit["[2021] ZACC 28"]?.status)
        assertEquals("https://collections.concourt.org.za/items/b99805db-3292-4995-81f0-75ee0f9c58d9", byCit["[2021] ZACC 28"]?.sourceUrl)

        assertEquals(CitationCheckStatus.VERIFIED, byCit["[2020] ZASCA 60"]?.status)
        assertTrue(byCit["[2020] ZASCA 60"]?.sourceUrl?.contains("lawlibrary.org.za/akn/za/judgment/zasca/2020/60") == true)

        assertEquals(CitationCheckStatus.VERIFIED, byCit["[2015] UKSC 67"]?.status)
        assertEquals("Paragraph 15 located in official text", byCit["[2015] UKSC 67"]?.pinpointFound)

        assertEquals(CitationCheckStatus.VERIFIED, byCit["347 U.S. 483"]?.status)
        assertEquals(CitationCheckStatus.VERIFIED, byCit["Regulation (EU) 2016/679"]?.status)
        assertEquals(CitationCheckStatus.NOT_FOUND, byCit["UAE Federal Decree-Law No. 31 of 2021"]?.status)

        val formatted = service.formatReportSection(report)
        assertTrue(formatted.contains("EXTERNAL LEGAL AUTHORITY CHECK (WEB SOURCES — NOT PART OF THE SEALED RECORD)"))
        assertTrue(formatted.contains("2026-12-31T05:00:00Z"))
        assertTrue(formatted.contains("The verdict on any named person is reserved for the court."))
        assertFalse(formatted.contains("%"))
    }

    @Test
    fun communicatorPromptFollowsV21ParalegalFraming() {
        val prompt = ConstitutionalPrompt.communicatorStandard()
        assertTrue(prompt.contains("paralegal", ignoreCase = true))
        assertTrue(prompt.contains("Alibi Lock"))
        assertTrue(prompt.contains("Bitcoin blockchain"))
        assertTrue(prompt.contains("never alter or supplement the sealed record", ignoreCase = true))
    }

    @Test
    fun liveSmokeTestAgainstRealCitationsWhenEnabled() = runTest {
        if (System.getProperty("verum.liveCitationSmoke") != "true" && System.getenv("VERUM_LIVE_CITATION_SMOKE") != "true") return@runTest
        val service = CitationCheckService()
        val text = """
            Fraai Uitzicht [2020] ZASCA 60 para 16;
            Zuma [2021] ZACC 28;
            Molaudzi v S [2015] ZACC 20;
            Supreme Court of Appeal authority: Toto v Special Investigating Unit 2001 (1) SA 673 (E);
            Cavendish [2015] UKSC 67;
            Brown 347 U.S. 483;
            Regulation (EU) 2016/679.
        """.trimIndent()
        val cites = LegalCitationExtractor.extractFromText(text, sourceDocument = "CCT-19-20-Smoke", sourcePage = 1)
        val report = service.checkAll(cites, gps = GpsRecord(-30.8636, 30.3703, timestamp = "2026-12-31T05:00:00Z"))
        println(service.formatReportSection(report))

        val byCit = report.results.associateBy { it.citation }
        assertEquals(CitationCheckStatus.VERIFIED, byCit["[2020] ZASCA 60"]?.status)
        assertEquals(CitationCheckStatus.VERIFIED, byCit["[2021] ZACC 28"]?.status)
        assertEquals(CitationCheckStatus.VERIFIED, byCit["[2015] ZACC 20"]?.status)
        assertEquals(CitationCheckStatus.MISMATCH, byCit["2001 (1) SA 673 (E)"]?.status)
        assertEquals(CitationCheckStatus.VERIFIED, byCit["[2015] UKSC 67"]?.status)
        assertEquals(CitationCheckStatus.VERIFIED, byCit["347 U.S. 483"]?.status)
        assertEquals(CitationCheckStatus.VERIFIED, byCit["Regulation (EU) 2016/679"]?.status)
    }
}
