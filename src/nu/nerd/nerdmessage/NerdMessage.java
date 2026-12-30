package nu.nerd.nerdmessage;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import com.avaje.ebean.EbeanServer;

import nu.nerd.nerdmessage.alerts.AlertHandler;
import nu.nerd.nerdmessage.commands.AlertCommands;
import nu.nerd.nerdmessage.commands.StaffCommands;
import nu.nerd.nerdmessage.commands.ChatCommands;
import nu.nerd.nerdmessage.commands.IgnoreCommands;
import nu.nerd.nerdmessage.commands.MOTDCommands;
import nu.nerd.nerdmessage.commands.MailCommands;
import nu.nerd.nerdmessage.commands.OtherCommands;
import nu.nerd.nerdmessage.mail.MailHandler;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;


public class NerdMessage extends JavaPlugin {


    public static NerdMessage instance;
    private final List<NMUser> users = new CopyOnWriteArrayList<NMUser>();
    private final HashMap<String, Integer> muteCounts = new HashMap<String, Integer>();
    private Integer alertThreshold;
    private String serverName;
    private volatile JedisPool jedisPool;
    private RedisListener redisListener;
    private MySQLHandler mySQLHandler;
    private MailHandler mailHandler;
    private AlertHandler alertHandler;


    @Override
    public void onEnable() {
        instance = this;
        loadConfig();
        establishRedisConnection();
        mySQLHandler = new MySQLHandler(this, getConfig());
        registerCommands();
        mailHandler = new MailHandler(this);
        alertHandler = new AlertHandler(this);
        new NerdMessageListener(this);
    }


    @Override
    public void onDisable() {
        closeRedisConnection();
        if (mySQLHandler != null && getConfig().getBoolean("mysql.enabled")) {
            mailHandler.clearOldMessages(); //clean up old read messages
            mySQLHandler.close(); //shut down the pool of MySQL connections
        }
        alertHandler.stop();
    }


    /**
     * Register command executors
     */
    public void registerCommands() {
        new ChatCommands(this);
        new IgnoreCommands(this);
        new StaffCommands(this);
        new MOTDCommands(this);
        new OtherCommands(this);
        new MailCommands(this);
        new AlertCommands(this);
    }


    /**
     * Save the default config if not present and load values from the config file.
     * Redis connection details are handled by establishRedisConnection()
     */
    public void loadConfig() {
        this.saveDefaultConfig();
        this.alertThreshold = this.getConfig().getInt("alert_threshold", 3);
        this.serverName = this.getConfig().getString("server_name", null);
    }
    
    
    /**
     * Reload the configuration file and redis
     */
    public void reload() {
        closeRedisConnection();
        this.reloadConfig();
        this.alertThreshold = this.getConfig().getInt("alert_threshold", 3);
        this.serverName = this.getConfig().getString("server_name", null);
        establishRedisConnection();
        alertHandler.stop();
        alertHandler.start();
    }


