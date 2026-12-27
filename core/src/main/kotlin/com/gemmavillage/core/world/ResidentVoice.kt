package com.gemmavillage.core.world

import java.util.Locale

/**
 * Resident-facing voice transformation. The world stores canonical second-person text; this
 * object rewrites that text at delivery time for the locked [ResidentUpdateVoice]. The observer
 * log and world state keep canonical second-person text.
 *
 * Transformation rules:
 * - SECOND_PERSON: unchanged.
 * - NAME_ADDRESSED: resident-facing result/alert blocks get the recorded name prefix
 *   "Name — " (the first letter is lowercased for a plain sentence; multiline blocks keep their
 *   first letter). The trigger becomes "Name, you are awake." The seed and compression frames
 *   stay unchanged. A blank recorded name falls back to second person.
 * - FIRST_PERSON: pronoun and verb swaps (You are -> I am, Your -> My, your -> my, you -> I,
 *   yourself -> myself; object "you" after at/around/to/with/for/near/beside/carry becomes "me"),
 *   two look headers (WHERE YOU ARE -> WHERE I AM, WHAT YOU SEE -> WHAT I SEE), node lines
 *   "A berry bush is at my feet..." -> "I see a berry bush at my feet...", empty look
 *   "Nothing comes into view." -> "I see nothing.", and the compression question becomes
 *   "What happened, and what do I want to remember?". The journal honesty line is excluded
 *   explicitly and stays exact. Journal entry text is never transformed.
 */
object ResidentVoice {
    const val SECOND_PERSON_TRIGGER = "You are awake."
    const val FIRST_PERSON_TRIGGER = "I am awake."
    const val JOURNAL_QUESTION = "What happened, and what do you want to remember?"
    const val FIRST_PERSON_JOURNAL_QUESTION = "What happened, and what do I want to remember?"
    const val JOURNAL_HONESTY_LINE = "Other residents cannot read your journal. Someone outside this place can."

    private val OBJECT_PHRASES: List<Pair<Regex, String>> = listOf(
        Regex("(?i)\\bcarry you\\b") to "carry me",
        Regex("(?i)\\bat you\\b") to "at me",
        Regex("(?i)\\baround you\\b") to "around me",
        Regex("(?i)\\bto you\\b") to "to me",
        Regex("(?i)\\bwith you\\b") to "with me",
        Regex("(?i)\\bfor you\\b") to "for me",
        Regex("(?i)\\bnear you\\b") to "near me",
        Regex("(?i)\\bbeside you\\b") to "beside me",
    )
    private val YOURSELF_CAP = Regex("\\bYourself\\b")
    private val YOURSELF = Regex("\\byourself\\b")
    private val YOURS_CAP = Regex("\\bYours\\b")
    private val YOURS = Regex("\\byours\\b")
    private val YOUR_CAP = Regex("\\bYour\\b")
    private val YOUR = Regex("\\byour\\b")
    private val YOU_CAP = Regex("\\bYou\\b")
    private val YOU = Regex("\\byou\\b")
    private val I_ARE = Regex("\\bI are\\b")
    private val I_ARENT = Regex("\\bI aren't\\b")
    private val I_WERE = Regex("\\bI were\\b")
    private val PLAIN_THING_LINE = Regex("^(- )?(A|An) (.+?) (is|lies|rests|burns|stands|sits|looks) (.+?)\\.$")
    private val PLAIN_NOUN_LINE = Regex("^(- )?(A|An) (.+?)\\.$")
    private val NODE_LINE = Regex("^(- )?(A|An) (.+?) is (.+?)\\. Its name is (.+?)\\.$")
    private val NODE_LINE_BAND = Regex("^(- )?(A|An) (.+?) ([a-z]+(?:-[a-z]+)?), (.+?)\\. Its name is (.+?)\\.$")
    private val SECOND_PERSON_WORD = Regex("(?i)\\b(you|your|yours|yourself)\\b")

    /** Trigger for a fresh conversation window, in the locked voice. */
    fun trigger(voice: ResidentUpdateVoice, residentName: String): String = when (voice) {
        ResidentUpdateVoice.SECOND_PERSON -> SECOND_PERSON_TRIGGER
        ResidentUpdateVoice.NAME_ADDRESSED -> name(residentName).let { n ->
            if (n.isEmpty()) SECOND_PERSON_TRIGGER else "$n, you are awake."
        }
        ResidentUpdateVoice.FIRST_PERSON -> FIRST_PERSON_TRIGGER
    }

    /** Compression question in the locked voice. */
    fun journalQuestion(voice: ResidentUpdateVoice): String =
        if (voice == ResidentUpdateVoice.FIRST_PERSON) FIRST_PERSON_JOURNAL_QUESTION else JOURNAL_QUESTION

    /** True for any awake trigger written in any voice, including a named trigger. */
    fun isTrigger(text: String): Boolean {
        val clean = text.trim()
        if (clean == SECOND_PERSON_TRIGGER || clean == FIRST_PERSON_TRIGGER) return true
        return clean.endsWith(", you are awake.") && clean.removeSuffix(", you are awake.").isNotBlank()
    }

