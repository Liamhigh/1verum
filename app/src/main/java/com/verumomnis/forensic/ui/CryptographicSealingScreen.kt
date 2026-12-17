package com.verumomnis.forensic.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.R
import com.verumomnis.forensic.ui.theme.Cormorant
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.MonoKicker
import com.verumomnis.forensic.ui.theme.SourceSans
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoGoldBorder
import com.verumomnis.forensic.ui.theme.VoGoldWash
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoPanel
import com.verumomnis.forensic.ui.theme.VoSurface
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary

/**
 * On-device explainer for Verum Omnis cryptographic sealing.
 *
 * Copy follows the Cryptographic Sealing Guide: what each layer does, the
 * optional name / address / ID carried inside the cover QR, every file in
 * the bundle, password delivery receipts, and the three ways to verify.
 * Images are bundled drawables so the screen works with no network.
 */
@Composable
fun CryptographicSealingScreen() {
    SelectionContainer {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .testTag("cryptographic-sealing-guide")
        ) {
            Hero()
            Spacer(Modifier.height(22.dp))
            Pillars()
            Spacer(Modifier.height(28.dp))
            WhySealingIsPowerful()
            Spacer(Modifier.height(28.dp))
            OptionalPersonalDetails()
            Spacer(Modifier.height(28.dp))
            BitcoinProof()
            Spacer(Modifier.height(28.dp))
            CertificateBundle()
            Spacer(Modifier.height(28.dp))
            PasswordProtection()
            Spacer(Modifier.height(28.dp))
            HowToVerify()
            Spacer(Modifier.height(22.dp))
            VoHonestyNote(
                title = "Scope & neutrality",
                text = "Verum Omnis never accuses or issues verdicts. Cryptographic sealing " +
                    "preserves the integrity, timing and chain of custody of a document, so that " +
                    "independent reviewers, institutions and courts can examine the record on its own merits."
            )
            Spacer(Modifier.height(18.dp))
            Text(
                "Questions or help verifying a sealed record",
                color = VoTextMuted,
                fontFamily = SourceSans,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "verumglobal.foundation/verify.html",
                color = VoGold,
                fontFamily = JetBrainsMono,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
            )
            Spacer(Modifier.height(14.dp))
            Text(
                "VERUM OMNIS FOUNDATION  ·  PATENT PENDING",
                color = VoTextMuted,
                fontFamily = JetBrainsMono,
                fontSize = 10.sp,
                letterSpacing = 0.8.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Hero() {
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            "INSTRUCTIONAL GUIDE",
            style = MonoKicker,
            color = VoGold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            "VERIFICATION OVERVIEW",
            style = MonoKicker,
            color = VoGold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        VoSerifHeading("Cryptographic Sealing", fontSize = 36, center = true)
        Spacer(Modifier.height(8.dp))
        Text(
            "How Verum Omnis sealed documents work — and why they are so powerful",
            fontFamily = Cormorant,
            fontSize = 18.sp,
            lineHeight = 24.sp,
            color = VoTextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .width(72.dp)
                .height(1.5.dp)
                .background(VoGold)
        )
        Spacer(Modifier.height(12.dp))
        Body(
            "A Verum Omnis seal fixes a document exactly as it existed at the moment of sealing. " +
                "It combines tamper-evident SHA-512 and SHA-256 fingerprints, visible watermarking, " +
                "a QR code anyone can scan with a phone, recorded GPS chain-of-custody details, and " +
                "an independent timestamp anchored in the Bitcoin blockchain through OpenTimestamps. " +
                "Any recipient can check a sealed file for themselves, even years later."
        )
    }
}

@Composable
private fun Pillars() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Pillar(
            "1",
            "Tamper-evident",
            "SHA-512 and SHA-256 fingerprints of the exact file bytes. Change a single character or pixel and the fingerprint changes completely."
        )
        Pillar(
            "2",
            "Independently timed",
            "The file's SHA-256 digest is anchored to a Bitcoin block through OpenTimestamps, a public record that stands on its own."
        )
        Pillar(
            "3",
            "Openly verifiable",
            "Scan the cover QR code, upload the file to the verify page, or check it on opentimestamps.org. Anyone can repeat the check."
        )
    }
}