    /**
     * Connect to the redis server and subscribe to "nerdmessage.*"
     * Redis is used for cross-server chat.
     */
    private void establishRedisConnection() {
        if (!getConfig().getBoolean("redis.enabled", false)) {
            getLogger().log(Level.WARNING, "Redis is not configured. Global broadcasts will not be available.");
            return;
        }

        final JedisPool pool;
        try {
            pool = RedisPoolFactory.create(getConfig(), getDataFolder().toPath());
        } catch (IOException | GeneralSecurityException ex) {
            getLogger().severe("Redis disabled. Check redis.tls.ca_certificate and its permissions.");
            return;
        } catch (RuntimeException ex) {
            getLogger().severe("Redis disabled. Check the Redis host, credentials, timeout and TLS settings.");
            return;
        }

        RedisListener listener = new RedisListener(this);
        redisListener = listener;
        jedisPool = pool;
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            try (Jedis jedis = pool.getResource()) {
                if (pool == jedisPool) {
                    jedis.psubscribe(listener, "nerdmessage.*");
                }
            } catch (RuntimeException ex) {
                if (pool == jedisPool) {
                    getLogger().severe("Redis subscription failed. Check connectivity, authentication and TLS settings.");
                }
            }
        });
    }


    private void closeRedisConnection() {
        JedisPool pool = jedisPool;
        jedisPool = null;
        if (pool != null) {
            try {
                redisListener.stop();
            } catch (RuntimeException ex) {
                getLogger().warning("Could not unsubscribe the previous Redis listener.");
            } finally {
                redisListener = null;
                pool.close();
            }
        }
    }


    /**
     * Publish a message to a Redis channel.
     * @param channel This will be concatenated with a "nerdmessage." namespace. e.g. nerdmessage.[channel]
     * @param message The message to send to the Redis channel
     */
    public void redisPublish(final String channel, final String message) {
        redisPublish(null, channel, message);
    }


    /**
     * Publish a message to a Redis channel.
     * @param sender Who issued the command. This player/console will recieve notice if sending fails.
     * @param channel This will be concatenated with a "nerdmessage." namespace. e.g. nerdmessage.[channel]
     * @param message The message to send to the Redis channel
     */
    public void redisPublish(final CommandSender sender, final String channel, final String message) {
        JedisPool pool = jedisPool;
        if (pool == null) return;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try (Jedis jedis = pool.getResource()) {
                if (pool == jedisPool) {
                    jedis.publish("nerdmessage." + channel, message);
                }
            } catch (RuntimeException ex) {
                if (pool != jedisPool) return;
                getLogger().severe("Redis publish failed. Check connectivity, authentication and TLS settings.");
                if (sender != null) {
                    Bukkit.getScheduler().runTask(this, () ->
                        sender.sendMessage(ChatColor.RED + "NerdMessage Error: Could not deliver the Redis message."));
                }
            }
        });
    }


    /**
     * Whether Redis is configured
     */
    public boolean crossServerEnabled() {
        return jedisPool != null;
    }


    /**
     * Get a connection from the MySQL pool
     * @throws SQLException
     */
    public Connection getSQLConnection() throws SQLException {
        return mySQLHandler.getConnection();
    }


    /**
     * Get the eBean ORM instance
     */
    public EbeanServer getDatabase() {
        return mySQLHandler.getDatabase();
    }


    /**
     * Get the mail handler instance
     */
    public MailHandler getMailHandler() {
        return mailHandler;
    }


    /**
     * Get the alert handler instance
     */
    public AlertHandler getAlertHandler() {
        return alertHandler;
    }


    public Player getPlayer(final String name) {
        Collection<? extends Player> players = getServer().getOnlinePlayers();

        Player found = null;
        String lowerName = name.toLowerCase();
        int delta = Integer.MAX_VALUE;
        for (Player player : players) {
            if (ChatColor.stripColor(player.getName()).toLowerCase().startsWith(lowerName)) {
                int curDelta = player.getName().length() - lowerName.length();
                if (curDelta < delta) {
                    found = player;
                    delta = curDelta;
                }
                if (curDelta == 0) break;
            }
        }
        return found;
    }


    public NMUser addUser(String username) {
        username = ChatColor.stripColor(username);
        NMUser u = new NMUser(this, username);
        users.add(u);
        return u;
    }


    public NMUser getOrCreateUser(String username) {
        username = ChatColor.stripColor(username);
        NMUser u = getUser(username);
        if (u == null) {
            u = addUser(username);
        }

        return u;
    }


    public NMUser getUser(String username) {
        username = ChatColor.stripColor(username);
        for (NMUser u : users) {
            if (username.equalsIgnoreCase(u.getName())) {
                return u;
            }
        }

        return null;
    }


    public void removeUser(String username) {
        NMUser u = getUser(username);
        if (u != null) {
            users.remove(u);
        }
    }


    public List<NMUser> getUsers() {
        return users;
    }


    public int getAlertThreshold() {
        return alertThreshold;
    }


    public String getServerName() {
        return serverName;
    }


    public HashMap<String, Integer> getMuteCounts() {
        return muteCounts;
    }

    public List<Player> getPlayersWithPerm(String permission) {
        ArrayList<Player> returnlist = new ArrayList<>();
        for(Player player : Bukkit.getOnlinePlayers()) {
            if(player.hasPermission(permission)) returnlist.add(player);
        }
        return returnlist;
    }


}
