package app.continuum.tv

/** Apple Lossless decoder (Apple's open-source reference code, built into libairplay). */
object Alac {
    init { System.loadLibrary("airplay") }
    @JvmStatic external fun open(cookie: ByteArray): Long
    @JvmStatic external fun decode(handle: Long, data: ByteArray, len: Int, out: ShortArray): Int
    @JvmStatic external fun close(handle: Long)
}
