package dev.orbit.launcher

import dev.orbit.shared.Proof
import org.junit.Assert.*
import org.junit.Test

class PhoneAuthTest {
    private var t = 1_000L
    private var saved: String? = null
    private fun auth() = PhoneAuth({ saved }, { saved = it }, { t }, { 42L })
    private fun PhoneAuth.paired(name: String = "Phone", old: String? = null): PhoneAuth.Result.Paired {
        openScreen()
        return pair(code()!!, name, old) as PhoneAuth.Result.Paired
    }
    private fun wrong(code: String) = if (code == "000000") "000001" else "000000"

    @Test fun codeOnlyWorksWhileTheScreenIsOpen() {
        val a = auth()
        assertSame(PhoneAuth.Result.Closed, a.pair("123456", "x"))
        a.openScreen(); val code = a.code()!!
        assertTrue(Regex("\\d{6}").matches(code))
        a.closeScreen()
        assertNull(a.code())
        assertSame(PhoneAuth.Result.Closed, a.pair(code, "x"))
    }

    @Test fun codeRunsOutAndIsReplaced() {
        val a = auth(); a.openScreen(); val code = a.code()!!
        t += PhoneAuth.CODE_MS
        assertSame(PhoneAuth.Result.Closed, a.pair(code, "x"))
        a.code()
        assertTrue(a.pair(a.code()!!, "x") is PhoneAuth.Result.Paired)
    }

    @Test fun codeWorksOnce() {
        val a = auth(); a.openScreen(); val code = a.code()!!
        assertTrue(a.pair(code, "x") is PhoneAuth.Result.Paired)
        assertSame(PhoneAuth.Result.Closed, a.pair(code, "y"))
    }

    @Test fun fewWrongTriesEvenWhenTheCodeIsRenewed() {
        val a = auth(); a.openScreen()
        repeat(PhoneAuth.MAX_WRONG - 1) {
            assertSame(PhoneAuth.Result.Wrong, a.pair(wrong(a.code()!!), "x"))
            t += PhoneAuth.CODE_MS   // a new code does not give new tries
        }
        val last = a.code()!!
        assertSame(PhoneAuth.Result.Locked, a.pair(wrong(last), "x"))
        assertNull(a.code())
        assertSame(PhoneAuth.Result.Locked, a.pair(last, "x"))
        a.openScreen()
        assertTrue(a.pair(a.code()!!, "x") is PhoneAuth.Result.Paired)
    }

    @Test fun wrongTriesNeverBlockOrHelpAPairedPhone() {
        val a = auth(); val p = a.paired()
        a.openScreen()
        repeat(100) { a.pair(wrong(a.code() ?: "123456"), "x"); a.find("0".repeat(64)) }
        assertEquals(p.phone.id, a.find(p.token)!!.id)
        // and a working phone does not give the attacker new tries
        assertSame(PhoneAuth.Result.Locked, a.pair("123456", "x"))
    }

    @Test fun tokenIsLongAndOnlyItsHashIsStored() {
        val a = auth(); val p = a.paired(); val q = a.paired()
        assertEquals(64, p.token.length)
        assertNotEquals(p.token, q.token)
        assertFalse(saved!!.contains(p.token))
        assertEquals(p.phone.id, auth().find(p.token)!!.id)   // still there after a restart
        for (bad in listOf(null, "", "482916", p.token.dropLast(1), p.phone.hash, p.phone.proofKey)) assertNull(a.find(bad))
    }

    @Test fun removing() {
        val a = auth(); val p = a.paired(); val q = a.paired()
        a.remove(p.phone.id)
        assertNull(a.find(p.token)); assertNotNull(a.find(q.token)); assertNull(auth().find(p.token))
        a.removeAll()
        assertNull(a.find(q.token)); assertTrue(auth().phones().isEmpty())
    }

    @Test fun pairingAgainReplacesTheOldEntry() {
        val a = auth(); val p = a.paired(); val q = a.paired(old = p.token)
        assertNull(a.find(p.token)); assertNotNull(a.find(q.token)); assertEquals(1, a.phones().size)
    }

