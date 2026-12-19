package com.rfm.edubot.building

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.util.Base64
import javax.imageio.ImageIO
import com.rfm.edubot.building.model.SignatureImage

/**
 * What a request says about a handover. On an edit a field left out keeps what is stored; an empty text or list
 * clears it, and so does a warranty of 0 months.
 */
data class HandoverDraft(
    val kind: String? = null,
    val date: String? = null,
    val clientRepName: String? = null,
    val clientRepRole: String? = null,
    val companyRepName: String? = null,
    val reservations: List<String>? = null,
    val delivered: List<String>? = null,
    val warrantyMonths: Int? = null,
    val notes: String? = null,
)

/**
 * What the signing screen sends: who signed for each side and the two drawn signatures (PNG pictures as base64, or as the
 * `data:image/png;base64,` address a canvas gives). The company's drawing is optional. [overrideReason] is an
 * administrator's reason for handing the work over with critical items still open.
 */
data class HandoverSigning(
    val clientName: String? = null,
    val clientSignature: String? = null,
    val companyName: String? = null,
    val companySignature: String? = null,
    val overrideReason: String? = null,
)

/** What a request says about a paper of the final dossier; on an edit a field left out is kept and an empty one clears it. */
data class DossierItemDraft(
    val title: String? = null,
    val category: String? = null,
    val required: Boolean? = null,
    val supplierId: String? = null,
    val receivedOn: String? = null,
    val notes: String? = null,
)

internal object HandoverLimits {
    /** Lines in a list (reservations, what was delivered) and the length of one. */
    const val LINES = 50
    const val LINE = 300

    /** The longest warranty a handover can state, in months. */
    const val MAX_WARRANTY_MONTHS = 600

    /** Handovers one project can have (a provisional one, a definitive one, and room for the odd partial one). */
    const val PER_PROJECT = 20

    /** Pending items copied into a signature; the signature also says how many there were. */
    const val OPEN_ITEMS = 300
}

internal object DossierLimits {
    const val ITEMS = 300
}

/**
 * Reads the picture of a drawn signature from what the screen sent. It must be a PNG of reasonable size that shows
 * some ink; whatever else it is, it is refused with a code the screen translates.
 */
internal object SignatureImages {
    /** What the picture itself may weigh once decoded. */
    const val MAX_BYTES = 200 * 1024
    private const val MAX_WIDTH = 2000
    private const val MAX_HEIGHT = 1000
    private const val MIN_INK_PIXELS = 30
    private val PNG_MARK = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** The picture, or null when none was sent; [Parsed.Bad] says why a picture was refused. */
    fun read(raw: String?): Parsed<SignatureImage?> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return Parsed.Good(null)
        val encoded = text.substringAfter("base64,", text)
        if (encoded.length > MAX_BYTES / 3 * 4 + 16) return Parsed.Bad("signature_too_large")
        val bytes = runCatching { Base64.getDecoder().decode(encoded) }.getOrNull() ?: return Parsed.Bad("invalid_signature")
        if (bytes.size > MAX_BYTES) return Parsed.Bad("signature_too_large")
        if (bytes.size < 33 || PNG_MARK.indices.any { bytes[it] != PNG_MARK[it] }) return Parsed.Bad("invalid_signature")
        // The size is in the header: look before decoding, so a small file that claims a huge picture is never opened.
        val width = int(bytes, 16)
        val height = int(bytes, 20)
        if (width !in 1..MAX_WIDTH || height !in 1..MAX_HEIGHT) return Parsed.Bad("invalid_signature")
        val image = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return Parsed.Bad("invalid_signature")
        if (!hasInk(image)) return Parsed.Bad("signature_empty")
        return Parsed.Good(SignatureImage(bytes))
    }

    private fun int(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF shl 24) or (bytes[at + 1].toInt() and 0xFF shl 16) or (bytes[at + 2].toInt() and 0xFF shl 8) or (bytes[at + 3].toInt() and 0xFF)

    /** At least a few visible dark pixels: a canvas nobody drew on is transparent or white all over. */
    private fun hasInk(image: BufferedImage): Boolean {
        var ink = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val argb = image.getRGB(x, y)
                val alpha = argb ushr 24
                val brightness = ((argb shr 16 and 0xFF) + (argb shr 8 and 0xFF) + (argb and 0xFF)) / 3
                if (alpha >= 32 && brightness < 200 && ++ink >= MIN_INK_PIXELS) return true
            }
        }
        return false
    }
}

/** "Chrome on macOS" for a browser's `User-Agent`, so a signature's proof reads in words; the raw text when it is none we know. */
internal object DeviceLabel {
    fun of(userAgent: String?): String? {
        val agent = userAgent?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val browser = when {
            "Edg/" in agent || "EdgA/" in agent || "EdgiOS/" in agent -> "Edge"
            "OPR/" in agent || "Opera" in agent -> "Opera"
            "Firefox/" in agent || "FxiOS/" in agent -> "Firefox"
            "Chrome/" in agent || "CriOS/" in agent -> "Chrome"
            "Safari/" in agent -> "Safari"
            else -> null
        }
        val system = when {
            "iPhone" in agent || "iPad" in agent -> "iOS"
            "Android" in agent -> "Android"
            "Windows" in agent -> "Windows"
            "Mac OS X" in agent || "Macintosh" in agent -> "macOS"
            "CrOS" in agent -> "ChromeOS"
            "Linux" in agent -> "Linux"
            else -> null
        }
        return when {
            browser != null && system != null -> "$browser · $system"
            browser != null -> browser
            system != null -> system
            else -> agent.take(60)
        }
    }
}
