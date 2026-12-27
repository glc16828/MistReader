package cn.mist.reader

import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Test

class PublicDnsTest {
    private fun address(s: String) = InetAddress.getByName(s)

    @Test fun wellKnownDns64OnlyAllowsPublicEmbeddedIpv4() {
        // Public IPv4 address on an IPv6-only network.
        assertTrue(publicAddress(address("64:ff9b::2ba1:dac2")))
        assertTrue(publicAddress(address("2606:4700::6810:b470")))
        listOf("64:ff9b::7f00:1", "64:ff9b::c0a8:101", "64:ff9b::a00:1",
            "64:ff9b::a9fe:a9fe", "64:ff9b::c612:1", "64:ff9b::", "64:ff9b::ac10:1")
            .forEach { assertFalse(it, publicAddress(address(it))) }
        assertFalse(publicAddress(address("192.168.1.1")))
        assertFalse(publicAddress(address("198.18.0.1")))
    }

    @Test fun platformAdvertisedNat64PrefixDoesNotAllowPrivateTargets() {
        val prefix = address("64:ff9b:1:abcd::").address.copyOfRange(0,12)
        assertFalse(publicAddress(address("64:ff9b:1:abcd::2ba1:dac2")))
        assertTrue(publicAddress(address("64:ff9b:1:abcd::2ba1:dac2"),prefix))
        assertFalse(publicAddress(address("64:ff9b:1:abcd::c0a8:101"),prefix))
        assertFalse(publicAddress(address("64:ff9b:1:ffff::2ba1:dac2"),prefix))
        val global = address("2600:1234:5678:9876::").address.copyOfRange(0,12)
        assertTrue(publicAddress(address("2600:1234:5678:9876::2ba1:dac2"),global))
        assertFalse(publicAddress(address("2600:1234:5678:9876::a00:1"),global))
        val local = address("fd00:1234::").address.copyOfRange(0,12)
        assertFalse(publicAddress(address("fd00:1234::2ba1:dac2"),local))
    }

    @Test fun mixedResolverResultsOnlyUseApprovedAddresses() {
        val public4=address("43.161.218.194")
        val public6=address("2606:4700::6810:b470")
        val translated=address("64:ff9b::2ba1:dac2")
        val bad=address("192.168.1.1")
        val bogus=address("198.18.0.1")
        assertEquals(listOf(public4,public6,translated),approvedDnsAddresses(listOf(bad,public4,bogus,public6,translated,public4)))
        assertTrue(approvedDnsAddresses(listOf(bad,bogus)).isEmpty())
    }
}
