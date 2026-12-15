-- Reconciliation: licences must always match open loans.
--   total_licences = available_licences + (loans not yet returned)
-- "Not yet returned" includes loans past their due date until the job or a borrower closes them, because their
-- licence is not released until then. A healthy database returns no rows. Any row is an item whose
-- licence count has drifted from its loans, and needs investigating.
select l.item_id,
       l.total_licences,
       l.available_licences,
       count(o.id) as open_loans
from licence l
left join loan o on o.item_id = l.item_id and o.returned_at is null
group by l.item_id, l.total_licences, l.available_licences
having l.total_licences <> l.available_licences + count(o.id);
