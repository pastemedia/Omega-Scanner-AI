package org.scanai

import org.junit.Assert.*
import org.junit.Test

class ScannerTest {
    @Test fun acceptsPerspectiveAndRejectsCrossedCorners() {
        assertTrue(validCrop(frame))
        assertTrue(validCrop(listOf(Corner(.22f,.17f),Corner(.83f,.04f),
            Corner(.9f,.92f),Corner(.15f,.87f))))
        assertFalse(validCrop(listOf(frame[0],frame[2],frame[1],frame[3])))
        assertFalse(validCrop(List(4) { frame[0] }))
        assertFalse(validCrop(frame.drop(1)))
        assertFalse(validCrop(frame.dropLast(1)+Corner(-.01f,.8f)))
    }

    @Test fun captureRequiresContinuousStability() {
        val stability=Stability()
        assertFalse(stability.ready(frame,0))
        assertFalse(stability.ready(frame,800))
        assertFalse(stability.ready(null,900))
        assertFalse(stability.ready(frame,1010))
        val changed=listOf(Corner(.1f,.1f))+frame.drop(1)
        assertFalse(stability.ready(changed,2010))
        assertTrue(stability.ready(changed,3000))
    }

    @Test fun scansSearchAllPagesAndPreserveOrder() {
        val sheet=Page("p1","d",0,"eng","Fiscal Report","")
        val second=Page("p2","d",1,"ben","বাংলা ভাষা","")
        val scan=Scan(Document("d","Invoices","Office"),listOf(second,sheet))
        assertEquals(listOf(sheet,second),scan.pages)
        for (q in listOf("invoice","OFFICE","report","ভাষা")) assertTrue(scan.matches(q))
        assertFalse(scan.matches("2021"))
    }

    @Test fun namesCannotTraverseDirectories() {
        assertFalse(safeName("../x/y").contains('/'))
        assertEquals("Scan",safeName(" "))
        assertEquals(60,safeName("x".repeat(80)).length)
    }
}
