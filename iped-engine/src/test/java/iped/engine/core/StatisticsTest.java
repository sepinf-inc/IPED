package iped.engine.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class StatisticsTest {

    @Test
    public void testUrlCredentialsAreNotLogged() {
        assertEquals("{mode=redis, redisUrl=redis://***@server:6379/0}",
                Statistics.maskUrlCredentials("{mode=redis, redisUrl=redis://user:secret@server:6379/0}"));
        assertEquals("{redisUrl=rediss://***@server:6379, mode=redis}",
                Statistics.maskUrlCredentials("{redisUrl=rediss://:secret@server:6379, mode=redis}"));

        // nothing to hide
        assertEquals("{redisUrl=redis://localhost:6379, mail=user@domain}",
                Statistics.maskUrlCredentials("{redisUrl=redis://localhost:6379, mail=user@domain}"));
    }
}
