package nu.nerd.nerdmessage;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPubSub;

public class RedisListener extends JedisPubSub {


    private static final int MAX_RETRY_SECONDS = 60;
    private final NerdMessage plugin;
    private final Logger logger;
    private final CountDownLatch stopped = new CountDownLatch(1);
    private boolean subscribed;
    private int retrySeconds;


    public RedisListener(NerdMessage plugin) {
        this(plugin, plugin.getLogger());
    }


    RedisListener(NerdMessage plugin, Logger logger) {
        this.plugin = plugin;
        this.logger = logger;
    }


    // One asynchronous worker per pool. Release its connection before waiting for a retry.
    void listen(JedisPool pool) {
        while (!isStopped() && !Thread.currentThread().isInterrupted()) {
            String reason = "ended unexpectedly";
            try {
                subscribeToMessages(pool);
            } catch (RuntimeException ex) {
                // Exception messages can contain credentials or connection details.
                reason = "failed (" + ex.getClass().getSimpleName() + ")";
            }
            if (isStopped() || Thread.currentThread().isInterrupted()) return;

            retrySeconds = nextRetrySeconds(retrySeconds);
            logger.warning("Redis subscription " + reason + ". Retrying in " + retrySeconds
                    + "s. Check connectivity, authentication and TLS settings.");
            try {
                if (stopped.await(retrySeconds, TimeUnit.SECONDS)) return;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }


    private void subscribeToMessages(JedisPool pool) {
        try (Jedis jedis = pool.getResource()) {
            if (isStopped()) return;
            try {
                jedis.psubscribe(this, "nerdmessage.*");
            } finally {
                synchronized (this) {
                    subscribed = false;
                }
                // Never return a connection still in subscription mode to a publisher.
                if (isSubscribed()) jedis.getConnection().setBroken();
            }
        }
    }


    static int nextRetrySeconds(int previous) {
        return Math.min(MAX_RETRY_SECONDS, Math.max(1, previous * 2));
    }


    private boolean isStopped() {
        return stopped.getCount() == 0;
    }


    synchronized void stop() {
        if (isStopped()) return;
        stopped.countDown();
        if (subscribed) {
            punsubscribe();
        }
    }


    @Override
    public synchronized void onPSubscribe(String pattern, int subscribedChannels) {
        // A reload can arrive while the subscription is still connecting.
        if (isStopped()) {
            punsubscribe();
        } else {
            subscribed = true;
            if (retrySeconds > 0) {
                retrySeconds = 0;
                logger.info("Redis subscription restored.");
            }
        }
    }


    @Override
    public void onPMessage(final String pattern, final String channel, final String message) {
        if (isStopped()) return;
        if (channel.equalsIgnoreCase("nerdmessage.mbg")) {
            for(Player player : plugin.getPlayersWithPerm("nerdmessage.mb")) {
                player.sendMessage(message);
            }
        }
        else if (channel.equalsIgnoreCase("nerdmessage.abg")) {
            for(Player player : plugin.getPlayersWithPerm("nerdmessage.ab")) {
                player.sendMessage(message);
            }
        }
        else if (channel.equalsIgnoreCase("nerdmessage.globalbroadcast")) {
            for(Player player : Bukkit.getOnlinePlayers()) {
                player.sendMessage(message);
            }
        }
        else if (channel.equalsIgnoreCase("nerdmessage.mail.new")) {
            new BukkitRunnable() {
                public void run() {
                    plugin.getMailHandler().notifyNewMessages(UUID.fromString(message), false);
                }
            }.runTaskAsynchronously(plugin);
        }
    }


}
