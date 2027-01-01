package nu.nerd.nerdmessage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;

import org.bukkit.configuration.ConfigurationSection;

import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

final class RedisPoolFactory {

    private RedisPoolFactory() {
    }

    static JedisPool create(ConfigurationSection config, Path dataFolder)
            throws IOException, GeneralSecurityException {
        String server = config.getString("redis.server", "localhost");
        int port = config.getInt("redis.port", 6379);
        int timeout = config.getInt("redis.timeout", 30);
        String username = config.getString("redis.username");
        String password = config.getString("redis.password");
        if (server.isBlank() || port < 1 || port > 65535 || timeout < 0) {
            throw new IllegalArgumentException("Check redis.server, redis.port and redis.timeout.");
        }

        var client = DefaultJedisClientConfig.builder().timeoutMillis(timeout);
        if (username != null && !username.isEmpty()) {
            if (password == null || password.isEmpty()) {
                throw new IllegalArgumentException("redis.username requires redis.password.");
            }
            client.user(username);
        }
        if (password != null && !password.isEmpty()) {
            client.password(password);
        }

        // A missing TLS section is a legacy configuration. Reject malformed opt-ins.
        if (config.contains("redis.tls") && (!config.isConfigurationSection("redis.tls")
                || !config.isBoolean("redis.tls.enabled"))) {
            throw new IllegalArgumentException("Set redis.tls.enabled to true or false.");
        }
        if (config.getBoolean("redis.tls.enabled", false)) {
            SSLParameters parameters = new SSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            client.ssl(true).sslParameters(parameters);
            Object ca = config.get("redis.tls.ca_certificate");
            if (ca != null) {
                if (!(ca instanceof String path) || path.isBlank()) {
                    throw new IllegalArgumentException("Set redis.tls.ca_certificate to a public certificate file or null.");
                }
                client.sslSocketFactory(trustContext(dataFolder.resolve(path)).getSocketFactory());
            }
        }

        JedisPoolConfig pool = new JedisPoolConfig();
        // One connection stays subscribed while the others publish.
        pool.setMaxTotal(Math.max(2, config.getInt("redis.max_connections", 4)));
        return new JedisPool(pool, new HostAndPort(server, port), client.build());
    }

    // Keep private authorities local to this Redis pool. Other plugins share the Java runtime.
    private static SSLContext trustContext(Path file) throws IOException, GeneralSecurityException {
        KeyStore roots = KeyStore.getInstance(KeyStore.getDefaultType());
        roots.load(null, null);
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        try (InputStream input = Files.newInputStream(file)) {
            for (Certificate certificate : factory.generateCertificates(input)) {
                if (!(certificate instanceof X509Certificate root) || root.getBasicConstraints() < 0) {
                    throw new GeneralSecurityException("Expected a certificate authority.");
                }
                root.checkValidity();
                roots.setCertificateEntry("redis-" + roots.size(), root);
            }
        }
        if (roots.size() == 0) {
            throw new GeneralSecurityException("Empty Redis trust file.");
        }

        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(roots);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }
}