@Composable
private fun Pillar(number: String, title: String, body: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoPanel, RoundedCornerShape(14.dp))
            .border(1.dp, VoGoldBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .border(1.dp, VoGold, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(number, color = VoGold, fontFamily = Cormorant, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = VoGold, fontFamily = Cormorant, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(body, color = VoTextPrimary, fontFamily = SourceSans, fontSize = 14.sp, lineHeight = 21.sp)
        }
    }
}

@Composable
private fun WhySealingIsPowerful() {
    GuideSection(
        number = "01",
        title = "Why cryptographic sealing is powerful"
    )
    Body(
        "Sealing adds a new cover page and several protective layers around your original document. " +
            "The original content is preserved exactly. The layers make any later change detectable and " +
            "let anyone confirm what was sealed, and when."
    )
    Spacer(Modifier.height(14.dp))
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LayerCard(
            "SHA-512 & SHA-256 fingerprints",
            "A cryptographic hash turns the whole file into a fixed fingerprint. The same bytes always " +
                "give the same fingerprint. Changing even a single character or pixel produces a completely " +
                "different fingerprint, so any alteration is detectable. The seal records the SHA-512 of the " +
                "file as uploaded. The SHA-256 digest of the delivered sealed file is what is anchored in Bitcoin."
        )
        LayerCard(
            "Visual watermarking",
            "Every sealed file is watermarked for added security and visual integrity. A full-page Verum Omnis " +
                "watermark sits behind the content of every page. Each page carries a footer stamp with the seal " +
                "reference, a shortened SHA-512, the sealing time and the page number, so a sealed original is " +
                "recognisable at a glance."
        )
        LayerCard(
            "Front-cover QR code",
            "The sealed cover carries a QR code with the seal details inside it. Scanning it with any smartphone " +
                "camera displays the seal reference, timestamp, page count, SHA-512 fingerprint, seal type and the " +
                "online verification link, verumglobal.foundation/verify.html."
        )
        LayerCard(
            "GPS coordinates & chain of custody",
            "With your permission, the GPS coordinates of where the document was sealed are recorded for chain " +
                "of custody, together with the location accuracy, device details and your identity. These details " +
                "are kept in your Private Certificate. They are not printed on the shareable cover or certificates " +
                "unless you choose to include them."
        )
        LayerCard(
            "Independent Bitcoin blockchain anchoring",
            "The sealed file's SHA-256 digest is submitted to OpenTimestamps and anchored in a Bitcoin block. " +
                "Because the record lives on a public blockchain, anyone can confirm it independently — even years " +
                "from now — by checking the sealed PDF together with its .ots proof file on opentimestamps.org."
        )
    }
    Spacer(Modifier.height(16.dp))
    GuideFigure(
        res = R.drawable.qr_cover_crop,
        description = "Front-cover QR code on a sealed PDF",
        captionTitle = "Figure 1.",
        caption = "The QR code on the front cover of a sealed PDF. Point any phone camera at it.",
        aspect = 1080f / 958f
    )
    Spacer(Modifier.height(8.dp))
    Text(
        "↓",
        color = VoGold,
        fontFamily = Cormorant,
        fontSize = 28.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    GuideFigure(
        res = R.drawable.qr_scan_crop,
        description = "Instant QR scan output",
        captionTitle = "Figure 2.",
        caption = "What the scan displays: seal reference, sealing date and time, page count, SHA-512 fingerprint, seal type and the online verification link.",
        aspect = 1080f / 1180f
    )
}

