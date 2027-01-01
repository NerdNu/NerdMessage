package nu.nerd.nerdmessage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;

import org.bukkit.configuration.MemoryConfiguration;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import redis.clients.jedis.JedisPool;

public class RedisPoolFactoryTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final MemoryConfiguration config = new MemoryConfiguration();

    private JedisPool create() throws Exception {
        return RedisPoolFactory.create(config, folder.getRoot().toPath());
    }

    @Test
    public void legacyConfigurationDoesNotNeedCredentialsOrCertificates() throws Exception {
        config.set("redis.max_connections", 1);
        try (JedisPool pool = create()) {
            assertEquals(2, pool.getMaxTotal());
        }
        config.set("redis.password", "legacy");
        config.set("redis.tls.enabled", false);
        config.set("redis.tls.ca_certificate", "missing.pem");
        try (JedisPool pool = create()) {
            assertEquals(2, pool.getMaxTotal());
        }
    }

    @Test
    public void usernameCannotSilentlyFallBackToAnonymous() {
        config.set("redis.username", "mail");
        config.set("redis.password", "");
        assertThrows(IllegalArgumentException.class, this::create);
    }

    @Test
    public void malformedTlsCannotSilentlyFallBackToPlaintext() {
        config.set("redis.tls", true);
        assertThrows(IllegalArgumentException.class, this::create);
        config.set("redis.tls", null);
        config.set("redis.tls.enabled", "true");
        assertThrows(IllegalArgumentException.class, this::create);
    }

    @Test
    public void configuredAuthorityMustBeReadableAndValid() throws Exception {
        config.set("redis.tls.enabled", true);
        config.set("redis.tls.ca_certificate", "ca.pem");
        assertThrows(IOException.class, this::create);
        Path file = folder.getRoot().toPath().resolve("ca.pem");
        Files.writeString(file, "invalid certificate");
        assertThrows(GeneralSecurityException.class, this::create);
    }
}