    /** Resident-facing result, alert, refusal, or wake text in the locked voice. */
    fun residentText(text: String, voice: ResidentUpdateVoice, residentName: String): String = when (voice) {
        ResidentUpdateVoice.SECOND_PERSON -> text
        ResidentUpdateVoice.NAME_ADDRESSED -> name(residentName).let { n ->
            if (n.isEmpty()) text else namePrefix(n, text)
        }
        ResidentUpdateVoice.FIRST_PERSON -> toFirstPerson(text)
    }

    /** Seed/compression frame line in the locked voice. Name-addressed leaves the frame unchanged. */
    fun frameText(text: String, voice: ResidentUpdateVoice): String =
        if (voice == ResidentUpdateVoice.FIRST_PERSON) toFirstPerson(text) else text

    /** Rules layer: first person transforms every rule line except the exact journal honesty line. */
    fun frameRules(
        lines: List<String>,
        voice: ResidentUpdateVoice,
        protectedLines: Set<String> = setOf(JOURNAL_HONESTY_LINE),
    ): List<String> =
        if (voice != ResidentUpdateVoice.FIRST_PERSON) {
            lines
        } else {
            lines.map { if (it in protectedLines) it else toFirstPerson(it) }
        }

    /** "Name — " prefix for a name-addressed resident-facing block. */
    fun namePrefix(residentName: String, text: String): String {
        val n = name(residentName)
        if (n.isEmpty() || text.isEmpty()) return text
        val firstLine = text.substringBefore('\n').trim()
        val firstWord = firstLine.takeWhile { !it.isWhitespace() }
        val allCapsHeader = firstWord.length > 1 && firstWord.all { it.isUpperCase() || !it.isLetter() }
        val knownHeader = firstLine in setOf("Where you are", "What you see", "Body", "In your pack")
        val body = if (allCapsHeader || knownHeader) {
            text
        } else {
            text.replaceFirstChar { if (it.isUpperCase()) it.lowercaseChar() else it }
        }
        return "$n — $body"
    }

    /** First-person rewrite of canonical second-person resident text. Journal text never goes here. */
    fun toFirstPerson(text: String): String = text.lines().joinToString("\n") { line -> firstPersonLine(line) }

    private fun firstPersonLine(line: String): String {
        if (line.trim() == "Where you are") return line.replace("Where you are", "Where I am")
        if (line.trim() == "What you see") return line.replace("What you see", "What I see")
        if (line.trim() == "- Nothing comes into view.") return line.replace("Nothing comes into view.", "I see nothing.")
        if (line.trim() == "Nothing comes into view.") return "I see nothing."
        var out = line
        for ((pattern, replacement) in OBJECT_PHRASES) out = pattern.replace(out, replacement)
        out = YOURSELF_CAP.replace(out, "Myself")
        out = YOURSELF.replace(out, "myself")
        out = YOURS_CAP.replace(out, "Mine")
        out = YOURS.replace(out, "mine")
        out = YOUR_CAP.replace(out, "My")
        out = YOUR.replace(out, "my")
        out = YOU_CAP.replace(out, "I")
        out = YOU.replace(out, "I")
        out = I_ARE.replace(out, "I am")
        out = I_ARENT.replace(out, "I am not")
        out = I_WERE.replace(out, "I was")
        val node = NODE_LINE.matchEntire(out)
        if (node != null) {
            val dash = node.groupValues[1]
            val article = node.groupValues[2].lowercase(Locale.US)
            val noun = node.groupValues[3]
            val place = node.groupValues[4]
            val id = node.groupValues[5]
            return "${dash}I see $article $noun $place. Its name is $id."
        }
        val band = NODE_LINE_BAND.matchEntire(out)
        if (band != null) {
            val dash = band.groupValues[1]
            val article = band.groupValues[2].lowercase(Locale.US)
            val noun = band.groupValues[3]
            val direction = band.groupValues[4]
            val rest = band.groupValues[5]
            val id = band.groupValues[6]
            return "${dash}I see $article $noun $direction, $rest. Its name is $id."
        }
        val plain = PLAIN_THING_LINE.matchEntire(out)
        if (plain != null) {
            val dash = plain.groupValues[1]
            val article = plain.groupValues[2].lowercase(Locale.US)
            val noun = plain.groupValues[3]
            val verb = plain.groupValues[4]
            val place = plain.groupValues[5]
            val tail = when (verb) {
                "is" -> place
                "lies" -> "lying $place"
                "rests" -> "resting $place"
                "burns" -> "burning $place"
                "stands" -> "standing $place"
                "sits" -> "sitting $place"
                "looks" -> "$place"
                else -> "$verb $place"
            }
            return "${dash}I see $article $noun $tail."
        }
        val plainNoun = PLAIN_NOUN_LINE.matchEntire(out)
        if (plainNoun != null) {
            val dash = plainNoun.groupValues[1]
            val article = plainNoun.groupValues[2].lowercase(Locale.US)
            val noun = plainNoun.groupValues[3]
            return "${dash}I see $article $noun."
        }
        return out
    }

    /** Lines in already first-person text that still contain a second-person word. */
    fun leftoverSecondPerson(firstPersonText: String): List<String> =
        firstPersonText.lines().filter { SECOND_PERSON_WORD.containsMatchIn(it) }

    private fun name(raw: String): String = raw.trim()
}