@Composable
private fun OptionalPersonalDetails() {
    GuideSection(
        number = "02",
        title = "Optional personal details in the QR code"
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("optional-qr-details")
            .background(VoGoldWash, RoundedCornerShape(16.dp))
            .border(1.dp, VoGold, RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        Text(
            "OPTIONAL — STRONGER CHAIN OF CUSTODY",
            color = VoGold,
            fontFamily = JetBrainsMono,
            fontSize = 11.sp,
            letterSpacing = 1.1.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "You can optionally embed your personal details — your name, your address, and your ID number — directly inside the front-cover QR code.",
            color = VoHeading,
            fontFamily = SourceSans,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(10.dp))
        Body(
            "Putting those details in the QR gives a stronger chain of custody and a clear attribution " +
                "of who sealed the document. A later scan of the cover can show the name, the address and " +
                "the ID number alongside the seal reference, the time and the fingerprint."
        )
        Spacer(Modifier.height(12.dp))
        DetailChip("Name", "Your full name, as you want it attributed on the seal.")
        Spacer(Modifier.height(8.dp))
        DetailChip("Address", "Your physical address, recorded with the sealing event.")
        Spacer(Modifier.height(8.dp))
        DetailChip("ID number", "Your ID or passport number, for attribution of who sealed the file.")
        Spacer(Modifier.height(12.dp))
        Body(
            "On Seal document, open Optional details, then Add Sender Identity. Enter your full name, " +
                "your ID or passport number, and your physical address before you seal. A contact email " +
                "can be added there as well. Those fields are written into the QR payload on the cover."
        )
        Spacer(Modifier.height(8.dp))
        Body(
            "Anyone who holds the sealed document can then read the details you chose to include. " +
                "Leave the identity fields blank when you want your name, address and ID number kept off " +
                "the shareable cover. They then stay in your Private Certificate, with the GPS coordinates, " +
                "device and time zone recorded at sealing."
        )
    }
}

@Composable
private fun DetailChip(label: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoBackground.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .border(1.dp, VoGoldBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            label.uppercase(),
            color = VoGold,
            fontFamily = JetBrainsMono,
            fontSize = 11.sp,
            letterSpacing = 1.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(3.dp))
        Text(body, color = VoTextPrimary, fontFamily = SourceSans, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun BitcoinProof() {
    GuideSection(
        number = "03",
        title = "Independent Bitcoin blockchain proof"
    )
    Body(
        "OpenTimestamps is an open standard for proving that a digital fingerprint existed no later " +
            "than a certain time. When you seal a document, its SHA-256 digest is sent to the OpenTimestamps " +
            "calendar servers, which combine it with many others and commit it into a Bitcoin transaction. " +
            "Once that transaction is confirmed in a Bitcoin block, the proof is permanent."
    )
    Spacer(Modifier.height(14.dp))
    LayerCard(
        "Pending, then confirmed",
        "Pending. Right after sealing, the .ots file is a small receipt showing the digest was accepted " +
            "by the calendar. The Bitcoin confirmation is still on its way, typically within 1–2 hours.\n\n" +
            "Confirmed. Once Bitcoin confirms, the receipt can be upgraded into the complete proof, which " +
            "names the exact Bitcoin block. The block proves the fingerprint existed no later than that block's time."
    )
    Spacer(Modifier.height(14.dp))
    Text(
        "Check it yourself",
        color = VoHeading,
        fontFamily = Cormorant,
        fontSize = 22.sp,
        fontWeight = FontWeight.Medium
    )
    Spacer(Modifier.height(8.dp))
    NumberedStep("1", "Open opentimestamps.org on a phone or computer.")
    NumberedStep("2", "Drop the .ots proof file into the first box and the sealed PDF into the second.")
    NumberedStep("3", "Read the result. A SUCCESS message names the Bitcoin block that attests when the file existed, as in Figure 3.")
    Spacer(Modifier.height(12.dp))
    GuideFigure(
        res = R.drawable.ots_crop,
        description = "OpenTimestamps verification showing a Bitcoin block attestation",
        captionTitle = "Figure 3.",
        caption = "Example verification on opentimestamps.org. The .ots proof and the sealed PDF carry the same SHA-256 hash, and Bitcoin block 980521 attests existence as of 17 December 2026 (SAST).",
        aspect = 1080f / 1680f
    )
    Spacer(Modifier.height(12.dp))
    GuideCallout(
        label = "WHY THIS IS POWERFUL",
        body = "The timestamp does not depend on any single company, server or clock. The Bitcoin blockchain is maintained by thousands of independent computers worldwide, so the proof can be checked by anyone, anywhere, long after the sealing.",
        gold = true
    )
}

@Composable
private fun CertificateBundle() {
    GuideSection(
        number = "04",
        title = "The complete certificate & file bundle"
    )
    Body(
        "Each time you seal a document, Verum Omnis produces a bundle of files. Here is what each one is for and who should receive it."
    )
    Spacer(Modifier.height(14.dp))
    BundlePreview(
        res = R.drawable.sealed_cover_preview,
        description = "Preview of a sealed document cover",
        title = "Sealed Document",
        caption = "Cover page with the QR code, seal details and footer stamp."
    )
    Spacer(Modifier.height(12.dp))
    BundlePreview(
        res = R.drawable.seal_certificate_preview,
        description = "Preview of a seal certificate",
        title = "Seal Certificate",
        caption = "Shareable summary. Sender identity is recorded privately."
    )
    Spacer(Modifier.height(12.dp))
    BundlePreview(
        res = R.drawable.anchor_certificate_preview,
        description = "Preview of a blockchain anchor certificate",
        title = "Blockchain Anchor Certificate",
        caption = "OpenTimestamps status and the file's digests."
    )
    Spacer(Modifier.height(16.dp))
    Text(
        "What each file in the bundle contains",
        color = VoHeading,
        fontFamily = Cormorant,
        fontSize = 22.sp,
        fontWeight = FontWeight.Medium
    )
    Spacer(Modifier.height(10.dp))
    BundleFileCard(
        title = "Sealed Document",
        fileName = "-sealed.pdf",
        audience = "Send to recipients",
        body = "Your original document with a new sealed cover page: QR code, seal ID, sealing time, SHA-512 of the file as uploaded, page count and seal type. Every page carries the watermark and the footer stamp, and the seal record is also embedded in the PDF metadata."
    )
    BundleFileCard(
        title = "Seal Certificate",
        fileName = "-seal-certificate.pdf",
        audience = "Send to recipients",
        body = "A shareable tamper-evidence certificate listing the document name, document SHA-512, seal ID, sealing time (ISO-8601), page count and OpenTimestamps status, with its own Scan to Verify QR code. Page 2 reproduces the Verum Omnis constitutional rules that governed the seal. Sender identity is recorded privately and is not shown."
    )
    BundleFileCard(
        title = "Blockchain Anchor Certificate",
        fileName = "-anchor-certificate.pdf",
        audience = "Send to recipients",
        body = "The anchor status (pending or confirmed), seal ID, the SHA-512 of the original upload and of the delivered sealed file, the OTS digest (SHA-256 of the exact delivered file), the calendar used and the submission time, plus instructions for checking it."
    )
    BundleFileCard(
        title = "OpenTimestamps proof",
        fileName = ".ots",
        audience = "Send with the sealed PDF",
        body = "The small machine-readable receipt that ties the sealed file's SHA-256 digest to Bitcoin. Keep it together with the sealed PDF. Both are needed to verify on opentimestamps.org."
    )
    BundleFileCard(
        title = "Private Certificate",
        fileName = "PRIVATE-do-not-share.pdf",
        audience = "Keep for your own records only",
        body = "Your personal custody record. It has the same seal details as the Seal Certificate, and adds a Sender Identity (Private) block: the device-reported GPS coordinates and accuracy of where the document was sealed, the device and time zone, and your identity details if you entered them.",
        privateFile = true
    )
    BundleFileCard(
        title = "Anchored Verification Certificate",
        fileName = "Issued by the verify page",
        audience = "Keep as a record of the check",
        body = "Produced when a sealed file is checked on the verification page. It states Fingerprint Matches, the SHA-512 of the file supplied, when it was checked, the OTS digest, and the Bitcoin anchor status with block number, block time and block hash — with lines for the checker to sign and date."
    )
    Spacer(Modifier.height(8.dp))
    Text(
        "The Private Certificate — for your personal records",
        color = VoHeading,
        fontFamily = Cormorant,
        fontSize = 22.sp,
        fontWeight = FontWeight.Medium
    )
    Spacer(Modifier.height(8.dp))
    Body(
        "Alongside the shareable Seal Certificate, Verum Omnis creates a separate Private Certificate " +
            "when identity, GPS or device details were captured. The shareable certificate states that the " +
            "sender identity was recorded privately by the sealer. The Private Certificate is where that record is kept."
    )
    Spacer(Modifier.height(8.dp))
    Body(
        "It preserves the extra custody details: the device-reported GPS coordinates and accuracy at the " +
            "moment of sealing, the device and its time zone, and your identity and address if you chose to " +
            "record them. Together with the seal ID, SHA-512 and sealing time, this is a complete " +
            "chain-of-custody record of the sealing event."
    )
    Spacer(Modifier.height(12.dp))
    GuideCallout(
        label = "KEEP IT PRIVATE",
        body = "Keep the Private Certificate for your own records. Its file name ends in PRIVATE-do-not-share as a reminder. If you ever need to show where and by whom a document was sealed, you can produce it deliberately.",
        gold = false
    )
}

@Composable
private fun PasswordProtection() {
    GuideSection(
        number = "05",
        title = "Password-protected sealed files"
    )
    Body(
        "A sealed file can also be password protected. This turns delivery into a practical proof of " +
            "service and human receipt. It is particularly useful when dealing with institutions, regulators " +
            "and formal counterparties."
    )
    Spacer(Modifier.height(12.dp))
    Text(
        "Proof of service & human receipt",
        color = VoGold,
        fontFamily = JetBrainsMono,
        fontSize = 11.sp,
        letterSpacing = 1.1.sp
    )
    Spacer(Modifier.height(8.dp))
    NumberedStep(
        "1",
        "Seal and protect. Seal your document and switch on password protection (delivery receipt mode). Choose a strong password of at least 8 characters."
    )
    NumberedStep(
        "2",
        "Send anywhere. Send the sealed, password-protected file by any channel: email, WhatsApp or other messaging apps, a portal upload, or a file-sharing link."
    )
    NumberedStep(
        "3",
        "The recipient asks. The file cannot be opened without the password, so the recipient must email or contact you to request it."
    )
    NumberedStep(
        "4",
        "A record is created. That request is a clear, timestamped record that a real human received the file and actively sought to read the document."
    )
    Spacer(Modifier.height(8.dp))
    LayerCard(
        "Why it works as proof of service",
        "Because the password is released when the recipient asks for it, a request shows that a real " +
            "person received the file and actively tried to open it. The request comes back to you in writing, " +
            "with the sender's address and the date and time, whatever channel you used to deliver the file. " +
            "Keep that message together with your Private Certificate and the sealed bundle."
    )
    Spacer(Modifier.height(10.dp))
    LayerCard(
        "Still fully sealed",
        "Password protection controls who can open the file. The seal still protects its integrity. " +
            "The SHA-512 fingerprint and the Bitcoin timestamp cover the exact delivered bytes and verify " +
            "normally. Share the password only with the intended recipient, and send it separately from the file."
    )
}

@Composable
private fun HowToVerify() {
    GuideSection(
        number = "06",
        title = "How to verify"
    )
    Body("Anyone who receives a sealed document can check it in three ways. No Verum Omnis account is needed.")
    Spacer(Modifier.height(12.dp))
    VerifyWay(
        kicker = "WAY 1  ·  ON A PHONE",
        title = "Scan the QR code",
        body = "Open the sealed PDF and point any smartphone camera at the QR code on the front cover. " +
            "The phone displays the seal reference, timestamp, page count, SHA-512 fingerprint and the " +
            "verification link (Figure 2). Tap the link to open the online check."
    )
    Spacer(Modifier.height(10.dp))
    VerifyWay(
        kicker = "WAY 2  ·  ONLINE",
        title = "Verify on the website",
        body = "Go to verumglobal.foundation/verify.html and upload the sealed PDF. The page checks the " +
            "fingerprint against the seal. Upload the Anchor Certificate there to check whether its Bitcoin " +
            "anchor is confirmed. A matching file can be issued an Anchored Verification Certificate."
    )
    Spacer(Modifier.height(10.dp))
    VerifyWay(
        kicker = "WAY 3  ·  INDEPENDENT",
        title = "Check Bitcoin directly",
        body = "Go to opentimestamps.org and upload the sealed PDF together with its .ots file (Figure 3). " +
            "For an offline check, recompute the fingerprint with sha512sum and compare it with the certificate, " +
            "or run ots verify against a Bitcoin node."
    )
}

@Composable
private fun GuideSection(number: String, title: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                number,
                color = VoGold,
                fontFamily = Cormorant,
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 30.sp,
                modifier = Modifier.width(42.dp).padding(top = 1.dp)
            )
            Text(
                title,
                color = VoHeading,
                fontFamily = Cormorant,
                fontSize = 26.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 30.sp,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.5.dp).background(VoGold))
    }
}

