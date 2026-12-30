package nu.nerd.nerdmessage;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNotNull;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

import org.bukkit.configuration.MemoryConfiguration;
import org.junit.Before;
import org.junit.Test;

import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.exceptions.JedisException;

// Run with tests/test-redis.sh. Never use an operator's Redis server or credentials.
public class RedisIntegrationTest {

    private final MemoryConfiguration config = new MemoryConfiguration();
    private Path directory;
    private int port;

    @Before
    public void configure() {
        String root = System.getenv("NERDMESSAGE_TEST_DIRECTORY");
        String base = System.getenv("NERDMESSAGE_TEST_PORT");
        assumeNotNull(root, base);
        directory = Path.of(root);
        port = Integer.parseInt(base);
        config.set("redis.server", "localhost");
        config.set("redis.port", port);
        config.set("redis.timeout", 2000);
    }

    private JedisPool create() throws Exception {
        return RedisPoolFactory.create(config, directory);
    }

    private void secure() {
        config.set("redis.port", port + 2);
        config.set("redis.username", "mail");
        config.set("redis.password", "named-password");
        config.set("redis.tls.enabled", true);
        config.set("redis.tls.ca_certificate", "ca.pem");
    }

    private void ping() throws Exception {
        try (JedisPool pool = create(); Jedis jedis = pool.getResource()) {
            assertEquals("PONG", jedis.ping());
        }
    }

    @Test
    public void legacyAndNamedPlaintextConnections() throws Exception {
        ping();
        config.set("redis.port", port + 1);
        config.set("redis.password", "legacy-password");
        ping();
        config.set("redis.username", "mail");
        config.set("redis.password", "named-password");
        config.set("redis.tls.enabled", false);
        ping();
    }

    @Test
    public void tlsDoesNotRequireANamedAccount() throws Exception {
        config.set("redis.port", port + 2);
        config.set("redis.password", "legacy-password");
        config.set("redis.tls.enabled", true);
        config.set("redis.tls.ca_certificate", "ca.pem");
        ping();
    }

    @Test
    public void tlsRejectsWrongHostnameUntrustedRootBadPasswordAndPlaintext() throws Exception {
        secure();
        ping();
        config.set("redis.server", "127.0.0.1");
        assertThrows(JedisException.class, this::ping);
        config.set("redis.server", "localhost");
        config.set("redis.tls.ca_certificate", null);
        assertThrows(JedisException.class, this::ping);
        secure();
        config.set("redis.password", "wrong");
        assertThrows(JedisException.class, this::ping);
        secure();
        config.set("redis.port", port + 1);
        assertThrows(JedisException.class, this::ping);
    }

    @Test
    public void secureSubscriberReceivesMessagesAndStopsOnReload() throws Exception {
        secure();
        CountDownLatch ready = new CountDownLatch(1);
        CompletableFuture<String> received = new CompletableFuture<>();
        RedisListener listener = new RedisListener(null) {
            @Override
            public void onPSubscribe(String pattern, int count) {
                super.onPSubscribe(pattern, count);
                ready.countDown();
            }

            @Override
            public void onPMessage(String pattern, String channel, String message) {
                received.complete(channel + ":" + message);
            }
        };
        try (JedisPool pool = create(); Jedis publisher = pool.getResource()) {
            FutureTask<Void> subscription = new FutureTask<>(() -> {
                try (Jedis subscriber = pool.getResource()) {
                    subscriber.psubscribe(listener, "nerdmessage.*");
                }
                return null;
            });
            Thread thread = new Thread(subscription);
            thread.setDaemon(true);
            thread.start();
            try {
                assertTrue(ready.await(5, SECONDS));
                publisher.publish("nerdmessage.mail.new", "test");
                assertEquals("nerdmessage.mail.new:test", received.get(5, SECONDS));
            } finally {
                listener.stop();
                subscription.get(5, SECONDS);
            }
        }
    }
}
