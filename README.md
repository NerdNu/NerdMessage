NerdMessage
===========
A plugin for cross server chat and messaging

Redis
-----

Redis is optional. Existing `config.yml` files keep their current behavior:
`redis.enabled` controls cross-server messaging, and connections use plaintext
unless `redis.tls.enabled` is `true`. Use plaintext only on trusted networks.

- For unauthenticated Redis, leave `username` and `password` unset.
- For password-only authentication, set `password` and leave `username` unset.
- For a named Redis account, set both `username` and `password`. Use the full
  username issued by the server. Keep credentials out of version control.

To enable Transport Layer Security (TLS) with a private certificate authority
(CA), merge these settings into the existing `redis` section. Retain the
appropriate credentials above.

```yaml
redis:
  enabled: true
  server: vex-db-dev
  port: 6379
  tls:
    enabled: true
    ca_certificate: ca.pem
```

Copy only the public CA certificate to `plugins/NerdMessage/ca.pem`. Relative
paths resolve from the plugin data directory. This file supplies the trusted
roots for NerdMessage's Redis connections only. Omit `ca_certificate` to use
Java's default trusted roots. The certificate must cover the name in `server`.

Publishing and subscribing use the same settings. If verification or
authentication fails, NerdMessage never retries in plaintext or anonymously.
Run `/nerdmessagereload` after changing Redis settings or replacing the CA
file. Check the server log and test a cross-server message after reloading.

If the initial subscription fails or Redis disconnects, NerdMessage retries
with the same settings after 1, 2, 4, 8, 16, then 32 seconds, and every
60 seconds thereafter. A confirmed subscription resets the delay and logs
recovery. Messages sent while disconnected are not replayed. Reloading or
disabling the plugin stops the previous listener and cancels pending retries.

Tests
-----

Run `mvn test` with Java 17 for the configuration tests. Run
`bash tests/test-redis.sh` with OpenSSL and a TLS-enabled Redis 7 server
installed for the integration tests. The script generates temporary certificates
and starts two local Redis processes on loopback. It requires no existing
Redis data or credentials.

Commands
--------

* `/msg <user> <message>` Send a message to a user
  * Aliases include /m, /t, /r, /reply and /tell
* `/cmsg <player> <message>` Send an attention-grabbing green "staff context" message to a player
* `/me <message>` Send an action message
* `/s <message>` Speak in sarastic italics
* `/ignore <user>` Temporarily ignore a user.
* `/unignore <user>` Unignore an ignored user.
* `/broadcast <message>` Broadcast a message to all online players, as the server.
* `/mb <message>` Mod Chat
* `/ab <message>` Admin Chat
* `/o <message>` Send an attention-grabbing green "staff context" message in public chat.
* `/mbg <message>` Global Mod Chat to all servers
* `/abg <message>` Global Admin Chat to all servers
* `/global-broadcast <message>` Broadcast a message to all online players on all servers.
* `/motd` Display the current MOTD
* `/setmotd <message>` Set the MOTD
* `/mbmotd` Display the current Moderator MOTD
* `/setmbmotd <message>` Set the Moderator MOTD
* `/abmotd` Display the current Administrator MOTD
* `/setabmotd <message>` Set the Administrator MOTD
* `/nerdmessagereload` Reload the configuration file
* `/mail` Mail system commands
