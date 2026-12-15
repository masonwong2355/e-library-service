package com.example.elibrary.lending.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Licence counts. Each change is one conditional UPDATE, so two readers cannot both get the last licence,
 * and it runs in the same transaction as the loan it belongs to.
 */
@Repository
public class LicenceRepository {

    /** available is what a borrower could get right now, which includes licences held by expired loans. */
    public record Counts(int total, int available) {
    }

    private final JdbcClient jdbc;

    LicenceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns 0 when none is available, or when the item has no licences at all. */
    public int take(UUID itemId) {
        return jdbc.sql("update licence set available_licences = available_licences - 1 "
                        + "where item_id = :id and available_licences > 0")
                .param("id", itemId)
                .update();
    }

    /** Returns 0 when every licence is already back, so a licence is never given back twice. */
    public int giveBack(UUID itemId) {
        return jdbc.sql("update licence set available_licences = available_licences + 1 "
                        + "where item_id = :id and available_licences < total_licences")
                .param("id", itemId)
                .update();
    }

    public boolean exists(UUID itemId) {
        return jdbc.sql("select count(*) from licence where item_id = :id")
                .param("id", itemId)
                .query(Integer.class)
                .single() > 0;
    }

    /**
     * Ids with no licence row are missing from the result. A licence held by a loan that has expired counts as
     * available, because the next borrower takes it over on the spot; the stored counter only catches up when the
     * loan is closed. This keeps what is shown in step with what a borrow will do.
     */
    public Map<UUID, Counts> find(Collection<UUID> itemIds, Instant now) {
        var found = new HashMap<UUID, Counts>();
        if (itemIds.isEmpty()) {
            return found;
        }
        jdbc.sql("""
                        select l.item_id, l.total_licences, l.available_licences + count(o.id) as available
                        from licence l
                        left join loan o on o.item_id = l.item_id and o.returned_at is null and o.due_at <= :now
                        where l.item_id in (:ids)
                        group by l.item_id, l.total_licences, l.available_licences
                        """)
                .param("ids", itemIds)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .query((rs, row) -> {
                    found.put(rs.getObject("item_id", UUID.class),
                            new Counts(rs.getInt("total_licences"), rs.getInt("available")));
                    return null;
                })
                .list();
        return found;
    }
}
