package com.example.elibrary.lending.repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * What an idempotent request created, per user and key. Generic: it knows operations and resource ids, not loans.
 * Plain SQL, because the table has a composite key and no behaviour, so an entity would add nothing.
 * shortcut: it sits in the lending module because it points at lending's users table; move it to shared
 * if a second module needs idempotency.
 */
@Repository
public class IdempotencyKeyRepository {

    public record Entry(String operation, String requestHash, UUID resourceId) {
    }

    private final JdbcClient jdbc;

    IdempotencyKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Entry> find(UUID userUuid, String key) {
        return jdbc.sql("select operation, request_hash, resource_id from idempotency_key "
                        + "where user_uuid = :user and key_value = :key")
                .param("user", userUuid)
                .param("key", key)
                .query((rs, row) -> new Entry(rs.getString("operation"), rs.getString("request_hash"),
                        rs.getObject("resource_id", UUID.class)))
                .optional();
    }

    public void save(UUID userUuid, String key, String operation, String requestHash, UUID resourceId) {
        jdbc.sql("insert into idempotency_key (user_uuid, key_value, operation, request_hash, resource_id) "
                        + "values (:user, :key, :operation, :hash, :resource)")
                .param("user", userUuid)
                .param("key", key)
                .param("operation", operation)
                .param("hash", requestHash)
                .param("resource", resourceId)
                .update();
    }

    public int deleteOlderThan(Duration age) {
        return jdbc.sql("delete from idempotency_key where created_at < now() - make_interval(secs => :secs)")
                .param("secs", age.toSeconds())
                .update();
    }

    /** SHA-256 of the operation and its inputs. The parts are joined with a character no UUID contains. */
    public static String fingerprint(String operation, String... parts) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((operation + "|" + String.join("|", parts)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
