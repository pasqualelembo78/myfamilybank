package com.intelligame.bank

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ResilientDnsTest {

    private fun ip(s: String): InetAddress = InetAddress.getByName(s)

    @Test
    fun systemResolverSuccessReturnsSystemAddresses() {
        var systemCalls = 0
        var dohCalls = 0
        val systemLookup: (String) -> List<InetAddress> = {
            systemCalls++
            listOf(ip("1.2.3.4"))
        }
        val dohLookup: (String) -> List<InetAddress> = {
            dohCalls++
            emptyList()
        }
        val result = ResilientDns.resolve("test-sys-ok.example", systemLookup, dohLookup)
        assertEquals(listOf(ip("1.2.3.4")), result)
        assertEquals(1, systemCalls)
        assertEquals(0, dohCalls)
    }

    @Test
    fun systemTimeoutFallsBackToDoH() {
        val systemLookup: (String) -> List<InetAddress> = { throw SocketTimeoutException("timeout") }
        var dohCalls = 0
        val dohLookup: (String) -> List<InetAddress> = {
            dohCalls++
            listOf(ip("8.8.4.4"))
        }
        val result = ResilientDns.resolve("test-sys-timeout.example", systemLookup, dohLookup)
        assertEquals(listOf(ip("8.8.4.4")), result)
        assertEquals(1, dohCalls)
    }

    @Test
    fun nodataThrowsUnknownHostException() {
        val systemLookup: (String) -> List<InetAddress> = { throw UnknownHostException("nx") }
        val dohLookup: (String) -> List<InetAddress> = { emptyList() }
        try {
            ResilientDns.resolve("test-nodata.example", systemLookup, dohLookup)
            throw AssertionError("expected UnknownHostException")
        } catch (e: UnknownHostException) {
            // expected
        }
    }

    @Test
    fun resolveCachesDoHResult() {
        val host = "test-cache.example"
        var dohCalls = 0
        val systemLookup: (String) -> List<InetAddress> = { throw UnknownHostException("nx") }
        val dohLookup: (String) -> List<InetAddress> = {
            dohCalls++
            listOf(ip("9.9.9.9"))
        }
        val r1 = ResilientDns.resolve(host, systemLookup, dohLookup)
        val r2 = ResilientDns.resolve(host, systemLookup, dohLookup)
        assertEquals(listOf(ip("9.9.9.9")), r1)
        assertEquals(listOf(ip("9.9.9.9")), r2)
        assertEquals(1, dohCalls)
    }

    @Test
    fun systemEmptyListFallsBackToDoH() {
        val systemLookup: (String) -> List<InetAddress> = { emptyList() }
        var dohCalls = 0
        val dohLookup: (String) -> List<InetAddress> = {
            dohCalls++
            listOf(ip("7.7.7.7"))
        }
        val result = ResilientDns.resolve("test-sys-empty.example", systemLookup, dohLookup)
        assertEquals(listOf(ip("7.7.7.7")), result)
        assertEquals(1, dohCalls)
    }
}
