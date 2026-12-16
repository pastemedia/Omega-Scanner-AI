package org.scanai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import org.junit.Assert.*
import org.junit.Test
import org.opencv.android.OpenCVLoader

class CleanupTest {
    @Test fun balancesWarmPaperWhileKeepingFaintRulesAndColoredStamps() {
        assertTrue(OpenCVLoader.initLocal())
        val source = Bitmap.createBitmap(800,1000,Bitmap.Config.ARGB_8888)
        val page = Canvas(source)
        val paint = Paint()
        paint.shader = LinearGradient(0f,0f,800f,0f,Color.rgb(244,222,190),Color.rgb(148,135,116),Shader.TileMode.CLAMP)
        page.drawPaint(paint)
        paint.shader = null
        paint.color = Color.argb(64,0,0,0)
        page.drawRect(100f,200f,700f,203f,paint)
        paint.color = Color.rgb(140,28,28)
        page.drawRect(140f,400f,232f,460f,paint)
        paint.color = Color.rgb(20,35,106)
        page.drawRect(580f,580f,646f,626f,paint)
        val original = source.getPixel(680,365)
        val scan = process(source,frame,Filter.SMART)
        try {
            assertEquals(source.width,scan.width)
            assertEquals(source.height,scan.height)
            assertEquals(original,source.getPixel(680,365))
            for (x in listOf(120,680)) {
                val blank = scan.getPixel(x,365)
                assertTrue(Color.red(blank) >= 245 && Color.green(blank) >= 245 && Color.blue(blank) >= 245)
                assertTrue(Color.green(blank)-Color.green(scan.getPixel(x,201)) > 70)
            }
            val red = scan.getPixel(190,430)
            val blue = scan.getPixel(610,600)
            assertTrue(Color.red(red)-Color.green(red) > 100)
            assertTrue(Color.blue(blue)-Color.red(blue) > 100)
        } finally {
            scan.recycle()
            source.recycle()
        }
    }

    @Test fun grayscaleOptimizationKeepsSingleColorMarksBetweenSampledRows() {
        assertTrue(OpenCVLoader.initLocal())
        val source = Bitmap.createBitmap(512,805,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        canvas.drawColor(Color.rgb(212,212,212))
        canvas.drawRect(70f,103f,382f,109f,Paint().apply { color = Color.rgb(138,138,138) })
        try {
            val mono = process(source,frame,Filter.SMART)
            try {
                val blank = mono.getPixel(80,50)
                val line = mono.getPixel(80,105)
                assertTrue(Color.green(blank) >= 250)
                assertTrue(Color.green(blank)-Color.green(line) > 70)
                assertEquals(Color.red(line),Color.green(line))
                assertEquals(Color.green(line),Color.blue(line))
            } finally { mono.recycle() }

            // The sampled rows are spaced 20 px apart. This mark sits in the
            // last partial band and requires inspecting the original image.
            canvas.drawRect(120f,791f,176f,795f,Paint().apply { color = Color.rgb(181,21,26) })
            val color = process(source,frame,Filter.SMART)
            try {
                val mark = color.getPixel(140,792)
                assertTrue(Color.red(mark)-Color.green(mark) > 120)
                assertTrue(Color.red(mark)-Color.blue(mark) > 120)
                assertEquals(255,Color.alpha(mark))
            } finally { color.recycle() }
        } finally { source.recycle() }
    }

    @Test fun smartKeepsPrintedGrayPatchesAndRemovesAnEdgeToEdgeShadow() {
        assertTrue(OpenCVLoader.initLocal())
        val source = Bitmap.createBitmap(1000,1400,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        canvas.drawColor(Color.WHITE)
        val paint = Paint()
        val steps = listOf(32,64,96,128,160,192,224)
        for ((i,tone) in steps.withIndex()) {
            paint.color = Color.rgb(tone,tone,tone)
            canvas.drawRect(120f+100*i,655f,220f+100*i,745f,paint)
        }
        paint.shader = LinearGradient(850f,0f,900f,0f,Color.WHITE,
            Color.rgb(155,155,155),Shader.TileMode.MIRROR)
        canvas.drawRect(850f,0f,950f,1400f,paint)
        val page = process(source,frame,Filter.SMART)
        try {
            val tones = steps.indices.map { Color.red(page.getPixel(170+100*it,700)) }
            assertTrue(tones.toString(),tones.zipWithNext().all { (a,b) -> b-a >= 14 })
            assertTrue(tones.toString(),tones[3] in 100..150)
            assertTrue(Color.red(page.getPixel(900,350)) > 190)
        } finally {
            page.recycle()
            source.recycle()
        }
    }

    @Test fun darkPhotoBypassesPaperCorrection() {
        assertTrue(OpenCVLoader.initLocal())
        val source = Bitmap.createBitmap(256,320,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        canvas.drawColor(Color.rgb(40,48,45))
        canvas.drawRect(40f,80f,150f,180f,Paint().apply { color = Color.LTGRAY })
        val output = process(source,frame,Filter.SMART)
        try {
            assertTrue(source.sameAs(output))
        } finally {
            output.recycle()
            source.recycle()
        }
    }
}
