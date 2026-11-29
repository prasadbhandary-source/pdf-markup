package com.prasadbhandary.pdfmarkup

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A line of recognised text with its height (bigger = more likely a title) and vertical position. */
private class Line(val text: String, val height: Int, val top: Int)

/**
 * Suggests a file name for a scan by reading it on the phone (ML Kit text recognition —
 * nothing is uploaded). Works out the kind of document and whose it is, e.g.
 * "Driving license Prasad Bhandary". Names you keep in file names are remembered locally,
 * so they're recognised more reliably next time.
 */
object Namer {

    suspend fun suggest(context: Context, pages: List<Uri>): String? {
        val lines = mutableListOf<Line>()
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            for ((i, page) in pages.take(2).withIndex()) {
                val result = recognizer.process(InputImage.fromFilePath(context, page)).await()
                for (block in result.textBlocks) for (l in block.lines) {
                    val box = l.boundingBox
                    lines += Line(l.text.trim(), box?.height() ?: 0, (box?.top ?: 0) + i * 100_000)
                }
            }
        } catch (_: Exception) {
            return null
        } finally {
            recognizer.close()
        }
        if (lines.isEmpty()) return null
        lines.sortBy { it.top }
        return build(lines, knownNames(context))
    }

    private fun build(lines: List<Line>, known: List<String>): String? {
        val text = lines.joinToString("\n") { it.text }
        val lower = text.lowercase(Locale.US)
        val type = docType(lower, text)
        val person = findName(lines, text, known)
        val parts = mutableListOf<String>()
        if (type != null) {
            parts += type.label
            if (type.withOrg) titleLine(lines, type.label)?.let { parts.add(0, it) }
            if (type.withDate) findMonth(text)?.let { parts += it }
        } else {
            titleLine(lines, null)?.let { parts += it }
        }
        person?.let { if (parts.none { p -> p.contains(it, ignoreCase = true) }) parts += it }
        if (parts.isEmpty()) return null
        return clean(parts.joinToString(" "))
    }

    // ---- Document type ---------------------------------------------------------------------

    private class Type(val label: String, val withOrg: Boolean = false, val withDate: Boolean = false)

    private fun docType(l: String, raw: String): Type? {
        fun has(vararg k: String) = k.any { l.contains(it) }
        return when {
            Regex("(?m)^P[<A-Z][A-Z]{3}").containsMatchIn(raw.replace(" ", "")) && has("passport") || has("passport no", "passport card") -> Type("Passport")
            has("passport") && has("nationality", "date of birth", "surname") -> Type("Passport")
            has("instruction permit", "learner", "learners permit") -> Type("Learner's permit")
            has("driver license", "driver's license", "drivers license", "driving licence", "driving license",
                "operator license", "operator's license", "operators license", "driver licence") -> Type("Driving license")
            has("identification card") && has("dob", "date of birth") -> Type("ID card")
            has("drug enforcement administration", "dea registration", "controlled substance registration") -> Type("DEA registration")
            has("board of medical licensure", "medical license", "license to practice medicine", "physician license") -> Type("Medical license")
            has("american board of pediatrics", "board certified", "diplomate") -> Type("Board certificate")
            has("certificate of birth", "birth certificate", "certificate of live birth") -> Type("Birth certificate")
            has("marriage certificate", "certificate of marriage", "marriage license") -> Type("Marriage certificate")
            has("social security") && has("card", "this number has been established") -> Type("Social Security card")
            has("certificate of title") -> Type("Vehicle title")
            has("registration") && has("vin", "vehicle", "plate") -> Type("Vehicle registration")
            has("insurance identification card", "auto id card", "proof of insurance") ||
                (has("insurance") && has("vin") && has("policy")) -> Type("Auto insurance card", withOrg = true)
            has("member id", "member #", "subscriber id", "group no", "group #", "rxbin", "rx bin") -> Type("Health insurance card", withOrg = true)
            has("immunization", "vaccination record", "vaccine record") -> Type("Vaccination record")
            has("reference range", "specimen", "lab report", "laboratory report") -> Type("Lab report")
            has("refills") && has("rx", "prescription", "sig") -> Type("Prescription")
            has("wage and tax statement", "w-2") && has("employer") -> Type("W-2", withDate = false)
            has("1099") -> Type("1099")
            has("1098") && has("mortgage") -> Type("1098 mortgage interest")
            has("form 1040", "u.s. individual income tax return") -> Type("Tax return")
            has("earnings statement", "pay stub", "paystub", "net pay") -> Type("Pay stub", withOrg = true, withDate = true)
            has("boarding pass") -> Type("Boarding pass", withOrg = true)
            has("report card", "progress report") && has("grade", "gpa", "student") -> Type("Report card")
            has("lease agreement", "residential lease") -> Type("Lease agreement")
            has("explanation of benefits", "this is not a bill") -> Type("Explanation of benefits", withOrg = true, withDate = true)
            has("statement period", "account summary", "beginning balance", "opening balance") -> Type("Statement", withOrg = true, withDate = true)
            has("amount due", "total due", "balance due", "pay this amount", "invoice") -> Type("Bill", withOrg = true, withDate = true)
            has("receipt", "subtotal", "change due") -> Type("Receipt", withOrg = true, withDate = true)
            has("warranty") -> Type("Warranty", withOrg = true)
            Regex("(?m)^dear ").containsMatchIn(l) -> Type("Letter", withOrg = true, withDate = true)
            else -> null
        }
    }

    // ---- Person's name ---------------------------------------------------------------------

    private val notName = setOf(
        "date", "birth", "address", "sex", "height", "weight", "eyes", "hair", "class", "expires", "issued",
        "license", "licence", "driver", "kentucky", "state", "united", "states", "america", "department",
        "number", "card", "member", "group", "plan", "policy", "account", "total", "amount", "street",
        "road", "drive", "lane", "way", "court", "the", "of", "and", "for", "to", "dob", "exp", "iss",
        "restrictions", "endorsements", "donor", "veteran", "signature", "type", "passport", "nationality",
    )

    private fun findName(lines: List<Line>, text: String, known: List<String>): String? {
        // 1. Names you've used before.
        val flat = text.replace(Regex("\\s+"), " ")
        known.firstOrNull { k ->
            flat.contains(k, ignoreCase = true) || flat.contains(k.split(" ").reversed().joinToString(" "), ignoreCase = true)
        }?.let { return it }

        // 2. Passport machine-readable zone: P<USABHANDARY<<PRASAD<<<<
        Regex("P[<A-Z][A-Z<]{3}([A-Z]+(?:<[A-Z]+)*)<<([A-Z]+(?:<[A-Z]+)*)")
            .find(text.replace(" ", "").replace("«", "<"))?.let { m ->
                val last = m.groupValues[1].replace('<', ' ')
                val first = m.groupValues[2].replace('<', ' ').split(' ').first()
                person(first, last)?.let { return it }
            }

        // 3. US licence/ID fields: "1 BHANDARY" / "2 PRASAD", or "LN BHANDARY" / "FN PRASAD".
        val caps = "([A-Z][A-Za-z'\\-]+(?:[ ,]+[A-Z][A-Za-z'\\-]*)*)"
        val last = lines.firstNotNullOfOrNull { Regex("^(?:1|LN|LAST NAME|SURNAME)[\\s:.]*$caps$").find(it.text)?.groupValues?.get(1) }
        val first = lines.firstNotNullOfOrNull { Regex("^(?:2|FN|FIRST NAME|GIVEN NAMES?)[\\s:.]*$caps$").find(it.text)?.groupValues?.get(1) }
        if (last != null && first != null) person(first.split(Regex("[ ,]+")).first(), last)?.let { return it }

        // 4. Labelled fields: "Name: ...", "Patient: ...", "Member: ...", value on same or next line.
        val label = Regex(
            "^(?:name|full name|patient|patient name|member|member name|subscriber|insured|name of insured|" +
                "employee|employee name|student|student name|account holder|bill to|named insured|holder)\\s*[:#]?\\s*(.*)$",
            RegexOption.IGNORE_CASE,
        )
        for ((i, l) in lines.withIndex()) {
            val m = label.find(l.text) ?: continue
            val value = m.groupValues[1].ifBlank { lines.getOrNull(i + 1)?.text ?: "" }
            parseName(value)?.let { return it }
        }

        // 5. "Dear Prasad Bhandary,"
        Regex("(?im)^dear\\s+(?:dr\\.?|mr\\.?|mrs\\.?|ms\\.?)?\\s*([A-Za-z'\\-]+(?:\\s+[A-Za-z'\\-]+){1,2})").find(text)?.let { m ->
            parseName(m.groupValues[1])?.let { return it }
        }
        return null
    }

    /** "BHANDARY, PRASAD K" -> "Prasad Bhandary"; "Prasad K Bhandary" -> "Prasad Bhandary". */
    private fun parseName(raw: String): String? {
        val s = raw.trim().trimEnd(',', '.').replace(Regex("\\s+"), " ")
        if (s.any { it.isDigit() }) return null
        if (s.contains(",")) {
            val (l, f) = s.split(",", limit = 2).map { it.trim() }
            return person(f.split(" ").firstOrNull() ?: return null, l)
        }
        val words = s.split(" ").filter { it.isNotBlank() }
        if (words.size !in 2..4) return null
        return person(words.first(), words.last())
    }

    private fun person(first: String, last: String): String? {
        val words = (first.trim().split(" ") + last.trim().split(" ")).filter { it.isNotBlank() }
        if (words.size < 2 || words.size > 4) return null
        if (words.any { it.length < 2 || it.lowercase() in notName || !it.all { c -> c.isLetter() || c == '\'' || c == '-' } }) return null
        return words.joinToString(" ") { titleCase(it) }
    }

    private fun titleCase(w: String): String =
        w.lowercase(Locale.US).split("-").joinToString("-") { p -> p.replaceFirstChar { it.titlecase(Locale.US) } }

    // ---- Organisation / title and date -----------------------------------------------------

    /** The biggest text near the top of page 1 — usually the company or document title. */
    private fun titleLine(lines: List<Line>, skip: String?): String? {
        val top = lines.filter { it.top < 100_000 }.take(15)
        return top.filter { l ->
            val t = l.text
            t.length in 3..40 && t.count { it.isLetter() } >= 3 && t.count { it.isDigit() } <= 2 &&
                (skip == null || !t.contains(skip, ignoreCase = true)) &&
                !Regex("(?i)^(page|date|account|statement|invoice|bill|receipt|www\\.|http)").containsMatchIn(t)
        }.maxByOrNull { it.height }?.text?.let { t ->
            val words = t.split(Regex("\\s+")).take(5)
            words.joinToString(" ") { if (it.length > 3 && it == it.uppercase()) titleCase(it) else it }
        }
    }

    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private fun findMonth(text: String): String? {
        Regex("\\b(0?[1-9]|1[0-2])[/\\-.](0?[1-9]|[12]\\d|3[01])[/\\-.]((?:20)?\\d{2})\\b").find(text)?.let { m ->
            val y = m.groupValues[3].let { if (it.length == 2) "20$it" else it }
            return monthName(m.groupValues[1].toInt() - 1) + " " + y
        }
        Regex("(?i)\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?\\s+(?:\\d{1,2},?\\s+)?(20\\d{2})\\b").find(text)?.let { m ->
            return monthName(months.indexOf(m.groupValues[1].lowercase())) + " " + m.groupValues[2]
        }
        return null
    }

    private fun monthName(i: Int) =
        SimpleDateFormat("MMM", Locale.US).format(Date(2000 - 1900, i, 1))

    private fun clean(s: String) =
        s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").replace(Regex("\\s+"), " ").trim().take(80)

    // ---- Remembered names (stored only on this phone) --------------------------------------

    private fun prefs(c: Context) = c.getSharedPreferences("namer", Context.MODE_PRIVATE)

    private fun knownNames(c: Context): List<String> = try {
        val a = JSONArray(prefs(c).getString("names", "[]"))
        (0 until a.length()).map { a.getString(it) }
    } catch (_: Exception) {
        emptyList()
    }

    /** After you save, remember a person's name that appears in the final file name. */
    fun learn(c: Context, finalName: String) {
        // Names go at the end ("Driving license Prasad Bhandary"), so look at the last 2–3 words.
        val words = finalName.removeSuffix(".pdf").trim().split(Regex("\\s+"))
        val docWords = setOf("driving", "license", "passport", "bill", "statement", "receipt", "card", "insurance",
            "health", "auto", "vehicle", "registration", "title", "lab", "report", "birth", "certificate", "tax",
            "return", "pay", "stub", "letter", "medical", "board", "learner's", "permit", "prescription",
            "vaccination", "record", "scan", "id", "dea", "benefits", "warranty", "agreement", "lease")
        fun ok(w: String) = w.length >= 2 && w[0].isUpperCase() && w.all { ch -> ch.isLetter() || ch == '-' || ch == '\'' } &&
            w.lowercase() !in notName && w.lowercase() !in docWords
        val name = listOf(3, 2).firstNotNullOfOrNull { n ->
            words.takeLast(n).takeIf { it.size == n && it.all(::ok) }?.joinToString(" ")
        } ?: return
        val list = (listOf(name) + knownNames(c).filter { !it.equals(name, true) }).take(30)
        prefs(c).edit().putString("names", JSONArray(list).toString()).apply()
    }
}
