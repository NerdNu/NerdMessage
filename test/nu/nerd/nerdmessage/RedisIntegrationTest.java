package nu.nerd.nerdmessage;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNotNull;

import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.logging.Logger;

import org.bukkit.configuration.MemoryConfiguration;
import org.junit.Before;
import org.junit.Test;

import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.args.ClientType;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.params.ClientKillParams;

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

    private FutureTask<Void> start(RedisListener listener, JedisPool pool) {
        FutureTask<Void> subscription = new FutureTask<>(() -> listener.listen(pool), null);
        Thread thread = new Thread(subscription);
        thread.setDaemon(true);
        thread.start();
        return subscription;
    }

    @Test
    public void secureSubscriberRecoversAfterDisconnectAndStopsOnReload() throws Exception {
        secure();
        config.set("redis.max_connections", 2);
        BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        Logger logger = Logger.getAnonymousLogger();
        logger.setFilter(record -> messages.add(record.getMessage()));
        RedisListener listener = new RedisListener(null, logger) {
            @Override
            public void onPSubscribe(String pattern, int count) {
                super.onPSubscribe(pattern, count);
                messages.add("ready");
            }

            @Override
            public void onPMessage(String pattern, String channel, String message) {
                messages.add(channel + ":" + message);
            }
        };
        try (JedisPool pool = create(); Jedis publisher = pool.getResource()) {
            FutureTask<Void> subscription = start(listener, pool);
            try {
                assertEquals("ready", messages.poll(5, SECONDS));
                assertEquals(1, publisher.publish("nerdmessage.mail.new", "before"));
                assertEquals("nerdmessage.mail.new:before", messages.poll(5, SECONDS));

                // A second disconnect checks that recovery reset the retry delay.
                for (String payload : new String[] {"first", "second"}) {
                    ClientKillParams subscriber = new ClientKillParams().user("mail").type(ClientType.PUBSUB);
                    assertEquals(1, publisher.clientKill(subscriber));
                    assertThat(messages.poll(5, SECONDS), containsString("Retrying in 1s"));
                    assertEquals("Redis subscription restored.", messages.poll(5, SECONDS));
                    assertEquals("ready", messages.poll(5, SECONDS));
                    assertEquals(1, publisher.publish("nerdmessage.mail.new", payload));
                    assertEquals("nerdmessage.mail.new:" + payload, messages.poll(5, SECONDS));
                }
            } finally {
                listener.stop();
                subscription.get(5, SECONDS);
            }
            assertEquals(0, publisher.publish("nerdmessage.mail.new", "stopped"));
        }
    }

    @Test
    public void stopCancelsPendingRetryAfterFailedStartup() throws Exception {
        secure();
        config.set("redis.password", "wrong");
        BlockingQueue<String> warnings = new LinkedBlockingQueue<>();
        Logger logger = Logger.getAnonymousLogger();
        logger.setFilter(record -> warnings.add(record.getMessage()));
        RedisListener listener = new RedisListener(null, logger);
        try (JedisPool pool = create()) {
            FutureTask<Void> subscription = start(listener, pool);
            try {
                assertThat(warnings.poll(5, SECONDS), containsString("Retrying in 1s"));
                assertThat(warnings.poll(5, SECONDS), containsString("Retrying in 2s"));
            } finally {
                listener.stop();
                subscription.get(1, SECONDS);
            }
            assertTrue(warnings.isEmpty());
        }
    }
}
