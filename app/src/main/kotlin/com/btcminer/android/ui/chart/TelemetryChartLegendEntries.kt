package com.btcminer.android.ui.chart

import android.graphics.Color
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.components.LegendEntry
import com.github.mikephil.charting.interfaces.datasets.IDataSet

object TelemetryChartLegendEntries {

    private const val HIDDEN_ALPHA = 88

    fun applyCustomLegend(chart: LineChart, hiddenLabels: Set<String>) {
        val data = chart.lineData ?: return
        val legend = chart.legend
        val entries = ArrayList<LegendEntry>(data.dataSetCount)
        for (i in 0 until data.dataSetCount) {
            val ds = data.getDataSetByIndex(i)
            // One legend row per data set (never skip): MPAndroidChart indexes label sizes by entry index.
            val label = ds.label?.takeIf { it.isNotEmpty() } ?: "Series ${i + 1}"
            val shown = label !in hiddenLabels
            entries.add(legendEntryForDataSet(ds, legend, label, dimmed = !shown))
        }
        legend.setCustom(entries)
    }

    private fun legendEntryForDataSet(
        ds: IDataSet<*>,
        legend: Legend,
        label: String,
        dimmed: Boolean,
    ): LegendEntry {
        var form = ds.form
        if (form == Legend.LegendForm.DEFAULT) form = legend.form
        val formSize = if (ds.formSize.isNaN()) legend.formSize else ds.formSize
        val formLineWidth = if (ds.formLineWidth.isNaN()) legend.formLineWidth else ds.formLineWidth
        val dash = ds.formLineDashEffect ?: legend.formLineDashEffect
        val color = if (dimmed) dimColor(ds.color) else ds.color
        return LegendEntry(label, form, formSize, formLineWidth, dash, color)
    }

    private fun dimColor(color: Int): Int =
        Color.argb(HIDDEN_ALPHA, Color.red(color), Color.green(color), Color.blue(color))
}