package org.scanai

import java.text.Normalizer

data class MayekDraft(val text: String, val flags: Set<String>)

/**
 * Forward conversion from pastemedia/Manipuri-AI, training/mayekscript.py.
 * Input is Manipuri written in Bengali script. Conversion keeps the language unchanged.
 */
object MayekScript {
    private val word = Regex("[ঀ-ৣৰৱ]+")
    private val base = mapping("কখগঘঙচছজঝঞটঠডঢণতথদধনপফবভমযরলশষসহৰৱ",
        "ꯀꯈꯒꯘꯉꯆꯆꯖꯓꯅꯇꯊꯗꯙꯅꯇꯊꯗꯙꯅꯄꯐꯕꯚꯃꯌꯔꯂꯁꯁꯁꯍꯔꯋ")
    private val finals = mapping("কলমপনতটঙ", "ꯛꯜꯝꯞꯟꯠꯠꯡ")
    private val signs = mapping("ািীুূেৈোৌ", "ꯥꯤꯤꯨꯨꯦꯩꯣꯧ")
    private val punctuation = mapping("০১২৩৪৫৬৭৮৯।॥", "꯰꯱꯲꯳꯴꯵꯶꯷꯸꯹꯫꯬")
    private val other = mapOf(
        'অ' to "ꯑ", 'ই' to "ꯏ", 'ঈ' to "ꯏ", 'উ' to "ꯎ", 'ঊ' to "ꯎ", 'ৎ' to "ꯠ", 'ং' to "ꯡ",
        'আ' to "ꯑꯥ", 'এ' to "ꯑꯦ", 'ঐ' to "ꯑꯩ", 'ও' to "ꯑꯣ", 'ঔ' to "ꯑꯧ", 'ঋ' to "ꯔꯤ"
    )
    private val suffixes = setOf("বা", "পা", "দা", "গী", "কি", "না", "গি", "খি", "লখি", "লে", "লি", "কনি")
    private val longestSuffix = suffixes.maxOf { it.length }
    private val lexicon = mapOf(
        "ডাঃ" to "ꯗꯥ.", "অমগী" to "ꯑꯃꯒꯤ", "অমনা" to "ꯑꯃꯅꯥ", "অমদা" to "ꯑꯃꯗꯥ",
        "অমনি" to "ꯑꯃꯅꯤ", "মনিপুরগী" to "ꯃꯅꯤꯄꯨꯔꯒꯤ", "ঐ" to "ꯑꯩ", "সিস্তেম" to "ꯁꯤꯁ꯭ꯇꯦꯝ",
        "মৈতৈলোন" to "ꯃꯩꯇꯩꯂꯣꯟ", "মণিপুর" to "ꯃꯅꯤꯄꯨꯔ", "মনিপুর" to "ꯃꯅꯤꯄꯨꯔ",
        "হায়খি" to "ꯍꯥꯏꯈꯤ", "খংবা" to "ꯈꯪꯕꯥ", "নং" to "ꯅꯪ", "ফীদবেক" to "ꯐꯤꯗꯕꯦꯛ"
    ).mapKeys { normalize(it.key) }

    private fun mapping(source: String, target: String): Map<Char, Char> {
        require(source.length == target.length)
        return source.zip(target).toMap()
    }

    private fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC)

    fun hasSource(text: String): Boolean = word.containsMatchIn(text)

    fun convert(text: String): MayekDraft {
        val flags = sortedSetOf<String>()
        val draft = word.replace(text) {
            val token = normalize(it.value)
            lexicon[token] ?: convertWord(token, flags)
        }
        return MayekDraft(buildString(draft.length) {
            for (c in draft) append(punctuation[c] ?: c)
        }, flags)
    }

    private fun convertWord(token: String, flags: MutableSet<String>): String = buildString {
        // NFC expands Bengali nukta letters. Fold them only after checking exceptions.
        val s = token.replace("য়", "য").replace("ড়", "র").replace("ঢ়", "র")
        for ((i,c) in s.withIndex()) {
            val followsBase = i > 0 && s[i - 1] in base
            val final = if (i > 0) finals[c] else null
            when {
                final != null && (i == s.lastIndex || s[i+1] == '্') -> append(final)
                final != null && s[i-1] != '্' && s.lastIndex-i <= longestSuffix &&
                    s.substring(i+1) in suffixes -> {
                    append(final)
                    flags.add("possible-suffix")
                }
                c in base -> append(base.getValue(c))
                c == '্' && followsBase -> if (last() !in finals.values) append('꯭')
                c in signs && followsBase -> append(signs.getValue(c))
                c in other -> {
                    if (c == 'ং') flags.add("nasal")
                    append(other.getValue(c))
                }
                else -> {
                    append(c)
                    flags.add("unresolved")
                }
            }
        }
    }

    private fun nearSpelling(entry: String, token: String): Boolean {
        if (entry.first() != token.first() || entry.last() != token.last()) return false
        if (entry.length == token.length) return entry.indices.count { entry[it] != token[it] } == 1
        // OCR sometimes loses a dependent vowel. Do not guess missing consonants.
        return entry.length == token.length + 1 && (1 until entry.lastIndex).any { i ->
            entry[i] in signs && entry.removeRange(i,i+1) == token
        }
    }

    /** Offer only unique single substitutions or a missing vowel mark in longer words.
     * The source spelling is the key. No suggestion is applied during conversion.
     */
    fun suggestions(text: String): Map<String, String> = buildMap {
        for (match in word.findAll(text)) {
            val token = normalize(match.value)
            if (token.length < 5 || token in lexicon) continue
            val candidate = lexicon.keys.singleOrNull { entry ->
                nearSpelling(entry, token)
            }
            if (candidate != null) put(match.value, candidate)
        }
    }
}
