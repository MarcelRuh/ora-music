package app.oramusic

import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Test

class BestEffortTest {
    @Test fun optionalNetworkFailureDoesNotAbortTheMainAction() {
        bestEffort { throw IOException() }
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNeverSwallowed() {
        bestEffort { throw CancellationException() }
    }
}
