package com.example.elibrary.lending.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private final JdbcClient jdbc;

    UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the user on first borrow; later calls refresh the username if the token carries one. */
    public UUID save(String subject, String username) {
        return jdbc.sql("insert into users (subject, username) values (:subject, :username) "
                        + "on conflict (subject) do update set username = coalesce(excluded.username, users.username) "
                        + "returning user_uuid")
                .param("subject", subject)
                .param("username", username)
                .query(UUID.class)
                .single();
    }

    /** Empty for someone who has never borrowed. */
    public Optional<UUID> find(String subject) {
        return jdbc.sql("select user_uuid from users where subject = :subject")
                .param("subject", subject)
                .query(UUID.class)
                .optional();
    }
}
