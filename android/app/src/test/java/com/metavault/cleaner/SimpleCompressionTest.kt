package com.metavault.cleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleCompressionTest {
    private val jpg = listOf("jpg")

    @Test
    fun compressKeepsFormatAndSizeAndUsesBalancedQualityByDefault() {
        val plan = simplePlan(SimpleSettings(), jpg)
        assertEquals(Resize.PERCENT, plan.resize)
        assertEquals(100, plan.percent)
        assertEquals(82, plan.quality)
        assertEquals(Output.JPG, plan.image)
        assertNull(plan.target)
        assertFalse(plan.fitImageTarget)
        assertEquals(4000 to 3000, plan.dimensions(4000, 3000))
    }

    @Test
    fun keepFormatFollowsTheSourceAndFallsBackToJpg() {
        assertEquals(Output.PNG, simpleKeepFormat(listOf("png", "PNG")))
        assertEquals(Output.WEBP, simpleKeepFormat(listOf("webp")))
        assertEquals(Output.JPG, simpleKeepFormat(listOf("jpeg", "jpg")))
        assertEquals(Output.JPG, simpleKeepFormat(listOf("png", "webp")))
        assertEquals(Output.JPG, simpleKeepFormat(listOf("heic")))
        assertEquals(Output.JPG, simpleKeepFormat(emptyList()))
    }

    @Test
    fun presetsMapToThreeDistinctQualities() {
        fun quality(p: SimplePreset) = simplePlan(SimpleSettings(preset = p), jpg).quality
        assertEquals(94, quality(SimplePreset.HIGH))
        assertEquals(82, quality(SimplePreset.BALANCED))
        assertEquals(58, quality(SimplePreset.SMALL))
    }

    @Test
    fun resizePresetsScaleByPercent() {
        val s = SimpleSettings(task = SimpleTask.RESIZE, scale = 50)
        val plan = simplePlan(s, jpg)
        assertEquals(2000 to 1500, plan.dimensions(4000, 3000))
        assertEquals(Output.JPG, plan.image)
        assertEquals(1000 to 750, simplePlan(s.copy(scale = 25), jpg).dimensions(4000, 3000))
    }

    @Test
    fun resizeByWidthKeepsTheAspectRatio() {
        val s = SimpleSettings(task = SimpleTask.RESIZE, byWidth = true, width = "1000")
        val plan = simplePlan(s, jpg)
        assertEquals(Resize.PIXELS, plan.resize)
        assertTrue(plan.lockRatio)
        assertEquals(1000 to 750, plan.dimensions(4000, 3000))
        assertTrue(simpleValid(s))
        assertFalse(simpleValid(s.copy(width = "")))
        assertFalse(simpleValid(s.copy(width = "0")))
        assertFalse(simpleValid(s.copy(width = "9000")))
    }

    @Test
    fun convertUsesTheChosenFormat() {
        val plan = simplePlan(SimpleSettings(task = SimpleTask.CONVERT, convertTo = Output.WEBP), listOf("png"))
        assertEquals(Output.WEBP, plan.image)
        assertEquals(82, plan.quality)
    }

    @Test
    fun targetSizeParsesKbAndMbAndRejectsBadInput() {
        assertEquals(512_000L, simpleTargetBytes("500", SizeUnit.KB))
        assertEquals(1_572_864L, simpleTargetBytes("1.5", SizeUnit.MB))
        assertEquals(1_572_864L, simpleTargetBytes("1,5", SizeUnit.MB))
        assertNull(simpleTargetBytes("", SizeUnit.KB))
        assertNull(simpleTargetBytes("abc", SizeUnit.KB))
        assertNull(simpleTargetBytes("0", SizeUnit.KB))
        assertNull(simpleTargetBytes("600", SizeUnit.MB))
    }

    @Test
    fun targetEntersThePlanForCompressAndConvertButNotResize() {
        val s = SimpleSettings(target = "200", unit = SizeUnit.KB)
        val compress = simplePlan(s, jpg)
        assertEquals(204_800L, compress.target)
        assertTrue(compress.fitImageTarget)
        assertFalse(simplePlan(s.copy(shrinkToFit = false), jpg).fitImageTarget)
        assertEquals(204_800L, simplePlan(s.copy(task = SimpleTask.CONVERT), jpg).target)
        val resize = simplePlan(s.copy(task = SimpleTask.RESIZE), jpg)
        assertNull(resize.target)
        assertFalse(resize.fitImageTarget)
    }

    @Test
    fun invalidTargetBlocksCompressButNotResize() {
        val bad = SimpleSettings(target = "abc")
        assertFalse(simpleValid(bad))
        assertTrue(simpleValid(bad.copy(task = SimpleTask.RESIZE)))
        assertTrue(simpleValid(SimpleSettings()))
    }

    @Test
    fun estimateReportsSavingsInPlainWords() {
        val summary = simpleEstimateSummary(1_000_000, 400_000, null)
        assertNotNull(summary)
        assertTrue(summary!!.headline.startsWith("About "))
        assertTrue(summary.detail!!.contains("60%"))
        assertFalse(summary.warning)
    }

    @Test
    fun estimateWarnsWhenTheOutputWouldBeLarger() {
        val summary = simpleEstimateSummary(1_000_000, 1_200_000, null)!!
        assertTrue(summary.warning)
        assertTrue(summary.detail!!.contains("larger"))
    }

    @Test
    fun estimateAimsForTheTargetWhenTheSampleIsAboveIt() {
        val summary = simpleEstimateSummary(3_000_000, 2_000_000, 500_000)!!
        assertTrue(summary.headline.startsWith("Aiming for under "))
        assertTrue(summary.detail!!.contains("83%"))
        assertTrue(summary.detail!!.contains("if the target is reached"))
    }

    @Test
    fun estimateIsAbsentWithoutAnyNumbers() {
        assertNull(simpleEstimateSummary(1_000_000, null, null))
        assertNull(simpleEstimateSummary(null, null, null))
    }
}
