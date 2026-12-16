package org.scanai

import org.junit.Assert.*
import org.junit.Test

class MayekScriptTest {
    @Test fun knownWordsAndDigits() {
        val result = MayekScript.convert("মণিপুর মৈতৈলোন ০১২৩৪৫৬৭৮৯।॥")
        assertEquals("ꯃꯅꯤꯄꯨꯔ ꯃꯩꯇꯩꯂꯣꯟ ꯰꯱꯲꯳꯴꯵꯶꯷꯸꯹꯫꯬", result.text)
        assertTrue(result.flags.isEmpty())
    }

    @Test fun respectsScriptBoundaries() {
        val mixed = "মৈতৈলোন\nEnglish 123 ꯑꯩ. ডাঃ"
        assertTrue(MayekScript.hasSource(mixed))
        val result = MayekScript.convert(mixed)
        assertEquals("ꯃꯩꯇꯩꯂꯣꯟ\nEnglish 123 ꯑꯩ. ꯗꯥ.",result.text)
        assertFalse(MayekScript.hasSource(result.text))
        assertFalse(MayekScript.hasSource("১২৩"))
        assertEquals(result, MayekScript.convert(result.text))
        assertEquals(MayekDraft("",emptySet()), MayekScript.convert(""))
    }

    @Test fun handlesNuktaAndEquivalentVowels() {
        assertEquals("ꯀꯔ ꯀꯔ ꯀꯔꯤ ꯌ ꯌ", MayekScript.convert("কড় কঢ় কড়ি য় য").text)
        assertEquals(MayekScript.convert("মৈতৈলোন হায়খি"), MayekScript.convert("মৈতৈলোন হায়খি"))
    }

    @Test fun distinguishesFinalLettersAndClusters() {
        val result = MayekScript.convert("জং ক্ শ্ র্ কল্ক ঁ হৈঙবা")
        assertEquals("ꯖꯡ ꯀ꯭ ꯁ꯭ ꯔ꯭ ꯀꯜꯛ ঁ ꯍꯩꯡꯕꯥ", result.text)
        assertEquals(setOf("nasal","possible-suffix","unresolved"),result.flags)
    }

    @Test fun missingVowelMarkIsSuggestedForReview() {
        assertEquals(mapOf("মতৈলোন" to "মৈতৈলোন"), MayekScript.suggestions("মতৈলোন"))
        assertTrue(MayekScript.suggestions("মৈতৈলোন").isEmpty())
    }

    @Test fun spellingSuggestionsNeverRewriteTheDraft() {
        val input = "মণেপুর"
        val before = MayekScript.convert(input)
        assertEquals(mapOf(input to "মণিপুর"), MayekScript.suggestions("$input $input"))
        assertEquals(before, MayekScript.convert(input))
        assertNotEquals(MayekScript.convert("মণিপুর"), before)
        // The middle spelling is equally close to মনিপুর and মণিপুর.
        assertTrue(MayekScript.suggestions("মণিপুর মমিপুর নং ꯑꯩ").isEmpty())
    }
}
