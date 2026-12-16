package com.efira.app.ui.modem

import com.efira.app.modem.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Page order: a mode's pages in the saved order, else the default. */
class PageOrderTest {
    private val lte = defaultPages(SourceKind.QUALCOMM, PageSet.LTE)

    @Test
    fun stockOrderWithoutAnySaved() {
        assertEquals(lte, ordered(lte, null))
        assertEquals(ModemPage.GRAPH, lte.first())
        assertEquals(ModemPage.EVENTS, lte.last())
    }

    @Test
    fun savedOrderIsKept() {
        val mine = listOf(ModemPage.SIGNALLING) + (lte - ModemPage.SIGNALLING)
        assertEquals(mine, ordered(lte, mine))
    }

    @Test
    fun aPageTheOrderLacksComesAfterTheOneBeforeItByDefault() {
        // Saved before DEDICATED existed: it goes right after CONFIG, as in the default.
        val mine = listOf(ModemPage.SIGNALLING) + (lte - ModemPage.SIGNALLING - ModemPage.DEDICATED)
        val result = ordered(lte, mine)
        assertEquals(lte.size, result.size)
        assertEquals(result.indexOf(ModemPage.CONFIG) + 1, result.indexOf(ModemPage.DEDICATED))
        // A missing first default page goes first.
        assertEquals(ModemPage.GRAPH, ordered(lte, lte - ModemPage.GRAPH).first())
    }

    @Test
    fun besideNrTheLteUplinkComesBeforeNrs() {
        val nsa = defaultPages(SourceKind.QUALCOMM, PageSet.NSA)
        // CA_DOWN, then LTE_UP, then CA_UP.
        assertEquals(nsa.indexOf(ModemPage.CA_DOWN) + 1, nsa.indexOf(ModemPage.LTE_UP))
        assertEquals(nsa.indexOf(ModemPage.LTE_UP) + 1, nsa.indexOf(ModemPage.CA_UP))
        assertFalse(ModemPage.LTE_UP in lte)
        assertEquals("LTE CA Matrix UL", pageTitle(ModemPage.LTE_UP, PageSet.NSA, SourceKind.QUALCOMM))
        // An NSA order saved before LTE_UP existed: it goes right after CA_DOWN, as in the default.
        val mine = listOf(ModemPage.SIGNALLING) + (nsa - ModemPage.SIGNALLING - ModemPage.LTE_UP)
        val result = ordered(nsa, mine)
        assertEquals(nsa.size, result.size)
        assertEquals(result.indexOf(ModemPage.CA_DOWN) + 1, result.indexOf(ModemPage.LTE_UP))
    }

    @Test
    fun wcdmaPagesComeInTheirOrder() {
        val wcdma = defaultPages(SourceKind.SHANNON, PageSet.UMTS)
        assertEquals(
            listOf("WCDMA Cell Graphing", "WCDMA UTRA Sessions", "WCDMA RACH Analysis", "WCDMA Data Metrics", "Cell Table", "WCDMA Dedicated Mode"),
            wcdma.take(6).map { pageTitle(it, PageSet.UMTS, SourceKind.SHANNON) },
        )
        assertEquals(listOf(ModemPage.SIGNALLING, ModemPage.EVENTS), wcdma.takeLast(2))
    }

    @Test
    fun pagesTheModeHasNotAreLeftOut() {
        // An order saved with root, used with MediaTek's L1 without root: no RACH, signalling or dedicated mode pages.
        val l1 = defaultPages(SourceKind.SHIZUKU, PageSet.LTE, l1 = true)
        val result = ordered(l1, lte.reversed())
        assertEquals(l1.reversed(), result)
    }

    @Test
    fun storedAndReadBack() {
        val mine = lte.reversed()
        val orders = PageOrders.NONE.with(PageSet.LTE, mine, lte)
        val text = orders.encode()
        assertEquals(orders, PageOrders.parse(text))
        assertEquals(mine, PageOrders.parse(text).of(PageSet.LTE))
        assertNull(PageOrders.parse(text).of(PageSet.NSA))
    }

    @Test
    fun theDefaultOrderIsForgotten() {
        val orders = PageOrders.NONE.with(PageSet.LTE, lte.reversed(), lte).with(PageSet.LTE, lte, lte)
        assertEquals("", orders.encode())
        assertNull(PageOrders.NONE.with(PageSet.LTE, lte.reversed(), lte).with(PageSet.LTE, null, lte).of(PageSet.LTE))
    }

    @Test
    fun junkIsIgnored() {
        assertEquals(PageOrders.NONE, PageOrders.parse(""))
        assertEquals(listOf(ModemPage.EVENTS, ModemPage.GRAPH), PageOrders.parse("lte=events,nope,graph,events;moon=graph;nr-sa=").of(PageSet.LTE))
        assertNull(PageOrders.parse("nr-sa=").of(PageSet.SA))
    }

    @Test
    fun withoutRootOneSetForEveryMode() {
        assertEquals(
            listOf(ModemPage.SESSIONS, ModemPage.GRAPH, ModemPage.CELLS, ModemPage.CONFIG, ModemPage.DATA, ModemPage.EVENTS),
            defaultPages(SourceKind.SHIZUKU, PageSet.PLAIN),
        )
        assertEquals(defaultPages(SourceKind.SHIZUKU, PageSet.PLAIN), defaultPages(SourceKind.ANDROID, PageSet.PLAIN))
    }
}
