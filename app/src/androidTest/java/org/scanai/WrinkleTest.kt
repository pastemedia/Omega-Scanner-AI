package org.scanai

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader
import kotlin.math.exp
import kotlin.math.roundToInt

class WrinkleTest {
    // A narrow shadow crosses a gray form row, faint rule and colored stamp.
    // The shadow also runs through blank paper at the top of the sheet.
    private fun foldedForm(): Bitmap {
        val page = Bitmap.createBitmap(720,960,Bitmap.Config.ARGB_8888)
        val row = IntArray(page.width)
        for (x in row.indices) {
            val dx = (x-355)/8.0
            row[x] = (237*(1-.36*exp(-dx*dx))).roundToInt()
        }
        val pixels = IntArray(row.size)
        for (y in 0 until page.height) {
            for (x in row.indices) {
                val paper = row[x]
                val tone = when {
                    x in 80..639 && y in 284..285 -> paper*3/4
                    x in 52..667 && y in 402..455 -> paper*4/5
                    x in 108..603 && y in 708..710 -> paper/9
                    else -> paper
                }
                pixels[x] = if (x in 310..400 && y in 547..555)
                    Color.rgb(paper*4/5,paper/8,paper/5) else Color.rgb(tone,tone,tone)
            }
            page.setPixels(pixels,0,pixels.size,0,y,page.width,1)
        }
        return page
    }

    @Test fun smartSmoothsAFoldWithoutErasingCrossingInk() {
        assertTrue(OpenCVLoader.initLocal())
        val source = foldedForm()
        val before = source.getPixel(355,152)
        val smart = process(source,frame,Filter.SMART)
        val previous = process(source,frame,Filter.SMART,PaperShape.AUTO,null,smoothWrinkles=false)
        try {
            assertEquals(before,source.getPixel(355,152))
            assertEquals(source.width,smart.width)
            assertEquals(source.height,smart.height)
            val paper = Color.red(smart.getPixel(355,152))
            assertTrue("Fold brightness $paper",paper >= 235)
            assertTrue(paper-Color.red(previous.getPixel(355,152)) > 40)
            assertTrue(paper-Color.red(smart.getPixel(355,284)) > 45)
            assertTrue(Color.red(smart.getPixel(355,709)) < 60)
            val stamp = smart.getPixel(355,550)
            assertTrue(Color.red(stamp)-Color.green(stamp)>85)
            val gray = Color.red(smart.getPixel(545,428))
            assertTrue("Printed gray $gray",gray in 170..225)
        } finally {
            source.recycle()
            smart.recycle()
            previous.recycle()
        }
    }

    @Test fun otherFiltersIgnoreWrinkleSetting() {
        assertTrue(OpenCVLoader.initLocal())
        val source = foldedForm()
        try {
            for (filter in Filter.entries.filter { it != Filter.SMART }) {
                val on = process(source,frame,filter)
                val off = process(source,frame,filter,PaperShape.AUTO,null,smoothWrinkles=false)
                try {
                    assertTrue(filter.name,on.sameAs(off))
                    if (filter == Filter.ORIGINAL) assertTrue(source.sameAs(on))
                } finally {
                    on.recycle()
                    off.recycle()
                }
            }
        } finally { source.recycle() }
    }
}