    @Test fun ticketPairsTheAppOnceWithoutTheScreen() {
        val a = auth(); val browser = a.paired()
        val ticket = a.ticketFor(browser.phone)!!
        val app = a.pair(ticket, "App") as PhoneAuth.Result.Paired
        assertSame(PhoneAuth.Result.Wrong, a.pair(ticket, "x"))
        assertNull(a.ticketFor(app.phone))               // not passed on again
        a.pair(a.ticketFor(browser.phone)!!, "App")
        assertEquals(2, a.phones().size)                 // the app counts once
        val late = a.ticketFor(browser.phone)!!; t += 3 * 60_000
        assertSame(PhoneAuth.Result.Wrong, a.pair(late, "x"))
        val gone = a.ticketFor(browser.phone)!!
        a.remove(browser.phone.id)
        assertTrue(a.phones().isEmpty())                 // the app goes with the browser that brought it
        assertSame(PhoneAuth.Result.Wrong, a.pair(gone, "x"))
    }

    @Test fun wrongTicketDoesNotUseUpTheCode() {
        val a = auth(); a.openScreen()
        repeat(20) { assertSame(PhoneAuth.Result.Wrong, a.pair("f".repeat(32), "x")) }
        assertNotNull(a.code())
    }

    @Test fun fullListRefusesNewPhones() {
        val a = auth(); repeat(PhoneAuth.MAX_PHONES) { a.paired() }
        a.openScreen()
        assertSame(PhoneAuth.Result.Full, a.pair(a.code()!!, "x"))
    }

    @Test fun namesCannotBreakTheList() {
        val a = auth(); val p = a.paired("Bad\tname\nwith  lines" + "x".repeat(200))
        val again = auth().phones().single()
        assertEquals(p.phone.name, again.name)
        assertTrue(again.name.startsWith("Bad name with lines") && again.name.length == 40)
        assertEquals("Phone", PhoneAuth.cleanName(" \n "))
        saved = "garbage\n\t\t\n"
        assertTrue(auth().phones().isEmpty())
    }

    @Test fun proofMatchesThePhoneApp() {
        // The same numbers are in the phone app's TvProofTest.
        assertEquals("5a4bdb539e7e8b70bdb75180217488aca850f35d407f0e1e322d02bd1334ac67", Proof.sign(Proof.key("ab".repeat(32)), "0123456789abcdef", "192.168.1.50"))
        val a = auth(); val p = a.paired(); val n = "0123456789abcdef".repeat(2)
        assertEquals(p.phone.id to Proof.sign(Proof.key(p.token), n, "10.0.0.2"), a.proof("zz,${p.phone.id}", n) { Proof.sign(it, n, "10.0.0.2") })
        assertNull(a.proof("zz", n) { it }); assertNull(a.proof(p.phone.id, "short") { it }); assertNull(a.proof("", n) { it })
    }

    @Test fun aTokenUsedEncryptedIsWorthlessOnThePlainConnection() {
        val a = auth(); val p = a.paired()
        assertFalse(a.find(p.token)!!.secure)               // a phone app from before, or a browser
        assertTrue(a.find(p.token, secure = true)!!.secure) // the app was updated
        assertNull(a.find(p.token))
        assertNotNull(a.find(p.token, secure = true))
        val b = auth()                                      // also after a restart of the TV
        assertNull(b.find(p.token)); assertNotNull(b.find(p.token, secure = true))
        b.openScreen()
        val q = b.pair(b.code()!!, "App", p.token, secure = true) as PhoneAuth.Result.Paired
        assertEquals(1, b.phones().size); assertNull(b.find(q.token)); assertNull(b.find(p.token, secure = true))
    }

    @Test fun readsPhonesSavedByTheVersionBefore() {
        val p = auth().paired()
        saved = saved!!.substringBeforeLast('\t')           // it had six fields
        assertEquals(p.phone.id, auth().find(p.token)!!.id)
    }
}