@Composable
private fun Body(text: String) {
    Text(
        text,
        color = VoTextPrimary,
        fontFamily = SourceSans,
        fontSize = 15.sp,
        lineHeight = 23.sp
    )
}

@Composable
private fun LayerCard(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoPanel, RoundedCornerShape(14.dp))
            .border(1.dp, VoBorder, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Text(title, color = VoHeading, fontFamily = Cormorant, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Text(body, color = VoTextPrimary, fontFamily = SourceSans, fontSize = 14.sp, lineHeight = 21.sp)
    }
}

@Composable
private fun GuideFigure(
    res: Int,
    description: String,
    captionTitle: String,
    caption: String,
    aspect: Float
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Image(
            painter = painterResource(res),
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, VoGold.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
        )
        Spacer(Modifier.height(8.dp))
        Text(
            captionTitle,
            color = VoHeading,
            fontFamily = SourceSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp
        )
        Text(
            caption,
            color = VoTextMuted,
            fontFamily = SourceSans,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )
    }
}

@Composable
private fun BundlePreview(res: Int, description: String, title: String, caption: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painter = painterResource(res),
            contentDescription = description,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth(0.72f)
                .aspectRatio(910f / 1287f)
                .clip(RoundedCornerShape(8.dp))
                .border(1.dp, VoGold.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
        )
        Spacer(Modifier.height(8.dp))
        Text(
            title,
            color = VoHeading,
            fontFamily = Cormorant,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center
        )
        Text(
            caption,
            color = VoTextMuted,
            fontFamily = SourceSans,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.9f)
        )
    }
}

