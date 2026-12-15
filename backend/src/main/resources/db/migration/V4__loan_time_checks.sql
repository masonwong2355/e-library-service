-- A loan must make sense in time: it is due after it was borrowed, and it is not returned before it was borrowed.
-- The application already guarantees both; this makes the database refuse anything else.

-- Check the existing rows first, so a problem is named instead of failing with a bare constraint error.
do $$
declare
    impossible text;
begin
    select string_agg(id::text, ', ') into impossible
    from loan
    where due_at <= borrowed_at
       or (returned_at is not null and returned_at < borrowed_at);
    if impossible is not null then
        raise exception 'Cannot add loan time constraints: these loans have impossible times: %', impossible;
    end if;
end $$;

alter table loan add constraint loan_due_after_borrowed check (due_at > borrowed_at);
alter table loan add constraint loan_not_returned_before_borrowed check (returned_at is null or returned_at >= borrowed_at);
