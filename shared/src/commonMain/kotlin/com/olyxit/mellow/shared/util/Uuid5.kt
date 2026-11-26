package com.olyxit.mellow.shared.util

private val DNS_NAMESPACE = hexToBytes("6ba7b8109dad11d180b400c04fd430c8")

/** Mellow's own namespace, derived once from the product domain. */
private val MELLOW_NAMESPACE: ByteArray = uuid5Bytes(DNS_NAMESPACE, "mellow.olyxit.com")

/** Name-based (SHA-1) UUID in Mellow's namespace. Same name always gives the same id. */
fun uuid5(name: String): String = formatUuid(uuid5Bytes(MELLOW_NAMESPACE, name))

/** RFC 4122 version 5 UUID in the DNS namespace; exposed for test vectors. */
internal fun uuid5Dns(name: String): String = formatUuid(uuid5Bytes(DNS_NAMESPACE, name))

private fun uuid5Bytes(namespace: ByteArray, name: String): ByteArray {
    val hash = sha1(namespace + name.encodeToByteArray())
    val out = hash.copyOf(16)
    out[6] = ((out[6].toInt() and 0x0f) or 0x50).toByte()
    out[8] = ((out[8].toInt() and 0x3f) or 0x80).toByte()
    return out
}

private const val HEX = "0123456789abcdef"

private fun formatUuid(bytes: ByteArray): String {
    val sb = StringBuilder(36)
    for (i in 0 until 16) {
        if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-')
        val b = bytes[i].toInt() and 0xff
        sb.append(HEX[b ushr 4]).append(HEX[b and 0x0f])
    }
    return sb.toString()
}

private fun hexToBytes(hex: String): ByteArray =
    ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

internal fun sha1(input: ByteArray): ByteArray {
    val bitLength = input.size.toLong() * 8
    val padding = ((56 - (input.size + 1) % 64) + 64) % 64
    val msg = ByteArray(input.size + 1 + padding + 8)
    input.copyInto(msg)
    msg[input.size] = 0x80.toByte()
    for (i in 0 until 8) msg[msg.size - 1 - i] = (bitLength ushr (8 * i)).toByte()

    var h0 = 0x67452301
    var h1 = 0xEFCDAB89.toInt()
    var h2 = 0x98BADCFE.toInt()
    var h3 = 0x10325476
    var h4 = 0xC3D2E1F0.toInt()
    val w = IntArray(80)

    var chunk = 0
    while (chunk < msg.size) {
        for (i in 0 until 16) {
            val o = chunk + i * 4
            w[i] = ((msg[o].toInt() and 0xff) shl 24) or
                ((msg[o + 1].toInt() and 0xff) shl 16) or
                ((msg[o + 2].toInt() and 0xff) shl 8) or
                (msg[o + 3].toInt() and 0xff)
        }
        for (i in 16 until 80) w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)

        var a = h0
        var b = h1
        var c = h2
        var d = h3
        var e = h4
        for (i in 0 until 80) {
            val f: Int
            val k: Int
            when {
                i < 20 -> { f = (b and c) or (b.inv() and d); k = 0x5A827999 }
                i < 40 -> { f = b xor c xor d; k = 0x6ED9EBA1 }
                i < 60 -> { f = (b and c) or (b and d) or (c and d); k = 0x8F1BBCDC.toInt() }
                else -> { f = b xor c xor d; k = 0xCA62C1D6.toInt() }
            }
            val temp = a.rotateLeft(5) + f + e + k + w[i]
            e = d
            d = c
            c = b.rotateLeft(30)
            b = a
            a = temp
        }
        h0 += a
        h1 += b
        h2 += c
        h3 += d
        h4 += e
        chunk += 64
    }

    val out = ByteArray(20)
    listOf(h0, h1, h2, h3, h4).forEachIndexed { i, h ->
        out[i * 4] = (h ushr 24).toByte()
        out[i * 4 + 1] = (h ushr 16).toByte()
        out[i * 4 + 2] = (h ushr 8).toByte()
        out[i * 4 + 3] = h.toByte()
    }
    return out
}