@Composable
private fun BundleFileCard(
    title: String,
    fileName: String,
    audience: String,
    body: String,
    privateFile: Boolean = false
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .background(VoPanel, RoundedCornerShape(14.dp))
            .border(1.dp, if (privateFile) VoGoldBorder else VoBorder, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Text(title, color = VoHeading, fontFamily = Cormorant, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        Text(
            wrapBreaks(fileName),
            color = VoAccentBlue,
            fontFamily = JetBrainsMono,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
        )
        Text(
            audience.uppercase(),
            color = VoGold,
            fontFamily = JetBrainsMono,
            fontSize = 10.sp,
            letterSpacing = 0.8.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(6.dp))
        Text(body, color = VoTextPrimary, fontFamily = SourceSans, fontSize = 14.sp, lineHeight = 21.sp)
    }
}

@Composable
private fun NumberedStep(number: String, body: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(VoSurface, CircleShape)
                .border(1.dp, VoGold, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(number, color = VoGold, fontFamily = JetBrainsMono, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            body,
            color = VoTextPrimary,
            fontFamily = SourceSans,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun VerifyWay(kicker: String, title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, VoBorder, RoundedCornerShape(14.dp))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(VoSurface)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(kicker, color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 10.sp, letterSpacing = 0.8.sp)
            Text(title, color = VoGold, fontFamily = Cormorant, fontSize = 20.sp, fontWeight = FontWeight.Medium)
        }
        Text(
            body,
            color = VoTextPrimary,
            fontFamily = SourceSans,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            modifier = Modifier.padding(14.dp)
        )
    }
}

@Composable
private fun GuideCallout(label: String, body: String, gold: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (gold) VoGoldWash else VoSurface, RoundedCornerShape(12.dp))
            .border(1.dp, if (gold) VoGoldBorder else VoBorder, RoundedCornerShape(12.dp))
            .padding(14.dp)
    ) {
        Text(
            label,
            color = VoGold,
            fontFamily = JetBrainsMono,
            fontSize = 11.sp,
            letterSpacing = 1.1.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(6.dp))
        Text(body, color = VoTextPrimary, fontFamily = SourceSans, fontSize = 14.sp, lineHeight = 21.sp)
    }
}

/** Lets the long private-file suffix wrap on a narrow phone and at large font scales. */
private fun wrapBreaks(value: String): String =
    if (value.length >= 26) value.replace("-", "-\u200b") else value
