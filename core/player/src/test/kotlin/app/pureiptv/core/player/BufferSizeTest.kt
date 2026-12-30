package app.pureiptv.core.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BufferSizeTest {
    private val mb = 1024L * 1024

    @Test
    fun `small devices keep most of their memory free`() {
        assertThat(PlayerFactory.bufferBytes(128 * mb)).isLessThan((43 * mb).toInt())
        assertThat(PlayerFactory.bufferBytes(192 * mb)).isEqualTo((64 * mb).toInt())
    }

    @Test
    fun `large devices buffer as much as Media3 does by default`() {
        assertThat(PlayerFactory.bufferBytes(512 * mb)).isEqualTo(144_310_272)
        assertThat(PlayerFactory.bufferBytes(Long.MAX_VALUE)).isEqualTo(144_310_272)
    }
}
