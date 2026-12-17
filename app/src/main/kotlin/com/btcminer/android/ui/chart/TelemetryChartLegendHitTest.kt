package com.btcminer.android.ui.chart

import android.graphics.Paint
import android.graphics.RectF
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.utils.Utils

data class TelemetryLegendTapTarget(
    val dataSetIndex: Int,
    val bounds: RectF,
)

/**
 * MPAndroidChart does not expose legend click targets; mirror horizontal BOTTOM layout from [LegendRenderer].
 */
object TelemetryChartLegendHitTest {

    private const val TAP_SLOP_DP = 8f

    fun computeTapTargets(chart: LineChart): List<TelemetryLegendTapTarget> {
        val legend = chart.legend
        if (!legend.isEnabled) return emptyList()
        val entries = legend.entries ?: return emptyList()
        if (entries.isEmpty()) return emptyList()

        val legendRenderer = chart.legendRenderer
        val labelPaint = legendRenderer.labelPaint
        legend.calculateDimensions(labelPaint, chart.viewPortHandler)

        if (legend.orientation != Legend.LegendOrientation.HORIZONTAL ||
            legend.verticalAlignment != Legend.LegendVerticalAlignment.BOTTOM
        ) {
            return emptyList()
        }

        val legendFontMetrics = Paint.FontMetrics()
        val labelLineHeight = Utils.getLineHeight(labelPaint, legendFontMetrics)
        val labelLineSpacing = Utils.getLineSpacing(labelPaint, legendFontMetrics) +
            Utils.convertDpToPixel(legend.yEntrySpace)
        val formYOffset = labelLineHeight - Utils.calcTextHeight(labelPaint, "ABC") / 2f

        val vph = chart.viewPortHandler
        val formToTextSpace = Utils.convertDpToPixel(legend.formToTextSpace)
        val xEntrySpace = Utils.convertDpToPixel(legend.xEntrySpace)
        val defaultFormSize = Utils.convertDpToPixel(legend.formSize)
        val stackSpace = Utils.convertDpToPixel(legend.stackSpace)
        val yoffset = legend.yOffset
        val xoffset = legend.xOffset

        var originPosX = when (legend.horizontalAlignment) {
            Legend.LegendHorizontalAlignment.LEFT ->
                vph.contentLeft() + xoffset
            Legend.LegendHorizontalAlignment.RIGHT ->
                vph.contentRight() - xoffset - legend.mNeededWidth
            Legend.LegendHorizontalAlignment.CENTER ->
                vph.contentLeft() + vph.contentWidth() / 2f + xoffset
            else -> vph.contentLeft() + xoffset
        }

        var posX = originPosX
        var posY = vph.chartHeight - yoffset - legend.mNeededHeight

        val calculatedLabelSizes = legend.calculatedLabelSizes
        val calculatedLabelBreakPoints = legend.calculatedLabelBreakPoints
        val direction = legend.direction

        val targets = ArrayList<TelemetryLegendTapTarget>(entries.size)
        for (i in entries.indices) {
            val e = entries[i]
            if (i < calculatedLabelBreakPoints.size && calculatedLabelBreakPoints[i]) {
                posX = originPosX
                posY += labelLineHeight + labelLineSpacing
            }

            val drawingForm = e.form != Legend.LegendForm.NONE
            val formSize = if (e.formSize.isNaN()) defaultFormSize else Utils.convertDpToPixel(e.formSize)
            val isStacked = e.label == null

            if (!isStacked) {
                var boxLeft = posX
                var boxRight = posX

                if (drawingForm) {
                    if (direction == Legend.LegendDirection.RIGHT_TO_LEFT) {
                        posX -= formSize
                    }
                    boxLeft = minOf(boxLeft, posX)
                    boxRight = maxOf(boxRight, posX + formSize)
                    if (direction == Legend.LegendDirection.LEFT_TO_RIGHT) {
                        posX += formSize
                    }
                }

                if (drawingForm) {
                    posX += if (direction == Legend.LegendDirection.RIGHT_TO_LEFT) -formToTextSpace else formToTextSpace
                }
                if (i >= calculatedLabelSizes.size) break
                val labelWidth = calculatedLabelSizes[i].width
                if (direction == Legend.LegendDirection.RIGHT_TO_LEFT) {
                    posX -= labelWidth
                }
                val labelLeft = posX
                val labelRight = labelLeft + labelWidth
                boxLeft = minOf(boxLeft, labelLeft)
                boxRight = maxOf(boxRight, labelRight)
                if (direction == Legend.LegendDirection.LEFT_TO_RIGHT) {
                    posX += labelWidth
                }
                posX += if (direction == Legend.LegendDirection.RIGHT_TO_LEFT) -xEntrySpace else xEntrySpace

                val padH = Utils.convertDpToPixel(2f)
                val padV = Utils.convertDpToPixel(4f)
                val bounds = RectF(
                    boxLeft - padH,
                    posY - padV,
                    boxRight + padH,
                    posY + labelLineHeight + padV,
                )
                targets.add(TelemetryLegendTapTarget(i, bounds))
            } else {
                if (drawingForm) {
                    if (direction == Legend.LegendDirection.RIGHT_TO_LEFT) {
                        posX -= formSize
                    } else {
                        posX += formSize
                    }
                }
                posX += if (direction == Legend.LegendDirection.RIGHT_TO_LEFT) -stackSpace else stackSpace
            }
        }

        return targets
    }

    fun dataSetIndexAt(
        chart: LineChart,
        x: Float,
        y: Float,
        targets: List<TelemetryLegendTapTarget>,
    ): Int? {
        if (!chart.legend.isEnabled) return null
        val slop = Utils.convertDpToPixel(TAP_SLOP_DP)
        for (target in targets) {
            val b = target.bounds
            if (x >= b.left - slop && x <= b.right + slop && y >= b.top - slop && y <= b.bottom + slop) {
                return target.dataSetIndex
            }
        }
        return null
    }
}