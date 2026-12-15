-- A foreign key can say "a book row must point at a BOOK item", but not "every BOOK item must have a book row".
-- Catalog items are therefore created together with their subtype in one transaction. This lists any item
-- that was left without one (for example by a partial manual insert). A healthy database returns no rows.
select i.id, i.item_type, i.title
from catalog_item i
where (i.item_type = 'BOOK'    and not exists (select 1 from book b    where b.item_id = i.id))
   or (i.item_type = 'JOURNAL' and not exists (select 1 from journal j where j.item_id = i.id));
