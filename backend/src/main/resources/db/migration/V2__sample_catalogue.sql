-- Demo data with fixed ids so the README can show working requests. Text is placeholder, written for this project.
-- Ids: books 1000..., journals 2000... (the last digits are the row number).

create temporary table sample_book as
select * from (values
    (1, 'Pride and Prejudice', 'Jane Austen',         5),
    (2, 'Frankenstein',        'Mary Shelley',        5),
    (3, 'Moby-Dick',           'Herman Melville',     5),
    (4, 'Dracula',             'Bram Stoker',         5),
    (5, 'Jane Eyre',           'Charlotte Bronte',    5),
    (6, 'Great Expectations',  'Charles Dickens',     5),
    (7, 'The Time Machine',    'H. G. Wells',         1),
    (8, 'Walden',              'Henry David Thoreau', 2)
) as t (n, title, author, licences);

insert into book (id, title, author, description, content)
select ('10000000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid, title, author,
       'Sample description of ' || title || '.',
       'Sample content of ' || title || E'.\n\nThis stands in for the licensed file. It is only served to a reader with an active loan.'
from sample_book;

insert into licence (item_id, total_licences, available_licences)
select ('10000000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid, licences, licences from sample_book;

drop table sample_book;

-- Each issue of a journal is its own row, with the issue in the title.
create temporary table sample_journal as
select * from (values
    (1, 'Journal of Sample Computing - Issue 1',     'Demo Press',      3),
    (2, 'Journal of Sample Computing - Issue 2',     'Demo Press',      3),
    (3, 'Annals of Placeholder Economics - Issue 1', 'Demo Press',      2),
    (4, 'Annals of Placeholder Economics - Issue 2', 'Demo Press',      1),
    (5, 'Review of Imaginary Biology - Issue 1',     'Example Society', 2),
    (6, 'Review of Imaginary Biology - Issue 2',     'Example Society', 2)
) as t (n, title, publisher, licences);

insert into journal (id, title, publisher, description)
select ('20000000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid, title, publisher,
       'Sample description of ' || title || '.'
from sample_journal;

insert into licence (item_id, total_licences, available_licences)
select ('20000000-0000-4000-8000-' || lpad(n::text, 12, '0'))::uuid, licences, licences from sample_journal;

drop table sample_journal;

insert into article (journal_id, title, authors, abstract, content, start_page)
select j.id,
       'Sample article ' || n || ' of ' || j.title,
       'A. Author, B. Author',
       'Sample abstract.',
       'Sample article text. This stands in for the licensed file and is only served to a reader with an active loan.',
       1 + (n - 1) * 12
from journal j cross join generate_series(1, 3) as n;
