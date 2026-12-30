package nu.nerd.nerdmessage;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class RedisListenerTest {

    @Test
    public void retryDelayDoublesUpToOneMinute() {
        int delay = 0;
        for (int expected : new int[] {1, 2, 4, 8, 16, 32, 60, 60}) {
            delay = RedisListener.nextRetrySeconds(delay);
            assertEquals(expected, delay);
        }
    }
}
