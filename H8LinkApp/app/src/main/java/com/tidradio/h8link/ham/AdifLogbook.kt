package com.tidradio.h8link.ham

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Maidenhead Locator (Grid Square) Calculator & Standard ADIF v3.1.4 (.adi) QSO Logbook Exporter.
 * Compatible with QRZ.com, LoTW, GridTracker, JTAlert, and Ham Radio Deluxe.
 */
object MaidenheadGrid {
    fun toGridSquare(lat: Double, lon: Double): String {
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return ""
        val adjLon = lon + 180.0
        val adjLat = lat + 90.0
        val f1 = ('A'.code + (adjLon / 20.0).toInt().coerceIn(0, 17)).toChar()
        val f2 = ('A'.code + (adjLat / 10.0).toInt().coerceIn(0, 17)).toChar()
        val s1 = ((adjLon % 20.0) / 2.0).toInt().coerceIn(0, 9)
        val s2 = (adjLat % 10.0).toInt().coerceIn(0, 9)
        val sub1 = ('a'.code + (((adjLon % 2.0) / (2.0 / 24.0)).toInt().coerceIn(0, 23))).toChar()
        val sub2 = ('a'.code + (((adjLat % 1.0) / (1.0 / 24.0)).toInt().coerceIn(0, 23))).toChar()
        return "$f1$f2$s1$s2$sub1$sub2"
    }
}

data class QsoLogEntry(
    val id: Long,
    val callsign: String,
    val freqMhz: String,
    val mode: String,         // FM, AM, APRS, SSTV, CW, FSK
    val rstSent: String = "59",
    val rstRcvd: String = "59",
    val gridSquare: String = "",
    val myGridSquare: String = "",
    val qsoDateUtc: String,   // YYYYMMDD
    val timeOnUtc: String,    // HHMMSS
    val comment: String = ""
)

object AdifLogbook {
    fun nowUtcDateAndTime(): Pair<String, String> {
        val now = Date()
        val dFmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val tFmt = SimpleDateFormat("HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return dFmt.format(now) to tFmt.format(now)
    }

    private fun field(tag: String, value: String): String {
        val clean = value.trim()
        if (clean.isEmpty()) return ""
        return "<$tag:${clean.length}>$clean "
    }

    fun exportAdif(entries: List<QsoLogEntry>, stationCallsign: String = ""): String {
        val sb = StringBuilder()
        sb.append("H8 Link (TIDRADIO TD-H8 Gen 4) Standard ADIF Logbook\r\n")
        sb.append("<ADIF_VER:5>3.1.4 <PROGRAMID:7>H8-Link <EOH>\r\n\r\n")
        for (e in entries) {
            sb.append(field("CALL", e.callsign.uppercase(Locale.US)))
            sb.append(field("QSO_DATE", e.qsoDateUtc))
            sb.append(field("TIME_ON", e.timeOnUtc))
            sb.append(field("FREQ", e.freqMhz))
            sb.append(field("MODE", e.mode.uppercase(Locale.US)))
            sb.append(field("RST_SENT", e.rstSent))
            sb.append(field("RST_RCVD", e.rstRcvd))
            sb.append(field("GRIDSQUARE", e.gridSquare))
            sb.append(field("MY_GRIDSQUARE", e.myGridSquare))
            if (stationCallsign.isNotBlank()) sb.append(field("STATION_CALLSIGN", stationCallsign.uppercase(Locale.US)))
            sb.append(field("COMMENT", e.comment))
            sb.append("<EOR>\r\n")
        }
        return sb.toString()
    }
}
